package com.simplesoftware.browser.activity.main

import android.provider.Settings
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
class PhoneTypingHintTest {
    private var visible = false
    private var useful = true
    private val host = object : PhoneTypingHint.Host {
        override var timesShown = 0
        override fun isUseful() = useful
        override fun setHintVisible(visible: Boolean) {
            this@PhoneTypingHintTest.visible = visible
        }
    }
    private val hint = PhoneTypingHint(host)

    @Test
    fun showsWithTheKeyboardOnlyTheFirstTimes() {
        repeat(PhoneTypingHint.MAX_SHOWS) {
            hint.onPageKeyboard(true)
            //the insets come again while the keyboard is up
            hint.onPageKeyboard(true)
            assertTrue(visible)
            hint.onPageKeyboard(false)
            assertFalse(visible)
        }
        assertEquals(PhoneTypingHint.MAX_SHOWS, host.timesShown)
        hint.onPageKeyboard(true)
        assertFalse(visible)
    }

    @Test
    fun goesAfterItsTimeAndStaysAway() {
        hint.onPageKeyboard(true)
        ShadowLooper.idleMainLooper(PhoneTypingHint.SHOWN_MS - 1, TimeUnit.MILLISECONDS)
        assertTrue(visible)
        ShadowLooper.idleMainLooper(1, TimeUnit.MILLISECONDS)
        assertFalse(visible)
        hint.onPageKeyboard(true)
        assertFalse(visible)
    }

    @Test
    fun doesNotCountWhenItIsOfNoUse() {
        useful = false
        hint.onPageKeyboard(true)
        assertFalse(visible)
        assertEquals(0, host.timesShown)
    }

    @Test
    fun knowsTheKeyboardOfThePhone() {
        val context = RuntimeEnvironment.getApplication()
        fun use(ime: String) = Settings.Secure.putString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD, ime)
        use("com.google.android.tv.remote.service/.ImeBridgeService")
        assertTrue(PhoneTypingHint.isPhoneKeyboard(context))
        use("com.example.keyboard/.Ime")
        assertFalse(PhoneTypingHint.isPhoneKeyboard(context))
        assertFalse(PhoneTypingHint.isSupported(context))
    }
}
