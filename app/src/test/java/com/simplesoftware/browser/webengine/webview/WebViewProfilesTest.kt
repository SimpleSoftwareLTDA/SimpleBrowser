package com.simplesoftware.browser.webengine.webview

import android.os.Build
import com.simplesoftware.browser.AppContext
import com.simplesoftware.browser.Config
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config as RoboConfig
import java.io.File

@RunWith(RobolectricTestRunner::class)
class WebViewProfilesTest {
    private val context get() = RuntimeEnvironment.getApplication()

    @Before
    fun setUp() {
        WebViewProfiles.resetForTests()
        AppContext.init(context, Config(context.getSharedPreferences("test.xml", 0),
            context.getSharedPreferences("credentials.xml", 0)))
        AppContext.provideConfig().incognitoMode = false
        AppContext.provideConfig().legacyIncognitoCleanupDone = false
    }

    @After
    fun tearDown() {
        WebViewProfiles.resetForTests()
        AppContext.provideConfig().incognitoMode = false
        AppContext.provideConfig().legacyIncognitoCleanupDone = false
    }

    @Test
    fun withoutMultiProfileThereIsNoIncognitoProfile() {
        WebViewProfiles.supportedForTests = false
        assertFalse(WebViewProfiles.isSupported)
        assertNull(WebViewProfiles.profileName(true))
        assertNull(WebViewProfiles.profileName(false))
    }

    @Test
    fun incognitoUsesItsOwnProfileWhenSupported() {
        WebViewProfiles.supportedForTests = true
        assertEquals(WebViewProfiles.INCOGNITO, WebViewProfiles.profileName(true))
        assertNull(WebViewProfiles.profileName(false))
        AppContext.provideConfig().incognitoMode = true
        assertEquals(WebViewProfiles.INCOGNITO, WebViewProfiles.profileNameOfShown())
    }

    @Test
    fun leftoverIncognitoDirectoriesOfTheOldProcessAreDeleted() {
        val dataRoot = context.filesDir.parentFile!!
        val leftoverData = File(dataRoot, "app_webview_incognito").apply { mkdirs() }
        File(leftoverData, "Cookies").writeText("session")
        val leftoverCache = File(context.cacheDir, "WebView_incognito").apply { mkdirs() }
        File(leftoverCache, "cache").writeText("x")
        val kept = File(dataRoot, "app_webview").apply { mkdirs() }
        File(kept, "Cookies").writeText("normal")

        WebViewProfiles.deleteLegacyIncognitoDirectories(context)

        assertFalse(leftoverData.exists())
        assertFalse(leftoverCache.exists())
        assertTrue(File(kept, "Cookies").exists())
    }

    @Test
    @RoboConfig(sdk = [Build.VERSION_CODES.N])
    fun dataMovedAsideOnOldAndroidIsGivenBack() {
        val dataRoot = context.filesDir.parentFile!!
        val current = File(dataRoot, "app_webview").apply { mkdirs() }
        File(current, "Cookies").writeText("incognito")
        val backup = File(dataRoot, "app_webview_backup").apply { mkdirs() }
        File(backup, "Cookies").writeText("normal")

        WebViewProfiles.deleteLegacyIncognitoDirectories(context)

        assertFalse(backup.exists())
        assertEquals("normal", File(dataRoot, "app_webview/Cookies").readText())
    }

    @Test
    fun startLegacyCleanupPersistsCompletionAndSkipsSubsequentRuns() = kotlinx.coroutines.runBlocking {
        val dataRoot = context.filesDir.parentFile!!
        val leftoverData = File(dataRoot, "app_webview_incognito").apply { mkdirs() }
        File(leftoverData, "Cookies").writeText("old")

        WebViewProfiles.startLegacyCleanup(context)
        WebViewProfiles.awaitLegacyCleanup()
        assertFalse(leftoverData.exists())
        assertTrue(AppContext.provideConfig().legacyIncognitoCleanupDone)

        // Reset in-memory state to simulate next cold start: persisted flag skips cleanup thread & file deletion
        WebViewProfiles.resetForTests()
        val recreated = File(dataRoot, "app_webview_incognito").apply { mkdirs() }
        try {
            File(recreated, "Cookies").writeText("skip")
            WebViewProfiles.startLegacyCleanup(context)
            WebViewProfiles.awaitLegacyCleanup()
            assertTrue(recreated.exists())
        } finally {
            recreated.deleteRecursively()
        }
    }
}
