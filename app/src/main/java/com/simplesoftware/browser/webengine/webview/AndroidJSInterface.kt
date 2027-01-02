package com.simplesoftware.browser.webengine.webview

import android.content.Context
import android.view.inputmethod.InputMethodManager
import android.webkit.JavascriptInterface
import com.simplesoftware.browser.utils.DownloadUtils
import com.simplesoftware.browser.webengine.DownloadRequest
import com.simplesoftware.browser.widgets.cursor.CursorLayout

class AndroidJSInterface(private val webEngine: WebViewWebEngine) {
    companion object {
        /**
         * A page's blob data is held in memory by the renderer already: cap the bridge payload
         * (~12 MB decoded / ~32 MB UTF-16) so a large blob cannot OOM low-RAM TV devices.
         */
        private const val MAX_BLOB_BASE64_LENGTH = 16 * 1024 * 1024
    }

    /** "Continue" of the certificate warning; [token]: the one its document got ([CertificateExceptions]) */
    @JavascriptInterface
    fun reloadWithSslTrust(token: String?) {
        val callback = webEngine.callback ?: return
        callback.getActivity().runOnUiThread {
            val view = webEngine.getView() as? WebViewEx ?: return@runOnUiThread
            //a warning restored with its tab has an old token: its page loads again, with a new warning
            if (!view.certificateExceptions.accept(token) && view.currentOriginalUrl?.scheme != "file") return@runOnUiThread
            webEngine.tab.url.apply { webEngine.loadUrl(this) }
        }
    }

    @JavascriptInterface
    fun takeBlobDownloadData(base64BlobData: String, fileName: String?, url: String, mimetype: String) {
        // Reject oversized payloads before posting across threads
        if (base64BlobData.length > MAX_BLOB_BASE64_LENGTH) return
        val callback = webEngine.callback ?: return
        // BrowserTab is main-thread only: check the page URL and dispatch the download on the UI thread
        callback.getActivity().runOnUiThread {
            val activeCallback = webEngine.callback ?: return@runOnUiThread
            //the interface is bound to every frame of every page: only a page of a site may start a download
            //(a file:, content: or about: page must not)
            val pageUrl = webEngine.tab.url
            if (!pageUrl.startsWith("http://") && !pageUrl.startsWith("https://")) return@runOnUiThread
            val finalFileName = DownloadUtils.safeFileName(fileName ?: DownloadUtils.guessFileName(url, null, mimetype))
            activeCallback.onDownloadRequested(
                DownloadRequest(
                    url = url,
                    referer = pageUrl,
                    userAgent = "Simple Browser",
                    fileName = finalFileName,
                    mimeType = mimetype,
                    base64BlobData = base64BlobData,
                )
            )
        }
    }

    @JavascriptInterface
    fun requestSoftInput() {
        val callback = webEngine.callback ?: return
        val activity = callback.getActivity()
        activity.runOnUiThread {
            if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
            val webView = webEngine.getView() as? WebViewEx ?: return@runOnUiThread
            if (!webView.isAttachedToWindow) return@runOnUiThread
            //the engine view is the WebView; its cursor surface, which routes the D-pad keys, is its parent
            (webView.parent as? CursorLayout)?.notifySoftInputRequested()
            webView.requestFocus()
            val imm = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.showSoftInput(webView, 0)
        }
    }

    @JavascriptInterface
    fun onInputBlurred() {
        val callback = webEngine.callback ?: return
        val activity = callback.getActivity()
        activity.runOnUiThread {
            val webView = webEngine.getView() as? WebViewEx
            (webView?.parent as? CursorLayout)?.notifySoftInputBlurred()
        }
    }
}
