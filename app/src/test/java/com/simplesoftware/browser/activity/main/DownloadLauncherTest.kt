package com.simplesoftware.browser.activity.main

import android.os.ParcelFileDescriptor
import com.simplesoftware.browser.service.downloads.DownloadCommands
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class DownloadLauncherTest {
    @Test
    fun startCommandDataSetsIncognitoFlagAndDropsRefererForIncognitoStream() {
        val pipe = ParcelFileDescriptor.createPipe()
        try {
            val streamBundle = DownloadLauncher.startCommandData(
                id = 7L,
                cookies = null,
                referer = "https://example.com/secret",
                incognito = true,
                proxy = null,
                folder = null,
                install = false,
                stream = pipe[0],
            )
            assertEquals(7L, streamBundle.getLong(DownloadCommands.KEY_ID))
            assertTrue(streamBundle.getBoolean(DownloadCommands.KEY_INCOGNITO))
            assertNull(streamBundle.getString(DownloadCommands.KEY_REFERER))

            val httpIncognitoBundle = DownloadLauncher.startCommandData(
                id = 8L,
                cookies = "a=1",
                referer = "https://example.com/secret",
                incognito = true,
                proxy = null,
                folder = null,
                install = false,
                stream = null,
            )
            assertTrue(httpIncognitoBundle.getBoolean(DownloadCommands.KEY_INCOGNITO))
            assertEquals("https://example.com/secret", httpIncognitoBundle.getString(DownloadCommands.KEY_REFERER))

            val normalBundle = DownloadLauncher.startCommandData(
                id = 9L,
                cookies = "a=1",
                referer = "https://example.com/page",
                incognito = false,
                proxy = null,
                folder = null,
                install = false,
                stream = null,
            )
            assertFalse(normalBundle.getBoolean(DownloadCommands.KEY_INCOGNITO))
            assertEquals("https://example.com/page", normalBundle.getString(DownloadCommands.KEY_REFERER))
        } finally {
            pipe[0].close()
            pipe[1].close()
        }
    }
}
