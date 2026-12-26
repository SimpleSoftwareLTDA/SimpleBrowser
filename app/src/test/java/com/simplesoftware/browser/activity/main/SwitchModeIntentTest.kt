package com.simplesoftware.browser.activity.main

import android.content.Intent
import android.net.Uri
import com.simplesoftware.browser.activity.IncognitoModeMainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class SwitchModeIntentTest {
    private val context get() = RuntimeEnvironment.getApplication()

    private fun viewIntent(url: String) = Intent(Intent.ACTION_VIEW, Uri.parse(url))

    private fun assertStartsNewTask(intent: Intent) {
        val flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        assertTrue(intent.flags and flags == flags)
    }

    /** A link opened by another app while incognito is on opens in the incognito activity */
    @Test
    fun linkGoesToTheIncognitoActivity() {
        val source = viewIntent("https://example.com/page?q=1")
            .putExtra("com.simplesoftware.browser.EXTRA_OPEN_IN_SAME_TAB", true)

        val intent = MainActivity.switchModeIntent(context, true, source)

        assertEquals(IncognitoModeMainActivity::class.java.name, intent.component?.className)
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals(Uri.parse("https://example.com/page?q=1"), intent.data)
        assertTrue(intent.getBooleanExtra("com.simplesoftware.browser.EXTRA_OPEN_IN_SAME_TAB", false))
        assertStartsNewTask(intent)
    }

    /** The sync link of a TV (an App Link with its secret in the fragment) keeps all of it */
    @Test
    fun syncLinkGoesToTheNormalActivity() {
        val url = "https://sb.robsoncassiano.software/sync#v=1&a=192.168.1.2&p=8000&s=secret"

        val intent = MainActivity.switchModeIntent(context, false, viewIntent(url))

        assertEquals(MainActivity::class.java.name, intent.component?.className)
        assertEquals(url, intent.dataString)
        assertStartsNewTask(intent)
    }

    @Test
    fun typeIsKeptWithTheData() {
        val source = Intent(Intent.ACTION_VIEW)
            .setDataAndType(Uri.parse("https://example.com/video.mp4"), "video/mp4")

        val intent = MainActivity.switchModeIntent(context, true, source)

        assertEquals(Uri.parse("https://example.com/video.mp4"), intent.data)
        assertEquals("video/mp4", intent.type)
    }

    /** Toggling incognito does not open the link the activity was started with again */
    @Test
    fun toggleForwardsNothing() {
        val intent = MainActivity.switchModeIntent(context, true, null)

        assertEquals(IncognitoModeMainActivity::class.java.name, intent.component?.className)
        assertNull(intent.action)
        assertNull(intent.data)
        assertStartsNewTask(intent)
    }
}
