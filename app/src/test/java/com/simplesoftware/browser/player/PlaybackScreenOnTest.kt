package com.simplesoftware.browser.player

import com.simplesoftware.browser.webengine.MediaState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The screen stays on while a video plays, and may turn off while it is paused */
class PlaybackScreenOnTest {
    private fun media(playing: Boolean, fullscreen: Boolean = true) = MediaState(playing = playing, position = 0.0,
        duration = 120.0, fullscreen = fullscreen, at = 0L)

    @Test
    fun nativePlayerKeepsTheScreenOnOnlyWhilePlayingWithoutError() {
        assertTrue(PlaybackScreenOn.forNativePlayer(playing = true, hasError = false, settingKeepsScreenOn = false))
        assertFalse(PlaybackScreenOn.forNativePlayer(playing = false, hasError = false, settingKeepsScreenOn = false))
        assertFalse(PlaybackScreenOn.forNativePlayer(playing = true, hasError = true, settingKeepsScreenOn = false))
        assertFalse(PlaybackScreenOn.forNativePlayer(playing = false, hasError = true, settingKeepsScreenOn = false))
    }

    @Test
    fun settingKeepsTheScreenOnInTheNativePlayerWhilePausedOrOnError() {
        assertTrue(PlaybackScreenOn.forNativePlayer(playing = false, hasError = false, settingKeepsScreenOn = true))
        assertTrue(PlaybackScreenOn.forNativePlayer(playing = true, hasError = true, settingKeepsScreenOn = true))
        assertTrue(PlaybackScreenOn.forNativePlayer(playing = false, hasError = true, settingKeepsScreenOn = true))
    }

    @Test
    fun pageFullscreenFollowsTheVideoOfThePage() {
        assertTrue(PlaybackScreenOn.forPageFullscreen(fullscreen = true, media = media(playing = true), settingKeepsScreenOn = false))
        assertFalse(PlaybackScreenOn.forPageFullscreen(fullscreen = true, media = media(playing = false), settingKeepsScreenOn = false))
    }

    @Test
    fun pageFullscreenWithoutMediaStateKeepsTheScreenOn() {
        assertTrue(PlaybackScreenOn.forPageFullscreen(fullscreen = true, media = null, settingKeepsScreenOn = false))
    }

    @Test
    fun settingKeepsTheScreenOnWhileTheVideoIsPaused() {
        assertTrue(PlaybackScreenOn.forPageFullscreen(fullscreen = true, media = media(playing = false), settingKeepsScreenOn = true))
    }

    @Test
    fun fullscreenOpeningTrustsOnlyMediaAlreadyInFullscreen() {
        //a paused state cached from before the view is not trusted: not reported yet, the screen stays on
        val stale = PlaybackScreenOn.mediaWhenFullscreenOpens(media(playing = false, fullscreen = false))
        assertNull(stale)
        assertTrue(PlaybackScreenOn.forPageFullscreen(fullscreen = true, media = stale, settingKeepsScreenOn = false))
        assertNull(PlaybackScreenOn.mediaWhenFullscreenOpens(media(playing = true, fullscreen = false)))
        assertNull(PlaybackScreenOn.mediaWhenFullscreenOpens(null))
        //a state that already says its media is in fullscreen is the media of the view
        val paused = media(playing = false, fullscreen = true)
        assertEquals(paused, PlaybackScreenOn.mediaWhenFullscreenOpens(paused))
        assertFalse(PlaybackScreenOn.forPageFullscreen(fullscreen = true,
            media = PlaybackScreenOn.mediaWhenFullscreenOpens(paused), settingKeepsScreenOn = false))
    }

    @Test
    fun outsideFullscreenOnlyTheSettingKeepsTheScreenOn() {
        assertFalse(PlaybackScreenOn.forPageFullscreen(fullscreen = false, media = media(playing = true), settingKeepsScreenOn = false))
        assertFalse(PlaybackScreenOn.forPageFullscreen(fullscreen = false, media = null, settingKeepsScreenOn = false))
        assertTrue(PlaybackScreenOn.forPageFullscreen(fullscreen = false, media = null, settingKeepsScreenOn = true))
    }
}
