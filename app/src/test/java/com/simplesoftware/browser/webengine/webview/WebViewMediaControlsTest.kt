package com.simplesoftware.browser.webengine.webview

import android.app.Activity
import android.content.Context
import android.webkit.ValueCallback
import android.webkit.WebView
import androidx.webkit.JavaScriptExecutionException
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebViewOutcomeReceiver
import com.simplesoftware.browser.webengine.PageVideo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class WebViewMediaControlsTest {
    private class RecordingWebView(context: Context) : WebView(context) {
        val scripts = ArrayList<String>()

        override fun evaluateJavascript(script: String, resultCallback: ValueCallback<String>?) {
            scripts += script
        }
    }

    @Test
    fun scriptVariantsIncludeOrExcludePageVideos() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val ctx = controller.get()
            val withVideos = WebViewMediaControls.script(ctx, includePageVideos = true)
            val mediaOnly = WebViewMediaControls.script(ctx, includePageVideos = false)
            assertTrue(withVideos.contains("tvBroWatchPageVideos("))
            assertTrue(withVideos.contains("PerformanceObserver"))
            assertFalse(mediaOnly.contains("PerformanceObserver"))
            assertTrue(mediaOnly.contains("tvBroWatchMedia("))
            assertTrue(mediaOnly.contains("typeof tvBroWatchPageVideos === 'function'"))
        } finally {
            controller.close()
        }
    }

    @Test
    fun fallbackPageFinishedInjectsMediaOnlyScript() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val wv = RecordingWebView(controller.get())
            val controls = WebViewMediaControls(
                webView = wv,
                onStateChanged = {},
                onVideosChanged = {},
                onMediaVideoChanged = {},
                detectPageVideos = true,
                allFrames = false,
            )
            controls.onPageFinished()
            assertEquals(1, wv.scripts.size)
            assertFalse(wv.scripts[0].contains("PerformanceObserver"))
            assertTrue(wv.scripts[0].contains("tvBroWatchMedia("))
        } finally {
            controller.close()
        }
    }

    @Test
    fun videoReportUsesWebViewUserAgentWhenOmittedAndIgnoresVideosWhenDisabled() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val wv = RecordingWebView(controller.get())
            wv.settings.userAgentString = "CustomTV/1.0"
            val frame = object : JavaScriptReplyProxy() {
                override fun postMessage(message: String) {}
                override fun postMessage(message: ByteArray) {}
                override fun executeJavaScript(
                    javaScript: String,
                    outcomeReceiver: WebViewOutcomeReceiver<String?, JavaScriptExecutionException>?,
                ) {}
            }
            val json = """{"videos":[{"url":"https://cdn.example.com/v.mp4","element":true}],"title":"T","page":"https://example.com/"}"""

            val tvVideos = ArrayList<List<PageVideo>>()
            val tvControls = WebViewMediaControls(
                webView = wv,
                onStateChanged = {},
                onVideosChanged = { tvVideos += it },
                onMediaVideoChanged = {},
                detectPageVideos = true,
                allFrames = false,
            )
            tvControls.onState(json, frame)
            assertEquals(1, tvVideos.size)
            assertEquals("CustomTV/1.0", tvVideos[0][0].userAgent)

            val phoneVideos = ArrayList<List<PageVideo>>()
            val phoneControls = WebViewMediaControls(
                webView = wv,
                onStateChanged = {},
                onVideosChanged = { phoneVideos += it },
                onMediaVideoChanged = {},
                detectPageVideos = false,
                allFrames = false,
            )
            phoneControls.onState(json, frame)
            phoneControls.onPageStarted()
            assertTrue(phoneVideos.isEmpty())
        } finally {
            controller.close()
        }
    }
}
