package com.oai.geminilivetranslate.ui

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity
import com.oai.geminilivetranslate.aistudio.AiStudioEndpoints
import com.oai.geminilivetranslate.aistudio.AiStudioScriptCatalog
import com.oai.geminilivetranslate.aistudio.AiStudioScriptLoader
import com.oai.geminilivetranslate.aistudio.AiStudioWebViewFactory
import com.oai.geminilivetranslate.core.SessionLogger
import com.oai.geminilivetranslate.network.GeminiVoiceOption
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

internal class AiStudioVoiceCatalogLoader(
    private val activity: AppCompatActivity,
    private val logger: SessionLogger,
) {
    private val main = Handler(Looper.getMainLooper())
    private var webView: WebView? = null
    private var host: FrameLayout? = null
    private var callback: ((List<GeminiVoiceOption>, String) -> Unit)? = null
    private var activeModel: String = ""
    private var discoveryStarted = false
    private var lastCount = 0
    private var stableHits = 0
    private var scansAfterVoiceOpen = 0

    @SuppressLint("SetJavaScriptEnabled")
    fun load(model: String, onDone: (List<GeminiVoiceOption>, String) -> Unit) {
        check(Looper.myLooper() == Looper.getMainLooper()) {
            "AI Studio voice catalog must start on main thread"
        }
        cancel()
        val cleanModel = normalizeModel(model)
        val cached = getCached(cleanModel)
        if (!cached.isNullOrEmpty()) {
            onDone(cached, "")
            return
        }
        activeModel = cleanModel
        callback = onDone
        val view = WebView(activity)
        AiStudioWebViewFactory.configureCatalogProbe(view)
        if (!AiStudioScriptLoader.installDocumentStartAssets(
                view,
                activity,
                listOf(AiStudioScriptCatalog.CATALOG_VOICE_PROBE),
            )
        ) {
            view.destroy()
            finish(emptyList(), "DOCUMENT_START_SCRIPT unsupported", 0, 0)
            return
        }
        val container = AiStudioWebViewFactory.attachOffscreenToActivity(activity, view)
        if (container == null) {
            view.destroy()
            finish(emptyList(), "no activity content root", 0, 0)
            return
        }
        webView = view
        host = container

        view.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                logger.log(3, TAG, "R39_VOICE_WEB_PAGE_STARTED model=$cleanModel host=${safeHost(url)}")
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                val hostName = safeHost(url)
                logger.log(3, TAG, "R39_VOICE_WEB_PAGE_FINISHED model=$cleanModel host=$hostName")
                if (hostName == "aistudio.google.com" && !discoveryStarted) {
                    discoveryStarted = true
                    main.postDelayed({ scanCatalog(0) }, 900L)
                }
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?,
            ) {
                if (request?.isForMainFrame == true) {
                    logger.log(1, TAG, "R39_VOICE_WEB_ERROR model=$cleanModel code=${error?.errorCode}")
                }
            }
        }

        val targetUrl = AiStudioEndpoints.liveModelUrl(cleanModel)
        logger.log(2, TAG, "R39_VOICE_WEB_START model=$cleanModel")
        view.loadUrl(targetUrl)
        main.postDelayed({
            if (callback != null && !discoveryStarted) {
                discoveryStarted = true
                scanCatalog(0)
            }
        }, 3_500L)
        main.postDelayed({
            if (callback != null) finish(emptyList(), "AI Studio voice catalog timeout", 0, 0)
        }, TIMEOUT_MS)
    }

    fun cancel() {
        callback = null
        cleanup()
    }

    private fun scanCatalog(attempt: Int) {
        val view = webView ?: return
        if (callback == null) return
        val script = "JSON.stringify(window.__AIS_VOICE_CATALOG__&&window.__AIS_VOICE_CATALOG__.scan?window.__AIS_VOICE_CATALOG__.scan():({ok:false,count:0,netHits:0,domHits:0,voices:[]}))"
        view.evaluateJavascript(script) { raw ->
            if (callback == null) return@evaluateJavascript
            val decoded = decodeEvalValue(raw)
            val root = runCatching { JSONObject(decoded) }.getOrNull()
            val netHits = root?.optInt("netHits", 0) ?: 0
            val domHits = root?.optInt("domHits", 0) ?: 0
            val openedVoice = root?.optBoolean("openedVoice", false) ?: false
            val voices = parseVoices(root)
            logger.log(
                3,
                TAG,
                "R39_VOICE_WEB_SCAN model=$activeModel attempt=${attempt + 1} count=${voices.size} netHits=$netHits domHits=$domHits openedVoice=$openedVoice",
            )
            if (voices.size > 0 && voices.size == lastCount) {
                stableHits++
            } else {
                lastCount = voices.size
                stableHits = 0
            }
            if (openedVoice) scansAfterVoiceOpen++
            val enoughDom = domHits >= 5 && stableHits >= 1
            val enoughLarge = voices.size >= 100 && stableHits >= 1
            val enoughAfterOpen = scansAfterVoiceOpen >= 3 && voices.size >= 5 && stableHits >= 1
            if (enoughDom || enoughLarge || enoughAfterOpen) {
                finish(voices, "", netHits, domHits)
            } else if (attempt < MAX_SCANS - 1) {
                main.postDelayed({ scanCatalog(attempt + 1) }, 1_100L)
            } else if (voices.isNotEmpty()) {
                finish(voices, "", netHits, domHits)
            } else {
                finish(emptyList(), "Không tìm thấy danh sách giọng trên AI Studio", netHits, domHits)
            }
        }
    }

    private fun parseVoices(root: JSONObject?): List<GeminiVoiceOption> {
        val array = root?.optJSONArray("voices") ?: return emptyList()
        val seen = LinkedHashMap<String, GeminiVoiceOption>()
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val id = item.optString("id").trim()
            if (id.isBlank()) continue
            val display = item.optString("displayName").trim().ifBlank { id }
            val lang = item.optString("languageCode").trim()
            val gender = item.optString("gender").trim()
            val accent = item.optString("accent").trim()
            val desc = item.optString("description").trim()
            seen.putIfAbsent(id.lowercase(), GeminiVoiceOption(id, display, lang, gender, accent, desc))
        }
        return seen.values.toList()
    }

    private fun finish(
        voices: List<GeminiVoiceOption>,
        error: String,
        netHits: Int,
        domHits: Int,
    ) {
        val done = callback ?: return
        callback = null
        val modelKey = activeModel
        if (voices.isNotEmpty() && modelKey.isNotBlank()) {
            cache[modelKey] = voices
        }
        logger.log(
            2,
            TAG,
            "R39_VOICE_WEB_RESULT model=$modelKey count=${voices.size} netHits=$netHits domHits=$domHits error=${error.ifBlank { "none" }}",
        )
        cleanup()
        done(voices, error)
    }

    private fun cleanup() {
        main.removeCallbacksAndMessages(null)
        val view = webView
        val container = host
        webView = null
        host = null
        discoveryStarted = false
        lastCount = 0
        stableHits = 0
        scansAfterVoiceOpen = 0
        AiStudioWebViewFactory.detachOffscreenAndDestroy(container, view)
    }

    private fun decodeEvalValue(raw: String?): String = AiStudioWebViewFactory.decodeEvalValue(raw)

    private fun safeHost(raw: String?): String = AiStudioEndpoints.safeHost(raw)

    companion object {
        private const val TAG = "VoiceCatalog"
        private const val TIMEOUT_MS = 22_000L
        private const val MAX_SCANS = 10

        private val cache = ConcurrentHashMap<String, List<GeminiVoiceOption>>()
        private val REGIONAL_ID_REGEX = Regex("^[a-z]{2,3}-[a-z]{2,4}-[a-z0-9_-]{2,}$", RegexOption.IGNORE_CASE)

        fun normalizeModel(model: String): String =
            model.trim().removePrefix("models/").lowercase()
                .ifBlank { AiStudioEndpoints.SCREEN_DESCRIPTION_MODEL }

        fun getCached(model: String): List<GeminiVoiceOption>? =
            cache[normalizeModel(model)]?.takeIf { it.isNotEmpty() }

        fun filterByLanguage(
            voices: List<GeminiVoiceOption>,
            languageCode: String,
        ): List<GeminiVoiceOption> {
            val want = languageCode.trim().lowercase()
            if (want.isBlank() || want == "all") return voices
            val prefix = want.substringBefore('-')
            val exact = ArrayList<GeminiVoiceOption>()
            val prefixMatches = ArrayList<GeminiVoiceOption>()
            val universal = ArrayList<GeminiVoiceOption>()
            for (v in voices) {
                val vLang = v.languageCode.trim().lowercase()
                val vId = v.id.trim().lowercase()
                when {
                    vLang == want || vId.startsWith("$want-") -> exact.add(v)
                    vLang.startsWith("$prefix-") || vLang == prefix || vId.startsWith("$prefix-") -> prefixMatches.add(v)
                    vLang.isBlank() && !REGIONAL_ID_REGEX.matches(vId) -> universal.add(v)
                }
            }
            val combined = ArrayList<GeminiVoiceOption>(exact.size + prefixMatches.size + universal.size)
            combined.addAll(exact)
            combined.addAll(prefixMatches)
            combined.addAll(universal)
            return if (combined.isNotEmpty()) combined else voices
        }

    }
}
