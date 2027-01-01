package com.simplesoftware.browser.activity.main

import android.content.Context
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.simplesoftware.browser.R
import com.simplesoftware.browser.stats.UsageContext
import com.simplesoftware.browser.stats.UsageStats
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowLooper

/** The first-start notice of the usage statistics */
@RunWith(RobolectricTestRunner::class)
class UsageNoticeDialogTest {
    private val activity: AppCompatActivity = Robolectric.buildActivity(AppCompatActivity::class.java)
        .also { it.get().setTheme(R.style.AppTheme) }
        .setup().get()
    private val sent = ArrayList<String>()
    private val stats = UsageStats(
        true, "phc_test", CoroutineScope(Dispatchers.Unconfined),
        { activity.getSharedPreferences("usage_notice_test", Context.MODE_PRIVATE) }, { false },
        { UsageContext("1.0", "generic", false, "tv", 34) },
        { sent += JSONObject(String(it)).getString("event") }, { 1L }, Dispatchers.Unconfined
    )

    private fun press(dialog: AlertDialog, button: Int) {
        dialog.getButton(button).performClick()
        ShadowLooper.idleMainLooper()
    }

    @Test
    fun okKeepsThemOnAndTellsTheOpening() {
        val dialog = showUsageNoticeDialog(activity, stats)
        assertTrue(sent.isEmpty())
        press(dialog, AlertDialog.BUTTON_POSITIVE)
        assertTrue(stats.enabled)
        assertEquals(listOf("app_opened"), sent)
        assertFalse(dialog.isShowing)
    }

    @Test
    fun turnOffSendsNothing() {
        val dialog = showUsageNoticeDialog(activity, stats)
        press(dialog, AlertDialog.BUTTON_NEGATIVE)
        assertFalse(stats.enabled)
        assertFalse(stats.noticeNeeded)
        assertTrue(sent.isEmpty())
        assertFalse(dialog.isShowing)
    }

    @Test
    fun readingThePolicyIsNotAnAnswer() {
        val dialog = showUsageNoticeDialog(activity, stats)
        press(dialog, AlertDialog.BUTTON_NEUTRAL)
        assertTrue(dialog.isShowing)
        assertTrue(stats.noticeNeeded)
        assertTrue(sent.isEmpty())
    }
}
