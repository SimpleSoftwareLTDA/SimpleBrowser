package com.simplesoftware.browser.widgets.cursor

import android.graphics.PointF
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View

/**
 * Zooms the page with an emulated two finger pinch at the center of [surface]. Always fingers,
 * whatever the [PointerMode] of the cursor: a mouse has no pinch.
 *
 * The events sequence: ACTION_DOWN of the first finger, ACTION_POINTER_2_DOWN of both, ACTION_MOVE
 * of both until they reach their end points, ACTION_POINTER_2_UP, ACTION_UP.
 * See https://stackoverflow.com/questions/11523423/how-to-generate-zoom-pinch-gesture-for-testing-for-android
 */
class PinchZoomGesture(private val surface: View, private val target: PointerTarget) {
    private var startTime = 0L
    private var zoomIn = true
    private val start1 = PointF()
    private val start2 = PointF()
    private val end1 = PointF()
    private val end2 = PointF()
    private val curr1 = PointF()
    private val curr2 = PointF()
    private val properties = arrayOf(
        MotionEvent.PointerProperties().also {
            it.id = 0
            it.toolType = MotionEvent.TOOL_TYPE_FINGER
        },
        MotionEvent.PointerProperties().also {
            it.id = 1
            it.toolType = MotionEvent.TOOL_TYPE_FINGER
        }
    )
    // the pressure and the size must be set, or the gesture does not work
    private val coords = arrayOf(
        MotionEvent.PointerCoords().also {
            it.pressure = 1f
            it.size = 1f
        },
        MotionEvent.PointerCoords().also {
            it.pressure = 1f
            it.size = 1f
        }
    )

    /** Does nothing while another pinch is in progress */
    fun start(zoomIn: Boolean) {
        if (startTime != 0L) {
            return
        }
        this.zoomIn = zoomIn
        startTime = SystemClock.uptimeMillis()
        updateEndpoints()
        curr1.set(start1)
        curr2.set(start2)
        dispatch(MotionEvent.ACTION_DOWN, 1, start1, start2, startTime)
        @Suppress("DEPRECATION")
        dispatch(MotionEvent.ACTION_POINTER_2_DOWN, 2, start1, start2, startTime)
        surface.postOnAnimation(stepRunnable)
    }

    /** Stops an in-flight pinch and cancels the synthetic touch stream. */
    fun cancel() {
        if (startTime == 0L) {
            return
        }
        surface.removeCallbacks(stepRunnable)
        dispatch(MotionEvent.ACTION_CANCEL, 2, curr1, curr2, SystemClock.uptimeMillis())
        startTime = 0L
    }

    private val stepRunnable: Runnable = object : Runnable {
        override fun run() {
            if (startTime == 0L) {
                return
            }
            updateEndpoints()
            val now = SystemClock.uptimeMillis()
            if (now - startTime < DURATION) {
                val progress = (now - startTime).toFloat() / DURATION
                curr1.set(start1.x + (end1.x - start1.x) * progress, start1.y + (end1.y - start1.y) * progress)
                curr2.set(start2.x + (end2.x - start2.x) * progress, start2.y + (end2.y - start2.y) * progress)
                dispatch(MotionEvent.ACTION_MOVE, 2, curr1, curr2, now)
                surface.postOnAnimation(this)
            } else {
                curr1.set(end1)
                curr2.set(end2)
                @Suppress("DEPRECATION")
                dispatch(MotionEvent.ACTION_POINTER_2_UP, 2, end1, end2, now)
                dispatch(MotionEvent.ACTION_UP, 1, end1, end2, now)
                startTime = 0L
            }
        }
    }

    private fun updateEndpoints() {
        val cx = surface.width / 2f
        val cy = surface.height / 2f
        val nearDx = ZOOM_FACTOR / 4f * surface.height
        val farDx = ZOOM_FACTOR / 2f * surface.height
        // Zooming in spreads the fingers, zooming out brings them together
        val startDx = if (zoomIn) nearDx else farDx
        val endDx = if (zoomIn) farDx else nearDx
        start1.set(cx - startDx, cy - startDx)
        start2.set(cx + startDx, cy + startDx)
        end1.set(cx - endDx, cy - endDx)
        end2.set(cx + endDx, cy + endDx)
    }

    private fun dispatch(action: Int, pointerCount: Int, p1: PointF, p2: PointF, eventTime: Long) {
        coords[0].x = p1.x
        coords[0].y = p1.y
        coords[1].x = p2.x
        coords[1].y = p2.y
        val event = MotionEvent.obtain(
            startTime, eventTime, action, pointerCount, properties, coords,
            0, 0, 1f, 1f, 0, 0, 0, 0
        )
        try {
            target.dispatchSyntheticTouch(event)
        } finally {
            event.recycle()
        }
    }

    companion object {
        private const val DURATION = 1000
        private const val ZOOM_FACTOR = 0.1f
    }
}
