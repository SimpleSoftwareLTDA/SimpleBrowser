package com.simplesoftware.browser.activity.main

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.inputmethod.InputMethodManager

/**
 * When the TV tells how to type with the phone (the remote of the Google TV app): the first [MAX_SHOWS] times
 * the keyboard opens for a field of a page. It goes after [SHOWN_MS], or with the keyboard.
 */
class PhoneTypingHint(private val host: Host) {
    interface Host {
        /** How many times the hint was shown, in all sessions */
        var timesShown: Int
        /** The TV can take text from the phone, and does not do so already */
        fun isUseful(): Boolean
        fun setHintVisible(visible: Boolean)
    }

    private val handler = Handler(Looper.getMainLooper())
    private val hideRunnable = Runnable { hide() }
    private var keyboardUp = false
    private var shown = false

    fun onPageKeyboard(up: Boolean) {
        if (keyboardUp == up) return
        keyboardUp = up
        if (!up) {
            hide()
        } else if (host.timesShown < MAX_SHOWS && host.isUseful()) {
            host.timesShown++
            shown = true
            host.setHintVisible(true)
            handler.postDelayed(hideRunnable, SHOWN_MS)
        }
    }

    /** Also when the shell goes away */
    fun hide() {
        handler.removeCallbacks(hideRunnable)
        if (!shown) return
        shown = false
        host.setHintVisible(false)
    }

    companion object {
        const val MAX_SHOWS = 3
        /** Time to read the steps and to take the phone */
        const val SHOWN_MS = 20_000L
        private const val REMOTE_SERVICE_PACKAGE = "com.google.android.tv.remote.service"

        /** The service of Google TV that the phone app talks to is on this TV (not on Fire TV) */
        fun isSupported(context: Context): Boolean =
            context.getSystemService(InputMethodManager::class.java)?.inputMethodList.orEmpty()
                .any { it.packageName == REMOTE_SERVICE_PACKAGE }

        /** The keyboard in use is the one of the phone */
        fun isPhoneKeyboard(context: Context): Boolean =
            Settings.Secure.getString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
                .orEmpty().startsWith("$REMOTE_SERVICE_PACKAGE/")
    }
}
