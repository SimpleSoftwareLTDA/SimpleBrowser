package com.simplesoftware.browser.webengine.webview

import android.app.Activity
import android.webkit.WebView
import androidx.appcompat.app.AppCompatActivity
import com.simplesoftware.browser.R
import com.simplesoftware.browser.model.BrowserTab
import com.simplesoftware.browser.webengine.EnginePolicies
import com.simplesoftware.browser.webengine.EngineUiHost
import com.simplesoftware.browser.webengine.TabEngineEvents
import com.simplesoftware.browser.webengine.WebEngineCallbacks
import com.simplesoftware.browser.widgets.cursor.CursorDrawerDelegate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.lang.reflect.Proxy

@RunWith(RobolectricTestRunner::class)
class WebViewWebEngineLongPressTest {
    private class RecordingUiHost(private val activity: Activity) : EngineUiHost by stub(EngineUiHost::class.java) {
        val menus = ArrayList<String?>()
        var menuCalls = 0

        override fun getActivity(): Activity = activity

        override fun onContextMenu(
            cursorDrawer: CursorDrawerDelegate, baseUri: String?, linkUri: String?, srcUri: String?,
            title: String?, altText: String?, textContent: String?, x: Int, y: Int
        ) {
            menuCalls++
            menus += baseUri
        }

        companion object {
            @Suppress("UNCHECKED_CAST")
            private fun <T> stub(type: Class<T>): T = Proxy.newProxyInstance(
                type.classLoader, arrayOf(type)
            ) { _, method, _ ->
                when (method.returnType) {
                    java.lang.Boolean.TYPE -> false
                    java.lang.Integer.TYPE -> 0
                    else -> null
                }
            } as T
        }
    }

    private fun activity(): AppCompatActivity {
        val activity = Robolectric.buildActivity(AppCompatActivity::class.java).setup().get()
        activity.setTheme(R.style.Theme_SimpleBrowser)
        return activity
    }

    private fun longPress(originalUrl: String?): RecordingUiHost {
        val activity = activity()
        val engine = WebViewWebEngine(BrowserTab())
        val host = RecordingUiHost(activity)
        engine.callback = WebEngineCallbacks(
            stubInterface(TabEngineEvents::class.java),
            stubInterface(EnginePolicies::class.java),
            host,
        )
        val view = engine.getOrCreateView(activity) as WebView
        assertNull(view.let { (it as WebViewEx).currentOriginalUrl })
        if (originalUrl != null) (view as WebViewEx).currentOriginalUrl = android.net.Uri.parse(originalUrl)

        engine.onLongPress(10, 20)
        val jsCallback = shadowOf(view).lastEvaluatedJavascriptCallback
        assertNotNull("onLongPress evaluates the long press script", jsCallback)
        jsCallback.onReceiveValue("null")
        return host
    }

    @Test
    fun longPressBeforeThePageUrlIsKnownDoesNotCrash() {
        val host = longPress(null)
        assertEquals(1, host.menuCalls)
        assertNull("a missing page URL is reported as null", host.menus.single())
    }

    @Test
    fun longPressReportsTheKnownPageUrl() {
        val host = longPress("https://example.com/page")
        assertEquals(1, host.menuCalls)
        assertEquals("https://example.com/page", host.menus.single())
    }

    companion object {
        @Suppress("UNCHECKED_CAST")
        private fun <T> stubInterface(type: Class<T>): T = Proxy.newProxyInstance(
            type.classLoader, arrayOf(type)
        ) { _, method, _ ->
            when (method.returnType) {
                java.lang.Boolean.TYPE -> false
                java.lang.Integer.TYPE -> 0
                else -> null
            }
        } as T
    }
}
