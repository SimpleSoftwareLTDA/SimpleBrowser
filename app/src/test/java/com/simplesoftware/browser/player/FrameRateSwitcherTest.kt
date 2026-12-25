package com.simplesoftware.browser.player

import android.view.Display
import androidx.appcompat.app.AppCompatActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.shadows.ShadowDisplayManager

/**
 * The display of the activity follows the frame rate of the video ([DisplayModeMatcher]), goes back to the system
 * while the activity is paused, and goes back when the player closes.
 */
@RunWith(RobolectricTestRunner::class)
class FrameRateSwitcherTest {
    private lateinit var controller: ActivityController<AppCompatActivity>
    private lateinit var activity: AppCompatActivity
    private lateinit var switcher: FrameRateSwitcher

    /** The constructor of Display.Mode is hidden from the SDK, so it is built by reflection */
    private fun mode(id: Int, width: Int, height: Int, refreshRate: Float): Display.Mode =
        Display.Mode::class.java.getDeclaredConstructor(Int::class.java, Int::class.java, Int::class.java, Float::class.java)
            .apply { isAccessible = true }.newInstance(id, width, height, refreshRate)

    @Before
    fun setUp() {
        controller = Robolectric.buildActivity(AppCompatActivity::class.java).setup()
        activity = controller.get()
        //the display starts in mode 0 (1920x1080 at 60 Hz); 720p at 24 Hz must not be taken for it
        @Suppress("DEPRECATION") val display = activity.windowManager.defaultDisplay
        ShadowDisplayManager.setSupportedModes(display.displayId,
            mode(0, 1920, 1080, 60f), mode(2, 1920, 1080, 24f), mode(3, 1920, 1080, 50f), mode(4, 1280, 720, 24f))
        switcher = FrameRateSwitcher(activity)
    }

    @After
    fun tearDown() {
        controller.close()
    }

    /** The mode the window asks for; 0 leaves it to the system */
    private val preferred: Int get() = activity.window.attributes.preferredDisplayModeId

    @Test
    fun filmsSwitchTo24HzAndVideosOf25FpsTo50Hz() {
        assertEquals(0, preferred)
        switcher.request(24f)
        assertEquals(2, preferred)
        switcher.request(25f)
        assertEquals(3, preferred)
    }

    @Test
    fun aRateTheCurrentModeFitsKeepsTheSystemMode() {
        switcher.request(24f)
        assertEquals(2, preferred)
        switcher.request(60f)
        assertEquals(0, preferred)
    }

    @Test
    fun unknownOrInvalidRatesKeepTheSystemMode() {
        for (fps in listOf(null, 0f, -1f, Float.NaN, 15.5f)) {
            switcher.request(24f)
            assertEquals(2, preferred)
            switcher.request(fps)
            assertEquals("fps " + fps, 0, preferred)
        }
    }

    @Test
    fun theSameRateAgainDoesNotAskAgain() {
        switcher.request(24f)
        assertEquals(2, preferred)
        //the window changed its mode by itself; the same rate is not a new request
        activity.window.attributes = activity.window.attributes.apply { preferredDisplayModeId = 0 }
        switcher.request(24f)
        assertEquals(0, preferred)
    }

    @Test
    fun pauseGivesTheModeBackAndResumeTakesItAgain() {
        switcher.request(24f)
        switcher.pause()
        assertEquals(0, preferred)
        switcher.resume()
        assertEquals(2, preferred)
    }

    @Test
    fun aRateAskedWhilePausedWaitsForResume() {
        switcher.pause()
        switcher.request(25f)
        assertEquals(0, preferred)
        switcher.resume()
        assertEquals(3, preferred)
    }

    @Test
    fun restoreGivesTheModeBackAndForgetsTheVideo() {
        switcher.request(24f)
        assertEquals(2, preferred)
        switcher.restore()
        assertEquals(0, preferred)
        //nothing to take again: the video is gone
        switcher.pause()
        switcher.resume()
        assertEquals(0, preferred)
    }
}
