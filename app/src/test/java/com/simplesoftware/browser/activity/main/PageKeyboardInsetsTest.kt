package com.simplesoftware.browser.activity.main

import android.view.View
import android.widget.FrameLayout
import androidx.core.graphics.Insets
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsCompat.Type
import com.simplesoftware.browser.webengine.webview.WebViewWebEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PageKeyboardInsetsTest {
    private val activity = Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
    private val page = FrameLayout(activity)
    private val field = View(activity).apply { isFocusable = true; isFocusableInTouchMode = true }
    private val engineView = View(activity).apply { isFocusable = true; isFocusableInTouchMode = true }
    private val root = FrameLayout(activity).apply {
        page.addView(engineView, 100, 100)
        addView(page, 100, 100)
        addView(field, 100, 100)
        activity.setContentView(this)
    }
    private var engineHandlesKeyboard = true
    private val pageKeyboard = ArrayList<Boolean>()
    private val insets = PageKeyboardInsets(root, page, { engineHandlesKeyboard }, pageKeyboard::add)

    private fun keyboard(height: Int) = WindowInsetsCompat.Builder()
        .setInsets(Type.systemBars(), Insets.of(0, 10, 0, 20))
        .setInsets(Type.ime(), Insets.of(0, 0, 0, height))
        .setVisible(Type.ime(), height > 0)
        .build()

    private fun keyboardGivenToPage(height: Int) = insets.apply(keyboard(height)).getInsets(Type.ime()).bottom

    @Test
    fun keyboardOfPageFieldGoesToTheEngineAndDoesNotShrinkThePage() {
        assertTrue(engineView.requestFocus())
        assertEquals(400, keyboardGivenToPage(400))
        assertEquals(10, root.paddingTop)
        assertEquals(20, root.paddingBottom)
        assertEquals(0, keyboardGivenToPage(0))
        assertEquals(20, root.paddingBottom)
    }

    @Test
    fun keyboardOfAppFieldShrinksTheWindow() {
        assertTrue(field.requestFocus())
        assertEquals(0, keyboardGivenToPage(400))
        assertEquals(400, root.paddingBottom)
        assertEquals(listOf(false), pageKeyboard)
    }

    @Test
    fun oldEngineGetsASmallerPage() {
        engineHandlesKeyboard = false
        assertTrue(engineView.requestFocus())
        assertEquals(0, keyboardGivenToPage(400))
        assertEquals(400, root.paddingBottom)
        assertEquals(listOf(true), pageKeyboard)
    }

    @Test
    fun onlyNewWebViewsHandleTheKeyboard() {
        assertTrue(WebViewWebEngine.handlesKeyboardInsets("139.0.7258.62"))
        assertTrue(WebViewWebEngine.handlesKeyboardInsets("159.0.8154.107"))
        assertFalse(WebViewWebEngine.handlesKeyboardInsets("138.0.7204.63"))
        assertFalse(WebViewWebEngine.handlesKeyboardInsets(null))
    }
}
