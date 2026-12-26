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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.lang.reflect.Proxy

@RunWith(RobolectricTestRunner::class)
class WebViewRenderProcessGoneTest {
    private fun activity(): AppCompatActivity {
        val activity = Robolectric.buildActivity(AppCompatActivity::class.java).setup().get()
        activity.setTheme(R.style.Theme_SimpleBrowser)
        return activity
    }

    private fun createEngine(activity: Activity): Pair<WebViewWebEngine, () -> Int> {
        var viewLostCalls = 0
        val tab = BrowserTab(url = "https://example.com/")
        val engine = WebViewWebEngine(tab)
        val events = Proxy.newProxyInstance(
            TabEngineEvents::class.java.classLoader,
            arrayOf(TabEngineEvents::class.java),
        ) { _, method, _ ->
            if (method.name == "onEngineViewLost") viewLostCalls++
            null
        } as TabEngineEvents
        val uiHost = Proxy.newProxyInstance(
            EngineUiHost::class.java.classLoader,
            arrayOf(EngineUiHost::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "getActivity" -> activity
                else -> when (method.returnType) {
                    java.lang.Boolean.TYPE -> false
                    java.lang.Integer.TYPE -> 0
                    else -> null
                }
            }
        } as EngineUiHost
        val policies = stubInterface(EnginePolicies::class.java)
        engine.callback = WebEngineCallbacks(events, policies, uiHost)
        engine.getOrCreateView(activity)
        return engine to { viewLostCalls }
    }

    @Test
    fun killedWhilePausedDropsViewWithoutLostPageOrCallback() {
        val activity = activity()
        val (engine, viewLostCalls) = createEngine(activity)

        engine.onPause()
        engine.webViewCallback.onRenderProcessGone(didCrash = false)

        assertNull(engine.getView())
        assertNull(engine.callback)
        assertEquals(0, viewLostCalls())

        val recreated = engine.getOrCreateView(activity) as WebView
        assertNull(shadowOf(recreated).lastLoadDataWithBaseURL)
    }

    @Test
    fun crashedWhilePausedStillReportsLossAndShowsCrashPage() {
        val activity = activity()
        val (engine, viewLostCalls) = createEngine(activity)

        engine.onPause()
        engine.webViewCallback.onRenderProcessGone(didCrash = true)

        assertNull(engine.getView())
        assertNull(engine.callback)
        assertEquals(1, viewLostCalls())

        val recreated = engine.getOrCreateView(activity) as WebView
        val loaded = shadowOf(recreated).lastLoadDataWithBaseURL
        assertNotNull(loaded)
        assertTrue(loaded.data.contains("RENDER_PROCESS_CRASHED"))
    }

    @Test
    fun killedAfterResumeStillReportsLossAndShowsKilledPage() {
        val activity = activity()
        val (engine, viewLostCalls) = createEngine(activity)

        engine.onPause()
        engine.onResume()
        engine.webViewCallback.onRenderProcessGone(didCrash = false)

        assertNull(engine.getView())
        assertNull(engine.callback)
        assertEquals(1, viewLostCalls())

        val recreated = engine.getOrCreateView(activity) as WebView
        val loaded = shadowOf(recreated).lastLoadDataWithBaseURL
        assertNotNull(loaded)
        assertTrue(loaded.data.contains("RENDER_PROCESS_KILLED"))
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> stubInterface(type: Class<T>): T = Proxy.newProxyInstance(
        type.classLoader,
        arrayOf(type),
    ) { _, method, _ ->
        when (method.returnType) {
            java.lang.Boolean.TYPE -> false
            java.lang.Integer.TYPE -> 0
            else -> null
        }
    } as T
}
