package com.simplesoftware.browser.widgets.cursor

import android.app.Activity
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.widget.FrameLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.time.Duration

/**
 * A long press of the cursor whose surface leaves the window before the long press timeout.
 */
@RunWith(RobolectricTestRunner::class)
class CursorLongPressDetachedTest {
    private class NoTarget : PointerTarget {
        override fun dispatchSyntheticTouch(event: android.view.MotionEvent) = true
        override fun dispatchSyntheticGenericMotion(event: android.view.MotionEvent) = true
        override val wheelScrollFactor = 64f
    }

    @Test
    fun aLongPressAfterTheSurfaceIsDetachedDoesNotCrash() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val container = FrameLayout(activity)
        activity.setContentView(container)
        val surface = View(activity)
        container.addView(surface, FrameLayout.LayoutParams(1920, 1080))
        surface.layout(0, 0, 1920, 1080)
        val delegate = CursorDrawerDelegate(activity, surface, NoTarget()).also { it.init() }
        val longPresses = ArrayList<Pair<Int, Int>>()
        delegate.callback = object : CursorDrawerDelegate.Callback {
            override fun onLongPress(x: Int, y: Int) {
                longPresses += x to y
            }
        }
        delegate.moveTo(100f, 100f)

        delegate.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER))
        container.removeView(surface)
        assertFalse(surface.isAttachedToWindow)
        assertNull(surface.keyDispatcherState)

        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))

        assertEquals(1, longPresses.size)
    }

    @Test
    fun aLongPressOnAnAttachedSurfaceIsReported() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val surface = View(activity)
        activity.setContentView(surface)
        surface.layout(0, 0, 1920, 1080)
        val delegate = CursorDrawerDelegate(activity, surface, NoTarget()).also { it.init() }
        val longPresses = ArrayList<Pair<Int, Int>>()
        delegate.callback = object : CursorDrawerDelegate.Callback {
            override fun onLongPress(x: Int, y: Int) {
                longPresses += x to y
            }
        }
        delegate.moveTo(100f, 100f)

        delegate.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))

        assertEquals(listOf(100 to 100), longPresses)
    }
}
