package com.simplesoftware.browser.webengine.webview

import android.app.Activity
import android.content.Context
import android.os.Build
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P])
class WebViewTeardownTest {
    private class RecordingWebViewEx(context: Context) : WebViewEx(
        context,
        object : Callback {
            override fun getActivity(): Activity? = null
            override fun onOpenInNewTabRequested(url: String) {}
            override fun onDownloadRequested(url: String) {}
            override fun onThumbnailError() {}
            override fun onShowCustomView(view: android.view.View) {}
            override fun onHideCustomView() {}
            override fun onProgressChanged(newProgress: Int) {}
            override fun onReceivedTitle(title: String) {}
            override fun onShowFileChooser(intent: android.content.Intent): Boolean = false
            override fun onReceivedIcon(icon: android.graphics.Bitmap) {}
            override fun requestPermissions(array: Array<String>, geo: Boolean) {}
            override fun shouldOverrideUrlLoading(url: String): Boolean = false
            override fun switchSiteView(url: String): Boolean = false
            override fun onPageStarted(url: String?) {}
            override fun onScrolled(scrollY: Int, dy: Int) {}
            override fun onPageFinished(url: String?) {}
            override fun onPageCertificateError(url: String?) {}
            override fun isDialogsBlockingEnabled(): Boolean = false
            override fun onBlockedAd(url: android.net.Uri) {}
            override fun onBlockedDialog(newTab: Boolean) {}
            override fun onCreateWindow(dialog: Boolean, userGesture: Boolean): WebViewEx? = null
            override fun closeWindow(window: android.webkit.WebView) {}
            override fun onDownloadStart(url: String, userAgent: String, contentDisposition: String, mimetype: String?, contentLength: Long) {}
            override fun onCopyTextToClipboardRequested(url: String) {}
            override fun onShareUrlRequested(url: String) {}
            override fun onOpenInExternalAppRequested(url: String) {}
            override fun onVisited(url: String) {}
            override fun onContextMenu(baseUrl: String?, href: String?, x: Int, y: Int) {}
            override fun onMediaStateChanged(state: com.simplesoftware.browser.webengine.MediaState?) {}
            override fun onPageVideosChanged(videos: List<com.simplesoftware.browser.webengine.PageVideo>) {}
            override fun onMediaVideoChanged(video: com.simplesoftware.browser.webengine.PageVideo?) {}
            override fun onRenderProcessGone(didCrash: Boolean) {}
        },
        AndroidJSInterface(WebViewWebEngine(com.simplesoftware.browser.model.BrowserTab()))
    ) {
        val calls = ArrayList<String>()

        override fun stopLoading() {
            calls += "stopLoading"
        }

        override fun removeJavascriptInterface(name: String) {
            calls += "removeJs:$name"
        }

        override fun clearHistory() {
            calls += "clearHistory"
        }
    }

    @Test
    fun teardownWithoutClearHistoryStopsAndRemovesBridges() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val wv = RecordingWebViewEx(controller.get())
            wv.teardown(clearHistory = false)
            assertEquals(listOf("stopLoading", "removeJs:SimpleBrowser", "removeJs:TVBroHiding"), wv.calls)
            assertFalse("clearHistory" in wv.calls)
        } finally {
            controller.close()
        }
    }

    @Test
    fun teardownWithClearHistoryClearsNavigationHistory() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val wv = RecordingWebViewEx(controller.get())
            wv.teardown(clearHistory = true)
            assertTrue(wv.calls.contains("stopLoading"))
            assertTrue(wv.calls.contains("removeJs:SimpleBrowser"))
            assertTrue(wv.calls.contains("removeJs:TVBroHiding"))
            assertEquals("clearHistory", wv.calls.last())
        } finally {
            controller.close()
        }
    }
}
