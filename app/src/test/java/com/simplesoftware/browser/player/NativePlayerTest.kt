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
}
