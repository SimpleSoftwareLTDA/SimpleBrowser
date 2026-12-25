package com.simplesoftware.browser.player

import com.simplesoftware.browser.webengine.MediaState
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The screen stays on while a video plays, and may turn off while it is paused */
class PlaybackScreenOnTest {
    private fun media(playing: Boolean) = MediaState(playing = playing, position = 0.0, duration = 120.0,
        fullscreen = true, at = 0L)

    @Test
    fun nativePlayerKeepsTheScreenOnOnlyWhilePlayingWithoutError() {
        assertTrue(PlaybackScreenOn.forNativePlayer(playing = true, hasError = false))
        assertFalse(PlaybackScreenOn.forNativePlayer(playing = false, hasError = false))
        assertFalse(PlaybackScreenOn.forNativePlayer(playing = true, hasError = true))
        assertFalse(PlaybackScreenOn.forNativePlayer(playing = false, hasError = true))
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
    fun outsideFullscreenOnlyTheSettingKeepsTheScreenOn() {
        assertFalse(PlaybackScreenOn.forPageFullscreen(fullscreen = false, media = media(playing = true), settingKeepsScreenOn = false))
        assertFalse(PlaybackScreenOn.forPageFullscreen(fullscreen = false, media = null, settingKeepsScreenOn = false))
        assertTrue(PlaybackScreenOn.forPageFullscreen(fullscreen = false, media = null, settingKeepsScreenOn = true))
    }
}
