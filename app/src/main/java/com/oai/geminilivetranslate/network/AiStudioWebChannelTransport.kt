package com.oai.geminilivetranslate.network

import android.os.SystemClock
import com.oai.geminilivetranslate.core.SessionLogger
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.ThreadLocalRandom
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * Direct WebChannel transport for Google AI Studio `/v1/bidiGenerateContent`.
 *
 * Executes Handshake, Forward POST, streaming Backchannel, and Terminate via Chromium's native
 * `fetch(..., { credentials: 'include' })` inside `AiStudioWaaWebViewHost` on
 * `https://aistudio.google.com` so TLS/HTTP2 fingerprint, browser headers (`Sec-Fetch-*`,
 * `Sec-Ch-Ua*`), cookies, and BotGuard WAA VM all share the exact same Chromium origin.
 */
internal class AiStudioWebChannelTransport(
    private val webHost: AiStudioWaaWebViewHost,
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
    private val activeBackchannelStreamId = AtomicInteger(0)

    @Volatile private var auth: AiStudioSessionAuthProvider.AuthSnapshot? = null
    @Volatile private var sid: String = ""
    @Volatile private var gsessionId: String = ""
    @Volatile private var rid: Long = 0L
    @Volatile private var ofs: Long = 0L
    @Volatile private var currentAid: Long = 0L
    @Volatile private var firstBackchannelEstablished = false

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
        val streamId = activeBackchannelStreamId.getAndSet(0)
        if (streamId > 0) {
            runCatching { webHost.wcCloseBackchannel(streamId) }
        }
        sendQueue.clear()
        queuedWireBytes.set(0L)

        if (graceful && sid.isNotEmpty()) {
            val snapshot = auth
            if (snapshot != null) {
                runCatching { sendTerminate(snapshot) }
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
            .toString()

        val headers = buildBrowserHeaders(
            authSnapshot = authSnapshot,
            contentType = "application/x-www-form-urlencoded",
            webChannelContentType = "application/json+protobuf",
        )
        logger.log(
            2,
            TAG,
            "HANDSHAKE_TX via=chromium_fetch rid=$rid tier=${authSnapshot.g1Tier ?: "none"} authUser=${authSnapshot.authUser} " +
                "visitId=${authSnapshot.visitId.take(8)}... extBinLen=${authSnapshot.ext519733851Bin?.length ?: 0} " +
                "wcContentType=application/json+protobuf",
        )

        val resp = webHost.wcFetchText(
            method = "POST",
            url = url,
            headers = headers,
            body = "count=0",
            timeoutMs = 25_000L,
        )
        val elapsed = SystemClock.elapsedRealtime() - startedAt
        val body = resp.body
        val respGsession = resp.gsessionId
        if (resp.status !in 200..299) {
            logger.log(
                0,
                TAG,
                "HANDSHAKE_HTTP_FAIL status=${resp.status} ms=$elapsed gsessionPresent=${respGsession.isNotEmpty()} " +
                    "body=${body.take(400)}",
            )
            throw IOException("WEBCHANNEL_HANDSHAKE_HTTP_${resp.status}: ${body.take(240)}")
        }
        val parsedSid = AiStudioBidiJspbCodec.parseHandshakeSid(body)
        if (parsedSid.isNullOrBlank()) {
            logger.log(
                0,
                TAG,
                "HANDSHAKE_SID_MISSING status=${resp.status} ms=$elapsed gsessionPresent=${respGsession.isNotEmpty()} " +
                    "body=${body.take(400)}",
            )
            throw IOException("WEBCHANNEL_HANDSHAKE_NO_SID: ${body.take(200)}")
        }
        sid = parsedSid
        gsessionId = respGsession
        rid += 1L
        if (gsessionId.isBlank()) {
            logger.log(1, TAG, "HANDSHAKE_GSESSION_MISSING via=chromium_fetch")
        }
        logger.log(
            2,
            TAG,
            "HANDSHAKE_OK via=chromium_fetch status=${resp.status} ms=$elapsed sid=${sid.take(10)}... " +
                "gsession=${if (gsessionId.isNotEmpty()) "${gsessionId.take(10)}..." else "<none>"} " +
                "nextRid=$rid bodyLen=${body.length}",
        )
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
            .toString()

        val form = StringBuilder(batch.sumOf { it.wireJson.length } + 64)
        form.append("count=").append(batch.size)
        form.append("&ofs=").append(localOfs)
        batch.forEachIndexed { idx, msg ->
            form.append("&req").append(idx).append("___data__=")
            form.append(URLEncoder.encode(msg.wireJson, "UTF-8"))
        }

        val headers = buildBrowserHeaders(
            authSnapshot = snapshot,
            contentType = "application/x-www-form-urlencoded",
        )
        val kindsSummary = batch.groupBy { it.kind.name }.entries.joinToString(",") { "${it.key}x${it.value.size}" }
        val totalWireChars = batch.sumOf { it.wireJson.length }

        val resp = webHost.wcFetchText(
            method = "POST",
            url = url,
            headers = headers,
            body = form.toString(),
            timeoutMs = 30_000L,
        )
        val body = resp.body
        val elapsed = SystemClock.elapsedRealtime() - startedAt
        if (resp.status !in 200..299) {
            logger.log(
                0,
                TAG,
                "FORWARD_HTTP_FAIL status=${resp.status} ms=$elapsed rid=$localRid ofs=$localOfs aid=$localAid " +
                    "kinds=$kindsSummary chars=$totalWireChars body=${body.take(400)}",
            )
            throw IOException("WEBCHANNEL_FORWARD_HTTP_${resp.status}: ${body.take(240)}")
        }
        if (!AiStudioBidiJspbCodec.isValidForwardAck(body)) {
            logger.log(
                0,
                TAG,
                "FORWARD_INVALID_ACK status=${resp.status} ms=$elapsed rid=$localRid ofs=$localOfs " +
                    "kinds=$kindsSummary body=${body.take(300)}",
            )
            throw IOException("WEBCHANNEL_FORWARD_INVALID_ACK: ${body.take(200)}")
        }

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
                "FORWARD_ACK_OK via=chromium_fetch post=#$postCount msgs=$msgCount ms=$elapsed rid=$localRid->$rid " +
                    "ofs=$localOfs->$ofs aid=$localAid kinds=$kindsSummary chars=$totalWireChars ack=${body.trim().take(48)}",
            )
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
                .toString()

            val headers = buildBrowserHeaders(authSnapshot = snapshot)
            logger.log(
                2,
                TAG,
                "BACKCHANNEL_OPEN via=chromium_fetch aid=$currentAid reconnects=${backchannelReconnects.get()} sid=${sid.take(10)}...",
            )

            val doneLatch = CountDownLatch(1)
            val streamErr = AtomicReference<Throwable?>(null)
            val pendingBuf = StringBuilder(16_384)
            val pendingLock = Any()

            try {
                val streamId = webHost.wcOpenBackchannel(
                    url = url,
                    headers = headers,
                    streamListener = object : AiStudioWaaWebViewHost.BackchannelStreamListener {
                        override fun onConnected(status: Int, contentType: String) {
                            val elapsed = SystemClock.elapsedRealtime() - startedAt
                            firstBackchannelEstablished = true
                            consecutiveErrors = 0
                            logger.log(
                                2,
                                TAG,
                                "BACKCHANNEL_CONNECTED via=chromium_fetch status=$status ms=$elapsed aid=$currentAid " +
                                    "contentType=${contentType.ifBlank { "none" }}",
                            )
                        }

                        override fun onHttpFail(status: Int, body: String) {
                            val elapsed = SystemClock.elapsedRealtime() - startedAt
                            logger.log(
                                0,
                                TAG,
                                "BACKCHANNEL_HTTP_FAIL status=$status ms=$elapsed aid=$currentAid body=${body.take(400)}",
                            )
                            streamErr.compareAndSet(null, IOException("WEBCHANNEL_BACKCHANNEL_HTTP_${status}: ${body.take(220)}"))
                            doneLatch.countDown()
                        }

                        override fun onChunk(text: String) {
                            if (closed.get() || text.isEmpty()) return
                            val frames: List<String> = synchronized(pendingLock) {
                                pendingBuf.append(text)
                                val parsed = AiStudioBidiJspbCodec.parseLengthPrefixedFrames(pendingBuf.toString())
                                pendingBuf.setLength(0)
                                if (parsed.remaining.isNotEmpty()) {
                                    pendingBuf.append(parsed.remaining)
                                }
                                parsed.frames
                            }
                            for (frameJson in frames) {
                                if (closed.get()) break
                                val chunkNum = backchannelChunksReceived.incrementAndGet()
                                processBackchannelFrame(chunkNum, frameJson)
                            }
                        }

                        override fun onEof() {
                            logger.log(2, TAG, "BACKCHANNEL_EOF aid=$currentAid chunks=${backchannelChunksReceived.get()}")
                            doneLatch.countDown()
                        }

                        override fun onError(message: String) {
                            streamErr.compareAndSet(null, IOException("WEBCHANNEL_BACKCHANNEL_FETCH_ERR: $message"))
                            doneLatch.countDown()
                        }
                    },
                )
                activeBackchannelStreamId.set(streamId)

                while (!closed.get()) {
                    if (doneLatch.await(500L, TimeUnit.MILLISECONDS)) break
                }
                activeBackchannelStreamId.compareAndSet(streamId, 0)

                val err = streamErr.get()
                if (err != null) {
                    throw err
                }
                if (!closed.get()) {
                    val rc = backchannelReconnects.incrementAndGet()
                    logger.log(2, TAG, "BACKCHANNEL_RECONNECT_AFTER_EOF count=$rc aid=$currentAid")
                }
            } catch (e: Throwable) {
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
            .toString()
        val headers = buildBrowserHeaders(authSnapshot = authSnapshot)
        webHost.wcTerminate(url, headers)
        logger.log(3, TAG, "TERMINATE_DISPATCHED via=chromium_fetch")
    }

    private fun buildBrowserHeaders(
        authSnapshot: AiStudioSessionAuthProvider.AuthSnapshot,
        contentType: String? = null,
        webChannelContentType: String? = null,
    ): Map<String, String> {
        val headers = LinkedHashMap<String, String>(10)
        headers["Authorization"] = authSnapshot.freshAuthorizationHeader()
        headers["X-Goog-Api-Key"] = authSnapshot.apiKey
        headers["X-Goog-AuthUser"] = authSnapshot.authUser
        headers["X-AIStudio-Visit-Id"] = authSnapshot.visitId
        headers["X-User-Agent"] = "grpc-web-javascript/0.1"
        if (!authSnapshot.g1Tier.isNullOrBlank()) {
            headers["X-AIStudio-G1-Tier"] = authSnapshot.g1Tier
        }
        if (!authSnapshot.ext519733851Bin.isNullOrBlank()) {
            headers["X-Goog-Ext-519733851-Bin"] = authSnapshot.ext519733851Bin
        }
        if (!contentType.isNullOrBlank()) {
            headers["Content-Type"] = contentType
        }
        if (!webChannelContentType.isNullOrBlank()) {
            headers["X-WebChannel-Content-Type"] = webChannelContentType
        }
        return headers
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
