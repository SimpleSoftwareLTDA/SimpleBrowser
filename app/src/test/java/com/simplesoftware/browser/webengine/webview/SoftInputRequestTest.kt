package com.simplesoftware.browser.webengine.webview

import android.app.Activity
import android.view.KeyEvent
import android.view.View
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity
import com.simplesoftware.browser.AppContext
import com.simplesoftware.browser.Config
import com.simplesoftware.browser.R
import com.simplesoftware.browser.model.BrowserTab
import com.simplesoftware.browser.webengine.EnginePolicies
import com.simplesoftware.browser.webengine.EngineUiHost
import com.simplesoftware.browser.webengine.TabEngineEvents
import com.simplesoftware.browser.webengine.WebEngineCallbacks
import com.simplesoftware.browser.widgets.cursor.CursorLayout
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import java.lang.reflect.Proxy

/**
 * The page reports a focused editable (generic_injects.js calls SimpleBrowser.requestSoftInput) and a
 * blurred one (onInputBlurred). The cursor surface around the WebView must learn about it, so the D-pad
 * and the selection keys go to the on-screen keyboard while a web text field is edited.
 */
@RunWith(RobolectricTestRunner::class)
class SoftInputRequestTest {
    private class ShownTab(val engine: WebViewWebEngine, val webView: View, val cursorLayout: CursorLayout)

    @Suppress("UNCHECKED_CAST")
    private fun <T> proxy(type: Class<T>, activity: Activity): T = Proxy.newProxyInstance(
        javaClass.classLoader, arrayOf(type)
    ) { _, method, _ ->
        when {
            method.name == "getActivity" -> activity
            method.returnType == Boolean::class.javaPrimitiveType -> false
            else -> null
        }
    } as T

    @After
    fun tearDown() {
        AppContext.provideConfig().interfaceMode = Config.InterfaceMode.AUTO
    }

    private fun shownTab(): ShownTab {
        AppContext.provideConfig().interfaceMode = Config.InterfaceMode.TV
        val activity = Robolectric.buildActivity(AppCompatActivity::class.java).setup().get()
        activity.setTheme(R.style.Theme_SimpleBrowser)
        val engine = WebViewWebEngine(BrowserTab())
        val webView = engine.getOrCreateView(activity)
        val parent = FrameLayout(activity)
        activity.setContentView(parent)
        engine.onAttachToWindow(
            WebEngineCallbacks(
                proxy(TabEngineEvents::class.java, activity),
                proxy(EnginePolicies::class.java, activity),
                proxy(EngineUiHost::class.java, activity),
            ),
            parent,
        )
        val cursorLayout = webView.parent as CursorLayout
        assertSame(parent, cursorLayout.parent)
        return ShownTab(engine, webView, cursorLayout)
    }

    private fun jsInterface(engine: WebViewWebEngine) = AndroidJSInterface(engine)

    @Test
    fun requestSoftInputLetsTheKeyboardTakeTheDpadAndSelectionKeys() {
        val tab = shownTab()
        val up = KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_UP)
        val center = KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER)
        assertTrue(tab.cursorLayout.dispatchKeyEvent(up))
        tab.cursorLayout.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_UP))

        jsInterface(tab.engine).requestSoftInput()

        assertFalse("D-pad must reach the on-screen keyboard", tab.cursorLayout.dispatchKeyEvent(up))
        assertFalse("Select must reach the on-screen keyboard", tab.cursorLayout.dispatchKeyEvent(center))
    }

    @Test
    fun inputBlurredGivesTheKeysBackToTheCursor() {
        val tab = shownTab()
        val up = KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_UP)
        val js = jsInterface(tab.engine)

        js.requestSoftInput()
        assertFalse(tab.cursorLayout.dispatchKeyEvent(up))

        js.onInputBlurred()
        assertTrue(tab.cursorLayout.dispatchKeyEvent(up))
        tab.cursorLayout.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_UP))
    }
}
