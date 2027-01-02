package com.simplesoftware.browser.webengine.webview

import android.app.Activity
import android.content.Context
import android.webkit.WebView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class WebViewTeardownTest {
    private class RecordingWebView(context: Context) : WebView(context) {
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
            val wv = RecordingWebView(controller.get())
            teardownWebView(
                webView = wv,
                clearHistory = false,
                clearCallbacks = { wv.calls += "clearCallbacks" },
                detachElementHiding = { wv.calls += "detachElementHiding" },
                detachMediaControls = { wv.calls += "detachMediaControls" },
                detachBlobDownloads = { wv.calls += "detachBlobDownloads" },
            )
            assertEquals(
                listOf(
                    "clearCallbacks",
                    "stopLoading",
                    "removeJs:SimpleBrowser",
                    "detachElementHiding",
                    "detachMediaControls",
                    "detachBlobDownloads",
                ),
                wv.calls,
            )
            assertFalse("clearHistory" in wv.calls)
        } finally {
            controller.close()
        }
    }

    @Test
    fun teardownWithClearHistoryClearsNavigationHistoryLast() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val wv = RecordingWebView(controller.get())
            teardownWebView(
                webView = wv,
                clearHistory = true,
                clearCallbacks = { wv.calls += "clearCallbacks" },
                detachElementHiding = { wv.calls += "detachElementHiding" },
            )
            assertEquals(
                listOf(
                    "clearCallbacks",
                    "stopLoading",
                    "removeJs:SimpleBrowser",
                    "detachElementHiding",
                    "clearHistory",
                ),
                wv.calls,
            )
        } finally {
            controller.close()
        }
    }

    @Test
    fun elementHidingDetachRemovesBridge() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val wv = RecordingWebView(controller.get())
            val hiding = WebViewElementHiding(wv, topUrl = { null })
            hiding.detach()
            assertEquals(listOf("removeJs:TVBroHiding"), wv.calls)
        } finally {
            controller.close()
        }
    }

    @Test
    fun currentOriginalUrlIsVolatile() {
        val field = WebViewEx::class.java.getDeclaredField("currentOriginalUrl")
        org.junit.Assert.assertTrue(java.lang.reflect.Modifier.isVolatile(field.modifiers))
    }
}
