package com.simplesoftware.browser

import android.content.ComponentName
import com.simplesoftware.browser.AppProcesses.Kind
import com.simplesoftware.browser.activity.IncognitoModeMainActivity
import com.simplesoftware.browser.activity.main.MainActivity
import com.simplesoftware.browser.channels.ChannelLaunchActivity
import com.simplesoftware.browser.channels.ChannelPostersProvider
import com.simplesoftware.browser.service.downloads.DownloadService
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class AppProcessesTest {
    private val pkg = "com.simplesoftware.browser.gecko"

    @Test
    fun theAppProcessIsInitialized() {
        assertEquals(Kind.APP, AppProcesses.kindOf(pkg, pkg))
    }

    @Test
    fun leftoverProcessNamesAreNotTheApp() {
        assertEquals(Kind.OTHER, AppProcesses.kindOf("$pkg:incognito", pkg))
        assertEquals(Kind.OTHER, AppProcesses.kindOf("$pkg:downloads", pkg))
    }

    @Test
    fun theProcessesOfLibrariesAreNotTheApps() {
        for (suffix in listOf("tab_disable_art_image_9", "isolatedTab_disable_art_image_0", "gpu_disable_art_image_",
                "socket_disable_art_image_", "crashhelper_disable_art_image_", "media", "utility_disable_art_image_")) {
            assertEquals(suffix, Kind.OTHER, AppProcesses.kindOf("$pkg:$suffix", pkg))
        }
    }

    /** A name that could not be read, or one of another package, must not leave the app uninitialized */
    @Test
    fun unknownNamesAreTakenForTheApp() {
        assertEquals(Kind.APP, AppProcesses.kindOf("", pkg))
        assertEquals(Kind.APP, AppProcesses.kindOf("java", pkg))
        assertEquals(Kind.APP, AppProcesses.kindOf("com.simplesoftware.browser", pkg))
    }

    @Test
    fun everyComponentRunsInTheAppProcess() {
        val context = RuntimeEnvironment.getApplication()
        val pm = context.packageManager
        val app = context.packageName
        val names = listOf(
            pm.getActivityInfo(ComponentName(context, MainActivity::class.java), 0).processName,
            pm.getActivityInfo(ComponentName(context, IncognitoModeMainActivity::class.java), 0).processName,
            pm.getServiceInfo(ComponentName(context, DownloadService::class.java), 0).processName,
            pm.getActivityInfo(ComponentName(context, ChannelLaunchActivity::class.java), 0).processName,
            pm.getProviderInfo(ComponentName(context, ChannelPostersProvider::class.java), 0).processName,
        )
        for (name in names) {
            assertEquals(app, name)
            assertEquals(Kind.APP, AppProcesses.kindOf(name, app))
        }
    }
}
