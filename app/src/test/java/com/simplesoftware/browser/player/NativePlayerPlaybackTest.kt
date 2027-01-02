package com.simplesoftware.browser.player

import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.ExoPlayer
import com.simplesoftware.browser.webengine.PageVideo
import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import java.io.File
import java.net.InetSocketAddress
import java.util.Collections

/**
 * The built-in player asks for the video as the page did (Referer, User-Agent and cookies), tells streams by their
 * manifests, and follows the commands of its screen: play, pause, seek, speed and repeat.
 */
@RunWith(RobolectricTestRunner::class)
class NativePlayerPlaybackTest {
    private lateinit var player: NativePlayer
    private val requests = Collections.synchronizedList(mutableListOf<Map<String, String>>())
    private lateinit var server: HttpServer

    /** A local file, so the tests do not depend on loading media from the network */
    private fun localVideo(name: String = "video.mp4") =
        PageVideo(File(RuntimeEnvironment.getApplication().cacheDir, name).apply { writeBytes(ByteArray(16)) }.toURI().toString(),
            PageVideo.Kind.FILE)

    private fun serverVideo(pageUrl: String? = null, userAgent: String? = null) =
        PageVideo("http://127.0.0.1:" + server.address.port + "/v.mp4", PageVideo.Kind.FILE, pageUrl = pageUrl, userAgent = userAgent)

    private val exo: ExoPlayer get() = player.exoPlayer as ExoPlayer

    @Before
    fun setUp() {
        player = NativePlayer(RuntimeEnvironment.getApplication())
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            requests += ex.requestHeaders.entries.associate { it.key.lowercase() to it.value.joinToString(",") }
            val body = ByteArray(16)
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.start()
    }

    @After
    fun tearDown() {
        player.release()
        server.stop(0)
    }

    /** Waits until the local server got a request (the loading runs on its own thread) */
    private fun awaitRequest(): Map<String, String> {
        val end = System.currentTimeMillis() + 10_000
        while (requests.isEmpty() && System.currentTimeMillis() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
        assertTrue("the player did not request the video", requests.isNotEmpty())
        return requests.first()
    }

    @Test
    fun streamsAreToldByTheirManifestsAndFilesByTheServer() {
        assertEquals(MimeTypes.APPLICATION_M3U8, NativePlayer.mimeType(PageVideo.Kind.HLS))
        assertEquals(MimeTypes.APPLICATION_MPD, NativePlayer.mimeType(PageVideo.Kind.DASH))
        assertNull(NativePlayer.mimeType(PageVideo.Kind.FILE))
    }

    @Test
    fun sameOriginVideoIsRequestedWithTheRefererTheUserAgentAndTheCookiesOfThePage() {
        val origin = "http://127.0.0.1:" + server.address.port
        player.open(
            serverVideo(pageUrl = "$origin/watch#t=10", userAgent = "SimpleBrowserTest/1.0"),
            cookies = { "sid=42; theme=dark" },
        )
        val headers = awaitRequest()
        assertEquals("$origin/watch", headers["referer"])
        assertEquals("SimpleBrowserTest/1.0", headers["user-agent"])
        assertEquals("sid=42; theme=dark", headers["cookie"])
    }

    @Test
    fun crossOriginHttpsPageToHttpVideoOmitsRefererAndCookies() {
        player.open(
            serverVideo(pageUrl = "https://example.com/watch", userAgent = "SimpleBrowserTest/1.0"),
            cookies = { "sid=42; theme=dark" },
        )
        val headers = awaitRequest()
        assertNull(headers["referer"])
        assertEquals("SimpleBrowserTest/1.0", headers["user-agent"])
        assertNull(headers["cookie"])
    }

    @Test
    fun crossOriginHttpPageToHttpVideoSendsOriginOnlyRefererAndNoCookies() {
        player.open(
            serverVideo(pageUrl = "http://other.example/watch?secret=1#frag", userAgent = "SimpleBrowserTest/1.0"),
            cookies = { "sid=42" },
        )
        val headers = awaitRequest()
        assertEquals("http://other.example/", headers["referer"])
        assertEquals("SimpleBrowserTest/1.0", headers["user-agent"])
        assertNull(headers["cookie"])
    }

    @Test
    fun blankHeadersOfThePageAreNotSent() {
        player.open(serverVideo(pageUrl = " ", userAgent = ""), cookies = { "" })
        val headers = awaitRequest()
        assertFalse(headers.containsKey("referer"))
        assertFalse(headers.containsKey("cookie"))
        //without the User-Agent of the engine, the one of the player stays
        assertTrue(headers["user-agent"] != "")
    }

    @Test
    fun thePlayerAsksTheSurfaceForTheFrameRateUnlessTheAppSwitchesTheDisplayItself() {
        player.open(localVideo(), cookies = null)
        assertEquals(C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_ONLY_IF_SEAMLESS, exo.videoChangeFrameRateStrategy)
        player.open(localVideo("other.mp4"), cookies = null, ownFrameRate = true)
        assertEquals(C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF, exo.videoChangeFrameRateStrategy)
    }

    @Test
    fun openStartsPlayingFromTheStartPosition() {
        assertNull(player.state.value)
        player.open(localVideo(), cookies = null, startPosition = 2.5)
        assertTrue(exo.playWhenReady)
        assertEquals(2500, exo.currentPosition)
        val state = player.state.value!!
        assertEquals(localVideo().url, state.video.url)
        assertTrue(state.media.playing)
        assertTrue(state.media.fullscreen)
    }

    @Test
    fun aNegativeStartPositionStartsAtTheBeginning() {
        player.open(localVideo(), cookies = null, startPosition = -4.0)
        assertEquals(0, exo.currentPosition)
    }

    @Test
    fun togglePausesAndPlaysAgain() {
        player.open(localVideo(), cookies = null)
        player.togglePlayback()
        assertFalse(exo.playWhenReady)
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(player.state.value!!.media.playing)
        player.togglePlayback()
        assertTrue(exo.playWhenReady)
        player.pause()
        assertFalse(exo.playWhenReady)
    }

    @Test
    fun seeksMoveToThePositionAndStayInsideTheVideo() {
        player.open(localVideo(), cookies = null)
        player.seekTo(3.0)
        assertEquals(3000, exo.currentPosition)
        player.seekBy(1.5)
        assertEquals(4500, exo.currentPosition)
        player.seekBy(-10.0)
        assertEquals(0, exo.currentPosition)
        player.seekTo(-2.0)
        assertEquals(0, exo.currentPosition)
    }

    @Test
    fun speedIsKeptForTheNextVideoAndRepeatUntilTheNextVideo() {
        player.open(localVideo(), cookies = null)
        assertEquals(1f, player.speed)
        assertFalse(player.looping)
        player.setSpeed(1.5f)
        player.looping = true
        assertEquals(1.5f, player.speed)
        assertTrue(player.looping)
        player.looping = false
        assertFalse(player.looping)
        player.looping = true
        //the next video starts at the speed chosen last, and without repeat
        val first = player.exoPlayer
        player.open(localVideo("other.mp4"), cookies = null)
        assertNotSame(first, player.exoPlayer)
        assertEquals(1.5f, player.speed)
        assertFalse(player.looping)
    }

    @Test
    fun releaseClosesTheVideoAndCommandsDoNothingAfterwards() {
        player.open(localVideo(), cookies = null)
        player.release()
        assertNull(player.state.value)
        assertNull(player.exoPlayer)
        player.togglePlayback()
        player.seekTo(3.0)
        player.seekBy(3.0)
        player.setSpeed(2f)
        player.looping = true
        player.pause()
        assertNull(player.state.value)
        assertEquals(1f, player.speed)
        assertFalse(player.looping)
        assertNull(player.trackSelection)
    }

    @Test
    fun commandsBeforeAnyVideoDoNothing() {
        player.togglePlayback()
        player.seekTo(1.0)
        player.release()
        assertNull(player.state.value)
    }
}
