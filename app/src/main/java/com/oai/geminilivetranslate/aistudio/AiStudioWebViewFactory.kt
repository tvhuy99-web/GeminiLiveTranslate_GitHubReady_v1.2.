package com.oai.geminilivetranslate.aistudio

import android.annotation.SuppressLint
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONTokener

/**
 * Shared WebView configuration, background-priority policy, offscreen hosting, and JS value
 * decoding utilities used across all AI Studio WebView modes (Batch, Live, Model/Voice catalogs).
 */
object AiStudioWebViewFactory {

    @SuppressLint("SetJavaScriptEnabled")
    fun configureInteractiveSession(
        webView: WebView,
        onBackgroundPolicyApplied: ((offscreenPreRaster: Boolean) -> Unit)? = null,
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            webView.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
        }
        val offscreenPreRaster = Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
        if (offscreenPreRaster) {
            webView.settings.offscreenPreRaster = true
        }
        onBackgroundPolicyApplied?.invoke(offscreenPreRaster)
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            cacheMode = WebSettings.LOAD_DEFAULT
            loadsImagesAutomatically = true
            javaScriptCanOpenWindowsAutomatically = true
            mediaPlaybackRequiresUserGesture = false
            allowFileAccess = false
            allowContentAccess = true
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        }
        enableCookies(webView)
    }

    @SuppressLint("SetJavaScriptEnabled")
    fun configureCatalogProbe(webView: WebView) {
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            cacheMode = WebSettings.LOAD_DEFAULT
            loadsImagesAutomatically = false
            mediaPlaybackRequiresUserGesture = true
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        }
        enableCookies(webView)
    }

    fun enableCookies(webView: WebView) {
        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(webView, true)
        }
    }

    /**
     * Attaches a WebView offscreen inside an Activity's content root without exposing it to
     * TalkBack / focus traversal. Returns the created host container, or null if no content root.
     */
    fun attachOffscreenToActivity(activity: AppCompatActivity, webView: WebView): FrameLayout? {
        val root = activity.findViewById<ViewGroup>(android.R.id.content) ?: return null
        val container = FrameLayout(activity).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            isFocusable = false
            isFocusableInTouchMode = false
        }
        val screenHeight = activity.resources.displayMetrics.heightPixels.coerceAtLeast(800)
        container.addView(
            webView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                screenHeight,
                Gravity.BOTTOM,
            ),
        )
        root.addView(
            container,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, screenHeight),
        )
        container.translationY = (screenHeight * 2).toFloat()
        return container
    }

    fun detachOffscreenAndDestroy(host: FrameLayout?, webView: WebView?) {
        webView?.let { view ->
            runCatching { view.stopLoading() }
            runCatching { view.loadUrl("about:blank") }
            runCatching { (view.parent as? ViewGroup)?.removeView(view) }
            runCatching { view.destroy() }
        }
        host?.let { container ->
            runCatching { (container.parent as? ViewGroup)?.removeView(container) }
        }
    }

    fun decodeEvalValue(raw: String?): String {
        if (raw.isNullOrBlank() || raw == "null") return ""
        return runCatching {
            when (val first = JSONTokener(raw).nextValue()) {
                is String -> first
                else -> first.toString()
            }
        }.getOrElse { raw }
    }
}
