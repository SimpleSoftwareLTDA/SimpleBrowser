package com.simplesoftware.browser.webengine.webview

import android.app.Activity
import android.content.Context
import android.net.Uri
import android.text.format.Formatter
import android.view.inputmethod.InputMethodManager
import android.webkit.JavascriptInterface
import android.webkit.WebView
import androidx.appcompat.app.AlertDialog
import androidx.webkit.WebViewCompat
import com.simplesoftware.browser.R
import com.simplesoftware.browser.utils.DownloadUtils
import com.simplesoftware.browser.webengine.DownloadRequest
import com.simplesoftware.browser.widgets.cursor.CursorLayout
import org.json.JSONException
import org.json.JSONObject

class AndroidJSInterface(private val webEngine: WebViewWebEngine) {
    /** "Continue" of the certificate warning; [token]: the one its document got ([CertificateExceptions]) */
    @JavascriptInterface
    fun reloadWithSslTrust(token: String?) {
        val callback = webEngine.callback ?: return
        callback.getActivity().runOnUiThread {
            val view = webEngine.getView() as? WebViewEx ?: return@runOnUiThread
            //a warning restored with its tab has an old token: its page loads again, with a new warning
            if (!view.certificateExceptions.accept(token)) return@runOnUiThread
            webEngine.tab.url.apply { webEngine.loadUrl(this) }
        }
    }

    internal fun dispatchBlobDownload(request: DownloadRequest) {
        webEngine.callback?.onDownloadRequested(request)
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

/**
 * Receives blob download payloads via [WebViewCompat.addWebMessageListener] so WebView supplies the
 * authenticated [sourceOrigin] of the sending frame, validates scheme/size/file name, and always
 * confirms the download with the user before dispatching it.
 */
internal class WebViewBlobDownloads(
    private val webView: WebView,
    private val supported: Boolean,
    private val getActivity: () -> Activity?,
    private val isCurrentTab: () -> Boolean,
    private val onConfirmed: (DownloadRequest) -> Unit,
) {
    private var confirmDialog: AlertDialog? = null
    @Volatile
    private var detached = false

    init {
        if (supported) {
            WebViewCompat.addWebMessageListener(webView, CHANNEL, setOf("*")) { _, message, sourceOrigin, _, _ ->
                onMessage(message.data, sourceOrigin)
            }
        }
    }

    internal fun onMessage(data: String?, sourceOrigin: Uri?) {
        if (detached) return
        val request = parseRequest(data, sourceOrigin) ?: return
        val activity = getActivity() ?: return
        activity.runOnUiThread {
            if (detached || !isCurrentTab() || activity.isFinishing || activity.isDestroyed) return@runOnUiThread
            if (confirmDialog?.isShowing == true) return@runOnUiThread
            val approxSize = Formatter.formatShortFileSize(activity, request.decodedSizeBytes)
            val dialog = AlertDialog.Builder(activity)
                .setTitle(R.string.blob_download_confirm_title)
                .setMessage(
                    activity.getString(
                        R.string.blob_download_confirm_message,
                        request.downloadRequest.referer,
                        request.downloadRequest.fileName,
                        approxSize,
                    )
                )
                .setPositiveButton(R.string.download) { _, _ ->
                    if (!detached && isCurrentTab()) {
                        onConfirmed(request.downloadRequest)
                    }
                }
                .setNegativeButton(R.string.cancel, null)
                .setOnDismissListener {
                    confirmDialog = null
                }
                .create()
            confirmDialog = dialog
            dialog.show()
        }
    }

    fun detach() {
        detached = true
        confirmDialog?.dismiss()
        confirmDialog = null
        if (supported) {
            WebViewCompat.removeWebMessageListener(webView, CHANNEL)
        }
    }

    internal class ParsedBlobRequest(val downloadRequest: DownloadRequest, val decodedSizeBytes: Long)

    companion object {
        internal const val CHANNEL = "TVBroBlobDownload"
        /**
         * A page's blob data is held in memory by the renderer already: cap the bridge payload
         * (~12 MB decoded / ~32 MB UTF-16) so a large blob cannot OOM low-RAM TV devices.
         */
        internal const val MAX_BLOB_BASE64_LENGTH = 16 * 1024 * 1024
        private const val MAX_JSON_LENGTH = MAX_BLOB_BASE64_LENGTH + 16 * 1024

        internal fun parseRequest(data: String?, sourceOrigin: Uri?): ParsedBlobRequest? {
            if (data == null || data.length > MAX_JSON_LENGTH) return null
            val origin = sourceOrigin ?: return null
            val scheme = origin.scheme ?: return null
            if (!scheme.equals("http", ignoreCase = true) && !scheme.equals("https", ignoreCase = true)) return null
            if (origin.host.isNullOrBlank()) return null

            val json = try {
                JSONObject(data)
            } catch (_: JSONException) {
                return null
            }
            val base64Data = json.optString("base64", "")
            if (base64Data.isEmpty() || base64Data.length > MAX_BLOB_BASE64_LENGTH) return null
            val blobUrl = json.optString("url", "")
            if (!blobUrl.startsWith("blob:", ignoreCase = true)) return null
            val rawFileName = if (json.isNull("fileName")) null else json.optString("fileName").takeIf { it.isNotEmpty() }
            val mimeType = json.optString("mimeType", "")
            val finalFileName = DownloadUtils.safeFileName(
                rawFileName ?: DownloadUtils.guessFileName(blobUrl, null, mimeType)
            )
            val originString = origin.toString()
            val request = DownloadRequest(
                url = blobUrl,
                referer = originString,
                userAgent = "Simple Browser",
                fileName = finalFileName,
                mimeType = mimeType,
                base64BlobData = base64Data,
            )
            return ParsedBlobRequest(request, estimateDecodedSize(base64Data))
        }

        internal fun estimateDecodedSize(base64Data: String): Long {
            val payload = base64Data.substringAfter(',', base64Data)
            val len = payload.length
            if (len == 0) return 0L
            val padding = when {
                len >= 2 && payload[len - 1] == '=' && payload[len - 2] == '=' -> 2
                payload[len - 1] == '=' -> 1
                else -> 0
            }
            return ((len.toLong() * 3L) / 4L - padding).coerceAtLeast(0L)
        }
    }
}
