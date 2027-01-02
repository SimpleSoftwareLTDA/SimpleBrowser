package com.simplesoftware.browser.activity.main

import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import androidx.appcompat.app.AppCompatActivity
import com.simplesoftware.browser.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
class TabUiHostExternalAppTest {
    private fun activity(): AppCompatActivity =
        Robolectric.buildActivity(AppCompatActivity::class.java).setup().get()

    /** Makes [component] a handler of https VIEW intents, so the parsed intent resolves to it */
    private fun registerHandler(activity: AppCompatActivity, component: ComponentName) {
        val packageManager = shadowOf(activity.packageManager)
        packageManager.addActivityIfNotPresent(component)
        val filter = IntentFilter(Intent.ACTION_VIEW).apply {
            addCategory(Intent.CATEGORY_DEFAULT)
            addCategory(Intent.CATEGORY_BROWSABLE)
            addDataScheme("https")
        }
        packageManager.addIntentFilterForActivity(component, filter)
    }

    @Test
    fun aMalformedIntentUrlDoesNotCrashAndStartsNothing() {
        val activity = activity()
        //launchFlags and an int extra that are not numbers make parseUri fail
        TabUiHost.openInExternalApp(activity, "intent://example.com/#Intent;scheme=https;launchFlags=zz;end")
        TabUiHost.openInExternalApp(activity, "intent://example.com/#Intent;scheme=https;i.extra=zz;end")
        assertNull(shadowOf(activity).nextStartedActivity)
        assertEquals(activity.getString(R.string.external_app_open_error), ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun anIntentUrlWithoutTheEndMarkerThrowsUriSyntaxExceptionAndStartsNothing() {
        val activity = activity()
        //an intent: url whose #Intent; section has no ";end" is rejected with URISyntaxException
        val url = "intent://example.com/#Intent;scheme=https;action=android.intent.action.VIEW"
        val thrown = try {
            Intent.parseUri(url, Intent.URI_INTENT_SCHEME)
            null
        } catch (e: Exception) {
            e
        }
        assertTrue("thrown: " + thrown, thrown is java.net.URISyntaxException)

        TabUiHost.openInExternalApp(activity, url)

        assertNull(shadowOf(activity).nextStartedActivity)
        assertEquals(activity.getString(R.string.external_app_open_error), ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun aWellFormedIntentUrlStartsTheResolvedAppWithTheBrowsableCategory() {
        val activity = activity()
        registerHandler(activity, ComponentName("com.other.app", "com.other.app.Viewer"))
        val url = "intent://example.com/page#Intent;scheme=https;action=android.intent.action.VIEW;end"

        TabUiHost.openInExternalApp(activity, url)

        val started = shadowOf(activity).nextStartedActivity
        assertNotNull(started)
        assertEquals("https://example.com/page", started.dataString)
        assertTrue(started.hasCategory(Intent.CATEGORY_BROWSABLE))
    }

    @Test
    fun anIntentUrlThatNamesThisAppIsNotStarted() {
        val activity = activity()
        registerHandler(activity, ComponentName(activity.packageName, "com.simplesoftware.browser.activity.main.MainActivity"))

        TabUiHost.openInExternalApp(activity, "intent://example.com/#Intent;scheme=https;end")

        assertNull(shadowOf(activity).nextStartedActivity)
        assertNull(
            TabUiHost.parseSafeExternalIntent(
                "intent://example.com/#Intent;scheme=https;package=${activity.packageName};end",
                activity,
            )
        )
    }
}
