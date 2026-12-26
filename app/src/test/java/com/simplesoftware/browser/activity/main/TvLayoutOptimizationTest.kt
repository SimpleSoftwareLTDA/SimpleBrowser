package com.simplesoftware.browser.activity.main

import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity
import com.simplesoftware.browser.R
import com.simplesoftware.browser.activity.main.view.VideoOsdView
import com.simplesoftware.browser.utils.traceSection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class TvLayoutOptimizationTest {
    @Test
    fun tvMainLayoutUsesFrameLayoutRootAndLinearActionBarWithoutRelativeDoubleMeasure() {
        val controller = Robolectric.buildActivity(AppCompatActivity::class.java)
            .also { it.get().setTheme(R.style.AppTheme) }
            .setup()
        try {
            val root = controller.get().layoutInflater.inflate(R.layout.activity_main, null)
            assertTrue("Expected FrameLayout root", root is FrameLayout)
            val actionBar = root.findViewById<View>(R.id.rlActionBar)
            assertTrue("Expected LinearLayout rlActionBar", actionBar is LinearLayout)
            assertEquals(View.GONE, actionBar.visibility)
            assertEquals(View.GONE, root.findViewById<View>(R.id.progressBar).visibility)

            val hintStub = root.findViewById<android.view.ViewStub>(R.id.stubPageVideoHint)
            val hintLp = hintStub.inflate().layoutParams as FrameLayout.LayoutParams
            assertEquals(Gravity.TOP or Gravity.END, hintLp.gravity)

            val rootFrame = root as FrameLayout
            for (i in 0 until rootFrame.childCount) {
                assertFalse("Expected no VideoOsdView in activity_main", rootFrame.getChildAt(i) is VideoOsdView)
            }

            val spinnerLp = root.findViewById<View>(R.id.progressBarGeneric).layoutParams as FrameLayout.LayoutParams
            assertEquals(Gravity.CENTER, spinnerLp.gravity)
        } finally {
            controller.close()
        }
    }

    @Test
    fun traceSectionReturnsResultAndPropagatesException() {
        assertEquals(42, traceSection("test.value") { 42 })
        var threw = false
        try {
            traceSection("test.error") { throw IllegalStateException("boom") }
        } catch (_: IllegalStateException) {
            threw = true
        }
        assertTrue(threw)
    }

    @Test
    fun notificationViewPositionsAtBottomCenterInFrameLayout() {
        val controller = Robolectric.buildActivity(AppCompatActivity::class.java)
            .also { it.get().setTheme(R.style.AppTheme) }
            .setup()
        try {
            val parent = FrameLayout(controller.get())
            val view = com.simplesoftware.browser.widgets.NotificationView.show(parent, R.drawable.ic_check, "Hello")
            val lp = view.layoutParams as FrameLayout.LayoutParams
            assertEquals(Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, lp.gravity)
            assertEquals(1, parent.childCount)
        } finally {
            controller.close()
        }
    }
}
