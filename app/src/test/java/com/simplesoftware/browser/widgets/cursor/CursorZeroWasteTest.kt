package com.simplesoftware.browser.widgets.cursor

import android.app.Activity
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class CursorZeroWasteTest {
    private class CountingView(activity: Activity) : View(activity) {
        var invalidateCount = 0
        var postInvalidateCount = 0

        override fun invalidate() {
            invalidateCount++
            super.invalidate()
        }

        override fun postInvalidate() {
            postInvalidateCount++
            super.postInvalidate()
        }

        fun resetCounts() {
            invalidateCount = 0
            postInvalidateCount = 0
        }
    }

    private class RecordingTarget : PointerTarget {
        val actions = ArrayList<Int>()
        override val wheelScrollFactor = 64f
        override fun dispatchSyntheticTouch(event: MotionEvent): Boolean {
            actions += event.actionMasked
            return true
        }

        override fun dispatchSyntheticGenericMotion(event: MotionEvent): Boolean = true
    }

    @Test
    fun pinchZoomCancelDispatchesActionCancelAndStopsLoop() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val surface = CountingView(activity)
        activity.setContentView(surface)
        surface.layout(0, 0, 1920, 1080)
        val target = RecordingTarget()
        val pinch = PinchZoomGesture(surface, target)

        pinch.start(zoomIn = true)
        assertEquals(listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN), target.actions)

        pinch.cancel()
        assertEquals(MotionEvent.ACTION_CANCEL, target.actions.last())
        val countAfterCancel = target.actions.size

        SystemClock.sleep(200)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(countAfterCancel, target.actions.size)
    }

    @Test
    fun idleHiddenCursorSkipsRedundantInvalidations() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val surface = CountingView(activity)
        activity.setContentView(surface)
        surface.layout(0, 0, 1920, 1080)
        val delegate = CursorDrawerDelegate(activity, surface, RecordingTarget()).also { it.init() }
        surface.resetCounts()

        delegate.onSizeChanged(1920, 1080, 0, 0)
        delegate.cancelActiveGestures()
        delegate.hideCursor()
        delegate.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER))
        delegate.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER))

        assertEquals(0, surface.invalidateCount)
        assertEquals(0, surface.postInvalidateCount)
    }

    @Test
    fun clampedEdgeCursorRevealsOnceThenStopsInvalidating() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val surface = CountingView(activity)
        activity.setContentView(surface)
        surface.layout(0, 0, 1920, 1080)
        val delegate = CursorDrawerDelegate(activity, surface, RecordingTarget()).also { it.init() }
        // Start hidden right at the left edge (y=100 stays inside Robolectric's default window height if re-laid out)
        delegate.cursorPosition.set(0f, 100f)
        surface.resetCounts()

        delegate.setDirection(-1f, 0f)
        val looper = shadowOf(Looper.getMainLooper())
        SystemClock.sleep(16)
        looper.runOneTask()
        assertEquals(1, surface.invalidateCount)

        repeat(4) {
            SystemClock.sleep(16)
            looper.runOneTask()
        }
        assertEquals(1, surface.invalidateCount)
    }
}
