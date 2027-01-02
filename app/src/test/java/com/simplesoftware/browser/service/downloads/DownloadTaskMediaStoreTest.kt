package com.simplesoftware.browser.service.downloads

import android.os.Build
import android.provider.MediaStore
import com.simplesoftware.browser.model.Download
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.R])
class DownloadTaskMediaStoreTest {
    @Test
    fun incognitoOmitsDownloadUriAndRefererUri() {
        val download = Download().apply {
            url = "https://user:pass@example.com/file.pdf?token=1#frag"
            refererHeader = "https://example.com/private/page?a=1#frag"
            mimeType = "application/pdf"
        }
        val values = mediaStoreContentValues(download, "file.pdf", incognito = true)
        assertEquals("file.pdf", values.getAsString(MediaStore.Downloads.DISPLAY_NAME))
        assertEquals("application/pdf", values.getAsString(MediaStore.Downloads.MIME_TYPE))
        assertEquals(1, values.getAsInteger(MediaStore.Downloads.IS_PENDING))
        assertFalse(values.containsKey(MediaStore.Downloads.DOWNLOAD_URI))
        assertFalse(values.containsKey(MediaStore.Downloads.REFERER_URI))
    }

    @Test
    fun normalModeWritesStrippedDownloadUriAndOriginOnlyRefererUri() {
        val download = Download().apply {
            url = "https://user:pass@example.com/file.pdf?token=1#frag"
            refererHeader = "https://example.com/private/page?a=1#frag"
            mimeType = "application/pdf"
        }
        val values = mediaStoreContentValues(download, "file.pdf", incognito = false)
        assertEquals("https://example.com/file.pdf?token=1", values.getAsString(MediaStore.Downloads.DOWNLOAD_URI))
        assertEquals("https://example.com/", values.getAsString(MediaStore.Downloads.REFERER_URI))
    }

    @Test
    fun normalModeOmitsNonHttpUris() {
        val download = Download().apply {
            url = "blob:https://example.com/1234"
            refererHeader = "about:blank"
            mimeType = "application/octet-stream"
        }
        val values = mediaStoreContentValues(download, "blob.bin", incognito = false)
        assertNull(values.getAsString(MediaStore.Downloads.DOWNLOAD_URI))
        assertNull(values.getAsString(MediaStore.Downloads.REFERER_URI))
    }
}
