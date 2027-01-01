package com.simplesoftware.browser.singleton

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class FaviconsPoolDiskCacheTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun trimDiskCacheRemovesOldestFilesAboveByteAndFileCapsAndStaleTempFiles() {
        val dir = temp.newFolder("favicons")
        val now = 10_000_000L
        val oldest = File(dir, "old.png").apply {
            writeBytes(ByteArray(100))
            setLastModified(now - 5_000)
        }
        val middle = File(dir, "mid.png").apply {
            writeBytes(ByteArray(100))
            setLastModified(now - 3_000)
        }
        val newest = File(dir, "new.png").apply {
            writeBytes(ByteArray(100))
            setLastModified(now - 1_000)
        }
        val staleTmp = File(dir, "stale.png.tmp").apply {
            writeBytes(ByteArray(10))
            setLastModified(now - 2 * 60 * 60 * 1000L)
        }
        val freshTmp = File(dir, "fresh.png.tmp").apply {
            writeBytes(ByteArray(10))
            setLastModified(now - 5_000)
        }

        // Byte cap keeps 200 bytes (2 newest PNGs) plus deletes stale .tmp
        val removedByBytes = FaviconsPool.trimDiskCache(dir, maxBytes = 200L, maxFiles = 10, nowMs = now)
        assertEquals(2, removedByBytes)
        assertFalse(oldest.exists())
        assertTrue(middle.exists())
        assertTrue(newest.exists())
        assertFalse(staleTmp.exists())
        assertTrue(freshTmp.exists())

        // File cap keeps only 1 newest PNG
        val removedByCount = FaviconsPool.trimDiskCache(dir, maxBytes = 10_000L, maxFiles = 1, nowMs = now)
        assertEquals(1, removedByCount)
        assertFalse(middle.exists())
        assertTrue(newest.exists())
    }
}
