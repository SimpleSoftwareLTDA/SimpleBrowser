package com.simplesoftware.browser.activity.main.view

import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.Player
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.simplesoftware.browser.R
import com.simplesoftware.browser.player.NativePlayer
import com.simplesoftware.browser.webengine.PageVideo
import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.time.Duration

/**
 * The built-in player on TV: Up shows the seek bar and the title without pausing the video (TV-PC), and the menu
 * of the player chooses the aspect ratio of the video (Fit, Fill, Zoom)
 */
@RunWith(RobolectricTestRunner::class)
class PlayerScreenViewControlsTest {
    private lateinit var controller: ActivityController<AppCompatActivity>
    private lateinit var view: PlayerScreenView

    /**
     * A server on the loopback that does not answer until the test ends: the video keeps buffering, with
     * playWhenReady, and never fails, so no source error comes later on the loading thread and shows the error
     * panel, which would take the keys (a local file fails to decode in Robolectric, at a time of its own)
     */
    private val serverRelease = CountDownLatch(1)
    private lateinit var server: HttpServer

    @Before
    fun openThePlayer() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            serverRelease.await()
            ex.sendResponseHeaders(404, -1)
            ex.close()
        }
        server.start()
        controller = Robolectric.buildActivity(AppCompatActivity::class.java).setup()
        val activity = controller.get()
        view = PlayerScreenView(activity)
        activity.setContentView(view)
        view.attach(activity.lifecycleScope, object : PlayerScreenView.Callback {
            override fun cookies(): ((url: String) -> String?)? = null
            override fun openInOtherApp(video: PageVideo): Boolean = false
            override fun onClosed() {}
        })
        view.show(bufferingVideo())
        awaitBuffering()
        layout()
    }

    @After
    fun closeThePlayer() {
        view.close()
        controller.close()
        serverRelease.countDown()
        server.stop(0)
    }

    private fun bufferingVideo() =
        PageVideo("http://127.0.0.1:" + server.address.port + "/movie.mp4", PageVideo.Kind.FILE)

    /** Waits until the player reports the video buffering and ready to play, and the screen has taken that state */
    private fun awaitBuffering() {
        val end = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < end) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
            val state = player().state.value
            if (state != null && state.buffering && state.error == null && exo().playWhenReady) break
            Thread.sleep(20)
        }
        shadowOf(Looper.getMainLooper()).idle()
        val state = player().state.value
        assertNotNull(state)
        assertTrue("buffering", state!!.buffering)
        assertNull(state.error)
        assertTrue(exo().playWhenReady)
        assertTrue(state.media.playing)
        assertFalse(view.findViewById<View>(R.id.llError).isVisible)
    }

    private fun keys(): com.simplesoftware.browser.activity.main.VideoModeController =
        PlayerScreenView::class.java.getDeclaredField("keys").apply { isAccessible = true }
            .get(view) as com.simplesoftware.browser.activity.main.VideoModeController

    private fun layout() {
        val root = controller.get().window.decorView
        root.measure(View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, 1920, 1080)
    }

    private fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun key(action: Int, keyCode: Int, repeat: Int = 0) =
        KeyEvent(0, 0, action, keyCode, repeat)

    private fun press(keyCode: Int): Boolean {
        val down = view.dispatchPlayerKey(key(KeyEvent.ACTION_DOWN, keyCode))
        view.dispatchPlayerKey(key(KeyEvent.ACTION_UP, keyCode))
        layout()
        return down
    }

    private fun exo(): Player = player().exoPlayer!!

    private fun player(): NativePlayer =
        PlayerScreenView::class.java.getDeclaredField("player").apply { isAccessible = true }.get(view) as NativePlayer

    private val osd: View get() = view.findViewById(R.id.vOsd)
    private val title: View get() = view.findViewById(R.id.llTitle)
    private val menu: PopupMenuView get() = view.findViewById(R.id.vMenu)
    private val playerView: PlayerView get() = view.findViewById(R.id.vPlayer)

    /** The bar hides a while after the video starts, while it plays */
    private fun hideTheBar() {
        idle(VideoModeHintWait)
    }

    private fun menuLabels(): List<String> {
        val list = menu.findViewById<LinearLayout>(R.id.llMenu)
        return (0 until list.childCount).mapNotNull { list.getChildAt(it).findViewById<TextView>(R.id.tvLabel)?.text?.toString() }
    }

    private fun clickMenuRow(label: String) {
        val list = menu.findViewById<ViewGroup>(R.id.llMenu)
        val row = (0 until list.childCount).map { list.getChildAt(it) }
            .first { it.findViewById<TextView>(R.id.tvLabel)?.text?.toString() == label }
        assertTrue(row.performClick())
        layout()
    }

    private fun openAspectRatioOptions() {
        assertTrue(press(KeyEvent.KEYCODE_DPAD_DOWN))
        assertTrue(menu.isOpen)
        val aspect = view.aspectRatio
        clickMenuRow(view.context.getString(R.string.player_menu_row, view.context.getString(R.string.player_aspect_ratio),
            view.context.getString(aspect.label)))
        assertTrue(menu.isOpen)
    }

    @Test
    fun upShowsTheSeekBarAndTheTitleWithoutPausing() {
        hideTheBar()
        assertFalse(osd.isVisible)
        assertFalse(title.isVisible)
        assertTrue(press(KeyEvent.KEYCODE_DPAD_UP))
        assertTrue(osd.isVisible)
        assertTrue(title.isVisible)
        //the playback goes on
        assertTrue(exo().playWhenReady)
        assertEquals(true, player().state.value?.media?.playing)
        assertFalse(menu.isOpen)
    }

    @Test
    fun theSeekBarShownByUpHidesAgainAfterAWhile() {
        hideTheBar()
        press(KeyEvent.KEYCODE_DPAD_UP)
        assertTrue(osd.isVisible)
        idle(2900)
        assertTrue(osd.isVisible)
        idle(200)
        assertFalse(osd.isVisible)
        assertFalse(title.isVisible)
        assertTrue(exo().playWhenReady)
    }

    @Test
    fun aHeldUpShowsTheBarOnceAndDoesNotPause() {
        hideTheBar()
        assertTrue(view.dispatchPlayerKey(key(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_UP)))
        for (i in 1..5) assertTrue(view.dispatchPlayerKey(key(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_UP, i)))
        assertTrue(view.dispatchPlayerKey(key(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_UP)))
        assertTrue(osd.isVisible)
        assertTrue(exo().playWhenReady)
    }

    @Test
    fun upWhilePausedKeepsTheVideoPausedAndTheBarShown() {
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertFalse(exo().playWhenReady)
        idle(VideoModeHintWait)
        assertTrue(osd.isVisible)
        assertTrue(press(KeyEvent.KEYCODE_DPAD_UP))
        assertFalse(exo().playWhenReady)
        idle(VideoModeHintWait)
        //paused: the bar stays, as it does after a pause
        assertTrue(osd.isVisible)
        assertTrue(title.isVisible)
    }

    @Test
    fun upDoesNotReachThePageUnderThePlayer() {
        assertTrue(view.dispatchPlayerKey(key(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_UP)))
        assertTrue(view.dispatchPlayerKey(key(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_UP)))
        view.close()
        assertFalse(view.dispatchPlayerKey(key(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_UP)))
    }

    @Test
    fun downStillOpensTheMenuAndOkStillPlaysAndPauses() {
        assertTrue(press(KeyEvent.KEYCODE_DPAD_DOWN))
        assertTrue(menu.isOpen)
        menu.hide()
        assertTrue(exo().playWhenReady)
        assertTrue(press(KeyEvent.KEYCODE_DPAD_CENTER))
        assertFalse(exo().playWhenReady)
        assertTrue(press(KeyEvent.KEYCODE_DPAD_CENTER))
        assertTrue(exo().playWhenReady)
    }

    @Test
    fun upWhileTheMenuIsOpenGoesToTheMenu() {
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertTrue(menu.isOpen)
        //the menu takes the navigation keys for its rows
        assertFalse(view.dispatchPlayerKey(key(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_UP)))
        assertTrue(menu.isOpen)
    }

    @Test
    fun leftAndRightStillSeek() {
        val before = exo().currentPosition
        assertTrue(press(KeyEvent.KEYCODE_DPAD_RIGHT))
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("seeked forward from $before to " + exo().currentPosition, exo().currentPosition >= before)
        assertTrue(exo().playWhenReady)
    }

    @Test
    fun theMenuOffersTheAspectRatio() {
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        val labels = menuLabels()
        assertTrue(labels.toString(), labels.contains("Aspect ratio: Fit"))
    }

    @Test
    fun choosingFillAndZoomAndFitSetsTheResizeModeOfThePlayerView() {
        assertEquals(AspectRatioFrameLayout.RESIZE_MODE_FIT, playerView.resizeMode)
        openAspectRatioOptions()
        assertEquals(listOf("Fit", "Fill", "Zoom"), menuLabels())
        clickMenuRow("Fill")
        assertFalse(menu.isOpen)
        assertEquals(PlayerScreenView.AspectRatio.FILL, view.aspectRatio)
        assertEquals(AspectRatioFrameLayout.RESIZE_MODE_FILL, playerView.resizeMode)

        openAspectRatioOptions()
        clickMenuRow("Zoom")
        assertEquals(PlayerScreenView.AspectRatio.ZOOM, view.aspectRatio)
        assertEquals(AspectRatioFrameLayout.RESIZE_MODE_ZOOM, playerView.resizeMode)

        openAspectRatioOptions()
        clickMenuRow("Fit")
        assertEquals(PlayerScreenView.AspectRatio.FIT, view.aspectRatio)
        assertEquals(AspectRatioFrameLayout.RESIZE_MODE_FIT, playerView.resizeMode)
        //choosing an aspect ratio does not pause the video
        assertTrue(exo().playWhenReady)
    }

    @Test
    fun theAspectRatioRowShowsTheChosenMode() {
        openAspectRatioOptions()
        clickMenuRow("Zoom")
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertTrue(menuLabels().toString(), menuLabels().contains("Aspect ratio: Zoom"))
    }

    @Test
    fun eachVideoStartsFitted() {
        openAspectRatioOptions()
        clickMenuRow("Fill")
        assertEquals(AspectRatioFrameLayout.RESIZE_MODE_FILL, playerView.resizeMode)
        view.show(bufferingVideo())
        awaitBuffering()
        assertEquals(PlayerScreenView.AspectRatio.FIT, view.aspectRatio)
        assertEquals(AspectRatioFrameLayout.RESIZE_MODE_FIT, playerView.resizeMode)
    }

    @Test
    fun theAspectRatiosMapToTheResizeModesOfMedia3() {
        assertEquals(AspectRatioFrameLayout.RESIZE_MODE_FIT, PlayerScreenView.AspectRatio.FIT.resizeMode)
        assertEquals(AspectRatioFrameLayout.RESIZE_MODE_FILL, PlayerScreenView.AspectRatio.FILL.resizeMode)
        assertEquals(AspectRatioFrameLayout.RESIZE_MODE_ZOOM, PlayerScreenView.AspectRatio.ZOOM.resizeMode)
        assertEquals(listOf(PlayerScreenView.AspectRatio.FIT, PlayerScreenView.AspectRatio.FILL,
            PlayerScreenView.AspectRatio.ZOOM), PlayerScreenView.AspectRatio.entries)
    }

    companion object {
        /** Longer than the bar shows when the player starts, with its hint */
        private const val VideoModeHintWait = 6000L
    }
}
