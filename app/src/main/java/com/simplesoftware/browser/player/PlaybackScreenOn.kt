package com.simplesoftware.browser.player

import com.simplesoftware.browser.webengine.MediaState

/**
 * When the playback keeps the screen on. While a video plays, the screen stays on; while it is paused or stopped,
 * the screen may turn off and the TV may show its ambient mode (the TV app quality rules TV-BU and TV-BY).
 */
object PlaybackScreenOn {
    /** The built-in player: only while its video plays and has no error */
    fun forNativePlayer(playing: Boolean, hasError: Boolean): Boolean = playing && !hasError

    /**
     * The fullscreen view of a page on TV ([fullscreen]): while the video of the page plays. When the page does
     * not report its media ([media] null), the screen stays on as long as the view is fullscreen. The setting
     * "keep screen on" ([settingKeepsScreenOn]) keeps it on anyway.
     */
    fun forPageFullscreen(fullscreen: Boolean, media: MediaState?, settingKeepsScreenOn: Boolean): Boolean =
        settingKeepsScreenOn || (fullscreen && (media == null || media.playing))
}
