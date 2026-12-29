package com.simplesoftware.browser.activity.main

import android.util.TypedValue
import android.view.View
import android.view.ViewStub
import androidx.appcompat.app.AppCompatActivity
import com.simplesoftware.browser.R
import com.simplesoftware.browser.activity.main.view.BookmarksPanelView
import com.simplesoftware.browser.activity.main.view.CursorMenuView
import com.simplesoftware.browser.activity.main.view.DownloadsPanelView
import com.simplesoftware.browser.activity.main.view.DownloadsScreenView
import com.simplesoftware.browser.activity.main.view.HistoryScreenView
import com.simplesoftware.browser.activity.main.view.HomeScreenView
import com.simplesoftware.browser.activity.main.view.PageVideoHintView
import com.simplesoftware.browser.activity.main.view.PhoneActionsSheet
import com.simplesoftware.browser.activity.main.view.PhoneBookmarksView
import com.simplesoftware.browser.activity.main.view.PhoneDownloadsView
import com.simplesoftware.browser.activity.main.view.PhoneHistoryView
import com.simplesoftware.browser.activity.main.view.PhoneMenuSheet
import com.simplesoftware.browser.activity.main.view.PhoneSettingsView
import com.simplesoftware.browser.activity.main.view.PhoneSiteSheet
import com.simplesoftware.browser.activity.main.view.PhoneSyncView
import com.simplesoftware.browser.activity.main.view.PhoneTabSwitcher
import com.simplesoftware.browser.activity.main.view.PlayerScreenView
import com.simplesoftware.browser.activity.main.view.PopupMenuView
import com.simplesoftware.browser.activity.main.view.SettingsScreenView
import com.simplesoftware.browser.activity.main.view.SitePanelView
import com.simplesoftware.browser.activity.main.view.TabMenuView
import com.simplesoftware.browser.activity.main.view.TvSyncScreenView
import com.simplesoftware.browser.activity.main.view.VideosPanelView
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
    private data class StubExpectation(
        val stubId: Int,
        val inflatedId: Int,
        val clazz: Class<out View>,
        val elevationDp: Float,
        val expectNullOutline: Boolean,
    )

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
                StubExpectation(R.id.stubHomeScreen, R.id.vHomeScreen, HomeScreenView::class.java, 0f, false),
                StubExpectation(R.id.stubPageVideoHint, R.id.vPageVideoHint, PageVideoHintView::class.java, 6f, false),
                StubExpectation(R.id.stubTabMenu, R.id.vTabMenu, TabMenuView::class.java, 7f, true),
                StubExpectation(R.id.stubSitePanel, R.id.vSitePanel, SitePanelView::class.java, 7f, true),
                StubExpectation(R.id.stubBookmarksPanel, R.id.vBookmarksPanel, BookmarksPanelView::class.java, 7f, true),
                StubExpectation(R.id.stubDownloadsScreen, R.id.vDownloadsScreen, DownloadsScreenView::class.java, 7f, true),
                StubExpectation(R.id.stubHistoryScreen, R.id.vHistoryScreen, HistoryScreenView::class.java, 7f, true),
                StubExpectation(R.id.stubSettingsScreen, R.id.vSettingsScreen, SettingsScreenView::class.java, 7f, true),
                StubExpectation(R.id.stubSyncScreen, R.id.vSyncScreen, TvSyncScreenView::class.java, 7f, true),
                StubExpectation(R.id.stubDownloadsPanel, R.id.vDownloadsPanel, DownloadsPanelView::class.java, 7f, true),
                StubExpectation(R.id.stubVideosPanel, R.id.vVideosPanel, VideosPanelView::class.java, 7f, true),
                StubExpectation(R.id.stubPlayerScreen, R.id.vPlayerScreen, PlayerScreenView::class.java, 7.5f, true),
                StubExpectation(R.id.stubPopupMenu, R.id.vPopupMenu, PopupMenuView::class.java, 8f, true),
                StubExpectation(R.id.stubCursorMenu, R.id.vCursorMenu, CursorMenuView::class.java, 0f, false),
            )
            for (item in expected) {
                assertNull("Expected inflated view not present before inflate()", root.findViewById<View>(item.inflatedId))
                val stub = root.findViewById<ViewStub>(item.stubId)
                assertNotNull(stub)
                val inflated = stub.inflate()
                assertTrue(item.clazz.isInstance(inflated))
                assertEquals(item.inflatedId, inflated.id)
                assertSame(inflated, root.findViewById<View>(item.inflatedId))
                assertEquals(dpToPx(activity, item.elevationDp), inflated.elevation, 0.01f)
                if (item.expectNullOutline) assertNull(inflated.outlineProvider)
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
                StubExpectation(R.id.stubHomeScreen, R.id.vHomeScreen, HomeScreenView::class.java, 0f, false),
                StubExpectation(R.id.stubMenuSheet, R.id.vMenuSheet, PhoneMenuSheet::class.java, 8f, false),
                StubExpectation(R.id.stubSiteSheet, R.id.vSiteSheet, PhoneSiteSheet::class.java, 8f, false),
                StubExpectation(R.id.stubTabSwitcher, R.id.vTabSwitcher, PhoneTabSwitcher::class.java, 8f, false),
                StubExpectation(R.id.stubBookmarks, R.id.vBookmarks, PhoneBookmarksView::class.java, 8f, false),
                StubExpectation(R.id.stubDownloads, R.id.vDownloads, PhoneDownloadsView::class.java, 8f, false),
                StubExpectation(R.id.stubHistory, R.id.vHistory, PhoneHistoryView::class.java, 8f, false),
                StubExpectation(R.id.stubSync, R.id.vSync, PhoneSyncView::class.java, 8f, false),
                StubExpectation(R.id.stubSettings, R.id.vSettings, PhoneSettingsView::class.java, 8f, false),
                StubExpectation(R.id.stubActionsSheet, R.id.vActionsSheet, PhoneActionsSheet::class.java, 9f, false),
            )
            for (item in expected) {
                assertNull("Expected inflated view not present before inflate()", root.findViewById<View>(item.inflatedId))
                val stub = root.findViewById<ViewStub>(item.stubId)
                assertNotNull(stub)
                val inflated = stub.inflate()
                assertTrue(item.clazz.isInstance(inflated))
                assertEquals(item.inflatedId, inflated.id)
                assertSame(inflated, root.findViewById<View>(item.inflatedId))
                assertEquals(dpToPx(activity, item.elevationDp), inflated.elevation, 0.01f)
            }
        } finally {
            controller.close()
        }
    }
}
