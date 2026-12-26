package com.simplesoftware.browser.player

import android.os.Looper
import androidx.media3.common.PlaybackException
import androidx.media3.exoplayer.ExoPlayer
import com.simplesoftware.browser.webengine.PageVideo
import java.io.File
import java.net.ServerSocket
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/**
 * After an error that a new attempt can fix, the built-in player prepares the video again after 2 s, 4 s and 8 s,
 * hides the error meanwhile, and gives up after the third attempt; other errors show at once. The timers of a
 * video that is released or replaced do nothing.
 */
@RunWith(RobolectricTestRunner::class)
class NativePlayerRetryTest {
    private lateinit var player: NativePlayer
    /** A port that nothing listens on: connecting to it fails as a network error */
    private var closedPort = 0

    private val exo: ExoPlayer get() = player.exoPlayer as ExoPlayer
    private val mainLooper get() = shadowOf(Looper.getMainLooper())

    private fun unreachableVideo() = PageVideo("http://127.0.0.1:$closedPort/v.mp4", PageVideo.Kind.FILE)

    /** A file that does not exist: the error (file not found) is not one a new attempt can fix */
    private fun missingVideo() =
        PageVideo(File(RuntimeEnvironment.getApplication().cacheDir, "missing-retry.mp4").toURI().toString(), PageVideo.Kind.FILE)

    private fun localVideo() =
        PageVideo(File(RuntimeEnvironment.getApplication().cacheDir, "retry.mp4").apply { writeBytes(ByteArray(16)) }.toURI().toString(),
            PageVideo.Kind.FILE)

    @Before
    fun setUp() {
        player = NativePlayer(RuntimeEnvironment.getApplication())
        closedPort = ServerSocket(0).use { it.localPort }
    }

    @After
    fun tearDown() {
        player.release()
    }

    private fun idle() = mainLooper.idle()

    private companion object {
        /** Step of the simulated clock in [awaitPlayerError] and [awaitPreparedAgain] */
        const val POLL_STEP_MS = 50L
    }

    private fun advance(ms: Long) {
        mainLooper.idleFor(Duration.ofMillis(ms))
        idle()
    }

    /** Waits until the player reports an error of its own (the loading runs on its own thread) */
    private fun awaitPlayerError() {
        val end = System.currentTimeMillis() + 20_000
        while (exo.playerError == null && System.currentTimeMillis() < end) {
            idle(); mainLooper.idleFor(Duration.ofMillis(50))
            Thread.sleep(20)
        }
        assertNotNull("the player did not fail", exo.playerError)
        idle()
    }

    /** Waits until the attempt prepared the video again, which clears the error of the player */
    private fun awaitPreparedAgain() {
        val end = System.currentTimeMillis() + 20_000
        while (exo.playerError != null && System.currentTimeMillis() < end) {
            idle(); mainLooper.idleFor(Duration.ofMillis(50))
            Thread.sleep(20)
        }
        assertNull("the player was not prepared again", exo.playerError)
    }

    /** Opens a video the player can not connect to, and waits for the first network error */
    private fun openFailingVideo(startPosition: Double = 0.0) {
        player.open(unreachableVideo(), cookies = null, startPosition = startPosition)
        awaitPlayerError()
        assertEquals(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, exo.playerError!!.errorCode)
    }

    @Test
    fun aTransientErrorWaitsTwoSecondsThenPreparesTheVideoAgain() {
        openFailingVideo()
        assertTrue(player.isRetryPending)
        assertEquals(1, player.retryAttempts)
        //the screen shows the buffering, not the error, while the attempt waits
        assertNull(player.state.value!!.error)
        assertTrue(player.state.value!!.buffering)
        //awaitPlayerError can move the clock up to one polling step (50 ms) past the error
        advance(1_999 - POLL_STEP_MS)
        assertTrue(player.isRetryPending)
        assertNotNull(exo.playerError)
        advance(POLL_STEP_MS + 1)
        assertFalse(player.isRetryPending)
        awaitPreparedAgain()
    }

    @Test
    fun attemptsWaitTwoFourAndEightSecondsAndTheFourthErrorIsShown() {
        openFailingVideo()
        listOf(2_000L, 4_000L, 8_000L).forEachIndexed { index, delay ->
            assertTrue("attempt ${index + 1}", player.isRetryPending)
            assertEquals(index + 1, player.retryAttempts)
            assertNull(player.state.value!!.error)
            //awaitPlayerError can move the clock up to one polling step (50 ms) past the error
            advance(delay - 1 - POLL_STEP_MS)
            assertTrue("attempt ${index + 1} ran early", player.isRetryPending)
            advance(POLL_STEP_MS + 1)
            assertFalse(player.isRetryPending)
            awaitPlayerError()
        }
        assertFalse(player.isRetryPending)
        assertEquals(3, player.retryAttempts)
        assertNotNull(player.state.value!!.error)
        assertEquals(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, player.state.value!!.error!!.errorCode)
    }

    @Test
    fun aVideoOnDemandGoesOnFromWhereItStopped() {
        openFailingVideo(startPosition = 30.0)
        assertEquals(30_000, exo.currentPosition)
        advance(2_000)
        assertEquals(30_000, exo.currentPosition)
    }

    @Test
    fun aPlayerBehindTheLiveWindowGoesBackToTheLiveEdge() {
        openFailingVideo(startPosition = 30.0)
        assertEquals(30_000, exo.currentPosition)
        //the player fell behind the window of its live stream: the next attempt starts at the live edge
        player.onPlaybackError(PlaybackException("behind", null, PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW))
        assertTrue(player.isRetryPending)
        assertEquals(2, player.retryAttempts)
        advance(4_000)
        assertFalse(player.isRetryPending)
        assertEquals(0, exo.currentPosition)
    }

    /** Lets the three attempts run, so the next transient error is shown */
    private fun useAllAttempts() {
        openFailingVideo()
        for (delay in listOf(2_000L, 4_000L, 8_000L)) {
            assertTrue(player.isRetryPending)
            advance(delay)
            awaitPlayerError()
        }
        assertEquals(3, player.retryAttempts)
        assertNotNull(player.state.value!!.error)
    }

    private fun networkError() = PlaybackException("network", null, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED)

    @Test
    fun tenSecondsOfPlaybackGiveAllTheAttemptsAgain() {
        useAllAttempts()
        player.onPlayingChanged(true)
        advance(10_000)
        assertEquals(0, player.retryAttempts)
        player.onPlaybackError(networkError())
        assertTrue(player.isRetryPending)
        assertEquals(1, player.retryAttempts)
    }

    @Test
    fun playbackShorterThanTenSecondsKeepsTheAttemptsUsed() {
        useAllAttempts()
        player.onPlayingChanged(true)
        advance(6_000)
        //buffering or a pause stops the playback before 10 s: the time played does not count
        player.onPlayingChanged(false)
        advance(10_000)
        player.onPlayingChanged(true)
        advance(6_000)
        assertEquals(3, player.retryAttempts)
        player.onPlaybackError(networkError())
        assertFalse(player.isRetryPending)
    }

    @Test
    fun releaseCancelsTheStablePlaybackTimer() {
        openFailingVideo()
        player.onPlayingChanged(true)
        player.release()
        advance(20_000)
        assertNull(player.state.value)
        player.onPlayingChanged(true)
        advance(20_000)
        assertEquals(0, player.retryAttempts)
    }

    @Test
    fun aMissingVideoShowsTheErrorAtOnce() {
        player.open(missingVideo(), cookies = null)
        awaitPlayerError()
        assertEquals(PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND, exo.playerError!!.errorCode)
        assertFalse(player.isRetryPending)
        assertEquals(0, player.retryAttempts)
        assertNotNull(player.state.value!!.error)
    }

    @Test
    fun aDecoderErrorShowsTheErrorAtOnce() {
        player.open(localVideo(), cookies = null)
        idle()
        player.onPlaybackError(PlaybackException("decoder", null, PlaybackException.ERROR_CODE_DECODING_FAILED))
        assertFalse(player.isRetryPending)
        assertEquals(0, player.retryAttempts)
    }

    @Test
    fun releaseCancelsThePendingAttempt() {
        openFailingVideo()
        assertTrue(player.isRetryPending)
        player.release()
        assertFalse(player.isRetryPending)
        advance(10_000)
        assertNull(player.state.value)
        assertNull(player.exoPlayer)
        assertEquals(0, player.retryAttempts)
    }

    @Test
    fun aNewVideoCancelsThePendingAttemptAndGetsAllTheAttempts() {
        openFailingVideo()
        assertTrue(player.isRetryPending)
        player.open(missingVideo(), cookies = null)
        assertFalse(player.isRetryPending)
        assertEquals(0, player.retryAttempts)
        awaitPlayerError()
        advance(10_000)
        assertFalse(player.isRetryPending)
        assertNotNull(player.state.value!!.error)
    }

    @Test
    fun okWhileAnAttemptWaitsTriesAgainAtOnce() {
        openFailingVideo()
        assertTrue(player.isRetryPending)
        player.togglePlayback()
        assertFalse(player.isRetryPending)
        assertTrue(exo.playWhenReady)
        awaitPreparedAgain()
    }

    @Test
    fun okWhileAnAttemptWaitsPlaysAVideoThatFailedWhilePaused() {
        player.open(unreachableVideo(), cookies = null, playWhenReady = false)
        awaitPlayerError()
        assertTrue(player.isRetryPending)
        assertFalse(exo.playWhenReady)
        player.togglePlayback()
        assertFalse(player.isRetryPending)
        assertTrue(exo.playWhenReady)
    }

    @Test
    fun aSeekWhileAnAttemptWaitsIsKept() {
        openFailingVideo(startPosition = 30.0)
        assertTrue(player.isRetryPending)
        player.seekTo(10.0)
        assertEquals(10_000, exo.currentPosition)
        player.togglePlayback()
        assertEquals(10_000, exo.currentPosition)
    }

    @Test
    fun errorsOnAPlayerWithoutVideoDoNothing() {
        player.onPlaybackError(PlaybackException("network", null, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED))
        assertFalse(player.isRetryPending)
    }
}
