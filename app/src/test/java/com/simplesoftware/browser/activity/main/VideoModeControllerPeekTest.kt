package com.simplesoftware.browser.activity.main

import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import com.simplesoftware.browser.webengine.MediaState
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.time.Duration

/** [VideoModeController.peek] shows the seek bar for a while and changes nothing else */
@RunWith(RobolectricTestRunner::class)
class VideoModeControllerPeekTest {
    private val calls = mutableListOf<String>()
    private var osd: VideoModeController.Osd? = null
    private val video = VideoModeController(object : VideoModeController.Host {
        override fun hideCursor() { calls += "hideCursor" }
        override fun showCursor() { calls += "showCursor" }
        override fun togglePlayback() { calls += "toggle" }
        override fun seekTo(position: Double) { calls += "seekTo" }
        override fun seekBy(delta: Double) { calls += "seekBy" }
        override fun renderOsd(osd: VideoModeController.Osd?) { this@VideoModeControllerPeekTest.osd = osd }
    })

    private fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    @Test
    fun peekShowsTheBarForAWhileWhileTheVideoPlays() {
        video.setFullscreen(true)
        video.setMedia(MediaState(true, 100.0, 1000.0, true, at = SystemClock.elapsedRealtime()))
        idle(6000)
        assertNull(osd)
        video.peek()
        assertNotNull(osd)
        idle(2900)
        assertNotNull(osd)
        idle(200)
        assertNull(osd)
        //no playback or seek command
        assertTrue(calls.none { it == "toggle" || it.startsWith("seek") })
    }

    @Test
    fun peekDoesNothingWhileTheKeysAreNotWithTheVideo() {
        video.peek()
        assertNull(osd)
        assertFalse(video.isActive)
    }

    @Test
    fun upStillGivesTheCursorBackInTheVideoModeOfAPage() {
        video.setFullscreen(true)
        video.setMedia(MediaState(true, 100.0, 1000.0, true, at = SystemClock.elapsedRealtime()))
        assertTrue(video.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_UP)))
        assertTrue(video.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_UP)))
        assertFalse(video.isActive)
        assertTrue(calls.contains("showCursor"))
    }
}
