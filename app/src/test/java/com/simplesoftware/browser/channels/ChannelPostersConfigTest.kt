package com.simplesoftware.browser.channels

import android.graphics.Bitmap
import com.simplesoftware.browser.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File

@RunWith(RobolectricTestRunner::class)
class ChannelPostersConfigTest {
    private val context = RuntimeEnvironment.getApplication()

    @Test
    fun opaquePostersUseRgb565() {
        val sample = Bitmap.createBitmap(128, 72, Bitmap.Config.ARGB_8888)
        val site = ChannelPosters.siteTile(context, "example.com", null)
        val file = ChannelPosters.fileTile(context, R.drawable.ic_downloads, "file.bin", "seed")
        val crop = ChannelPosters.wideCrop(sample)
        val cover = ChannelPosters.wideCover(sample)
        try {
            assertEquals(Bitmap.Config.RGB_565, site.config)
            assertEquals(Bitmap.Config.RGB_565, file.config)
            assertEquals(Bitmap.Config.RGB_565, crop.config)
            assertEquals(Bitmap.Config.RGB_565, cover.config)
        } finally {
            sample.recycle()
            site.recycle()
            file.recycle()
            crop.recycle()
            cover.recycle()
        }
    }

    @Test
    fun posterWritesWebpAndRecyclesRenderedBitmap() {
        val key = ChannelPosters.key("test-rgb565", System.nanoTime())
        lateinit var rendered: Bitmap
        val uri = ChannelPosters.poster(context, ChannelKind.TABS, key) {
            ChannelPosters.siteTile(context, "example.com", null).also { rendered = it }
        }
        val file = File(ChannelPosters.postersDir(context), "${ChannelKind.TABS.id}/$key.webp")
        try {
            assertNotNull(uri)
            assertTrue(file.isFile)
            assertTrue(rendered.isRecycled)
        } finally {
            file.delete()
        }
    }
}
