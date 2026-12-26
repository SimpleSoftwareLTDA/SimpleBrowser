package com.simplesoftware.browser.player

import com.simplesoftware.browser.AppContext
import com.simplesoftware.browser.Config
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

/**
 * The built-in player keeps the playback speed the user chose and starts the next video at it, and falls back to
 * the normal speed when the kept value is missing or not one of the speeds of the menu.
 */
@RunWith(RobolectricTestRunner::class)
class NativePlayerSpeedPreferenceTest {
    private lateinit var player: NativePlayer
    private val config: Config get() = AppContext.provideConfig()

    private fun localVideo(name: String) =
        PageVideo(File(RuntimeEnvironment.getApplication().cacheDir, name).apply { writeBytes(ByteArray(16)) }.toURI().toString(),
            PageVideo.Kind.FILE)

    @Before
    fun setUp() {
        config.playerPlaybackSpeed = null
        player = NativePlayer(RuntimeEnvironment.getApplication())
    }

    @After
    fun tearDown() {
        player.release()
        config.playerPlaybackSpeed = null
    }

    @Test
    fun withoutAChoiceAVideoStartsAtTheNormalSpeed() {
        assertNull(config.playerPlaybackSpeed)
        player.open(localVideo("a.mp4"), cookies = null)
        assertEquals(1f, player.speed)
    }

    @Test
    fun theChosenSpeedIsKept() {
        player.open(localVideo("a.mp4"), cookies = null)
        player.setSpeed(1.5f)
        assertEquals(1.5f, player.speed)
        assertEquals(1.5f, config.playerPlaybackSpeed)
        player.setSpeed(0.75f)
        assertEquals(0.75f, config.playerPlaybackSpeed)
    }

    @Test
    fun theNextVideoStartsAtTheChosenSpeed() {
        player.open(localVideo("a.mp4"), cookies = null)
        player.setSpeed(2f)
        player.open(localVideo("b.mp4"), cookies = null)
        assertEquals(2f, player.speed)
        player.release()
        //a new player, as after the player screen was closed, reads the same choice
        player = NativePlayer(RuntimeEnvironment.getApplication())
        player.open(localVideo("c.mp4"), cookies = null)
        assertEquals(2f, player.speed)
    }

    @Test
    fun goingBackToTheNormalSpeedIsKeptToo() {
        player.open(localVideo("a.mp4"), cookies = null)
        player.setSpeed(1.25f)
        player.setSpeed(1f)
        player.open(localVideo("b.mp4"), cookies = null)
        assertEquals(1f, player.speed)
    }

    @Test
    fun aSpeedOutsideTheMenuIsNotKept() {
        player.open(localVideo("a.mp4"), cookies = null)
        player.setSpeed(1.5f)
        player.setSpeed(3f)
        assertEquals(3f, player.speed)
        assertEquals(1.5f, config.playerPlaybackSpeed)
    }

    @Test
    fun restoringTheSpeedOfASuspendedVideoDoesNotChangeTheKeptSpeed() {
        player.open(localVideo("a.mp4"), cookies = null)
        player.setSpeed(1.5f)
        //as PlayerScreenView restores a video suspended at the normal speed
        player.restoreSpeed(1f)
        assertEquals(1f, player.speed)
        assertEquals(1.5f, config.playerPlaybackSpeed)
        player.open(localVideo("b.mp4"), cookies = null)
        assertEquals(1.5f, player.speed)
    }

    @Test
    fun aSpeedChosenWithoutAnOpenVideoIsNotKept() {
        player.setSpeed(2f)
        assertNull(config.playerPlaybackSpeed)
    }

    @Test
    fun anInvalidKeptSpeedFallsBackToTheNormalSpeed() {
        for (invalid in listOf(0f, 3f, -1f, 1.1f, Float.NaN, Float.POSITIVE_INFINITY)) {
            config.playerPlaybackSpeed = invalid
            player.open(localVideo("a.mp4"), cookies = null)
            assertEquals("kept $invalid", 1f, player.speed)
        }
    }

    @Test
    fun aKeptValueOfAnotherTypeFallsBackToTheNormalSpeed() {
        config.prefs.edit().putString(Config.PLAYER_PLAYBACK_SPEED_KEY, "fast").commit()
        assertNull(config.playerPlaybackSpeed)
        player.open(localVideo("a.mp4"), cookies = null)
        assertEquals(1f, player.speed)
    }

    @Test
    fun everySpeedOfTheMenuIsKeptAndRestored() {
        for (speed in PlayerTracks.SPEEDS) {
            player.open(localVideo("a.mp4"), cookies = null)
            player.setSpeed(speed)
            player.open(localVideo("b.mp4"), cookies = null)
            assertEquals(speed, player.speed)
        }
    }

    @Test
    fun supportedSpeedKeepsTheSpeedsOfTheMenuOnly() {
        for (speed in PlayerTracks.SPEEDS) assertEquals(speed, PlayerTracks.supportedSpeed(speed))
        assertEquals(1f, PlayerTracks.supportedSpeed(null))
        assertEquals(1f, PlayerTracks.supportedSpeed(4f))
        assertEquals(1f, PlayerTracks.supportedSpeed(Float.NaN))
    }
}
