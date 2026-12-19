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
import org.json.JSONObject


internal class AiStudioModelCatalogLoader(
    private val activity: AppCompatActivity,
    private val logger: SessionLogger,
) {
    private val main = Handler(Looper.getMainLooper())
    private var webView: WebView? = null
    private var host: FrameLayout? = null
    private var callback: ((List<String>, String) -> Unit)? = null
    private var discoveryStarted = false

    @SuppressLint("SetJavaScriptEnabled")
    fun load(onDone: (List<String>, String) -> Unit) {
        check(Looper.myLooper() == Looper.getMainLooper()) {
            "AI Studio model catalog must start on main thread"
        }
        cancel()
        callback = onDone
        val view = WebView(activity)
        AiStudioWebViewFactory.configureCatalogProbe(view)
        if (!AiStudioScriptLoader.installDocumentStartAssets(
                view,
                activity,
                listOf(AiStudioScriptCatalog.BATCH_MODEL_AND_ATTACHMENT_SUPPORT),
            )
        ) {
            view.destroy()
            finish(emptyList(), "DOCUMENT_START_SCRIPT unsupported")
            return
        }
        val container = AiStudioWebViewFactory.attachOffscreenToActivity(activity, view)
        if (container == null) {
            view.destroy()
            finish(emptyList(), "no activity content root")
            return
        }
        webView = view
        host = container

        view.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                logger.log(3, "ApiSettings", "R34_MODEL_WEB_PAGE_STARTED host=${safeHost(url)}")
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                val hostName = safeHost(url)
                logger.log(3, "ApiSettings", "R34_MODEL_WEB_PAGE_FINISHED host=$hostName")
                if (hostName == "aistudio.google.com" && !discoveryStarted) {
                    discoveryStarted = true
                    main.postDelayed({ scanCatalog(0) }, 700L)
                }
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?,
            ) {
                if (request?.isForMainFrame == true) {
                    logger.log(1, "ApiSettings", "R34_MODEL_WEB_ERROR code=${error?.errorCode}")
                }
            }
        }

        logger.log(2, "ApiSettings", "R34_VIDEO_MODEL_LIST_WEB_START host=aistudio.google.com")
        view.loadUrl(AI_STUDIO_MODELS_URL)
        main.postDelayed({
            if (callback != null && !discoveryStarted) {
                discoveryStarted = true
                scanCatalog(0)
            }
        }, 3_500L)
        main.postDelayed({
            if (callback != null) finish(emptyList(), "AI Studio model catalog timeout")
        }, TIMEOUT_MS)
    }

    fun cancel() {
        callback = null
        cleanup()
    }

    private fun scanCatalog(attempt: Int) {
        val view = webView ?: return
        if (callback == null) return
        val discover = "JSON.stringify(window.__AIS_R11_SUPPORT__&&window.__AIS_R11_SUPPORT__.discoverModels?window.__AIS_R11_SUPPORT__.discoverModels():({ok:false,error:'r11-model-discovery-not-installed'}))"
        view.evaluateJavascript(discover) { raw ->
            if (callback == null) return@evaluateJavascript
            val decoded = decodeEvalValue(raw)
            val models = parseModels(decoded)
            logger.log(
                3,
                "ApiSettings",
                "R34_VIDEO_MODEL_LIST_WEB_SCAN attempt=${attempt + 1} usable=${models.size}",
            )
            if (attempt == 0) {
                val openPicker = "JSON.stringify(window.__AIS_R11_SUPPORT__&&window.__AIS_R11_SUPPORT__.openModelPicker?window.__AIS_R11_SUPPORT__.openModelPicker():({ok:false,error:'r11-model-picker-not-installed'}))"
                view.evaluateJavascript(openPicker) { pickerRaw ->
                    logger.log(
                        3,
                        "ApiSettings",
                        "R34_VIDEO_MODEL_PICKER ${decodeEvalValue(pickerRaw).take(500)}",
                    )
                    main.postDelayed({ scanCatalog(1) }, 900L)
                }
            } else if (models.size >= MIN_WEB_MODELS) {
                finish(models, "")
            } else if (attempt < MAX_SCANS - 1) {
                main.postDelayed({ scanCatalog(attempt + 1) }, 900L)
            } else {
                finish(emptyList(), "AI Studio returned only ${models.size} usable model(s)")
            }
        }
    }

    private fun parseModels(decoded: String): List<String> {
        val root = runCatching { JSONObject(decoded) }.getOrNull() ?: return emptyList()
        val array = root.optJSONArray("models") ?: return emptyList()
        val ids = ArrayList<String>()
        for (i in 0 until array.length()) {
            val id = array.optJSONObject(i)?.optString("id").orEmpty()
            if (id.isNotBlank()) ids += id
        }
        return videoDescriptionCandidates(ids)
    }

    private fun finish(models: List<String>, error: String) {
        val done = callback ?: return
        callback = null
        val safe = videoDescriptionCandidates(models)
        cleanup()
        done(safe, error)
    }

    private fun cleanup() {
        main.removeCallbacksAndMessages(null)
        val view = webView
        val container = host
        webView = null
        host = null
        discoveryStarted = false
        AiStudioWebViewFactory.detachOffscreenAndDestroy(container, view)
    }

    private fun decodeEvalValue(raw: String?): String = AiStudioWebViewFactory.decodeEvalValue(raw)

    private fun safeHost(raw: String?): String = AiStudioEndpoints.safeHost(raw)

    companion object {
        private const val AI_STUDIO_MODELS_URL = AiStudioEndpoints.NEW_CHAT_URL
        private const val TIMEOUT_MS = 15_000L
        private const val MAX_SCANS = 5
        private const val MIN_WEB_MODELS = 2

        internal fun videoDescriptionCandidates(rawModels: Collection<String>): List<String> =
            rawModels.asSequence()
                .map { it.trim().removePrefix("models/") }
                .filter {
                    it.matches(
                        Regex(
                            "^gemini-[a-z0-9][a-z0-9._-]{2,110}$",
                            RegexOption.IGNORE_CASE,
                        ),
                    )
                }
                .filterNot { id ->
                    val value = id.lowercase()
                    value.contains("transcribe") ||
                        value.contains("embedding") ||
                        value.contains("-tts") ||
                        value.contains("tts-") ||
                        value.contains("-live") ||
                        value.startsWith("gemini-live") ||
                        value.contains("imagen") ||
                        value.contains("-image") ||
                        value.contains("image-") ||
                        value.contains("computer-use")
                }
                .distinct()
                .sorted()
                .toList()
    }
}
