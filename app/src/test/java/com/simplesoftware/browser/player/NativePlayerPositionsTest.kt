package com.simplesoftware.browser.player

import android.content.Context
import android.os.Looper
import androidx.media3.common.C
import org.junit.Assert.assertNotEquals
import org.robolectric.Shadows.shadowOf
import java.time.Duration
import com.simplesoftware.browser.webengine.PageVideo
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File

/** The built-in player goes on from the position saved for the video, unless it is told where to start */
@RunWith(RobolectricTestRunner::class)
class NativePlayerPositionsTest {
    private lateinit var positions: PlaybackPositions
    private lateinit var player: NativePlayer

    private fun video(name: String = "video.mp4", duration: Double? = null): PageVideo {
        val file = File(RuntimeEnvironment.getApplication().cacheDir, name).apply { writeBytes(ByteArray(16)) }
        return PageVideo(file.toURI().toString(), PageVideo.Kind.FILE, title = name, duration = duration)
    }

    private val exo get() = player.exoPlayer!!

    @Before
    fun setUp() {
        val prefs = RuntimeEnvironment.getApplication().getSharedPreferences(PlaybackPositions.PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        positions = PlaybackPositions(prefs)
        player = NativePlayer(RuntimeEnvironment.getApplication(), positions = positions)
    }

    @After
    fun tearDown() {
        player.release()
    }

    @Test
    fun opensAtTheSavedPosition() {
        positions.save(video(), 42_000)
        player.open(video(), cookies = null)
        assertEquals(42_000, exo.currentPosition)
    }

    @Test
    fun opensAtTheBeginningWithoutASavedPosition() {
        player.open(video(), cookies = null)
        assertEquals(0, exo.currentPosition)
    }

    @Test
    fun aGivenStartPositionWinsOverTheSavedOne() {
        positions.save(video(), 42_000)
        player.open(video(), cookies = null, startPosition = 3.0)
        assertEquals(3_000, exo.currentPosition)
    }

    @Test
    fun resumeSavedFalseStartsAtTheBeginning() {
        positions.save(video(), 42_000)
        player.open(video(), cookies = null, resumeSaved = false)
        assertEquals(0, exo.currentPosition)
    }

    @Test
    fun doesNotResumeASavedPositionOutsideTheKnownDuration() {
        positions.save(video(duration = 30.0), 42_000)
        player.open(video(duration = 30.0), cookies = null)
        assertEquals(0, exo.currentPosition)
    }

    @Test
    fun doesNotResumeASavedPositionInTheWatchedPart() {
        positions.save(video(duration = 100.0), 96_000)
        player.open(video(duration = 100.0), cookies = null)
        assertEquals(0, exo.currentPosition)
    }

    private fun clipBytes(): ByteArray {
        val file = listOf(File("src/test/resources/playback_positions_clip.mp4"), File("app/src/test/resources/playback_positions_clip.mp4"))
            .first { it.isFile }
        return file.readBytes()
    }

    /** A 12 s clip (H.264 and AAC), so the player learns the duration of the video */
    private fun clip(pageDuration: Double? = null): PageVideo {
        val file = File(RuntimeEnvironment.getApplication().cacheDir, "clip.mp4")
        file.writeBytes(clipBytes())
        return PageVideo(file.toURI().toString(), PageVideo.Kind.FILE, title = "clip.mp4", duration = pageDuration)
    }

    /** Waits until the player knows the duration, which is when a restored position is checked again */
    private fun awaitDuration() {
        val end = System.currentTimeMillis() + 15_000
        while (exo.duration == C.TIME_UNSET && exo.playerError == null && System.currentTimeMillis() < end) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
            Thread.sleep(20)
        }
        assertNotEquals("the player did not learn the duration", C.TIME_UNSET, exo.duration)
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun aRestoredPositionInTheWatchedPartStartsAgainWhenTheDurationBecomesKnown() {
        //the page gave no duration: 11.8 s of a 12 s clip is accepted at open, then found in the watched part
        positions.save(clip(), 11_800)
        player.open(clip(), cookies = null)
        assertEquals(11_800, exo.currentPosition)
        awaitDuration()
        assertEquals(0, exo.currentPosition)
        assertNull(positions.load(clip()))
    }

    @Test
    fun aRestoredPositionIsCheckedAgainstTheDurationOfThePlayerNotTheStaleOneOfThePage() {
        //the page says 100 s, the clip lasts 12 s
        positions.save(clip(pageDuration = 100.0), 11_800)
        player.open(clip(pageDuration = 100.0), cookies = null)
        assertEquals(11_800, exo.currentPosition)
        awaitDuration()
        assertEquals(0, exo.currentPosition)
    }

    @Test
    fun aRestoredPositionInsideTheVideoStaysWhenTheDurationBecomesKnown() {
        positions.save(clip(), 6_000)
        player.open(clip(), cookies = null)
        awaitDuration()
        assertEquals(6_000, exo.currentPosition)
        assertEquals(6_000L, positions.load(clip()))
    }

    @Test
    fun releaseBeforeFiveSecondsKeepsTheSavedPosition() {
        positions.save(video(), 42_000)
        player.open(video(), cookies = null, resumeSaved = false)
        player.release()
        assertEquals(42_000L, positions.load(video()))
    }

    @Test
    fun withoutAStoreNothingIsSavedOrResumed() {
        positions.save(video(), 42_000)
        val plain = NativePlayer(RuntimeEnvironment.getApplication(), positions = null)
        try {
            plain.open(video(), cookies = null)
            assertEquals(0, plain.exoPlayer!!.currentPosition)
        } finally {
            plain.release()
        }
        assertEquals(42_000L, positions.load(video()))
        assertNull(positions.load(video("other.mp4")))
    }

}
