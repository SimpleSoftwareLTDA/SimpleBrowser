package com.simplesoftware.browser.activity.main

import android.content.ComponentName
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import com.simplesoftware.browser.activity.IncognitoModeMainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class MainActivityManifestTest {
    private val context get() = RuntimeEnvironment.getApplication()

    private fun configChanges(activity: Class<*>): Int =
        context.packageManager.getActivityInfo(ComponentName(context, activity), 0).configChanges

    /** The engine views live as long as their tabs: a recreated activity would lose them */
    @Test
    fun browserActivityIsNotRecreatedWhenTheScreenRotatesOrResizes() {
        val handled = ActivityInfo.CONFIG_ORIENTATION or ActivityInfo.CONFIG_SCREEN_SIZE or
                ActivityInfo.CONFIG_SCREEN_LAYOUT or ActivityInfo.CONFIG_SMALLEST_SCREEN_SIZE or
                ActivityInfo.CONFIG_UI_MODE or ActivityInfo.CONFIG_KEYBOARD or
                ActivityInfo.CONFIG_KEYBOARD_HIDDEN or ActivityInfo.CONFIG_NAVIGATION
        val changes = configChanges(MainActivity::class.java)
        assertTrue(changes and handled == handled)
    }

    @Test
    fun incognitoActivityHandlesTheSameChanges() {
        assertEquals(configChanges(MainActivity::class.java), configChanges(IncognitoModeMainActivity::class.java))
    }

    @Test
    fun bothBrowserActivitiesRunInTheAppProcess() {
        val app = context.packageName
        assertEquals(app, context.packageManager.getActivityInfo(
            ComponentName(context, MainActivity::class.java), 0).processName)
        assertEquals(app, context.packageManager.getActivityInfo(
            ComponentName(context, IncognitoModeMainActivity::class.java), 0).processName)
    }

    @Test
    fun startupProviderRemovesUnusedInitializersAndKeepsProfileInstaller() {
        val provider = context.packageManager.getProviderInfo(
            ComponentName(context, "androidx.startup.InitializationProvider"),
            PackageManager.GET_META_DATA
        )
        val meta = provider.metaData
        assertNotNull(meta)
        assertTrue(meta!!.containsKey("androidx.profileinstaller.ProfileInstallerInitializer"))
        assertFalse(meta.containsKey("androidx.emoji2.text.EmojiCompatInitializer"))
        assertFalse(meta.containsKey("androidx.lifecycle.ProcessLifecycleInitializer"))
    }
}
