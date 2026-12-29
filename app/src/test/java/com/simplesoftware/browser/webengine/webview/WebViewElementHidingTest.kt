package com.simplesoftware.browser.webengine.webview

import android.app.Activity
import android.content.Context
import android.net.Uri
import android.webkit.ValueCallback
import android.webkit.WebView
import com.simplesoftware.browser.webengine.EngineAdBlocker
import com.simplesoftware.browser.webengine.PageHidingStyles
import com.simplesoftware.browser.webengine.WebEngineFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class WebViewElementHidingTest {
    private class RecordingWebView(context: Context) : WebView(context) {
        val bridges = HashMap<String, Any>()
        val evals = ArrayList<Pair<String, ValueCallback<String>?>>()

        override fun addJavascriptInterface(`object`: Any, name: String) {
            bridges[name] = `object`
        }

        override fun removeJavascriptInterface(name: String) {
            bridges.remove(name)
        }

        override fun evaluateJavascript(script: String, resultCallback: ValueCallback<String>?) {
            evals += script to resultCallback
        }
    }

    @Test
    fun parseNamesMatchesSplitAndFilterBehavior() {
        assertEquals(emptyList<String>(), WebViewElementHiding.parseNames(null))
        assertEquals(emptyList<String>(), WebViewElementHiding.parseNames(""))
        assertEquals(emptyList<String>(), WebViewElementHiding.parseNames("   "))
        assertEquals(listOf("ad"), WebViewElementHiding.parseNames("ad"))
        assertEquals(listOf("ad"), WebViewElementHiding.parseNames("  ad  "))
        assertEquals(listOf("ad", "banner", "slot"), WebViewElementHiding.parseNames(" ad  banner slot "))
    }

    @Test
    fun encodeStylesMatchesJsonOutputAndReusesEmptyConstants() {
        assertSame(WebViewElementHiding.EMPTY_STYLES, WebViewElementHiding.encodeStyles("", false))
        assertSame(WebViewElementHiding.EMPTY_STYLES_GENERIC, WebViewElementHiding.encodeStyles("", true))
        val css = ".ad,\"x\"\\y\n\t#id{display:none!important}\n"
        val encoded = WebViewElementHiding.encodeStyles(css, true)
        val parsed = org.json.JSONObject(encoded)
        assertEquals(css, parsed.getString("css"))
        assertTrue(parsed.getBoolean("generic"))
    }

    @Test
    fun bridgeFastReturnsEmptyStylesAndSkipsGenericWithoutNames() {
        var genericCalls = 0
        val previous = WebEngineFactory.adBlocker
        WebEngineFactory.adBlocker = object : EngineAdBlocker {
            override fun shouldBlock(url: Uri, type: String?, acceptHeader: String?, isMainFrame: Boolean, documentUrl: Uri?, topUrl: Uri?) = false
            override val blocksPages = false
            override fun hidingStyles(documentUrl: Uri, topUrl: Uri?) = PageHidingStyles.NONE
            override fun genericHidingStyles(documentUrl: Uri, topUrl: Uri?, classes: List<String>, ids: List<String>): String {
                genericCalls++
                return ".x{display:none}"
            }
        }
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val wv = RecordingWebView(controller.get())
            WebViewElementHiding(wv, { null }, documentStart = false)
            val bridge = wv.bridges["TVBroHiding"]!!
            val stylesMethod = bridge.javaClass.getMethod("styles", String::class.java, Boolean::class.javaPrimitiveType)
            val genericMethod = bridge.javaClass.getMethod(
                "generic",
                String::class.java,
                Boolean::class.javaPrimitiveType,
                String::class.java,
                String::class.java,
            )

            assertSame(WebViewElementHiding.EMPTY_STYLES, stylesMethod.invoke(bridge, "https://example.com/", true))
            assertEquals("", genericMethod.invoke(bridge, "https://example.com/", true, "", ""))
            assertEquals("", genericMethod.invoke(bridge, "https://example.com/", true, "   ", null))
            assertEquals(0, genericCalls)
        } finally {
            WebEngineFactory.adBlocker = previous
            controller.close()
        }
    }

    @Test
    fun fallbackSkipsReevaluatingFullScriptWhenAlreadyStartedAndGatesOnEnabled() {
        var enabled = false
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val wv = RecordingWebView(controller.get())
            val hiding = WebViewElementHiding(wv, { null }, documentStart = false, isEnabled = { enabled })
            hiding.onPageStarted()
            hiding.onPageFinished()
            assertTrue(wv.evals.isEmpty())

            enabled = true
            hiding.onPageStarted()
            assertEquals(1, wv.evals.size)
            assertTrue(wv.evals[0].first.contains("tvBroHideElements"))

            hiding.onPageFinished()
            assertEquals(2, wv.evals.size)
            assertTrue(wv.evals[1].first.contains("tvBroHidingStarted"))
            wv.evals[1].second?.onReceiveValue("true")
            assertEquals(2, wv.evals.size)

            wv.evals[1].second?.onReceiveValue("false")
            assertEquals(3, wv.evals.size)
            assertTrue(wv.evals[2].first.contains("tvBroHideElements"))
        } finally {
            controller.close()
        }
    }
}
