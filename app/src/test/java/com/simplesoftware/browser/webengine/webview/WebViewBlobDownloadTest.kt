package com.simplesoftware.browser.webengine.webview

import android.content.DialogInterface
import android.net.Uri
import android.os.Looper
import android.webkit.WebView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.simplesoftware.browser.R
import com.simplesoftware.browser.webengine.DownloadRequest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowAlertDialog

@RunWith(RobolectricTestRunner::class)
class WebViewBlobDownloadTest {
    private fun activity(): AppCompatActivity {
        val activity = Robolectric.buildActivity(AppCompatActivity::class.java).setup().get()
        activity.setTheme(R.style.Theme_SimpleBrowser)
        return activity
    }

    private fun message(
        base64: String = "data:text/plain;base64,SGVsbG8=",
        fileName: String? = "report.txt",
        url: String = "blob:https://frame.example.com/123",
        mimeType: String = "text/plain",
        spoofedReferer: String? = "https://bank.example.com",
    ): String = JSONObject().apply {
        put("base64", base64)
        put("fileName", fileName)
        put("url", url)
        put("mimeType", mimeType)
        if (spoofedReferer != null) put("referer", spoofedReferer)
    }.toString()

    @Test
    fun bridgeMethodTakeBlobDownloadDataIsRemoved() {
        val methods = AndroidJSInterface::class.java.methods.map { it.name }
        assertFalse("takeBlobDownloadData must be removed", "takeBlobDownloadData" in methods)
    }

    @Test
    fun parseRequestAcceptsOnlyHttpHttpsSourceOriginAndUsesItAsReferer() {
        val rejected = listOf(
            null,
            Uri.parse("file:///data/data/pkg/secret"),
            Uri.parse("content://com.example/a"),
            Uri.parse("about:blank"),
            Uri.parse("data:text/html,hi"),
            Uri.parse("javascript:void(0)"),
        )
        for (origin in rejected) {
            assertNull("origin=$origin must be rejected", WebViewBlobDownloads.parseRequest(message(), origin))
        }

        val parsed = WebViewBlobDownloads.parseRequest(
            message(fileName = "../../evil?.txt", spoofedReferer = "https://spoofed.example/"),
            Uri.parse("https://iframe.example.com"),
        )
        assertNotNull(parsed)
        assertEquals("https://iframe.example.com", parsed!!.downloadRequest.referer)
        assertEquals("evil.txt", parsed.downloadRequest.fileName)
        assertEquals(5L, parsed.decodedSizeBytes)
    }

    @Test
    fun parseRequestRejectsOversizedPayloadAndNonBlobUrl() {
        val tooBig = "A".repeat(WebViewBlobDownloads.MAX_BLOB_BASE64_LENGTH + 1)
        assertNull(
            WebViewBlobDownloads.parseRequest(
                message(base64 = tooBig),
                Uri.parse("https://example.com"),
            )
        )
        assertNull(
            WebViewBlobDownloads.parseRequest(
                message(url = "https://example.com/file.txt"),
                Uri.parse("https://example.com"),
            )
        )
    }

    @Test
    fun confirmationDialogDisplaysOriginFileNameAndSizeAndDispatchesOnlyOnConfirm() {
        val activity = activity()
        val dispatched = ArrayList<DownloadRequest>()
        val handler = WebViewBlobDownloads(
            webView = WebView(activity),
            supported = false,
            getActivity = { activity },
            isCurrentTab = { true },
            onConfirmed = { dispatched += it },
        )

        handler.onMessage(message(fileName = "../notes.txt"), Uri.parse("https://iframe.example.com"))
        shadowOf(Looper.getMainLooper()).idle()

        val dialog = ShadowAlertDialog.getLatestDialog() as AlertDialog
        assertTrue(dialog.isShowing)
        val body = dialog.findViewById<android.widget.TextView>(android.R.id.message)!!.text.toString()
        assertTrue(body, body.contains("https://iframe.example.com"))
        assertTrue(body, body.contains("notes.txt"))
        assertTrue(body, body.contains("5"))
        assertTrue(dispatched.isEmpty())

        dialog.getButton(DialogInterface.BUTTON_NEGATIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(dispatched.isEmpty())

        handler.onMessage(message(fileName = "../notes.txt"), Uri.parse("https://iframe.example.com"))
        shadowOf(Looper.getMainLooper()).idle()
        val confirm = ShadowAlertDialog.getLatestDialog() as AlertDialog
        confirm.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(1, dispatched.size)
        assertEquals("https://iframe.example.com", dispatched[0].referer)
        assertEquals("notes.txt", dispatched[0].fileName)
    }

    @Test
    fun backgroundTabOrDetachedHandlerDoesNotShowDialog() {
        val activity = activity()
        var current = false
        val handler = WebViewBlobDownloads(
            webView = WebView(activity),
            supported = false,
            getActivity = { activity },
            isCurrentTab = { current },
            onConfirmed = {},
        )

        handler.onMessage(message(), Uri.parse("https://iframe.example.com"))
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(ShadowAlertDialog.getLatestDialog())

        current = true
        handler.detach()
        handler.onMessage(message(), Uri.parse("https://iframe.example.com"))
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(ShadowAlertDialog.getLatestDialog())
    }
}
