package com.simplesoftware.browser.player

import com.simplesoftware.browser.webengine.PageVideo
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** The Media3 session of the built-in player lives while a video is open and the activity is resumed */
@RunWith(RobolectricTestRunner::class)
class NativePlayerTest {
    private val video = PageVideo("https://example.com/video.mp4", PageVideo.Kind.FILE)

    @Test
    fun sessionExistsWhileTheVideoIsOpen() {
        val player = NativePlayer(RuntimeEnvironment.getApplication())
        assertNull(player.mediaSession)
        player.open(video, cookies = null)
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
            player.open(video, cookies = null)
            player.setResumed(false)
            assertNull(player.mediaSession)
            player.setResumed(true)
            assertNotNull(player.mediaSession)
        } finally {
            player.release()
        }
    }

    @Test
    fun videoOpenedWhilePausedHasNoSessionUntilResumed() {
        val player = NativePlayer(RuntimeEnvironment.getApplication())
        try {
            player.setResumed(false)
            player.open(video, cookies = null)
            assertNull(player.mediaSession)
            player.setResumed(true)
            assertNotNull(player.mediaSession)
        } finally {
            player.release()
        }
    }

    @Test
    fun openingAnotherVideoReplacesTheSession() {
        val player = NativePlayer(RuntimeEnvironment.getApplication())
        try {
            player.open(video, cookies = null)
            val first = player.mediaSession
            player.open(PageVideo("https://example.com/other.mp4", PageVideo.Kind.FILE), cookies = null)
            assertNotNull(player.mediaSession)
            assertSame(player.exoPlayer, player.mediaSession!!.player)
            assert(first !== player.mediaSession)
        } finally {
            player.release()
        }
    }
}
