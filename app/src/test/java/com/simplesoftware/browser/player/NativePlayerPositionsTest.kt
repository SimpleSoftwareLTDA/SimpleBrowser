package com.simplesoftware.browser.player

import android.content.Context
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
