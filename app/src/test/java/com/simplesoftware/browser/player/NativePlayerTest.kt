package com.simplesoftware.browser.player

import androidx.media3.common.C
import com.simplesoftware.browser.webengine.PageVideo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File

/** The built-in player takes the audio focus, and its Media3 session lives while a video is open and the activity is resumed */
@RunWith(RobolectricTestRunner::class)
class NativePlayerTest {
    /** A local file, so the tests do not depend on loading media from the network */
    private fun video(name: String = "video.mp4"): PageVideo {
        val file = File(RuntimeEnvironment.getApplication().cacheDir, name).apply { writeBytes(ByteArray(16)) }
        return PageVideo(file.toURI().toString(), PageVideo.Kind.FILE)
    }

    @Test
    fun playerUsesMediaAudioAttributes() {
        val player = NativePlayer(RuntimeEnvironment.getApplication())
        try {
            player.open(video(), cookies = null)
            val exo = player.exoPlayer
            assertNotNull(exo)
            assertEquals(C.USAGE_MEDIA, exo!!.audioAttributes.usage)
            assertEquals(C.AUDIO_CONTENT_TYPE_MOVIE, exo.audioAttributes.contentType)
        } finally {
            player.release()
        }
    }

    @Test
    fun noSessionBeforeTheActivityIsResumed() {
        val player = NativePlayer(RuntimeEnvironment.getApplication())
        try {
            assertNull(player.mediaSession)
            player.open(video(), cookies = null)
            assertNull(player.mediaSession)
            player.setResumed(true)
            assertNotNull(player.mediaSession)
        } finally {
            player.release()
        }
    }

    @Test
    fun sessionExistsWhileTheVideoIsOpenAndResumed() {
        val player = NativePlayer(RuntimeEnvironment.getApplication())
        player.setResumed(true)
        assertNull(player.mediaSession)
        player.open(video(), cookies = null)
        val session = player.mediaSession
        assertNotNull(session)
        assertSame(player.exoPlayer, session!!.player)
        player.release()
        assertNull(player.mediaSession)
    }

    @Test
    fun sessionIsReleasedWhileTheActivityIsPaused() {
        val player = NativePlayer(RuntimeEnvironment.getApplication())
        try {
            player.setResumed(true)
            player.open(video(), cookies = null)
            player.setResumed(false)
            assertNull(player.mediaSession)
            player.setResumed(true)
            assertNotNull(player.mediaSession)
        } finally {
            player.release()
        }
    }

    @Test
    fun videoOpenedWhilePausedAfterAPreviousSessionWaitsForResume() {
        val player = NativePlayer(RuntimeEnvironment.getApplication())
        try {
            player.setResumed(true)
            player.open(video(), cookies = null)
            assertNotNull(player.mediaSession)
            player.setResumed(false)
            player.open(video("other.mp4"), cookies = null)
            assertNull(player.mediaSession)
            player.release()
            assertNull(player.mediaSession)
            player.setResumed(true)
            //no video is open after release
            assertNull(player.mediaSession)
            player.open(video(), cookies = null)
            assertNotNull(player.mediaSession)
        } finally {
            player.release()
        }
    }

    @Test
    fun twoPlayersOpenAtTheSameTimeHoldDistinctSessions() {
        val first = NativePlayer(RuntimeEnvironment.getApplication())
        val second = NativePlayer(RuntimeEnvironment.getApplication())
        try {
            first.setResumed(true)
            second.setResumed(true)
            first.open(video(), cookies = null)
            //a second session with the id of the first would throw IllegalStateException
            second.open(video("other.mp4"), cookies = null)
            val firstSession = first.mediaSession
            val secondSession = second.mediaSession
            assertNotNull(firstSession)
            assertNotNull(secondSession)
            assertSame(first.exoPlayer, firstSession!!.player)
            assertSame(second.exoPlayer, secondSession!!.player)
            assertNotEquals(firstSession.id, secondSession.id)
        } finally {
            first.release()
            second.release()
        }
    }

    @Test
    fun openingAnotherVideoReplacesTheSession() {
        val player = NativePlayer(RuntimeEnvironment.getApplication())
        try {
            player.setResumed(true)
            player.open(video(), cookies = null)
            val first = player.mediaSession
            player.open(video("other.mp4"), cookies = null)
            assertNotNull(player.mediaSession)
            assertSame(player.exoPlayer, player.mediaSession!!.player)
            assert(first !== player.mediaSession)
        } finally {
            player.release()
        }
    }

    @Test
    fun lowRamLoadControlUsesBoundedBuffers() {
        val lowRam = NativePlayer.createLoadControl(lowRam = true)
        val regular = NativePlayer.createLoadControl(lowRam = false)
        val cls = lowRam.javaClass
        fun longField(obj: Any, name: String) = cls.getDeclaredField(name).apply { isAccessible = true }.getLong(obj)
        fun intField(obj: Any, name: String) = cls.getDeclaredField(name).apply { isAccessible = true }.getInt(obj)
        fun boolField(obj: Any, name: String) = cls.getDeclaredField(name).apply { isAccessible = true }.getBoolean(obj)

        assertEquals(NativePlayer.LOW_RAM_MIN_BUFFER_MS * 1000L, longField(lowRam, "minBufferUs"))
        assertEquals(NativePlayer.LOW_RAM_MAX_BUFFER_MS * 1000L, longField(lowRam, "maxBufferUs"))
        assertEquals(NativePlayer.LOW_RAM_TARGET_BUFFER_BYTES, intField(lowRam, "targetBufferBytesOverwrite"))
        assertEquals(false, boolField(lowRam, "prioritizeTimeOverSizeThresholds"))
        assertEquals(0L, longField(lowRam, "backBufferDurationUs"))
        // Regular profile keeps a larger max buffer than low-RAM
        assert(longField(regular, "maxBufferUs") > longField(lowRam, "maxBufferUs"))
    }

    @Test
    fun twoGbTotalRamIsTreatedAsLowRamEvenWithoutLowRamFlag() {
        val tclTvBytes = 1_957_140L * 1024L
        assertEquals(true, NativePlayer.isLowRamMemory(isLowRamFlag = true, totalMemBytes = 4L * 1024 * 1024 * 1024))
        assertEquals(true, NativePlayer.isLowRamMemory(isLowRamFlag = false, totalMemBytes = tclTvBytes))
        assertEquals(true, NativePlayer.isLowRamMemory(isLowRamFlag = false, totalMemBytes = NativePlayer.LOW_RAM_TOTAL_MEM_BYTES))
        assertEquals(false, NativePlayer.isLowRamMemory(isLowRamFlag = false, totalMemBytes = NativePlayer.LOW_RAM_TOTAL_MEM_BYTES + 1))
        assertEquals(false, NativePlayer.isLowRamMemory(isLowRamFlag = false, totalMemBytes = 0L))
    }

    @Test
    fun openWithPlayWhenReadyFalseStaysPaused() {
        val player = NativePlayer(RuntimeEnvironment.getApplication(), lowRam = true)
        try {
            player.open(video(), cookies = null, playWhenReady = false)
            assertEquals(false, player.exoPlayer!!.playWhenReady)
            assertEquals(false, player.state.value!!.media.playing)
        } finally {
            player.release()
        }
    }
}
