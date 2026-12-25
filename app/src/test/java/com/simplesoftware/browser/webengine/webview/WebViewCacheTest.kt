package com.simplesoftware.browser.webengine.webview

import android.app.Activity
import android.content.Context
import android.webkit.WebView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class WebViewCacheTest {
    private class RecordingWebView(context: Context) : WebView(context) {
        val calls = ArrayList<String>()
        var failOnClear = false

        override fun clearCache(includeDiskFiles: Boolean) {
            calls += "clearCache:$includeDiskFiles"
            if (failOnClear) throw IllegalStateException("boom")
        }

        override fun stopLoading() {
            calls += "stopLoading"
        }

        override fun destroy() {
            calls += "destroy"
        }
    }

    @Test
    fun clearWebViewCacheUsesApplicationContextAndDestroysTempWebView() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val activity = controller.get()
            var receivedContext: Context? = null
            lateinit var created: RecordingWebView
            clearWebViewCache(activity) { ctx ->
                receivedContext = ctx
                RecordingWebView(ctx).also { created = it }
            }
            assertSame(activity.applicationContext, receivedContext)
            assertEquals(listOf("clearCache:true", "stopLoading", "destroy"), created.calls)
        } finally {
            controller.close()
        }
    }

    @Test
    fun clearWebViewCacheDestroysTempWebViewEvenIfClearThrows() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            lateinit var created: RecordingWebView
            var threw = false
            try {
                clearWebViewCache(controller.get()) { ctx ->
                    RecordingWebView(ctx).apply { failOnClear = true }.also { created = it }
                }
            } catch (_: IllegalStateException) {
                threw = true
            }
            assertTrue(threw)
            assertEquals(listOf("clearCache:true", "stopLoading", "destroy"), created.calls)
        } finally {
            controller.close()
        }
    }
}
