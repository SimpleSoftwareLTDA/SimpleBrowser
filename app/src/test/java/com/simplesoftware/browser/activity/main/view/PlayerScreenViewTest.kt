package com.simplesoftware.browser.activity.main.view

import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.simplesoftware.browser.R
import com.simplesoftware.browser.player.NativePlayer
import com.simplesoftware.browser.webengine.MediaCommand
import com.simplesoftware.browser.webengine.PageVideo
import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.Shadows.shadowOf
import java.io.File
import java.net.InetSocketAddress
import java.time.Duration
import java.util.concurrent.CountDownLatch

/**
 * The player screen on TV: it opens over the window and closes with Back, shows the title of the video, takes the
 * media keys of the remote, opens its menu with Down, and when the playback fails offers the video to another app.
 */
@RunWith(RobolectricTestRunner::class)
class PlayerScreenViewTest {
    private lateinit var controller: ActivityController<AppCompatActivity>
    private lateinit var activity: AppCompatActivity
    private lateinit var view: PlayerScreenView
    private var closed = 0
    private var otherAppVideo: PageVideo? = null
    private var otherAppOpens = false

    /** A server that does not answer until the test ends: the video keeps buffering, without an error */
    private val serverRelease = CountDownLatch(1)
    private lateinit var server: HttpServer

    @Before
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            serverRelease.await()
            ex.sendResponseHeaders(404, -1)
            ex.close()
        }
        server.start()
        controller = Robolectric.buildActivity(AppCompatActivity::class.java).setup()
        activity = controller.get()
        view = PlayerScreenView(activity)
        view.attach(activity.lifecycleScope, object : PlayerScreenView.Callback {
            override fun cookies(): ((url: String) -> String?)? = null
            override fun openInOtherApp(video: PageVideo): Boolean {
                otherAppVideo = video
                return otherAppOpens
            }
            override fun onClosed() { closed++ }
        })
        activity.setContentView(view)
    }

    @After
    fun tearDown() {
        serverRelease.countDown()
        view.close()
        controller.close()
        server.stop(0)
    }

    private fun player() =
        PlayerScreenView::class.java.getDeclaredField("player").apply { isAccessible = true }.get(view) as NativePlayer

    private fun bufferingVideo() = PageVideo("http://127.0.0.1:" + server.address.port + "/movie.mp4", PageVideo.Kind.FILE)

    private fun localVideo(title: String? = null) =
        PageVideo(File(activity.cacheDir, "clip.mp4").apply { writeBytes(ByteArray(16)) }.toURI().toString(),
            PageVideo.Kind.FILE, title = title, width = 1280, height = 720)

    private fun missingVideo() =
        PageVideo(File(activity.cacheDir, "missing.mp4").toURI().toString(), PageVideo.Kind.FILE)

    private fun <T : View> find(id: Int): T = view.findViewById(id)

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    /** Waits until the error panel shows (the loading runs on its own thread) */
    private fun awaitError() {
        val end = System.currentTimeMillis() + 10_000
        while (find<View>(R.id.llError).visibility != View.VISIBLE && System.currentTimeMillis() < end) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
            Thread.sleep(20)
        }
        assertEquals(View.VISIBLE, find<View>(R.id.llError).visibility)
    }

    private fun key(keyCode: Int, action: Int = KeyEvent.ACTION_DOWN) = view.dispatchPlayerKey(KeyEvent(action, keyCode))

    @Test
    fun theScreenIsClosedUntilAVideoShows() {
        assertFalse(view.isOpen)
        assertEquals(View.GONE, view.visibility)
        assertFalse(view.backCallback.isEnabled)
        //closing a screen that is not open does nothing
        view.close()
        assertEquals(0, closed)
    }

    @Test
    fun showOpensTheScreenAndTakesBack() {
        view.show(bufferingVideo())
        assertTrue(view.isOpen)
        assertEquals(View.VISIBLE, view.visibility)
        assertTrue(view.backCallback.isEnabled)
        assertSame(player().exoPlayer, find<androidx.media3.ui.PlayerView>(R.id.vPlayer).player)
    }

    @Test
    fun closeHidesTheScreenReleasesTheVideoAndTellsThePageOnce() {
        view.show(bufferingVideo())
        view.close()
        assertFalse(view.isOpen)
        assertEquals(View.GONE, view.visibility)
        assertFalse(view.backCallback.isEnabled)
        assertNull(player().exoPlayer)
        assertNull(player().state.value)
        assertNull(find<androidx.media3.ui.PlayerView>(R.id.vPlayer).player)
        assertEquals(1, closed)
        view.close()
        assertEquals(1, closed)
    }

    @Test
    fun theTitleIsTheOneOfThePageElseTheNameOfTheFile() {
        view.show(localVideo(title = "Big Buck Bunny"))
        assertEquals("Big Buck Bunny", find<TextView>(R.id.tvTitle).text.toString())
        assertEquals("MP4 · 1280×720", find<TextView>(R.id.tvCaption).text.toString())
        view.show(localVideo(title = " "))
        assertEquals("clip.mp4", find<TextView>(R.id.tvTitle).text.toString())
    }

    @Test
    fun backClosesTheMenuFirstThenThePlayer() {
        view.show(bufferingVideo())
        idle()
        val menu = find<View>(R.id.vMenu)
        assertTrue(key(KeyEvent.KEYCODE_DPAD_DOWN))
        idle()
        assertEquals(View.VISIBLE, menu.visibility)
        view.backCallback.handleOnBackPressed()
        idle()
        assertEquals(View.GONE, menu.visibility)
        assertTrue(view.isOpen)
        view.backCallback.handleOnBackPressed()
        assertFalse(view.isOpen)
        assertEquals(1, closed)
    }

    @Test
    fun theMenuKeyOpensTheMenuWhenReleased() {
        view.show(bufferingVideo())
        idle()
        val menu = find<View>(R.id.vMenu)
        assertTrue(key(KeyEvent.KEYCODE_MENU))
        idle()
        assertEquals(View.GONE, menu.visibility)
        assertTrue(key(KeyEvent.KEYCODE_MENU, KeyEvent.ACTION_UP))
        idle()
        assertEquals(View.VISIBLE, menu.visibility)
    }

    @Test
    fun keysOfNoUseStayInThePlayerAndTheScreenTakesNoneWhenClosed() {
        assertFalse(key(KeyEvent.KEYCODE_DPAD_LEFT))
        assertFalse(view.mediaCommand(MediaCommand.TOGGLE))
        view.show(bufferingVideo())
        idle()
        assertTrue(key(KeyEvent.KEYCODE_DPAD_UP))
        assertFalse(key(KeyEvent.KEYCODE_VOLUME_UP))
    }

    @Test
    fun theMediaKeysOfTheRemoteControlTheVideo() {
        view.show(bufferingVideo())
        idle()
        val exo = player().exoPlayer!!
        assertTrue(view.mediaCommand(MediaCommand.PAUSE))
        assertFalse(exo.playWhenReady)
        assertTrue(view.mediaCommand(MediaCommand.TOGGLE))
        assertTrue(exo.playWhenReady)
        player().seekTo(25.0)
        view.mediaCommand(MediaCommand.REWIND)
        assertEquals(15_000, exo.currentPosition)
        view.mediaCommand(MediaCommand.FAST_FORWARD)
        assertEquals(25_000, exo.currentPosition)
        view.mediaCommand(MediaCommand.STOP)
        assertFalse(exo.playWhenReady)
        view.close()
        assertFalse(view.mediaCommand(MediaCommand.TOGGLE))
    }

    @Test
    fun aFailedPlaybackShowsTheErrorAndTheWayBackClosesThePlayer() {
        view.show(missingVideo())
        awaitError()
        assertEquals("ERROR_CODE_IO_FILE_NOT_FOUND", find<TextView>(R.id.tvError).text.toString())
        assertEquals(View.GONE, find<View>(R.id.pbBuffering).visibility)
        //the error panel takes the navigation keys for its buttons
        assertFalse(key(KeyEvent.KEYCODE_DPAD_DOWN))
        assertEquals(View.GONE, find<View>(R.id.vMenu).visibility)
        find<View>(R.id.btnBack).performClick()
        assertFalse(view.isOpen)
        assertEquals(1, closed)
    }

    @Test
    fun anotherAppGetsTheVideoAndThePlayerClosesOnlyIfItOpened() {
        val video = missingVideo()
        view.show(video)
        awaitError()
        find<View>(R.id.btnOtherApp).performClick()
        assertEquals(video, otherAppVideo)
        assertTrue(view.isOpen)
        assertEquals(0, closed)
        otherAppOpens = true
        find<View>(R.id.btnOtherApp).performClick()
        assertFalse(view.isOpen)
        assertEquals(1, closed)
    }

    @Test
    fun aNewVideoHidesTheErrorOfThePreviousOne() {
        view.show(missingVideo())
        awaitError()
        view.show(bufferingVideo())
        idle()
        assertEquals(View.GONE, find<View>(R.id.llError).visibility)
        assertTrue(view.isOpen)
    }
}
