package com.simplesoftware.browser.activity.main

import android.os.Build
import android.view.View
import android.view.Window
import android.view.WindowManager
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat

/**
 * Lets the keyboard of a page field cover the page instead of shrinking it, like in Chrome: the engine then
 * shrinks only the visual viewport. Sites tell by the difference that the keyboard is up: Instagram takes the
 * focus off its fields when both sizes change. The fields of the app still shrink the window.
 */
class PageKeyboardInsets(
    private val root: View,
    private val page: View,
    private val pageHandlesKeyboard: () -> Boolean,
    private val onPageKeyboard: (up: Boolean) -> Unit = {},
) {
    fun install(window: Window) {
        //before Android 11 the insets do not tell the keyboard from the system bars: the window shrinks
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        @Suppress("DEPRECATION")
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets -> apply(insets) }
    }

    internal fun apply(insets: WindowInsetsCompat): WindowInsetsCompat {
        val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
        val keyboard = insets.getInsets(WindowInsetsCompat.Type.ime())
        val ofPage = keyboard.bottom > 0 && page.hasFocus()
        onPageKeyboard(ofPage)
        val toPage = ofPage && pageHandlesKeyboard()
        root.setPadding(bars.left, bars.top, bars.right,
            if (toPage) bars.bottom else maxOf(bars.bottom, keyboard.bottom))
        //the engine must also be told that the keyboard is gone: the page would keep the smaller viewport
        val toEngine = if (toPage) keyboard.bottom else 0
        return WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, toEngine))
            .setVisible(WindowInsetsCompat.Type.ime(), toPage)
            .build()
    }
}
