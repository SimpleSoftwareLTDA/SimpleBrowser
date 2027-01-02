package com.simplesoftware.browser.activity.main.view

import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import com.simplesoftware.browser.player.NativePlayer
import com.simplesoftware.browser.webengine.PageVideo
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import java.io.File

/** The player screen releases the Media3 session while its activity is paused and creates it again on resume */
@RunWith(RobolectricTestRunner::class)
class PlayerScreenViewSessionTest {
    private fun sessionOf(view: PlayerScreenView): Any? {
        val field = PlayerScreenView::class.java.getDeclaredField("player").apply { isAccessible = true }
        return (field.get(view) as NativePlayer).mediaSession
    }

    private fun localVideo(): PageVideo {
        val file = File.createTempFile("video", ".mp4").apply { writeBytes(ByteArray(16)); deleteOnExit() }
        return PageVideo(file.toURI().toString(), PageVideo.Kind.FILE)
    }

    private fun show(controller: ActivityController<AppCompatActivity>): PlayerScreenView {
        val activity = controller.get()
        val view = PlayerScreenView(activity)
        view.attach(activity.lifecycleScope, object : PlayerScreenView.Callback {
            override fun cookies(): ((url: String) -> String?)? = null
            override fun openInOtherApp(video: PageVideo): Boolean = false
            override fun onClosed() {}
        })
        view.show(localVideo())
        return view
    }

    @Test
    fun sessionFollowsThePauseAndResumeOfTheScreen() {
        val controller = Robolectric.buildActivity(AppCompatActivity::class.java).setup()
        val view = show(controller)
        try {
            assertNotNull(sessionOf(view))
            view.onPause()
            assertNull(sessionOf(view))
            view.onResume()
            assertNotNull(sessionOf(view))
            view.close()
            assertNull(sessionOf(view))
        } finally {
            view.close()
            controller.close()
        }
    }

    @Test
    fun videoShownWhileTheActivityIsNotResumedHasNoSessionUntilResume() {
        val controller = Robolectric.buildActivity(AppCompatActivity::class.java).setup()
        controller.pause()
        val view = show(controller)
        try {
            assert(controller.get().lifecycle.currentState != Lifecycle.State.RESUMED)
            assertNull(sessionOf(view))
            controller.resume()
            view.onResume()
            assertNotNull(sessionOf(view))
        } finally {
            view.close()
            controller.close()
        }
    }

    private fun playerOf(view: PlayerScreenView): NativePlayer {
        val field = PlayerScreenView::class.java.getDeclaredField("player").apply { isAccessible = true }
        return field.get(view) as NativePlayer
    }

    @Test
    fun exoPlayerIsReleasedOnStopAndRestoredPausedOnStart() {
        val controller = Robolectric.buildActivity(AppCompatActivity::class.java).setup()
        val view = show(controller)
        try {
            val player = playerOf(view)
            assertNotNull(player.exoPlayer)
            assertNotNull(player.mediaSession)

            view.onPause()
            assertNotNull(player.exoPlayer)
            assertNull(player.mediaSession)

            view.onStop()
            assert(view.isOpen)
            assertNull(player.exoPlayer)
            assertNull(player.mediaSession)

            view.onStart()
            assertNotNull(player.exoPlayer)
            assert(!player.exoPlayer!!.playWhenReady)
            assertNull(player.mediaSession)

            view.onResume()
            assertNotNull(player.exoPlayer)
            assert(!player.exoPlayer!!.playWhenReady)
            assertNotNull(player.mediaSession)
        } finally {
            view.close()
            controller.close()
        }
    }
}
