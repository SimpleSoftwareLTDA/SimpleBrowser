package com.simplesoftware.browser.webengine.webview

import android.graphics.Bitmap
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class HomePageHelperTest {
    @Test
    fun savedFileIsStreamedDirectlyWithoutBitmapLookup() {
        val raw = byteArrayOf(1, 2, 3, 4, 5)
        val file = File.createTempFile("fav", ".png").apply {
            writeBytes(raw)
            deleteOnExit()
        }
        var cachedCalled = false
        var fetchCalled = false
        val response = HomePageHelper.faviconResponse(
            host = "example.com",
            savedFile = { file },
            cachedBitmap = { cachedCalled = true; null },
            fetchBitmap = { fetchCalled = true; null },
        )
        assertEquals("image/png", response.mimeType)
        assertArrayEquals(raw, response.data.use { it.readBytes() })
        assertFalse(cachedCalled)
        assertFalse(fetchCalled)
    }

    @Test
    fun fallsBackToCachedBitmapThenFetchThen404() {
        val bmp = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
        var fetched = false
        val fromCache = HomePageHelper.faviconResponse(
            host = "incognito.example",
            savedFile = { null },
            cachedBitmap = { bmp },
            fetchBitmap = { fetched = true; null },
        )
        assertEquals("image/png", fromCache.mimeType)
        assertTrue(fromCache.data.use { it.readBytes() }.isNotEmpty())
        assertFalse(fetched)

        val notFound = HomePageHelper.faviconResponse(
            host = "missing.example",
            savedFile = { null },
            cachedBitmap = { null },
            fetchBitmap = { fetched = true; null },
        )
        assertEquals(404, notFound.statusCode)
        assertTrue(fetched)
    }
}
