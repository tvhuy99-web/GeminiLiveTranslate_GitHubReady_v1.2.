package com.oai.geminilivetranslate.network

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.widget.FrameLayout
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.oai.geminilivetranslate.GeminiTranslateApp
import com.oai.geminilivetranslate.core.SessionLogger
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URI
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Ultra-thin hidden Chromium WebView host on `https://aistudio.google.com` whose ONLY jobs are:
 *  1. Passively sniff AI Studio's real RPC keys directly from outgoing requests:
 *     - MakerSuite `x-goog-api-key` from `alkalimakersuite-pa.clients6.google.com` /
 *       `webchannel-alkalimakersuite-pa.clients6.google.com`
 *     - WAA `x-goog-api-key` from `waa-pa.clients6.google.com` (distinct Google project!)
 *     plus `x-aistudio-visit-id`, `x-goog-authuser`, and `x-aistudio-g1-tier`.
 *  2. Execute Google's official BotGuard interpreter (downloaded by Kotlin OkHttp and evaluated
 *     via `evaluateJavascript` to bypass `require-trusted-types-for 'script'` CSP cleanly) and
 *     run `vm.a(program, ...)` -> `asyncSnapshotFn` to produce fresh `!` proofs.
 *
 * It NEVER loads `/live` UI or clicks any DOM buttons.
 */
internal class AiStudioWaaWebViewHost(
    private val appContext: Context,
    private val logger: SessionLogger,
) {
    data class SniffedConfig(
        val apiKey: String,
        val waaApiKey: String,
        val visitId: String,
        val authUser: String,
        val g1Tier: String?,
        val userAgent: String,
        val ext519733851Bin: String?,
    )

    data class WaaChallenge(
        val interpreterUrl: String,
        val interpreterJs: String,
        val interpreterHash: String,
        val program: String,
        val globalName: String,
        val slotShape: String,
    )

    private val main = Handler(Looper.getMainLooper())
    private val closed = AtomicBoolean(false)
    private val signSeq = AtomicInteger(0)
    private val signLock = Any()

    @Volatile private var webView: WebView? = null
    @Volatile private var hostContainer: FrameLayout? = null
    @Volatile private var attachedToWindow: Boolean = false
    @Volatile private var userAgent: String = ""
    private val generate204Count = AtomicInteger(0)
    @Volatile private var lastGenerate204AtMs: Long = 0L
    @Volatile private var sniffedMakerSuiteKey: String = cachedMakerSuiteKey
    @Volatile private var sniffedMakerSuiteHost: String = if (cachedMakerSuiteKey.isNotEmpty()) "cache" else ""
    @Volatile private var sniffedWaaKey: String = cachedWaaKey
    @Volatile private var sniffedWaaHost: String = if (cachedWaaKey.isNotEmpty()) "cache" else ""
    @Volatile private var sniffedVisitId: String = ""
    @Volatile private var sniffedAuthUser: String = "0"
    @Volatile private var sniffedG1Tier: String? = null
    @Volatile private var sniffedExt519733851Bin: String = cachedExt519733851Bin
    @Volatile private var sniffedWaaRequestKey: String = ""
    @Volatile private var pageLoaded = false

    private val seenClients6Hosts = ConcurrentHashMap.newKeySet<String>()
    private val ignoredHostsLogged = ConcurrentHashMap.newKeySet<String>()
    private val makerSuiteKeyLatch = CountDownLatch(if (cachedMakerSuiteKey.isNotEmpty()) 0 else 1)
    private val waaKeyLatch = CountDownLatch(if (cachedWaaKey.isNotEmpty()) 0 else 1)
    private val extBinLatch = CountDownLatch(if (cachedExt519733851Bin.isNotEmpty()) 0 else 1)
    private val pageLoadedLatch = CountDownLatch(1)
    private val vmReadyLatch = CountDownLatch(1)
    private val vmErrorRef = AtomicReference<String?>(null)
    private val vmReady = AtomicBoolean(false)

    private data class PendingSign(
        val latch: CountDownLatch = CountDownLatch(1),
        val proof: AtomicReference<String?> = AtomicReference(null),
        val error: AtomicReference<String?> = AtomicReference(null),
        val startedAtMs: Long = SystemClock.elapsedRealtime(),
    )

    data class FetchResult(
        val status: Int,
        val body: String,
        val gsessionId: String,
    )

    interface BackchannelStreamListener {
        fun onConnected(status: Int, contentType: String)
        fun onHttpFail(status: Int, body: String)
        fun onChunk(text: String)
        fun onEof()
        fun onError(message: String)
    }

    private data class PendingFetch(
        val latch: CountDownLatch = CountDownLatch(1),
        val result: AtomicReference<FetchResult?> = AtomicReference(null),
        val error: AtomicReference<String?> = AtomicReference(null),
    )

    private val pendingSigns = ConcurrentHashMap<Int, PendingSign>()
    private val fetchSeq = AtomicInteger(0)
    private val pendingFetches = ConcurrentHashMap<Int, PendingFetch>()
    private val streamSeq = AtomicInteger(0)
    private val activeStreams = ConcurrentHashMap<Int, BackchannelStreamListener>()

    fun bootstrapConfig(timeoutMs: Long = 25_000L): SniffedConfig {
        val startedAt = SystemClock.elapsedRealtime()
        logger.log(
            2,
            TAG,
            "HOST_START url=$BOOTSTRAP_URL timeoutMs=$timeoutMs " +
                "cachedMakerSuite=${sniffedMakerSuiteKey.isNotEmpty()} cachedWaa=${sniffedWaaKey.isNotEmpty()}",
        )
        val initLatch = CountDownLatch(1)
        val initErr = AtomicReference<Throwable?>(null)
        main.post {
            runCatching { createWebViewOnMain() }
                .onFailure { initErr.set(it) }
            initLatch.countDown()
        }
        initLatch.await(5_000L, TimeUnit.MILLISECONDS)
        initErr.get()?.let {
            logger.log(0, TAG, "HOST_CREATE_FAILED: ${it.message}", it)
            throw it
        }

        // Wait for pageLoaded (so V8 main world is ready for BotGuard eval) + MakerSuite key + WAA key
        val deadline = startedAt + timeoutMs
        fun remainingMs(): Long = (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(1L)

        val gotMakerSuite = makerSuiteKeyLatch.await(remainingMs(), TimeUnit.MILLISECONDS)
        val gotWaa = if (gotMakerSuite) waaKeyLatch.await(remainingMs(), TimeUnit.MILLISECONDS) else false
        if (!pageLoaded) {
            pageLoadedLatch.await(remainingMs().coerceAtMost(5_000L), TimeUnit.MILLISECONDS)
        }
        if (sniffedExt519733851Bin.isBlank()) {
            extBinLatch.await(remainingMs().coerceAtMost(4_000L), TimeUnit.MILLISECONDS)
        }

        val elapsed = SystemClock.elapsedRealtime() - startedAt
        if (!gotMakerSuite || sniffedMakerSuiteKey.isBlank()) {
            logger.log(
                0,
                TAG,
                "MAKERSUITE_KEY_TIMEOUT ms=$elapsed pageLoaded=$pageLoaded " +
                    "seenHosts=[${seenClients6Hosts.joinToString(",")}] ignoredHosts=[${ignoredHostsLogged.joinToString(",")}]",
            )
            throw IllegalStateException("AI_STUDIO_MAKERSUITE_API_KEY_NOT_FOUND_TIMEOUT_${elapsed}ms")
        }
        if (!gotWaa || sniffedWaaKey.isBlank()) {
            logger.log(
                0,
                TAG,
                "WAA_KEY_TIMEOUT ms=$elapsed pageLoaded=$pageLoaded " +
                    "makerSuiteKey=${AiStudioSessionAuthProvider.maskKey(sniffedMakerSuiteKey)} " +
                    "seenHosts=[${seenClients6Hosts.joinToString(",")}] ignoredHosts=[${ignoredHostsLogged.joinToString(",")}]",
            )
            throw IllegalStateException("AI_STUDIO_WAA_API_KEY_NOT_FOUND_TIMEOUT_${elapsed}ms")
        }

        val visitId = sniffedVisitId.ifBlank { AiStudioSessionAuthProvider.newVisitId() }
        logger.log(
            2,
            TAG,
            "BOOTSTRAP_CONFIG_OK ms=$elapsed makerSuiteHost=$sniffedMakerSuiteHost " +
                "makerSuiteKey=${AiStudioSessionAuthProvider.maskKey(sniffedMakerSuiteKey)} " +
                "waaHost=$sniffedWaaHost waaKey=${AiStudioSessionAuthProvider.maskKey(sniffedWaaKey)} " +
                "visitId=${visitId.take(8)}... authUser=$sniffedAuthUser sniffedTier=${sniffedG1Tier ?: "none"} " +
                "extBinLen=${sniffedExt519733851Bin.length} uaLen=${userAgent.length}",
        )
        return SniffedConfig(
            apiKey = sniffedMakerSuiteKey,
            waaApiKey = sniffedWaaKey,
            visitId = visitId,
            authUser = sniffedAuthUser,
            g1Tier = sniffedG1Tier,
            userAgent = userAgent,
            ext519733851Bin = sniffedExt519733851Bin.ifBlank { null },
        )
    }

    /**
     * Fetches the WAA challenge and BotGuard interpreter JS via Kotlin OkHttp (avoiding CORS
     * and Trusted Types restrictions), then evaluates the interpreter and boots the VM inside
     * the real `https://aistudio.google.com` WebView context.
     */
    fun initWaaVm(
        httpClient: OkHttpClient,
        authSnapshot: AiStudioSessionAuthProvider.AuthSnapshot,
        timeoutMs: Long = 20_000L,
    ) {
        val startedAt = SystemClock.elapsedRealtime()
        logger.log(
            2,
            TAG,
            "WAA_INIT_START mode=page_native_only attached=$attachedToWindow alreadyReady=${vmReady.get()} " +
                "gen204=${generate204Count.get()} timeoutMs=$timeoutMs",
        )
        if (!vmReady.get()) {
            val finished = vmReadyLatch.await(timeoutMs, TimeUnit.MILLISECONDS)
            val elapsed = SystemClock.elapsedRealtime() - startedAt
            val err = vmErrorRef.get()
            if (!finished || !vmReady.get() || err != null) {
                val msg = err ?: "WAA_PAGE_NATIVE_VM_TIMEOUT_${elapsed}ms"
                logger.log(0, TAG, "WAA_INIT_FAILED mode=page_native_only ms=$elapsed gen204=${generate204Count.get()} reason=$msg")
                throw IllegalStateException(msg)
            }
        }
        // Allow the page's official WAA /generate_204 beacons and persistent state to settle
        val settleStart = SystemClock.elapsedRealtime()
        val maxSettleMs = 2_500L
        while (!closed.get() && (SystemClock.elapsedRealtime() - settleStart) < maxSettleMs) {
            val count = generate204Count.get()
            val last = lastGenerate204AtMs
            val sinceLast = if (last > 0L) SystemClock.elapsedRealtime() - last else Long.MAX_VALUE
            if (count > 0 && sinceLast >= 800L) break
            Thread.sleep(150L)
        }
        main.post {
            val wv = webView ?: return@post
            wv.evaluateJavascript("window.__AIS_WAA__ && window.__AIS_WAA__.reportEnv();", null)
        }
        logger.log(
            2,
            TAG,
            "WAA_INIT_COMPLETE mode=page_native_only ms=${SystemClock.elapsedRealtime() - startedAt} " +
                "settleMs=${SystemClock.elapsedRealtime() - settleStart} gen204=${generate204Count.get()} attached=$attachedToWindow",
        )
    }

    /**
     * Produces a fresh `!`-prefixed WAA proof for `bindingPrompt` (serialized per protocol spec).
     */
    fun sign(bindingPrompt: String, timeoutMs: Long = 10_000L): String = synchronized(signLock) {
        if (closed.get()) throw IllegalStateException("WAA_HOST_CLOSED")
        if (!vmReady.get()) throw IllegalStateException("WAA_VM_NOT_READY")

        val digestHex = AiStudioSessionAuthProvider.sha256LowerHex(bindingPrompt)
        val reqId = signSeq.incrementAndGet()
        val pending = PendingSign()
        pendingSigns[reqId] = pending

        val js = "window.__AIS_WAA__ && window.__AIS_WAA__.sign($reqId, ${JSONObject.quote(digestHex)});"
        main.post {
            val wv = webView
            if (wv == null || closed.get()) {
                pending.error.set("WEBVIEW_CLOSED_DURING_SIGN")
                pending.latch.countDown()
            } else {
                wv.evaluateJavascript(js, null)
            }
        }

        val ok = pending.latch.await(timeoutMs, TimeUnit.MILLISECONDS)
        pendingSigns.remove(reqId)
        val elapsed = SystemClock.elapsedRealtime() - pending.startedAtMs
        val err = pending.error.get()
        val proof = pending.proof.get()
        if (!ok || err != null || proof.isNullOrBlank()) {
            val reason = err ?: "WAA_SIGN_TIMEOUT_${elapsed}ms"
            logger.log(
                0,
                TAG,
                "WAA_SIGN_FAILED reqId=$reqId ms=$elapsed promptLen=${bindingPrompt.length} reason=$reason",
            )
            throw IllegalStateException(reason)
        }
        if (reqId <= 5 || reqId % 25 == 0 || bindingPrompt.isNotEmpty()) {
            logger.log(
                3,
                TAG,
                "WAA_SIGN_OK reqId=$reqId ms=$elapsed promptLen=${bindingPrompt.length} " +
                    "digestPrefix=${digestHex.take(10)} proofPrefix=${proof.take(6)} proofLen=${proof.length}",
            )
        }
        return proof
    }

    fun wcFetchText(
        method: String,
        url: String,
        headers: Map<String, String>,
        body: String?,
        timeoutMs: Long = 25_000L,
    ): FetchResult {
        if (closed.get()) throw IOException("WAA_HOST_CLOSED")
        val reqId = fetchSeq.incrementAndGet()
        val pending = PendingFetch()
        pendingFetches[reqId] = pending

        val hdrJson = JSONObject()
        for ((k, v) in headers) {
            hdrJson.put(k, v)
        }
        val bodyArg = if (body != null) JSONObject.quote(body) else "null"
        val js = "window.__AIS_WAA__ && window.__AIS_WAA__.wcFetchText(" +
            "$reqId, ${JSONObject.quote(method)}, ${JSONObject.quote(url)}, $hdrJson, $bodyArg);"
        main.post {
            val wv = webView
            if (wv == null || closed.get()) {
                pending.error.set("WEBVIEW_CLOSED_DURING_FETCH")
                pending.latch.countDown()
            } else {
                wv.evaluateJavascript(js, null)
            }
        }

        val ok = pending.latch.await(timeoutMs, TimeUnit.MILLISECONDS)
        pendingFetches.remove(reqId)
        val err = pending.error.get()
        val res = pending.result.get()
        if (!ok || err != null || res == null) {
            throw IOException(err ?: "WEBVIEW_FETCH_TIMEOUT_${timeoutMs}ms")
        }
        return res
    }

    fun wcOpenBackchannel(
        url: String,
        headers: Map<String, String>,
        streamListener: BackchannelStreamListener,
    ): Int {
        if (closed.get()) throw IOException("WAA_HOST_CLOSED")
        val streamId = streamSeq.incrementAndGet()
        activeStreams[streamId] = streamListener

        val hdrJson = JSONObject()
        for ((k, v) in headers) {
            hdrJson.put(k, v)
        }
        val js = "window.__AIS_WAA__ && window.__AIS_WAA__.wcOpenBackchannel(" +
            "$streamId, ${JSONObject.quote(url)}, $hdrJson);"
        main.post {
            val wv = webView
            if (wv == null || closed.get()) {
                activeStreams.remove(streamId)?.onError("WEBVIEW_CLOSED_BEFORE_BC")
            } else {
                wv.evaluateJavascript(js, null)
            }
        }
        return streamId
    }

    fun wcCloseBackchannel(streamId: Int) {
        if (streamId <= 0) return
        activeStreams.remove(streamId)
        main.post {
            val wv = webView ?: return@post
            wv.evaluateJavascript(
                "window.__AIS_WAA__ && window.__AIS_WAA__.wcCloseBackchannel($streamId);",
                null,
            )
        }
    }

    fun wcTerminate(url: String, headers: Map<String, String>) {
        val hdrJson = JSONObject()
        for ((k, v) in headers) {
            hdrJson.put(k, v)
        }
        val js = "window.__AIS_WAA__ && window.__AIS_WAA__.wcTerminate(${JSONObject.quote(url)}, $hdrJson);"
        main.post {
            val wv = webView ?: return@post
            wv.evaluateJavascript(js, null)
        }
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        logger.log(2, TAG, "HOST_CLOSE pendingSigns=${pendingSigns.size} pendingFetches=${pendingFetches.size} activeStreams=${activeStreams.size}")
        pendingFetches.values.forEach { pf ->
            pf.error.compareAndSet(null, "WAA_HOST_CLOSED")
            pf.latch.countDown()
        }
        pendingFetches.clear()
        val streamsCopy = activeStreams.values.toList()
        activeStreams.clear()
        streamsCopy.forEach { runCatching { it.onError("WAA_HOST_CLOSED") } }
        pendingSigns.values.forEach { p ->
            p.error.compareAndSet(null, "WAA_HOST_CLOSED")
            p.latch.countDown()
        }
        pendingSigns.clear()
        makerSuiteKeyLatch.countDown()
        waaKeyLatch.countDown()
        extBinLatch.countDown()
        pageLoadedLatch.countDown()
        vmReadyLatch.countDown()
        main.post {
            val container = hostContainer
            hostContainer = null
            attachedToWindow = false
            if (container != null) {
                runCatching { (container.parent as? ViewGroup)?.removeView(container) }
            }
            val wv = webView
            webView = null
            if (wv != null) {
                runCatching { wv.stopLoading() }
                runCatching { wv.removeJavascriptInterface(JS_BRIDGE_NAME) }
                runCatching { wv.loadUrl("about:blank") }
                runCatching { wv.destroy() }
            }
        }
    }

    private fun recordSniffedHeaders(
        source: String,
        host: String,
        apiKey: String,
        visitId: String,
        authUser: String,
        g1Tier: String,
        ext519733851Bin: String = "",
    ) {
        val normalizedHost = host.lowercase().trim()
        if (normalizedHost.isNotEmpty() && (normalizedHost.endsWith("clients6.google.com") || normalizedHost.endsWith("googleapis.com"))) {
            seenClients6Hosts.add(normalizedHost)
        }

        val isMakerSuite = isMakerSuiteHost(normalizedHost)
        val isWaa = isWaaHost(normalizedHost)

        if (apiKey.startsWith("AIza") && apiKey.length >= 30) {
            when {
                isMakerSuite -> {
                    if (sniffedMakerSuiteKey.isBlank()) {
                        sniffedMakerSuiteKey = apiKey
                        sniffedMakerSuiteHost = normalizedHost
                        cachedMakerSuiteKey = apiKey
                        logger.log(
                            2,
                            TAG,
                            "MAKERSUITE_KEY_SNIFFED source=$source host=$normalizedHost apiKey=${AiStudioSessionAuthProvider.maskKey(apiKey)}",
                        )
                        makerSuiteKeyLatch.countDown()
                    }
                }

                isWaa -> {
                    if (sniffedWaaKey.isBlank()) {
                        sniffedWaaKey = apiKey
                        sniffedWaaHost = normalizedHost
                        cachedWaaKey = apiKey
                        logger.log(
                            2,
                            TAG,
                            "WAA_KEY_SNIFFED source=$source host=$normalizedHost apiKey=${AiStudioSessionAuthProvider.maskKey(apiKey)}",
                        )
                        waaKeyLatch.countDown()
                    }
                }

                normalizedHost.isNotEmpty() && ignoredHostsLogged.add(normalizedHost) -> {
                    logger.log(
                        3,
                        TAG,
                        "KEY_IGNORED_OTHER_HOST source=$source host=$normalizedHost apiKey=${AiStudioSessionAuthProvider.maskKey(apiKey)}",
                    )
                }
            }
        }

        if (visitId.isNotEmpty() && sniffedVisitId.isBlank()) {
            sniffedVisitId = visitId
            logger.log(3, TAG, "VISIT_ID_SNIFFED source=$source host=$normalizedHost visitId=${visitId.take(8)}...")
        }
        if (authUser.isNotEmpty() && isMakerSuite) {
            sniffedAuthUser = authUser
        }
        if (g1Tier.isNotEmpty() && sniffedG1Tier.isNullOrBlank()) {
            sniffedG1Tier = g1Tier
            logger.log(2, TAG, "TIER_SNIFFED source=$source host=$normalizedHost g1Tier=$g1Tier")
        }
        if (ext519733851Bin.isNotEmpty() && sniffedExt519733851Bin.isBlank()) {
            sniffedExt519733851Bin = ext519733851Bin
            cachedExt519733851Bin = ext519733851Bin
            logger.log(2, TAG, "EXT_BIN_SNIFFED source=$source host=$normalizedHost len=${ext519733851Bin.length}")
            extBinLatch.countDown()
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createWebViewOnMain() {
        val activity = GeminiTranslateApp.currentActivity()?.takeIf { !it.isFinishing && !it.isDestroyed }
        val wv = WebView(activity ?: appContext)
        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            cacheMode = WebSettings.LOAD_DEFAULT
            loadsImagesAutomatically = true
            allowContentAccess = true
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            mediaPlaybackRequiresUserGesture = true
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                offscreenPreRaster = true
            }
        }
        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(wv, true)
        }
        runCatching {
            val root = activity?.findViewById<ViewGroup>(android.R.id.content)
            val dm = (activity ?: appContext).resources.displayMetrics
            val w = dm.widthPixels.coerceAtLeast(1080)
            val h = dm.heightPixels.coerceAtLeast(1920)
            if (activity != null && root != null) {
                val container = FrameLayout(activity).apply {
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                    isFocusable = false
                    isFocusableInTouchMode = false
                    isClickable = false
                    alpha = 0f
                }
                container.addView(
                    wv,
                    FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        h,
                        Gravity.BOTTOM,
                    ),
                )
                root.addView(
                    container,
                    ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, h),
                )
                container.translationY = (h * 2).toFloat()
                hostContainer = container
                attachedToWindow = true
            } else {
                wv.measure(
                    View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY),
                )
                wv.layout(0, 0, w, h)
                attachedToWindow = false
            }
            logger.log(2, TAG, "HOST_WINDOW_ATTACH attached=$attachedToWindow hasActivity=${activity != null} size=${w}x$h")
        }
        userAgent = wv.settings.userAgentString.orEmpty()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching { wv.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false) }
        }

        wv.addJavascriptInterface(JsBridge(), JS_BRIDGE_NAME)

        val supportsDocStart = WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
        if (supportsDocStart) {
            WebViewCompat.addDocumentStartJavaScript(
                wv,
                DOCUMENT_START,
                setOf("https://aistudio.google.com"),
            )
            logger.log(3, TAG, "DOC_START_SCRIPT_INSTALLED via=WebViewCompat")
        } else {
            logger.log(1, TAG, "DOC_START_SCRIPT_UNSUPPORTED fallback=onPageFinished")
        }

        wv.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(msg: ConsoleMessage): Boolean {
                val lvl = when (msg.messageLevel()) {
                    ConsoleMessage.MessageLevel.ERROR -> 1
                    ConsoleMessage.MessageLevel.WARNING -> 3
                    else -> return true
                }
                val text = msg.message().orEmpty()
                if (text.contains("AIS_WAA") || text.contains("waa") || text.contains("bg") || lvl == 1) {
                    logger.log(lvl, TAG, "WEBVIEW_CONSOLE[${msg.messageLevel()}] ${text.take(260)}")
                }
                return true
            }
        }

        wv.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView,
                request: WebResourceRequest,
            ): WebResourceResponse? {
                val uri = request.url
                val host = uri?.host?.lowercase().orEmpty()
                val reqPath = uri?.path.orEmpty()
                if (reqPath.contains("generate_204")) {
                    val c = generate204Count.incrementAndGet()
                    lastGenerate204AtMs = SystemClock.elapsedRealtime()
                    if (c <= 6) {
                        logger.log(2, TAG, "WAA_GENERATE_204_SEEN count=$c host=$host path=${reqPath.take(80)}")
                    }
                } else if (reqPath.startsWith("/js/bg/")) {
                    logger.log(2, TAG, "WAA_BG_SCRIPT_SEEN host=$host path=${reqPath.take(100)}")
                }
                if (host.endsWith("clients6.google.com") || host.endsWith("googleapis.com")) {
                    seenClients6Hosts.add(host)
                    var apiKey = runCatching { uri?.getQueryParameter("key") }.getOrNull().orEmpty().trim()
                    var visitId = ""
                    var authUser = ""
                    var g1Tier = ""
                    var extBin = ""
                    val hdrs = request.requestHeaders
                    if (!hdrs.isNullOrEmpty()) {
                        for ((k, v) in hdrs) {
                            when (k.lowercase()) {
                                "x-goog-api-key" -> if (v.isNotBlank()) apiKey = v.trim()
                                "x-aistudio-visit-id" -> visitId = v.trim()
                                "x-goog-authuser" -> authUser = v.trim()
                                "x-aistudio-g1-tier" -> g1Tier = v.trim()
                                "x-goog-ext-519733851-bin" -> extBin = v.trim()
                            }
                        }
                    }
                    if (apiKey.isNotEmpty() || visitId.isNotEmpty() || g1Tier.isNotEmpty() || extBin.isNotEmpty()) {
                        recordSniffedHeaders(
                            source = "native_intercept",
                            host = host,
                            apiKey = apiKey,
                            visitId = visitId,
                            authUser = authUser,
                            g1Tier = g1Tier,
                            ext519733851Bin = extBin,
                        )
                    }
                }
                return null
            }

            override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
                logger.log(3, TAG, "PAGE_STARTED url=${url?.take(120)}")
            }

            override fun onPageFinished(view: WebView, url: String?) {
                pageLoaded = true
                pageLoadedLatch.countDown()
                logger.log(2, TAG, "PAGE_FINISHED url=${url?.take(120)}")
                if (!supportsDocStart) {
                    view.evaluateJavascript(DOCUMENT_START, null)
                }
            }

            override fun onReceivedError(
                view: WebView,
                request: WebResourceRequest,
                error: WebResourceError,
            ) {
                if (request.isForMainFrame) {
                    logger.log(
                        0,
                        TAG,
                        "MAIN_FRAME_ERROR code=${error.errorCode} desc=${error.description} url=${request.url}",
                    )
                }
            }
        }

        webView = wv
        wv.loadUrl(BOOTSTRAP_URL)
    }

    private inner class JsBridge {
        @JavascriptInterface
        fun onEvent(jsonText: String) {
            val obj = runCatching { JSONObject(jsonText) }.getOrNull() ?: return
            val kind = obj.optString("kind", "")
            val payload = obj.optJSONObject("payload") ?: JSONObject()
            when (kind) {
                "HEADER_SNIFF" -> {
                    val rawUrl = payload.optString("url", "").trim()
                    val host = extractHost(rawUrl)
                    val queryKey = extractQueryKey(rawUrl)
                    val apiKey = payload.optString("apiKey", "").trim().ifBlank { queryKey }
                    recordSniffedHeaders(
                        source = payload.optString("source", "js"),
                        host = host,
                        apiKey = apiKey,
                        visitId = payload.optString("visitId", "").trim(),
                        authUser = payload.optString("authUser", "").trim(),
                        g1Tier = payload.optString("g1Tier", "").trim(),
                        ext519733851Bin = payload.optString("extBin", "").trim(),
                    )
                }

                "WAA_VM_READY" -> {
                    val alreadyReady = !vmReady.compareAndSet(false, true)
                    logger.log(
                        2,
                        TAG,
                        "WAA_VM_READY source=${payload.optString("source", "manual")} alreadyReady=$alreadyReady " +
                            "hash=${payload.optString("hash").take(16)} " +
                            "globalName=${payload.optString("globalName")} " +
                            "programLen=${payload.optInt("programLen")} ms=${payload.optLong("ms")}",
                    )
                    vmReadyLatch.countDown()
                }

                "WC_FETCH_RESULT" -> {
                    val reqId = payload.optInt("reqId", -1)
                    val pf = pendingFetches[reqId]
                    if (pf != null) {
                        pf.result.set(
                            FetchResult(
                                status = payload.optInt("status", 0),
                                body = payload.optString("body", ""),
                                gsessionId = payload.optString("gsessionid", ""),
                            ),
                        )
                        pf.latch.countDown()
                    }
                }

                "WC_FETCH_ERROR" -> {
                    val reqId = payload.optInt("reqId", -1)
                    val pf = pendingFetches[reqId]
                    if (pf != null) {
                        pf.error.set(payload.optString("error", "WEBVIEW_FETCH_ERROR"))
                        pf.latch.countDown()
                    }
                }

                "WC_BC_CONNECTED" -> {
                    val streamId = payload.optInt("streamId", -1)
                    activeStreams[streamId]?.onConnected(
                        status = payload.optInt("status", 200),
                        contentType = payload.optString("contentType", ""),
                    )
                }

                "WC_BC_HTTP_FAIL" -> {
                    val streamId = payload.optInt("streamId", -1)
                    activeStreams.remove(streamId)?.onHttpFail(
                        status = payload.optInt("status", 0),
                        body = payload.optString("body", ""),
                    )
                }

                "WC_BC_CHUNK" -> {
                    val streamId = payload.optInt("streamId", -1)
                    activeStreams[streamId]?.onChunk(payload.optString("text", ""))
                }

                "WC_BC_EOF" -> {
                    val streamId = payload.optInt("streamId", -1)
                    activeStreams.remove(streamId)?.onEof()
                }

                "WC_BC_ERROR" -> {
                    val streamId = payload.optInt("streamId", -1)
                    activeStreams.remove(streamId)?.onError(payload.optString("error", "WEBVIEW_BC_ERROR"))
                }

                "WAA_VM_ERROR" -> {
                    val err = payload.optString("error", "WAA_VM_UNKNOWN_ERROR")
                    logger.log(
                        0,
                        TAG,
                        "WAA_VM_ERROR stage=${payload.optString("stage")} error=$err detail=${payload.optString("detail").take(260)}",
                    )
                    vmErrorRef.compareAndSet(null, err)
                    vmReadyLatch.countDown()
                }

                "WAA_SIGN_RESULT" -> {
                    val reqId = payload.optInt("reqId", -1)
                    val proof = payload.optString("proof", "")
                    val pending = pendingSigns[reqId]
                    if (pending != null) {
                        pending.proof.set(proof)
                        pending.latch.countDown()
                    }
                }

                "WAA_SIGN_ERROR" -> {
                    val reqId = payload.optInt("reqId", -1)
                    val err = payload.optString("error", "WAA_SIGN_UNKNOWN_ERROR")
                    val pending = pendingSigns[reqId]
                    if (pending != null) {
                        pending.error.set(err)
                        pending.latch.countDown()
                    }
                }

                "WAA_PAGE_XHR_OBSERVED" -> {
                    val urlPath = payload.optString("path", "").take(120)
                    val hdrNames = payload.optString("headerNames", "").take(200)
                    val bodyPreview = payload.optString("body", "").take(160)
                    val extractedKey = payload.optString("reqKey", "").trim()
                    if (extractedKey.isNotEmpty() && sniffedWaaRequestKey.isBlank()) {
                        sniffedWaaRequestKey = extractedKey
                    }
                    logger.log(
                        2,
                        TAG,
                        "WAA_PAGE_XHR_OBSERVED path=$urlPath headers=[$hdrNames] reqKey=${extractedKey.ifBlank { "none" }} body=$bodyPreview",
                    )
                }

                "MAKERSUITE_PAGE_XHR_OBSERVED" -> {
                    logger.log(
                        2,
                        TAG,
                        "MAKERSUITE_PAGE_XHR_OBSERVED path=${payload.optString("path").take(120)} " +
                            "headers=[${payload.optString("headerNames").take(260)}] " +
                            "hasExtBin=${payload.optBoolean("hasExtBin", false)}",
                    )
                }

                "WAA_WEBVIEW_ENV" -> {
                    logger.log(
                        2,
                        TAG,
                        "WAA_WEBVIEW_ENV vis=${payload.optString("vis")} hidden=${payload.optBoolean("hidden", true)} " +
                            "inner=${payload.optInt("innerW")}x${payload.optInt("innerH")} " +
                            "outer=${payload.optInt("outerW")}x${payload.optInt("outerH")} " +
                            "dpr=${payload.optDouble("dpr", 0.0)} iframes=${payload.optInt("iframes")} " +
                            "iframeInfo=[${payload.optString("iframeInfo").take(220)}] " +
                            "hasBotguard=${payload.optBoolean("hasBotguard", false)}",
                    )
                }

                "WAA_PAGE_BG_A_CALLED" -> {
                    logger.log(
                        2,
                        TAG,
                        "WAA_PAGE_BG_A_CALLED where=${payload.optString("where")} progLen=${payload.optInt("progLen")} args=${payload.optInt("argCount")}",
                    )
                }

                "DIAG" -> {
                    val lvl = payload.optInt("level", 3)
                    logger.log(lvl, TAG, "JS_${payload.optString("stage")} ${payload.optString("msg").take(300)}")
                }
            }
        }
    }

    companion object {
        private const val TAG = "AiStudioWaaHost"
        private const val JS_BRIDGE_NAME = "AIStudioWaaBridge"
        private const val BOOTSTRAP_URL = "https://aistudio.google.com/prompts/new_chat"
        private const val WAA_CREATE_URL =
            "https://waa-pa.clients6.google.com/\$rpc/google.internal.waa.v1.Waa/Create"
        private const val WAA_REQUEST_KEY = "lmnUSbltwc5ULv48iKLX"
        private val IDENT_REGEX = Regex("^[A-Za-z_\$][A-Za-z0-9_\$]{1,40}\$")
        private val BG_HASH_REGEX = Regex("/js/bg/([^/.?]+)\\.js")
        private val QUERY_KEY_REGEX = Regex("(?:^|[?&])key=(AIza[0-9A-Za-z_-]{30,})")

        @Volatile private var cachedMakerSuiteKey: String = ""
        @Volatile private var cachedWaaKey: String = ""
        @Volatile private var cachedExt519733851Bin: String = ""

        internal fun isMakerSuiteHost(host: String): Boolean {
            val h = host.lowercase().trim()
            return h == "alkalimakersuite-pa.clients6.google.com" ||
                h == "webchannel-alkalimakersuite-pa.clients6.google.com"
        }

        internal fun isWaaHost(host: String): Boolean {
            val h = host.lowercase().trim()
            return h == "waa-pa.clients6.google.com" || h == "jnn-pa.googleapis.com"
        }

        internal fun extractHost(rawUrl: String): String {
            if (rawUrl.isBlank()) return ""
            return runCatching { URI(rawUrl).host?.lowercase().orEmpty() }.getOrDefault("")
        }

        internal fun extractQueryKey(rawUrl: String): String {
            if (rawUrl.isBlank()) return ""
            return QUERY_KEY_REGEX.find(rawUrl)?.groupValues?.getOrNull(1).orEmpty()
        }

        /**
         * Pure Kotlin parser for `Waa/Create` response: extracts slot 1 Base64, adds 97 to every
         * byte, parses the UTF-8 JSON array, and extracts interpreter URL/JS/hash, program, and globalName.
         */
        internal fun decodeWaaChallenge(rawCreateResponse: String): WaaChallenge {
            val outer = JSONArray(AiStudioBidiJspbCodec.normalizeSparseJson(rawCreateResponse.trim()))
            val obfuscated = if (outer.length() > 1 && !outer.isNull(1)) outer.optString(1, "") else ""
            if (obfuscated.isBlank()) {
                throw IllegalStateException("WAA_CHALLENGE_MISSING_SLOT_1 outerLen=${outer.length()}")
            }
            var normalizedB64 = obfuscated.replace('-', '+').replace('_', '/').replace(Regex("\\s+"), "")
            while (normalizedB64.length % 4 != 0) normalizedB64 += "="
            val bytes = Base64.getDecoder().decode(normalizedB64)
            for (i in bytes.indices) {
                bytes[i] = ((bytes[i].toInt() + 97) and 0xFF).toByte()
            }
            val decodedJson = String(bytes, Charsets.UTF_8)
            val parsed = JSONArray(AiStudioBidiJspbCodec.normalizeSparseJson(decodedJson))

            fun unwrapString(v: Any?): String {
                if (v is String) return v
                if (v is JSONArray) {
                    for (j in 0 until v.length()) {
                        val s = v.opt(j) as? String
                        if (!s.isNullOrEmpty()) return s
                    }
                }
                return ""
            }

            var interpreterUrl = ""
            var interpreterJs = ""
            var interpreterHash = ""
            var program = ""
            var globalName = ""
            val shapeParts = mutableListOf<String>()

            for (i in 0 until parsed.length()) {
                val v = parsed.opt(i)
                val u = unwrapString(v)
                val desc = when {
                    v == null || v === JSONObject.NULL -> "null"
                    v is JSONArray -> "arr(${v.length()})"
                    v is String -> "str(${v.length})"
                    else -> v.javaClass.simpleName
                }
                shapeParts.add("$i:$desc")
                if (u.contains("/js/bg/")) {
                    interpreterUrl = u
                }
            }

            if (parsed.length() > 1 && interpreterUrl.isEmpty()) {
                val s1 = unwrapString(parsed.opt(1))
                if (s1.contains("/js/bg/") || s1.startsWith("http") || s1.startsWith("//")) {
                    interpreterUrl = s1
                }
            }
            if (parsed.length() > 2) {
                val s2 = unwrapString(parsed.opt(2))
                if (s2.length > 1000 && s2.contains("function")) {
                    interpreterJs = s2
                }
            }
            if (parsed.length() > 3) {
                val s3 = parsed.opt(3) as? String
                if (s3 != null && s3.length in 16..128) interpreterHash = s3
            }
            if (parsed.length() > 4) {
                val s4 = parsed.opt(4) as? String
                if (s4 != null && s4.length > 100) program = s4
            }
            if (parsed.length() > 5) {
                val s5 = parsed.opt(5) as? String
                if (s5 != null && IDENT_REGEX.matches(s5)) globalName = s5
            }

            if (program.isEmpty()) {
                var best = ""
                for (i in 0 until parsed.length()) {
                    val s = parsed.opt(i) as? String ?: continue
                    if (s.length > best.length && !s.contains("/js/bg/") && !s.contains("function")) {
                        best = s
                    }
                }
                program = best
            }
            if (interpreterHash.isEmpty() && interpreterUrl.isNotEmpty()) {
                BG_HASH_REGEX.find(interpreterUrl)?.groupValues?.getOrNull(1)?.let { interpreterHash = it }
            }
            if (interpreterUrl.isEmpty() && interpreterHash.isNotEmpty()) {
                interpreterUrl = "https://www.google.com/js/bg/$interpreterHash.js"
            }
            if (interpreterUrl.startsWith("//")) {
                interpreterUrl = "https:$interpreterUrl"
            }
            if (globalName.isEmpty()) {
                for (i in parsed.length() - 1 downTo 0) {
                    val s = parsed.opt(i) as? String ?: continue
                    if (IDENT_REGEX.matches(s) && s != interpreterHash) {
                        globalName = s
                        break
                    }
                }
            }

            return WaaChallenge(
                interpreterUrl = interpreterUrl,
                interpreterJs = interpreterJs,
                interpreterHash = interpreterHash,
                program = program,
                globalName = globalName,
                slotShape = shapeParts.joinToString(", "),
            )
        }

        val DOCUMENT_START: String = """
(function(){
  'use strict';
  if(window.__AIS_WAA__&&window.__AIS_WAA__.installed)return;

  const state={
    installed:true,
    asyncSnapshotFn:null,
    vmHash:'',
    vmGlobalName:'',
    vmReady:false
  };

  function emit(kind,payload){
    try{
      const b=window.AIStudioWaaBridge;
      if(b&&typeof b.onEvent==='function'){
        b.onEvent(JSON.stringify({kind:kind,payload:payload||{}}));
      }
    }catch(_){}
  }

  function recordHeader(name,value,source,url){
    const k=String(name||'').toLowerCase().trim();
    const v=String(value||'').trim();
    if(!v)return;
    const out={source:source,url:String(url||'')};
    let interesting=false;
    if(k==='x-goog-api-key'&&v.startsWith('AIza')&&v.length>=30){
      out.apiKey=v;interesting=true;
    }else if(k==='x-aistudio-visit-id'){
      out.visitId=v;interesting=true;
    }else if(k==='x-goog-authuser'){
      out.authUser=v;interesting=true;
    }else if(k==='x-aistudio-g1-tier'){
      out.g1Tier=v;interesting=true;
    }else if(k==='x-goog-ext-519733851-bin'){
      out.extBin=v;interesting=true;
    }
    if(interesting){
      emit('HEADER_SNIFF',out);
    }
  }

  function scanHeadersObj(h,source,url){
    if(!h)return;
    if(typeof h.forEach==='function'){
      h.forEach(function(val,key){recordHeader(key,val,source,url);});
    }else if(Array.isArray(h)){
      for(let i=0;i<h.length;i++){
        if(Array.isArray(h[i])&&h[i].length>=2)recordHeader(h[i][0],h[i][1],source,url);
      }
    }else if(typeof h==='object'){
      const keys=Object.keys(h);
      for(let i=0;i<keys.length;i++){recordHeader(keys[i],h[keys[i]],source,url);}
    }
  }

  try{
    const origFetch=window.fetch;
    if(typeof origFetch==='function'){
      window.fetch=function(input,init){
        try{
          const url=typeof input==='string'?input:(input&&typeof input.url==='string'?input.url:'');
          if(url.indexOf('waa-pa.clients6.google.com')>=0||url.indexOf('alkalimakersuite-pa.clients6.google.com')>=0){
            emit('HEADER_SNIFF',{source:'fetch_url',url:url});
          }
          if(input&&input.headers)scanHeadersObj(input.headers,'fetch_req',url);
          if(init&&init.headers)scanHeadersObj(init.headers,'fetch',url);
        }catch(_){}
        return origFetch.apply(this,arguments);
      };
    }
  }catch(_){}

  try{
    const origOpen=XMLHttpRequest.prototype.open;
    XMLHttpRequest.prototype.open=function(method,url){
      try{
        const u=String(url||'');
        this.__aisUrl=u;
        if(u.indexOf('waa-pa.clients6.google.com')>=0||u.indexOf('alkalimakersuite-pa.clients6.google.com')>=0){
          emit('HEADER_SNIFF',{source:'xhr_url',url:u});
        }
      }catch(_){}
      return origOpen.apply(this,arguments);
    };
    const origSetHeader=XMLHttpRequest.prototype.setRequestHeader;
    XMLHttpRequest.prototype.setRequestHeader=function(name,value){
      try{
        if(!this.__aisHdrs)this.__aisHdrs=[];
        this.__aisHdrs.push(String(name||'').toLowerCase());
        recordHeader(name,value,'xhr',this.__aisUrl||'');
      }catch(_){}
      return origSetHeader.apply(this,arguments);
    };
    let msXhrLogged=0;
    const origSend=XMLHttpRequest.prototype.send;
    XMLHttpRequest.prototype.send=function(body){
      try{
        const u=String(this.__aisUrl||'');
        if(u.indexOf('waa-pa.clients6.google.com')>=0){
          const bodyStr=typeof body==='string'?body:'';
          let rk='';
          try{
            const parsed=JSON.parse(bodyStr);
            if(Array.isArray(parsed)&&typeof parsed[0]==='string'&&parsed[0].length>=8&&parsed[0].length<=48){
              rk=parsed[0];
            }
          }catch(_){}
          emit('WAA_PAGE_XHR_OBSERVED',{
            path:u.replace(/^https?:\/\/[^/]+/,'').slice(0,120),
            headerNames:(this.__aisHdrs||[]).join(','),
            reqKey:rk,
            body:bodyStr.slice(0,140)
          });
        }else if(u.indexOf('alkalimakersuite-pa.clients6.google.com')>=0&&msXhrLogged<3){
          msXhrLogged++;
          const hdrs=this.__aisHdrs||[];
          emit('MAKERSUITE_PAGE_XHR_OBSERVED',{
            path:u.replace(/^https?:\/\/[^/]+/,'').slice(0,120),
            headerNames:hdrs.join(','),
            hasExtBin:hdrs.indexOf('x-goog-ext-519733851-bin')>=0
          });
        }
      }catch(_){}
      return origSend.apply(this,arguments);
    };
  }catch(_){}

  async function bootProgram(globalName,program,hash){
    const t0=Date.now();
    try{
      const ifrList=(document&&document.querySelectorAll)?Array.from(document.querySelectorAll('iframe')):[];
      const ifrInfo=ifrList.slice(0,3).map(function(f){
        let bg=false;
        try{bg=!!(f.contentWindow&&f.contentWindow[globalName]&&typeof f.contentWindow[globalName].a==='function');}catch(_){}
        return (f.src||'about:blank').slice(0,60)+'(bg='+bg+')';
      }).join(';');
      emit('WAA_WEBVIEW_ENV',{
        innerW:window.innerWidth||0,
        innerH:window.innerHeight||0,
        outerW:window.outerWidth||0,
        outerH:window.outerHeight||0,
        dpr:window.devicePixelRatio||0,
        iframes:ifrList.length,
        iframeInfo:ifrInfo,
        hasBotguard:!!(window[globalName]&&typeof window[globalName].a==='function')
      });
      const vm=window[globalName];
      if(!vm||typeof vm.a!=='function'){
        throw new Error('WAA_VM_GLOBAL_MISSING name='+globalName+' type='+typeof vm);
      }
      const asyncFn=await new Promise(function(resolve,reject){
        let settled=false;
        const timer=setTimeout(function(){
          if(!settled){
            settled=true;
            reject(new Error('WAA_ASYNC_SNAPSHOT_FN_TIMEOUT'));
          }
        },15000);
        const setupCb=function(aFn){
          if(!settled){
            settled=true;
            clearTimeout(timer);
            resolve(aFn);
          }
        };
        try{
          const ret=vm.a(
            program,
            setupCb,
            true,
            undefined,
            function(){},
            [[],[]],
            undefined,
            false,
            undefined
          );
          if(ret&&typeof ret.catch==='function'){
            ret.catch(function(err){
              if(!settled){
                settled=true;
                clearTimeout(timer);
                reject(err);
              }
            });
          }
        }catch(err){
          if(!settled){
            settled=true;
            clearTimeout(timer);
            reject(err);
          }
        }
      });
      if(typeof asyncFn!=='function'){
        throw new Error('WAA_ASYNC_SNAPSHOT_FN_INVALID type='+typeof asyncFn);
      }
      state.asyncSnapshotFn=asyncFn;
      state.vmHash=hash||'';
      state.vmGlobalName=globalName||'';
      state.vmReady=true;
      emit('WAA_VM_READY',{
        hash:state.vmHash,
        globalName:state.vmGlobalName,
        programLen:program.length,
        ms:Date.now()-t0
      });
    }catch(e){
      emit('WAA_VM_ERROR',{
        stage:'bootProgram',
        error:String(e&&e.message||e),
        detail:String(e&&e.stack||'').slice(0,260)
      });
    }
  }

  function sign(reqId,sha256Hex){
    try{
      if(!state.vmReady||typeof state.asyncSnapshotFn!=='function'){
        emit('WAA_SIGN_ERROR',{reqId:reqId,error:'WAA_VM_NOT_READY'});
        return;
      }
      state.asyncSnapshotFn(function(proof){
        if(typeof proof==='string'&&proof.length>0){
          emit('WAA_SIGN_RESULT',{reqId:reqId,proof:proof});
        }else{
          emit('WAA_SIGN_ERROR',{reqId:reqId,error:'WAA_EMPTY_PROOF type='+typeof proof});
        }
      },[{content:sha256Hex},undefined,undefined,undefined]);
    }catch(e){
      emit('WAA_SIGN_ERROR',{reqId:reqId,error:String(e&&e.message||e)});
    }
  }

  function reportEnv(){
    try{
      const ifrList=(document&&document.querySelectorAll)?Array.from(document.querySelectorAll('iframe')):[];
      const ifrInfo=ifrList.slice(0,3).map(function(f){
        let bg=false;
        try{bg=!!(f.contentWindow&&f.contentWindow.botguard&&typeof f.contentWindow.botguard.a==='function');}catch(_){}
        return (f.src||'about:blank').slice(0,60)+'(bg='+bg+')';
      }).join(';');
      emit('WAA_WEBVIEW_ENV',{
        vis:String(document&&document.visibilityState||''),
        hidden:!!(document&&document.hidden),
        innerW:window.innerWidth||0,
        innerH:window.innerHeight||0,
        outerW:window.outerWidth||0,
        outerH:window.outerHeight||0,
        dpr:window.devicePixelRatio||0,
        iframes:ifrList.length,
        iframeInfo:ifrInfo,
        hasBotguard:!!(window.botguard&&typeof window.botguard.a==='function')
      });
    }catch(_){}
  }

  (function hookBotGuard(){
    function wrapFnA(origA,where){
      if(typeof origA!=='function'||origA.__aisWrappedFn)return origA;
      const wrapped=function(){
        try{
          const progLen=typeof arguments[0]==='string'?arguments[0].length:0;
          emit('WAA_PAGE_BG_A_CALLED',{where:where,progLen:progLen,argCount:arguments.length});
          if(typeof arguments[1]==='function'&&!state.vmReady){
            const origCb=arguments[1];
            const t0=Date.now();
            arguments[1]=function(aFn){
              try{
                if(typeof aFn==='function'&&!state.vmReady){
                  state.asyncSnapshotFn=aFn;
                  state.vmHash='page_native';
                  state.vmGlobalName='botguard';
                  state.vmReady=true;
                  emit('WAA_VM_READY',{
                    source:'page_native',
                    hash:'page_native',
                    globalName:'botguard',
                    programLen:progLen,
                    ms:Date.now()-t0
                  });
                }
              }catch(_){}
              return origCb.apply(this,arguments);
            };
          }
        }catch(_){}
        return origA.apply(this,arguments);
      };
      try{wrapped.__aisWrappedFn=true;}catch(_){}
      return wrapped;
    }

    function wrapBgObj(obj,where){
      if(!obj||typeof obj!=='object'||obj.__aisWrappedObj)return obj;
      try{obj.__aisWrappedObj=true;}catch(_){}
      let curA=(typeof obj.a==='function')?wrapFnA(obj.a,where):obj.a;
      try{
        Object.defineProperty(obj,'a',{
          configurable:true,
          enumerable:true,
          get:function(){return curA;},
          set:function(v){curA=(typeof v==='function')?wrapFnA(v,where):v;}
        });
      }catch(_){
        if(typeof obj.a==='function')obj.a=wrapFnA(obj.a,where);
      }
      return obj;
    }

    function installOnWin(win,where){
      if(!win||win.__aisBgHooked)return;
      try{win.__aisBgHooked=true;}catch(_){}
      let currentBg=win.botguard;
      if(currentBg)currentBg=wrapBgObj(currentBg,where);
      try{
        Object.defineProperty(win,'botguard',{
          configurable:true,
          enumerable:true,
          get:function(){return currentBg;},
          set:function(v){currentBg=wrapBgObj(v,where);}
        });
      }catch(_){}
    }

    installOnWin(window,'main');

    // Also hook same-origin iframes (e.g. bscframe) if BotGuard initializes there
    try{
      const origCreate=document.createElement;
      document.createElement=function(tag){
        const el=origCreate.apply(this,arguments);
        if(String(tag||'').toLowerCase()==='iframe'){
          el.addEventListener('load',function(){
            try{if(el.contentWindow)installOnWin(el.contentWindow,'iframe');}catch(_){}
          });
        }
        return el;
      };
    }catch(_){}
  })();

  const bcControllers={};

  async function wcFetchText(reqId,method,url,headersObj,bodyStr){
    try{
      const opts={
        method:method||'POST',
        credentials:'include',
        headers:headersObj||{}
      };
      if(bodyStr!==null&&bodyStr!==undefined){
        opts.body=bodyStr;
      }
      const resp=await window.fetch(url,opts);
      const text=await resp.text();
      const gs=resp.headers.get('X-HTTP-Session-Id')||resp.headers.get('gsessionid')||'';
      emit('WC_FETCH_RESULT',{
        reqId:reqId,
        status:resp.status,
        body:text,
        gsessionid:gs
      });
    }catch(e){
      emit('WC_FETCH_ERROR',{
        reqId:reqId,
        error:String(e&&e.message||e)
      });
    }
  }

  async function wcOpenBackchannel(streamId,url,headersObj){
    const ctrl=typeof AbortController==='function'?new AbortController():null;
    if(ctrl)bcControllers[streamId]=ctrl;
    try{
      const opts={
        method:'GET',
        credentials:'include',
        headers:headersObj||{}
      };
      if(ctrl)opts.signal=ctrl.signal;
      const resp=await window.fetch(url,opts);
      if(!resp.ok){
        let errText='';
        try{errText=await resp.text();}catch(_){}
        delete bcControllers[streamId];
        emit('WC_BC_HTTP_FAIL',{
          streamId:streamId,
          status:resp.status,
          body:errText.slice(0,500)
        });
        return;
      }
      emit('WC_BC_CONNECTED',{
        streamId:streamId,
        status:resp.status,
        contentType:resp.headers.get('Content-Type')||''
      });
      if(!resp.body||typeof resp.body.getReader!=='function'){
        const fullText=await resp.text();
        if(fullText)emit('WC_BC_CHUNK',{streamId:streamId,text:fullText});
        delete bcControllers[streamId];
        emit('WC_BC_EOF',{streamId:streamId});
        return;
      }
      const reader=resp.body.getReader();
      const decoder=new TextDecoder('utf-8');
      while(true){
        const r=await reader.read();
        if(r.done)break;
        if(r.value&&r.value.length>0){
          const chunk=decoder.decode(r.value,{stream:true});
          if(chunk)emit('WC_BC_CHUNK',{streamId:streamId,text:chunk});
        }
      }
      const tail=decoder.decode();
      if(tail)emit('WC_BC_CHUNK',{streamId:streamId,text:tail});
      delete bcControllers[streamId];
      emit('WC_BC_EOF',{streamId:streamId});
    }catch(e){
      delete bcControllers[streamId];
      if(e&&e.name==='AbortError'){
        emit('WC_BC_EOF',{streamId:streamId});
      }else{
        emit('WC_BC_ERROR',{streamId:streamId,error:String(e&&e.message||e)});
      }
    }
  }

  function wcCloseBackchannel(streamId){
    const ctrl=bcControllers[streamId];
    delete bcControllers[streamId];
    if(ctrl){
      try{ctrl.abort();}catch(_){}
    }
  }

  function wcTerminate(url,headersObj){
    try{
      window.fetch(url,{
        method:'POST',
        credentials:'include',
        headers:headersObj||{},
        body:''
      }).catch(function(){});
    }catch(_){}
  }

  window.__AIS_WAA__={
    installed:true,
    bootProgram:bootProgram,
    reportEnv:reportEnv,
    sign:sign,
    wcFetchText:wcFetchText,
    wcOpenBackchannel:wcOpenBackchannel,
    wcCloseBackchannel:wcCloseBackchannel,
    wcTerminate:wcTerminate
  };
})();
        """.trimIndent()
    }
}
