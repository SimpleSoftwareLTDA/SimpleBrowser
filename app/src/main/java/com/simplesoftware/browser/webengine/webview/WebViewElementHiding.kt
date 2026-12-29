package com.simplesoftware.browser.webengine.webview

import android.content.Context
import android.net.Uri
import android.webkit.JavascriptInterface
import android.webkit.WebView
import androidx.webkit.ScriptHandler
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.simplesoftware.browser.webengine.WebEngineFactory
import org.json.JSONObject
import java.util.Collections

/**
 * Element hiding of the ad blocker in a WebView: `element_hiding.js` runs at the start of every document of
 * every frame (DOCUMENT_START_SCRIPT), or else in the main frame when the page starts and when it finishes.
 * It asks the `TVBroHiding` bridge synchronously, so the CSS of the page is there before its elements show.
 * WebView runs no such script in frames of about:blank and about:srcdoc: the script of their page hides
 * their elements (with the selectors of that page).
 * The bridge runs on a thread of WebView; [topUrl] gives the page of the tab for frames, whose site setting
 * applies (the top frame is the page itself: [topUrl] may still be the previous page there).
 */
internal class WebViewElementHiding(
    private val webView: WebView,
    private val topUrl: () -> Uri?,
    private val documentStart: Boolean = WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT),
    private val isEnabled: () -> Boolean = { WebEngineFactory.adBlocker != null },
) {
    private var scriptHandler: ScriptHandler? = null
    private var injectedForCurrentPage = false

    init {
        // Keep the bridge registered so enabling ad blocking later works on the first navigation without recreating WebViews
        webView.addJavascriptInterface(Bridge(), BRIDGE)
        if (documentStart && isEnabled()) {
            installScriptHandler()
        }
    }

    private fun installScriptHandler() {
        scriptHandler = WebViewCompat.addDocumentStartJavaScript(webView, script(webView.context), setOf("*"))
    }

    private fun removeScriptHandler() {
        scriptHandler?.remove()
        scriptHandler = null
    }

    /** Without document start scripts the script runs at onPageStarted and is checked before re-running on finish */
    fun onPageStarted() {
        injectedForCurrentPage = false
        if (!isEnabled()) {
            removeScriptHandler()
            return
        }
        if (documentStart) {
            if (scriptHandler == null) {
                installScriptHandler()
                // The navigation in progress started before the document-start script was registered
                webView.evaluateJavascript(script(webView.context), null)
            }
            return
        }
        webView.evaluateJavascript(script(webView.context), null)
        injectedForCurrentPage = true
    }

    fun onPageFinished() {
        if (!isEnabled() || documentStart) return
        if (!injectedForCurrentPage) {
            webView.evaluateJavascript(script(webView.context), null)
            injectedForCurrentPage = true
            return
        }
        webView.evaluateJavascript(CHECK_STARTED_JS) { result ->
            if (result != "true" && isEnabled()) {
                webView.evaluateJavascript(script(webView.context), null)
            }
        }
    }

    /** Removes the document-start script and JS interface binding before the WebView is destroyed. */
    fun detach() {
        removeScriptHandler()
        webView.removeJavascriptInterface(BRIDGE)
    }

    /** What the script asks; any page can call it, it only tells the CSS of a page */
    private inner class Bridge {
        @JavascriptInterface
        fun styles(url: String?, top: Boolean): String {
            if (!isEnabled()) return EMPTY_STYLES
            val blocker = WebEngineFactory.adBlocker ?: return EMPTY_STYLES
            if (url == null) return EMPTY_STYLES
            val document = Uri.parse(url)
            val styles = blocker.hidingStyles(document, page(document, top))
            return encodeStyles(styles.css, styles.generic)
        }

        @JavascriptInterface
        fun generic(url: String?, top: Boolean, classes: String?, ids: String?): String {
            if (classes.isNullOrEmpty() && ids.isNullOrEmpty()) return ""
            if (!isEnabled()) return ""
            val blocker = WebEngineFactory.adBlocker ?: return ""
            if (url == null) return ""
            val parsedClasses = parseNames(classes)
            val parsedIds = parseNames(ids)
            if (parsedClasses.isEmpty() && parsedIds.isEmpty()) return ""
            val document = Uri.parse(url)
            return blocker.genericHidingStyles(document, page(document, top), parsedClasses, parsedIds)
        }

        private fun page(document: Uri, top: Boolean): Uri? = if (top) document else topUrl()
    }

    companion object {
        private const val BRIDGE = "TVBroHiding"
        internal const val EMPTY_STYLES = """{"css":"","generic":false}"""
        internal const val EMPTY_STYLES_GENERIC = """{"css":"","generic":true}"""
        private const val CHECK_STARTED_JS = "!!(document&&document.tvBroHidingStarted)"
        @Volatile
        private var script: String? = null

        internal fun encodeStyles(css: String, generic: Boolean): String {
            if (css.isEmpty()) return if (generic) EMPTY_STYLES_GENERIC else EMPTY_STYLES
            val sb = StringBuilder(css.length + 32)
            sb.append("{\"css\":\"")
            for (i in 0 until css.length) {
                when (val c = css[i]) {
                    '"' -> sb.append("\\\"")
                    '\\' -> sb.append("\\\\")
                    '\n' -> sb.append("\\n")
                    '\r' -> sb.append("\\r")
                    '\t' -> sb.append("\\t")
                    else -> if (c.code < 0x20) {
                        // Fall back to JSONObject for rare control characters
                        return JSONObject().put("css", css).put("generic", generic).toString()
                    } else {
                        sb.append(c)
                    }
                }
            }
            sb.append("\",\"generic\":").append(generic).append('}')
            return sb.toString()
        }

        internal fun parseNames(text: String?): List<String> {
            if (text.isNullOrEmpty()) return emptyList()
            val len = text.length
            var start = 0
            while (start < len && text[start] == ' ') start++
            if (start == len) return emptyList()
            var end = text.indexOf(' ', start)
            if (end == -1) {
                return Collections.singletonList(if (start == 0) text else text.substring(start))
            }
            val first = text.substring(start, end)
            start = end + 1
            while (start < len && text[start] == ' ') start++
            if (start == len) return Collections.singletonList(first)
            // Pre-size ArrayList with an approximate token count to avoid resizing churn
            var spaces = 1
            for (i in start until len) if (text[i] == ' ') spaces++
            val result = ArrayList<String>(spaces + 1)
            result.add(first)
            while (start < len) {
                end = text.indexOf(' ', start)
                if (end == -1) {
                    result.add(text.substring(start))
                    break
                }
                if (end > start) {
                    result.add(text.substring(start, end))
                }
                start = end + 1
            }
            return result
        }

        /** The shared script in a function of its own, started with the bridge */
        private fun script(context: Context): String = script ?: ("(function () {\n" +
                context.assets.open("element_hiding.js").bufferedReader().use { it.readText() } + """
                if (!window.$BRIDGE) return;
                const bridge = window.$BRIDGE;
                const top = window === window.top;
                tvBroHideElements({
                    styles: callback => callback(JSON.parse(bridge.styles(location.href, top))),
                    generic: (classes, ids, callback) =>
                        callback(bridge.generic(location.href, top, classes.join(' '), ids.join(' '))),
                    //WebView runs no document start script in frames of about:blank and about:srcdoc
                    frames: true
                });
            })();""").also { script = it }
    }
}
