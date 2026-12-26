package com.simplesoftware.browser.webengine.webview

import android.content.Context
import android.graphics.Rect
import android.widget.Button
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity
import com.simplesoftware.browser.R
import com.simplesoftware.browser.model.BrowserTab
import com.simplesoftware.browser.webengine.EnginePolicies
import com.simplesoftware.browser.webengine.EngineUiHost
import com.simplesoftware.browser.webengine.TabEngineEvents
import com.simplesoftware.browser.webengine.WebEngineCallbacks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import java.lang.reflect.Proxy

@RunWith(RobolectricTestRunner::class)
class WebViewInitialFocusTest {
    private class Screen {
        val activity: AppCompatActivity
        val root: FrameLayout
        val tabsContainer: FrameLayout
        val other: Button

        init {
            activity = Robolectric.buildActivity(AppCompatActivity::class.java).setup().get()
            activity.setTheme(R.style.Theme_SimpleBrowser)
            root = FrameLayout(activity)
            tabsContainer = FrameLayout(activity)
            other = Button(activity).apply { isFocusable = true; isFocusableInTouchMode = true }
            root.addView(tabsContainer)
            root.addView(other)
            activity.setContentView(root)
        }
    }

    /** Robolectric's WebView.requestFocus always returns false, so record the call instead of the resulting focus. */
    private class RecordingWebView(
        context: Context,
        callback: WebViewEx.Callback,
        jsInterface: AndroidJSInterface
    ) : WebViewEx(context, callback, jsInterface) {
        var focusRequests = 0

        override fun requestFocus(direction: Int, previouslyFocusedRect: Rect?): Boolean {
            focusRequests++
            return super.requestFocus(direction, previouslyFocusedRect)
        }
    }

    @Suppress("UNCHECKED_CAST")
    private inline fun <reified T : Any> stub(): T = Proxy.newProxyInstance(
        T::class.java.classLoader,
        arrayOf(T::class.java)
    ) { _, method, _ ->
        when (method.returnType) {
            java.lang.Boolean.TYPE -> false
            java.lang.Integer.TYPE -> 0
            else -> null
        }
    } as T

    private fun callbacks() = WebEngineCallbacks(stub<TabEngineEvents>(), stub<EnginePolicies>(), stub<EngineUiHost>())

    private fun engine(screen: Screen): Pair<WebViewWebEngine, RecordingWebView> {
        val engine = WebViewWebEngine(BrowserTab())
        engine.getOrCreateView(screen.activity)
        val field = WebViewWebEngine::class.java.getDeclaredField("webView").apply { isAccessible = true }
        val current = field.get(engine) as WebViewEx
        val callback = WebViewEx::class.java.getDeclaredField("callback").apply { isAccessible = true }.get(current) as WebViewEx.Callback
        val js = WebViewEx::class.java.getDeclaredField("jsInterface").apply { isAccessible = true }.get(current) as AndroidJSInterface
        val recording = RecordingWebView(screen.activity, callback, js)
        field.set(engine, recording)
        return engine to recording
    }

    private fun clearFocus(screen: Screen) {
        screen.root.findFocus()?.clearFocus()
        screen.other.clearFocus()
    }

    @Test
    fun attachGivesFocusToThePageWhenNothingInTheWindowHasFocus() {
        val screen = Screen()
        val (engine, webView) = engine(screen)
        clearFocus(screen)
        assertNull(screen.root.findFocus())

        engine.onAttachToWindow(callbacks(), screen.tabsContainer)

        assertEquals(1, webView.focusRequests)
        assertFalse(screen.other.hasFocus())
    }

    @Test
    fun attachKeepsTheFocusOfAnotherView() {
        val screen = Screen()
        val (engine, webView) = engine(screen)
        assertTrue(screen.other.requestFocus())
        assertSame(screen.other, screen.root.findFocus())

        engine.onAttachToWindow(callbacks(), screen.tabsContainer)

        assertEquals(0, webView.focusRequests)
        assertTrue(screen.other.hasFocus())
        assertSame(screen.other, screen.root.findFocus())
    }
}
