package com.simplesoftware.browser.activity.main

import android.util.TypedValue
import android.view.View
import android.view.ViewStub
import androidx.appcompat.app.AppCompatActivity
import com.simplesoftware.browser.R
import com.simplesoftware.browser.activity.main.view.DownloadsScreenView
import com.simplesoftware.browser.activity.main.view.HistoryScreenView
import com.simplesoftware.browser.activity.main.view.PhoneDownloadsView
import com.simplesoftware.browser.activity.main.view.PhoneHistoryView
import com.simplesoftware.browser.activity.main.view.PhoneSettingsView
import com.simplesoftware.browser.activity.main.view.PhoneSyncView
import com.simplesoftware.browser.activity.main.view.PlayerScreenView
import com.simplesoftware.browser.activity.main.view.SettingsScreenView
import com.simplesoftware.browser.activity.main.view.TvSyncScreenView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ViewStubLazyInflationTest {
    private fun dpToPx(activity: AppCompatActivity, dp: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dp, activity.resources.displayMetrics)

    @Test
    fun tvMainLayoutDefersHeavyScreensWithViewStubsAndPreservesAttributes() {
        val controller = Robolectric.buildActivity(AppCompatActivity::class.java)
            .also { it.get().setTheme(R.style.AppTheme) }
            .setup()
        try {
            val activity = controller.get()
            val root = activity.layoutInflater.inflate(R.layout.activity_main, null)
            val expected = listOf(
                Triple(R.id.stubDownloadsScreen, R.id.vDownloadsScreen, DownloadsScreenView::class.java to 7f),
                Triple(R.id.stubHistoryScreen, R.id.vHistoryScreen, HistoryScreenView::class.java to 7f),
                Triple(R.id.stubSettingsScreen, R.id.vSettingsScreen, SettingsScreenView::class.java to 7f),
                Triple(R.id.stubSyncScreen, R.id.vSyncScreen, TvSyncScreenView::class.java to 7f),
                Triple(R.id.stubPlayerScreen, R.id.vPlayerScreen, PlayerScreenView::class.java to 7.5f),
            )
            for ((stubId, inflatedId, classAndElevation) in expected) {
                assertNull("Expected inflated view not present before inflate()", root.findViewById<View>(inflatedId))
                val stub = root.findViewById<ViewStub>(stubId)
                assertNotNull(stub)
                val inflated = stub.inflate()
                assertTrue(classAndElevation.first.isInstance(inflated))
                assertEquals(inflatedId, inflated.id)
                assertSame(inflated, root.findViewById<View>(inflatedId))
                assertEquals(dpToPx(activity, classAndElevation.second), inflated.elevation, 0.01f)
                assertNull(inflated.outlineProvider)
            }
        } finally {
            controller.close()
        }
    }

    @Test
    fun phoneMainLayoutDefersHeavyScreensWithViewStubsAndPreservesAttributes() {
        val controller = Robolectric.buildActivity(AppCompatActivity::class.java)
            .also { it.get().setTheme(R.style.AppTheme) }
            .setup()
        try {
            val activity = controller.get()
            val root = activity.layoutInflater.inflate(R.layout.activity_main_phone, null)
            val expected = listOf(
                Triple(R.id.stubDownloads, R.id.vDownloads, PhoneDownloadsView::class.java to 8f),
                Triple(R.id.stubHistory, R.id.vHistory, PhoneHistoryView::class.java to 8f),
                Triple(R.id.stubSync, R.id.vSync, PhoneSyncView::class.java to 8f),
                Triple(R.id.stubSettings, R.id.vSettings, PhoneSettingsView::class.java to 8f),
            )
            for ((stubId, inflatedId, classAndElevation) in expected) {
                assertNull("Expected inflated view not present before inflate()", root.findViewById<View>(inflatedId))
                val stub = root.findViewById<ViewStub>(stubId)
                assertNotNull(stub)
                val inflated = stub.inflate()
                assertTrue(classAndElevation.first.isInstance(inflated))
                assertEquals(inflatedId, inflated.id)
                assertSame(inflated, root.findViewById<View>(inflatedId))
                assertEquals(dpToPx(activity, classAndElevation.second), inflated.elevation, 0.01f)
            }
        } finally {
            controller.close()
        }
    }
}
