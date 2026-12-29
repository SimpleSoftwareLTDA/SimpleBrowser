package com.simplesoftware.browser.widgets

import android.app.Activity
import android.widget.FrameLayout
import com.simplesoftware.browser.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import java.lang.ref.WeakReference

@RunWith(RobolectricTestRunner::class)
class NotificationViewTest {
    @Suppress("UNCHECKED_CAST")
    private fun currentLastView(): NotificationView? {
        val field = NotificationView::class.java.getDeclaredField("lastView").apply { isAccessible = true }
        return (field.get(null) as? WeakReference<NotificationView>)?.get()
    }

    @Test
    fun replacingToastCancelsPreviousAndTracksOnlyLatestView() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val activity = controller.get()
            val root = FrameLayout(activity)
            activity.setContentView(root)

            val first = NotificationView.show(root, R.drawable.ic_favorites, "First")
            val second = NotificationView.show(root, R.drawable.ic_favorites, "Second")

            assertEquals(1, root.childCount)
            assertSame(second, root.getChildAt(0))
            assertSame(second, currentLastView())
            assertFalse(first.isAttachedToWindow)

            root.removeView(second)
            assertEquals(null, currentLastView())
        } finally {
            controller.close()
        }
    }
}
