package com.oai.geminilivetranslate.network

import android.os.SystemClock
import com.oai.geminilivetranslate.core.SessionLogger
import okhttp3.Call
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.io.InputStreamReader
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.ThreadLocalRandom
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/**
 * Pure Kotlin/OkHttp WebChannel transport for Google AI Studio `/v1/bidiGenerateContent`.
 *
 * Implements the exact 3-stream WebChannel lifecycle:
 *  1. Handshake (`VER=8`, `CVER=22`, `count=0`) -> extracts `gsessionid` + `SID`.
 *  2. Long-poll Backchannel (`RID=rpc`, UTF-16 length-prefixed framing) -> commits `AID` and
 *     dispatches decoded `ServerEvent`s, auto-reconnecting on transient EOF/IO errors.
 *  3. Single-flight Forward POST worker (batches up to 25 queued messages, commits `RID+1` and
 *     `ofs+N` strictly on HTTP 200 with valid 3-integer ACK array).
 */
internal class AiStudioWebChannelTransport(
    private val logger: SessionLogger,
    private val maxQueuedWireBytes: Long,
    private val listener: Listener,
) {
    interface Listener {
        fun onHandshakeComplete(sid: String, gsessionId: String)
        fun onServerEvent(event: AiStudioBidiJspbCodec.ServerEvent)
        fun onTransportError(error: Throwable)
        fun onTransportClosed(reason: String)
    }

    enum class FrameKind {
        SETUP,
        AUDIO,
        IMAGE,
        TEXT,
        MEDIA_END,
        CLIENT_CONTENT,
    }

    private data class QueuedMessage(
        val kind: FrameKind,
        val wireJson: String,
        val byteSize: Long,
        val diagnosticId: Long,
        val enqueuedAtMs: Long = SystemClock.elapsedRealtime(),
    )

    private val forwardClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    private val backchannelClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.SECONDS) // streaming long-poll
        .retryOnConnectionFailure(false)
        .build()

    private val closed = AtomicBoolean(false)
    private val terminalEmitted = AtomicBoolean(false)
    private val sendQueue = LinkedBlockingDeque<QueuedMessage>()
    private val queuedWireBytes = AtomicLong(0L)
    private val maxObservedQueuedBytes = AtomicLong(0L)
    private val backpressureEvents = AtomicLong(0L)
    private val forwardPostsSent = AtomicLong(0L)
    private val forwardMessagesSent = AtomicLong(0L)
    private val backchannelChunksReceived = AtomicLong(0L)
    private val backchannelReconnects = AtomicLong(0L)

    @Volatile private var auth: AiStudioSessionAuthProvider.AuthSnapshot? = null
    @Volatile private var sid: String = ""
    @Volatile private var gsessionId: String = ""
    @Volatile private var rid: Long = 0L
    @Volatile private var ofs: Long = 0L
    @Volatile private var currentAid: Long = 0L
    @Volatile private var firstBackchannelEstablished = false
    @Volatile private var activeBackchannelCall: Call? = null
    @Volatile private var activeForwardCall: Call? = null

    fun connect(authSnapshot: AiStudioSessionAuthProvider.AuthSnapshot) {
        if (closed.get()) return
        this.auth = authSnapshot
        this.rid = ThreadLocalRandom.current().nextLong(10_000L, 90_000L)
        this.ofs = 0L
        this.currentAid = 0L

        performHandshake(authSnapshot)
        listener.onHandshakeComplete(sid, gsessionId)

        thread(name = "AiStudioWC-Backchannel", isDaemon = true) {
            runBackchannelLoop()
        }
        thread(name = "AiStudioWC-Forward", isDaemon = true) {
            runForwardLoop()
        }
    }

    fun enqueue(
        kind: FrameKind,
        wireJson: String,
        diagnosticId: Long = 0L,
        dropOlderSameKindIfImage: Boolean = false,
    ): GeminiLiveClient.SendResult {
        if (closed.get()) return GeminiLiveClient.SendResult.CLOSED
        val bytes = wireJson.length.toLong()

        if (dropOlderSameKindIfImage && kind == FrameKind.IMAGE) {
            // Keep screen description ultra-fresh by replacing any still-queued older JPEG frame
            val iter = sendQueue.iterator()
            while (iter.hasNext()) {
                val existing = iter.next()
                if (existing.kind == FrameKind.IMAGE) {
                    iter.remove()
                    queuedWireBytes.addAndGet(-existing.byteSize)
                    logger.log(
                        3,
                        TAG,
                        "QUEUE_DROP_STALE_IMAGE droppedId=${existing.diagnosticId} newId=$diagnosticId",
                    )
                }
            }
        }

        val projected = queuedWireBytes.get() + bytes
        if (kind != FrameKind.SETUP && maxQueuedWireBytes > 0L && projected > maxQueuedWireBytes) {
            backpressureEvents.incrementAndGet()
            logger.log(
                1,
                TAG,
                "BACKPRESSURE kind=$kind id=$diagnosticId queued=$projected limit=$maxQueuedWireBytes queueSize=${sendQueue.size}",
            )
            return GeminiLiveClient.SendResult.BACKPRESSURED
        }

        sendQueue.offerLast(QueuedMessage(kind, wireJson, bytes, diagnosticId))
        val nowQueued = queuedWireBytes.addAndGet(bytes)
        updateMaxQueued(nowQueued)
        return GeminiLiveClient.SendResult.SENT
    }

    fun backpressureStats(): GeminiLiveClient.BackpressureStats = GeminiLiveClient.BackpressureStats(
        queuedWireBytes = queuedWireBytes.get().coerceAtLeast(0L),
        maxObservedWireBytes = maxObservedQueuedBytes.get(),
        backpressureEvents = backpressureEvents.get(),
    )

    fun close(graceful: Boolean = true, reason: String = "client-close") {
        if (!closed.compareAndSet(false, true)) return
        logger.log(
            2,
            TAG,
            "TRANSPORT_CLOSE graceful=$graceful reason=$reason sid=${sid.take(8)} " +
                "rid=$rid ofs=$ofs aid=$currentAid posts=${forwardPostsSent.get()} " +
                "msgs=${forwardMessagesSent.get()} bcChunks=${backchannelChunksReceived.get()} " +
                "bcReconnects=${backchannelReconnects.get()}",
        )
        runCatching { activeBackchannelCall?.cancel() }
        runCatching { activeForwardCall?.cancel() }
        sendQueue.clear()
        queuedWireBytes.set(0L)

        if (graceful && sid.isNotEmpty()) {
            val snapshot = auth
            if (snapshot != null) {
                thread(name = "AiStudioWC-Terminate", isDaemon = true) {
                    sendTerminate(snapshot)
                }
            }
        }
        emitClosedOnce(reason)
    }

    private fun performHandshake(authSnapshot: AiStudioSessionAuthProvider.AuthSnapshot) {
        val startedAt = SystemClock.elapsedRealtime()
        val url = ENDPOINT_URL.toHttpUrl().newBuilder()
            .addQueryParameter("VER", "8")
            .addQueryParameter("RID", rid.toString())
            .addQueryParameter("CVER", "22")
            .addQueryParameter("X-HTTP-Session-Id", "gsessionid")
            .addQueryParameter("zx", randomZx())
            .addQueryParameter("t", "1")
            .build()

        val form = FormBody.Builder()
            .add("count", "0")
            .build()

        val request = applyCommonHeaders(
            Request.Builder()
                .url(url)
                .post(form)
                .header("X-WebChannel-Content-Type", "application/json+protobuf"),
            authSnapshot,
        ).build()
        logger.log(
            2,
            TAG,
            "HANDSHAKE_TX rid=$rid tier=${authSnapshot.g1Tier ?: "none"} authUser=${authSnapshot.authUser} " +
                "visitId=${authSnapshot.visitId.take(8)}... wcContentType=application/json+protobuf",
        )

        forwardClient.newCall(request).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            val elapsed = SystemClock.elapsedRealtime() - startedAt
            val respGsession = resp.header("X-HTTP-Session-Id")
                ?: resp.header("gsessionid")
                ?: ""
            if (!resp.isSuccessful) {
                logger.log(
                    0,
                    TAG,
                    "HANDSHAKE_HTTP_FAIL status=${resp.code} ms=$elapsed gsessionPresent=${respGsession.isNotEmpty()} " +
                        "body=${body.take(400)}",
                )
                throw IOException("WEBCHANNEL_HANDSHAKE_HTTP_${resp.code}: ${body.take(240)}")
            }
            val parsedSid = AiStudioBidiJspbCodec.parseHandshakeSid(body)
            if (parsedSid.isNullOrBlank()) {
                logger.log(
                    0,
                    TAG,
                    "HANDSHAKE_SID_MISSING status=${resp.code} ms=$elapsed gsessionPresent=${respGsession.isNotEmpty()} " +
                        "body=${body.take(400)}",
                )
                throw IOException("WEBCHANNEL_HANDSHAKE_NO_SID: ${body.take(200)}")
            }
            sid = parsedSid
            gsessionId = respGsession
            rid += 1L
            if (gsessionId.isBlank()) {
                logger.log(
                    1,
                    TAG,
                    "HANDSHAKE_GSESSION_MISSING respHeaders=[${resp.headers.names().joinToString(",")}]",
                )
            }
            logger.log(
                2,
                TAG,
                "HANDSHAKE_OK status=${resp.code} ms=$elapsed sid=${sid.take(10)}... " +
                    "gsession=${if (gsessionId.isNotEmpty()) "${gsessionId.take(10)}..." else "<none>"} " +
                    "nextRid=$rid bodyLen=${body.length}",
            )
        }
    }

    private fun runForwardLoop() {
        val batch = ArrayList<QueuedMessage>(MAX_BATCH_SIZE)
        while (!closed.get()) {
            try {
                val first = sendQueue.poll(500L, TimeUnit.MILLISECONDS) ?: continue
                batch.clear()
                batch.add(first)
                while (batch.size < MAX_BATCH_SIZE) {
                    val next = sendQueue.pollFirst() ?: break
                    batch.add(next)
                }
                var batchBytes = 0L
                for (item in batch) batchBytes += item.byteSize
                queuedWireBytes.addAndGet(-batchBytes)

                sendForwardBatch(batch)
            } catch (e: InterruptedException) {
                if (closed.get()) break
            } catch (e: Throwable) {
                if (closed.get()) break
                logger.log(0, TAG, "FORWARD_LOOP_FATAL: ${e.message}", e)
                emitErrorOnce(e)
                close(graceful = false, reason = "forward-error:${e.message}")
                break
            }
        }
    }

    private fun sendForwardBatch(batch: List<QueuedMessage>) {
        val snapshot = auth ?: throw IllegalStateException("MISSING_AUTH_SNAPSHOT")
        val localRid = rid
        val localOfs = ofs
        val localAid = currentAid
        val startedAt = SystemClock.elapsedRealtime()

        val urlBuilder = ENDPOINT_URL.toHttpUrl().newBuilder()
            .addQueryParameter("VER", "8")
        if (gsessionId.isNotBlank()) {
            urlBuilder.addQueryParameter("gsessionid", gsessionId)
        }
        val url = urlBuilder
            .addQueryParameter("SID", sid)
            .addQueryParameter("RID", localRid.toString())
            .addQueryParameter("AID", localAid.toString())
            .addQueryParameter("zx", randomZx())
            .addQueryParameter("t", "1")
            .build()

        val formBuilder = FormBody.Builder()
            .add("count", batch.size.toString())
            .add("ofs", localOfs.toString())

        batch.forEachIndexed { idx, msg ->
            formBuilder.add("req${idx}___data__", msg.wireJson)
        }

        val request = applyCommonHeaders(Request.Builder().url(url).post(formBuilder.build()), snapshot).build()
        val call = forwardClient.newCall(request)
        activeForwardCall = call

        val kindsSummary = batch.groupBy { it.kind.name }.entries.joinToString(",") { "${it.key}x${it.value.size}" }
        val totalWireChars = batch.sumOf { it.wireJson.length }

        call.execute().use { resp ->
            activeForwardCall = null
            val body = resp.body?.string().orEmpty()
            val elapsed = SystemClock.elapsedRealtime() - startedAt
            if (!resp.isSuccessful) {
                logger.log(
                    0,
                    TAG,
                    "FORWARD_HTTP_FAIL status=${resp.code} ms=$elapsed rid=$localRid ofs=$localOfs aid=$localAid " +
                        "kinds=$kindsSummary chars=$totalWireChars body=${body.take(400)}",
                )
                throw IOException("WEBCHANNEL_FORWARD_HTTP_${resp.code}: ${body.take(240)}")
            }
            if (!AiStudioBidiJspbCodec.isValidForwardAck(body)) {
                logger.log(
                    0,
                    TAG,
                    "FORWARD_INVALID_ACK status=${resp.code} ms=$elapsed rid=$localRid ofs=$localOfs " +
                        "kinds=$kindsSummary body=${body.take(300)}",
                )
                throw IOException("WEBCHANNEL_FORWARD_INVALID_ACK: ${body.take(200)}")
            }

            // Commit RID + 1 and ofs + N only after valid HTTP 200 + 3-int ACK
            rid = localRid + 1L
            ofs = localOfs + batch.size.toLong()
            val postCount = forwardPostsSent.incrementAndGet()
            val msgCount = forwardMessagesSent.addAndGet(batch.size.toLong())

            val hasSetupOrControl = batch.any {
                it.kind == FrameKind.SETUP || it.kind == FrameKind.MEDIA_END ||
                    it.kind == FrameKind.TEXT || it.kind == FrameKind.CLIENT_CONTENT
            }
            if (hasSetupOrControl || postCount <= 5L || postCount % 20L == 0L) {
                logger.log(
                    2,
                    TAG,
                    "FORWARD_ACK_OK post=#$postCount msgs=$msgCount ms=$elapsed rid=$localRid->$rid " +
                        "ofs=$localOfs->$ofs aid=$localAid kinds=$kindsSummary chars=$totalWireChars ack=${body.trim().take(48)}",
                )
            }
        }
    }

    private fun runBackchannelLoop() {
        var consecutiveErrors = 0
        while (!closed.get()) {
            val snapshot = auth ?: break
            val startedAt = SystemClock.elapsedRealtime()
            val urlBuilder = ENDPOINT_URL.toHttpUrl().newBuilder()
                .addQueryParameter("VER", "8")
                .addQueryParameter("RID", "rpc")
                .addQueryParameter("SID", sid)
            if (gsessionId.isNotBlank()) {
                urlBuilder.addQueryParameter("gsessionid", gsessionId)
            }
            val url = urlBuilder
                .addQueryParameter("AID", currentAid.toString())
                .addQueryParameter("CI", "0")
                .addQueryParameter("TYPE", "xmlhttp")
                .addQueryParameter("zx", randomZx())
                .addQueryParameter("t", "1")
                .build()

            val request = applyCommonHeaders(Request.Builder().url(url).get(), snapshot).build()
            val call = backchannelClient.newCall(request)
            activeBackchannelCall = call

            logger.log(
                2,
                TAG,
                "BACKCHANNEL_OPEN aid=$currentAid reconnects=${backchannelReconnects.get()} sid=${sid.take(10)}...",
            )

            try {
                call.execute().use { resp ->
                    val elapsed = SystemClock.elapsedRealtime() - startedAt
                    if (!resp.isSuccessful) {
                        val errBody = runCatching { resp.body?.string().orEmpty() }.getOrDefault("")
                        logger.log(
                            0,
                            TAG,
                            "BACKCHANNEL_HTTP_FAIL status=${resp.code} ms=$elapsed aid=$currentAid body=${errBody.take(400)}",
                        )
                        throw IOException("WEBCHANNEL_BACKCHANNEL_HTTP_${resp.code}: ${errBody.take(220)}")
                    }

                    firstBackchannelEstablished = true
                    consecutiveErrors = 0
                    logger.log(
                        2,
                        TAG,
                        "BACKCHANNEL_CONNECTED status=${resp.code} ms=$elapsed aid=$currentAid " +
                            "contentType=${resp.header("Content-Type") ?: "none"}",
                    )

                    val body = resp.body ?: throw IOException("WEBCHANNEL_BACKCHANNEL_EMPTY_BODY")
                    val reader = InputStreamReader(body.byteStream(), Charsets.UTF_8)
                    val charBuf = CharArray(8192)
                    val pendingBuf = StringBuilder(16_384)

                    while (!closed.get()) {
                        val read = reader.read(charBuf)
                        if (read < 0) {
                            logger.log(2, TAG, "BACKCHANNEL_EOF aid=$currentAid chunks=${backchannelChunksReceived.get()}")
                            break
                        }
                        if (read == 0) continue
                        pendingBuf.append(charBuf, 0, read)
                        val parsed = AiStudioBidiJspbCodec.parseLengthPrefixedFrames(pendingBuf.toString())
                        pendingBuf.setLength(0)
                        if (parsed.remaining.isNotEmpty()) {
                            pendingBuf.append(parsed.remaining)
                        }
                        for (frameJson in parsed.frames) {
                            val chunkNum = backchannelChunksReceived.incrementAndGet()
                            processBackchannelFrame(chunkNum, frameJson)
                        }
                    }
                }
                activeBackchannelCall = null

                if (!closed.get()) {
                    // Clean EOF on long-poll -> reconnect preserving SID, gsessionid, AID
                    val rc = backchannelReconnects.incrementAndGet()
                    logger.log(2, TAG, "BACKCHANNEL_RECONNECT_AFTER_EOF count=$rc aid=$currentAid")
                }
            } catch (e: Throwable) {
                activeBackchannelCall = null
                if (closed.get()) break
                consecutiveErrors++
                logger.log(
                    if (firstBackchannelEstablished && consecutiveErrors <= MAX_RECONNECT_ERRORS) 1 else 0,
                    TAG,
                    "BACKCHANNEL_ERROR attempt=$consecutiveErrors established=$firstBackchannelEstablished " +
                        "aid=$currentAid err=${e.message}",
                    e,
                )
                if (!firstBackchannelEstablished || consecutiveErrors > MAX_RECONNECT_ERRORS) {
                    emitErrorOnce(e)
                    close(graceful = false, reason = "backchannel-error:${e.message}")
                    break
                }
                val rc = backchannelReconnects.incrementAndGet()
                val backoffMs = (400L * consecutiveErrors).coerceAtMost(2_000L)
                logger.log(1, TAG, "BACKCHANNEL_RETRY_SCHEDULED count=$rc backoffMs=$backoffMs aid=$currentAid")
                try {
                    Thread.sleep(backoffMs)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }
    }

    private fun processBackchannelFrame(chunkNum: Long, frameJson: String) {
        if (chunkNum <= 5L) {
            logger.log(2, TAG, "BACKCHANNEL_RAW_FRAME chunk=#$chunkNum len=${frameJson.length} body=${frameJson.take(600)}")
        }
        val envelopes = AiStudioBidiJspbCodec.decodeBackchannelFrame(frameJson)
        if (envelopes.isEmpty()) {
            logger.log(3, TAG, "BACKCHANNEL_EMPTY_FRAME chunk=#$chunkNum raw=${frameJson.take(160)}")
            return
        }
        for (env in envelopes) {
            if (env.serverAid > 0L && env.serverAid <= currentAid) {
                logger.log(3, TAG, "BACKCHANNEL_DUP_SKIP serverAid=${env.serverAid} currentAid=$currentAid")
                continue
            }
            for (event in env.events) {
                when (event) {
                    is AiStudioBidiJspbCodec.ServerEvent.RpcError -> {
                        val rawDetail = event.rawJson.ifBlank { env.rawSnippet }.take(600)
                        logger.log(
                            0,
                            TAG,
                            "SERVER_RPC_ERROR aid=${env.serverAid} code=${event.code} http=${event.httpStatus} " +
                                "msg=${event.message} raw=$rawDetail",
                        )
                        listener.onServerEvent(event)
                        val suffix = if (event.code < 0 && rawDetail.isNotBlank()) " raw=${rawDetail.take(240)}" else ""
                        emitErrorOnce(
                            IOException("AI_STUDIO_RPC_${event.code}(HTTP_${event.httpStatus}): ${event.message}$suffix"),
                        )
                        close(graceful = false, reason = "rpc-error-${event.code}")
                        return
                    }

                    is AiStudioBidiJspbCodec.ServerEvent.Control -> {
                        if (event.kind != "noop") {
                            logger.log(2, TAG, "SERVER_CONTROL aid=${env.serverAid} kind=${event.kind}")
                        }
                        if (event.kind == "close" || event.kind == "stop") {
                            listener.onServerEvent(event)
                            close(graceful = false, reason = "server-${event.kind}")
                            return
                        }
                    }

                    else -> {
                        listener.onServerEvent(event)
                    }
                }
            }
            if (env.serverAid > currentAid) {
                currentAid = env.serverAid
            }
        }
    }

    private fun sendTerminate(authSnapshot: AiStudioSessionAuthProvider.AuthSnapshot) {
        val urlBuilder = ENDPOINT_URL.toHttpUrl().newBuilder()
            .addQueryParameter("VER", "8")
        if (gsessionId.isNotBlank()) {
            urlBuilder.addQueryParameter("gsessionid", gsessionId)
        }
        val url = urlBuilder
            .addQueryParameter("SID", sid)
            .addQueryParameter("RID", rid.toString())
            .addQueryParameter("AID", currentAid.toString())
            .addQueryParameter("TYPE", "terminate")
            .addQueryParameter("zx", randomZx())
            .build()
        val req = applyCommonHeaders(
            Request.Builder().url(url).post(FormBody.Builder().build()),
            authSnapshot,
        ).build()
        runCatching {
            forwardClient.newCall(req).execute().use { resp ->
                logger.log(3, TAG, "TERMINATE_SENT status=${resp.code}")
            }
        }
    }

    private fun applyCommonHeaders(
        builder: Request.Builder,
        authSnapshot: AiStudioSessionAuthProvider.AuthSnapshot,
    ): Request.Builder {
        builder
            .header("Authorization", authSnapshot.freshAuthorizationHeader())
            .header("Cookie", authSnapshot.cookieHeader)
            .header("Origin", AiStudioSessionAuthProvider.ORIGIN)
            .header("Referer", AiStudioSessionAuthProvider.REFERER)
            .header("User-Agent", authSnapshot.userAgent)
            .header("X-Goog-Api-Key", authSnapshot.apiKey)
            .header("X-Goog-AuthUser", authSnapshot.authUser)
            .header("X-AIStudio-Visit-Id", authSnapshot.visitId)
            .header("X-User-Agent", "grpc-web-javascript/0.1")
        if (!authSnapshot.g1Tier.isNullOrBlank()) {
            builder.header("X-AIStudio-G1-Tier", authSnapshot.g1Tier)
        }
        return builder
    }

    private fun updateMaxQueued(current: Long) {
        while (true) {
            val prev = maxObservedQueuedBytes.get()
            if (current <= prev) break
            if (maxObservedQueuedBytes.compareAndSet(prev, current)) break
        }
    }

    private fun emitErrorOnce(error: Throwable) {
        if (terminalEmitted.compareAndSet(false, true)) {
            listener.onTransportError(error)
        }
    }

    private fun emitClosedOnce(reason: String) {
        if (terminalEmitted.compareAndSet(false, true)) {
            listener.onTransportClosed(reason)
        }
    }

    private fun randomZx(): String {
        val chars = "abcdefghijklmnopqrstuvwxyz0123456789"
        val sb = StringBuilder(12)
        val rnd = ThreadLocalRandom.current()
        for (i in 0 until 12) sb.append(chars[rnd.nextInt(chars.length)])
        return sb.toString()
    }

    companion object {
        private const val TAG = "AiStudioWC"
        private const val ENDPOINT_URL =
            "https://webchannel-alkalimakersuite-pa.clients6.google.com/v1/bidiGenerateContent"
        private const val MAX_BATCH_SIZE = 25
        private const val MAX_RECONNECT_ERRORS = 4
    }
}
