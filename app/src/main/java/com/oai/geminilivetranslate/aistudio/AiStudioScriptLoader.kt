package com.oai.geminilivetranslate.aistudio

import android.content.Context
import android.webkit.WebView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.util.concurrent.ConcurrentHashMap

/**
 * Thread-safe cached loader and WebView installer for AI Studio JS assets under `assets/aistudio/`.
 */
object AiStudioScriptLoader {
    private val cache = ConcurrentHashMap<String, String>()

    fun load(context: Context, relativePath: String): String {
        return cache.computeIfAbsent(relativePath) { path ->
            context.applicationContext.assets
                .open("${AiStudioScriptCatalog.ASSET_DIR}/$path")
                .bufferedReader(Charsets.UTF_8)
                .use { it.readText() }
        }
    }

    /**
     * Builds the Live document-start guard script that activates lean error-only forensic
     * diagnostics on `gemini-live-1` routes before installing the native tap interceptor.
     */
    fun loadLiveGuardWithForensics(context: Context): String {
        val forensic = load(context, AiStudioScriptCatalog.COMMON_FORENSIC_DIAGNOSTICS)
        val nativeTap = load(context, AiStudioScriptCatalog.COMMON_NATIVE_TAP_GUARD)
        return buildString(forensic.length + nativeTap.length + 96) {
            append("(function(){if(/gemini-live-1(?![a-z0-9_-])/i.test(String(location.href||''))){\n")
            append(forensic)
            append("\n}})();\n")
            append(nativeTap)
        }
    }

    /**
     * Builds the recovery script bundle re-evaluated if document-start hooks miss a page load.
     */
    fun loadLiveBootstrapRecoveryBundle(context: Context): String {
        val languageGuard = load(context, AiStudioScriptCatalog.LIVE_LANGUAGE_GUARD)
        val bootstrap = load(context, AiStudioScriptCatalog.LIVE_PRODUCTION_BOOTSTRAP)
        return "$languageGuard\n$bootstrap"
    }

    /**
     * Installs an ordered list of raw JS scripts as WebView document-start scripts.
     * Returns `false` if `DOCUMENT_START_SCRIPT` is unsupported by the device WebView.
     */
    fun installDocumentStartRawScripts(
        webView: WebView,
        rawScripts: List<String>,
        origins: Set<String> = setOf(AiStudioEndpoints.ORIGIN),
    ): Boolean {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            return false
        }
        for (script in rawScripts) {
            WebViewCompat.addDocumentStartJavaScript(webView, script, origins)
        }
        return true
    }

    /**
     * Loads and installs an ordered list of asset JS paths as WebView document-start scripts.
     */
    fun installDocumentStartAssets(
        webView: WebView,
        context: Context,
        assetPaths: List<String>,
        origins: Set<String> = setOf(AiStudioEndpoints.ORIGIN),
    ): Boolean {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            return false
        }
        for (path in assetPaths) {
            WebViewCompat.addDocumentStartJavaScript(webView, load(context, path), origins)
        }
        return true
    }
}
