package com.simplesoftware.browser.widgets.cursor

import android.animation.ValueAnimator
import android.app.Activity
import android.view.MotionEvent
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class CursorAppearAnimatorTest {
    private val noOpTarget = object : PointerTarget {
        override val wheelScrollFactor: Float = 64f
        override val contextClickOnLongPress: Boolean = false
        override fun dispatchSyntheticTouch(event: MotionEvent): Boolean = false
        override fun dispatchSyntheticGenericMotion(event: MotionEvent): Boolean = false
    }

    private fun animatorOf(delegate: CursorDrawerDelegate): ValueAnimator? {
        val field = CursorDrawerDelegate::class.java.getDeclaredField("appearAnimator").apply { isAccessible = true }
        return field.get(delegate) as ValueAnimator?
    }

    private fun radiusMultiplierOf(delegate: CursorDrawerDelegate): Float {
        val field = CursorDrawerDelegate::class.java.getDeclaredField("cursorRadiusAnimationMultiplier")
            .apply { isAccessible = true }
        return field.getFloat(delegate)
    }

    @Test
    fun animateAppearingCancelsPreviousAnimatorAndHideOrCancelClearsIt() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val activity = controller.get()
            val delegate = CursorDrawerDelegate(activity, View(activity), noOpTarget)

            delegate.animateAppearing()
            val first = animatorOf(delegate)
            assertNotNull(first)
            assertTrue(first!!.isRunning)

            delegate.animateAppearing()
            val second = animatorOf(delegate)
            assertNotNull(second)
            assertNotSame(first, second)
            assertFalse(first.isRunning)
            assertTrue(second!!.isRunning)

            delegate.cancelActiveGestures()
            assertFalse(second.isRunning)
            assertNull(animatorOf(delegate))
            assertEquals(1f, radiusMultiplierOf(delegate), 0f)

            delegate.animateAppearing()
            val third = animatorOf(delegate)
            assertNotNull(third)
            assertTrue(third!!.isRunning)

            delegate.hideCursor()
            assertFalse(third.isRunning)
            assertNull(animatorOf(delegate))
            assertEquals(1f, radiusMultiplierOf(delegate), 0f)

            delegate.animateAppearing()
            val fourth = animatorOf(delegate)
            assertNotNull(fourth)
            assertTrue(fourth!!.isRunning)

            delegate.onDetachedFromWindow()
            assertFalse(fourth.isRunning)
            assertNull(animatorOf(delegate))
            assertEquals(1f, radiusMultiplierOf(delegate), 0f)
        } finally {
            controller.close()
        }
    }
}
