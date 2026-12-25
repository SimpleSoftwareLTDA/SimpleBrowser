package com.simplesoftware.browser.player

import androidx.media3.common.C
import com.simplesoftware.browser.webengine.PageVideo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** The built-in player takes the audio focus, as a media app on TV should */
@RunWith(RobolectricTestRunner::class)
class NativePlayerTest {
    @Test
    fun playerUsesMediaAudioAttributes() {
        val player = NativePlayer(RuntimeEnvironment.getApplication())
        try {
            player.open(PageVideo("https://example.com/video.mp4", PageVideo.Kind.FILE), cookies = null)
            val exo = player.exoPlayer
            assertNotNull(exo)
            assertEquals(C.USAGE_MEDIA, exo!!.audioAttributes.usage)
            assertEquals(C.AUDIO_CONTENT_TYPE_MOVIE, exo.audioAttributes.contentType)
        } finally {
            player.release()
        }
    }
}
