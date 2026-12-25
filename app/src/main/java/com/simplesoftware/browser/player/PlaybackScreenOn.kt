package com.simplesoftware.browser.player

import com.simplesoftware.browser.webengine.MediaState

/**
 * When the playback keeps the screen on. While a video plays, the screen stays on; while it is paused or stopped,
 * the screen may turn off and the TV may show its ambient mode (the TV app quality rules TV-BU and TV-BY).
 */
object PlaybackScreenOn {
    /**
     * The built-in player: while its video plays and has no error. The setting "keep screen on"
     * ([settingKeepsScreenOn]) keeps it on anyway, as for the fullscreen view of a page ([forPageFullscreen]).
     */
    fun forNativePlayer(playing: Boolean, hasError: Boolean, settingKeepsScreenOn: Boolean): Boolean =
        settingKeepsScreenOn || (playing && !hasError)

    /**
     * The fullscreen view of a page on TV ([fullscreen]): while the video of the page plays. When the page does
     * not report its media ([media] null), the screen stays on as long as the view is fullscreen. The setting
     * "keep screen on" ([settingKeepsScreenOn]) keeps it on anyway.
     */
    fun forPageFullscreen(fullscreen: Boolean, media: MediaState?, settingKeepsScreenOn: Boolean): Boolean =
        settingKeepsScreenOn || (fullscreen && (media == null || media.playing))

    /**
     * The media to trust when the fullscreen view of a page opens, before the page reports the media of that view.
     * The cached [media] may be from before the view (a video paused in the page, for example) and would clear
     * the screen-on flag until the page reports. Only a state that already says its media is in fullscreen
     * ([MediaState.fullscreen]) is trusted; any other state counts as not reported yet (null), which keeps the
     * screen on. Once the page reports its media while the view is open, that report is used as it is.
     */
    fun mediaWhenFullscreenOpens(media: MediaState?): MediaState? = media?.takeIf { it.fullscreen }
}
