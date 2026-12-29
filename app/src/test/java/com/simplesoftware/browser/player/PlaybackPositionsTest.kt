package com.simplesoftware.browser.player

import android.content.Context
import com.simplesoftware.browser.webengine.PageVideo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** The saved positions of the built-in player: the key of a video, what is saved, forgotten and resumed, and the cap */
@RunWith(RobolectricTestRunner::class)
class PlaybackPositionsTest {
    private lateinit var positions: PlaybackPositions

    private fun video(
        url: String = "https://cdn.example.net/v/abc.mp4",
        title: String? = "Episode 1",
        pageUrl: String? = "https://www.example.com/watch/1",
        duration: Double? = null,
    ) = PageVideo(url, PageVideo.Kind.FILE, title = title, pageUrl = pageUrl, duration = duration)

    @Before
    fun setUp() {
        val prefs = RuntimeEnvironment.getApplication().getSharedPreferences(PlaybackPositions.PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        positions = PlaybackPositions(prefs)
    }

    // Keys

    @Test
    fun keyIsTheHostOfThePageTheFrameTheTitleAndThePathOfTheVideo() {
        assertEquals(
            "host-title:www.example.com|https://www.example.com/watch/1|Episode 1|https://cdn.example.net/v/abc.mp4",
            PlaybackPositions.keyOf(video()),
        )
        //the query of the stream may change (signed CDN addresses), the key does not; nor does the fragment
        assertEquals(PlaybackPositions.keyOf(video()), PlaybackPositions.keyOf(video(url = "https://cdn.example.net/v/abc.mp4?sig=2&e=3")))
        assertEquals(PlaybackPositions.keyOf(video()), PlaybackPositions.keyOf(video(url = "https://cdn.example.net/v/abc.mp4#t=10")))
        //the fragment of the frame does not count
        assertEquals(PlaybackPositions.keyOf(video()), PlaybackPositions.keyOf(video(pageUrl = "https://www.example.com/watch/1#comments")))
        //the host is case-insensitive, the title is trimmed
        assertEquals(PlaybackPositions.keyOf(video()), PlaybackPositions.keyOf(video(title = " Episode 1 ", pageUrl = "https://WWW.Example.com/watch/1")))
    }

    @Test
    fun videosOfTheSameFrameOrWithTheSameTitleHaveDifferentKeys() {
        //two videos of the same frame share its title
        assertTrue(PlaybackPositions.keyOf(video()) != PlaybackPositions.keyOf(video(url = "https://cdn.example.net/v/other.mp4")))
        //two pages of the same host with the same title, and the same path of the video
        assertTrue(PlaybackPositions.keyOf(video()) != PlaybackPositions.keyOf(video(pageUrl = "https://www.example.com/watch/2")))
    }

    @Test
    fun keyUsesTheHostOfTheVideoWithoutAPage() {
        assertEquals("host-title:cdn.example.net||Episode 1|https://cdn.example.net/v/abc.mp4", PlaybackPositions.keyOf(video(pageUrl = null)))
    }

    @Test
    fun keyFallsBackToThePageAddressWhenTheTitleIsBlank() {
        assertEquals("page:https://www.example.com/watch/1", PlaybackPositions.keyOf(video(title = null)))
        assertEquals("page:https://www.example.com/watch/1", PlaybackPositions.keyOf(video(title = "  ")))
    }

    @Test
    fun keyFallsBackToTheVideoAddressWhenTheTitleOrTheHostIsMissing() {
        assertEquals("media:file:///sdcard/movie.mp4", PlaybackPositions.keyOf(video(url = "file:///sdcard/movie.mp4", title = null, pageUrl = null)))
        //no host at all (a local file) and no page: the address of the video, even with a title
        assertEquals("media:file:///sdcard/movie.mp4", PlaybackPositions.keyOf(video(url = "file:///sdcard/movie.mp4", pageUrl = null)))
        //a host without a title and without a page
        assertEquals("media:https://cdn.example.net/v/abc.mp4", PlaybackPositions.keyOf(video(title = "", pageUrl = null)))
    }

    @Test
    fun differentVideosHaveDifferentPositions() {
        positions.save(video(title = "Episode 1"), 60_000)
        positions.save(video(title = "Episode 2"), 90_000)
        assertEquals(60_000L, positions.load(video(title = "Episode 1")))
        assertEquals(90_000L, positions.load(video(title = "Episode 2")))
        assertNull(positions.load(video(title = "Episode 3")))
    }

    // Saving and removing

    @Test
    fun savesFromFiveSecondsOn() {
        assertEquals(PlaybackPositions.Update.KEEP, PlaybackPositions.updateFor(0, 600_000, live = false, ended = false))
        assertEquals(PlaybackPositions.Update.KEEP, PlaybackPositions.updateFor(4_999, 600_000, live = false, ended = false))
        assertEquals(PlaybackPositions.Update.SAVE, PlaybackPositions.updateFor(5_000, 600_000, live = false, ended = false))
        assertEquals(PlaybackPositions.Update.SAVE, PlaybackPositions.updateFor(300_000, 600_000, live = false, ended = false))
        //duration not known yet
        assertEquals(PlaybackPositions.Update.SAVE, PlaybackPositions.updateFor(30_000, null, live = false, ended = false))
    }

    @Test
    fun liveStreamsAreNotSaved() {
        assertEquals(PlaybackPositions.Update.KEEP, PlaybackPositions.updateFor(60_000, null, live = true, ended = false))
        assertEquals(PlaybackPositions.Update.KEEP, PlaybackPositions.updateFor(60_000, 600_000, live = true, ended = false))
        assertEquals(PlaybackPositions.Update.KEEP, PlaybackPositions.updateFor(600_000, 600_000, live = true, ended = true))
    }

    @Test
    fun removesThePositionFromNinetyFivePercentOn() {
        assertEquals(PlaybackPositions.Update.SAVE, PlaybackPositions.updateFor(569_999, 600_000, live = false, ended = false))
        assertEquals(PlaybackPositions.Update.REMOVE, PlaybackPositions.updateFor(570_000, 600_000, live = false, ended = false))
        assertEquals(PlaybackPositions.Update.REMOVE, PlaybackPositions.updateFor(599_000, 600_000, live = false, ended = false))
    }

    @Test
    fun removesThePositionWhenPlaybackEnds() {
        assertEquals(PlaybackPositions.Update.REMOVE, PlaybackPositions.updateFor(20_000, 600_000, live = false, ended = true))
        assertEquals(PlaybackPositions.Update.REMOVE, PlaybackPositions.updateFor(1_000, null, live = false, ended = true))
    }

    @Test
    fun removeForgetsThePosition() {
        positions.save(video(), 60_000)
        positions.remove(video())
        assertNull(positions.load(video()))
        assertTrue(positions.recentKeys().isEmpty())
        positions.remove(video())
    }

    // Resume

    @Test
    fun resumesFromTheSavedPosition() {
        assertEquals(60_000L, PlaybackPositions.resumePosition(60_000, 600_000))
        assertEquals(60_000L, PlaybackPositions.resumePosition(60_000, null))
        assertNull(PlaybackPositions.resumePosition(null, 600_000))
    }

    @Test
    fun doesNotResumeBeforeFiveSecondsOrLiveStreams() {
        assertNull(PlaybackPositions.resumePosition(4_000, 600_000))
        assertNull(PlaybackPositions.resumePosition(60_000, null, live = true))
    }

    @Test
    fun doesNotResumeOutsideTheDuration() {
        //past the end
        assertNull(PlaybackPositions.resumePosition(700_000, 600_000))
        assertNull(PlaybackPositions.resumePosition(600_000, 600_000))
        //in the watched part
        assertNull(PlaybackPositions.resumePosition(580_000, 600_000))
        assertEquals(569_000L, PlaybackPositions.resumePosition(569_000, 600_000))
    }

    // Cap

    @Test
    fun keepsOnlyTheVideosUsedLast() {
        val max = PlaybackPositions.MAX_ENTRIES
        for (i in 1..max) positions.save(video(title = "Video $i"), 10_000L + i)
        assertEquals(max, positions.recentKeys().size)
        //using the oldest one again keeps it
        positions.save(video(title = "Video 1"), 20_000)
        positions.save(video(title = "Video ${max + 1}"), 30_000)
        assertEquals(max, positions.recentKeys().size)
        assertEquals(20_000L, positions.load(video(title = "Video 1")))
        assertNull(positions.load(video(title = "Video 2")))
        assertEquals(30_000L, positions.load(video(title = "Video ${max + 1}")))
        for (i in max + 2..max + 50) positions.save(video(title = "Video $i"), 40_000)
        assertEquals(max, positions.recentKeys().size)
        val prefs = RuntimeEnvironment.getApplication().getSharedPreferences(PlaybackPositions.PREFS_NAME, Context.MODE_PRIVATE)
        assertEquals(max + 1, prefs.all.size) //the entries and the list of the recent keys
        assertFalse(positions.recentKeys().contains(PlaybackPositions.keyOf(video(title = "Video 3"))))
    }

    @Test
    fun repeatedSaveForLatestVideoSkipsRecentJsonWrite() {
        val backing = RuntimeEnvironment.getApplication().getSharedPreferences(PlaybackPositions.PREFS_NAME, Context.MODE_PRIVATE)
        val writtenKeys = ArrayList<String>()
        var applyCalls = 0
        val recordingPrefs = object : android.content.SharedPreferences by backing {
            override fun edit(): android.content.SharedPreferences.Editor {
                val realEditor = backing.edit()
                return object : android.content.SharedPreferences.Editor by realEditor {
                    override fun putLong(key: String?, value: Long): android.content.SharedPreferences.Editor {
                        if (key != null) writtenKeys += key
                        realEditor.putLong(key, value)
                        return this
                    }

                    override fun putString(key: String?, value: String?): android.content.SharedPreferences.Editor {
                        if (key != null) writtenKeys += key
                        realEditor.putString(key, value)
                        return this
                    }

                    override fun apply() {
                        applyCalls++
                        realEditor.apply()
                    }
                }
            }
        }
        val recorded = PlaybackPositions(recordingPrefs)
        val v = video(title = "Episode 1")

        recorded.save(v, 10_000)
        assertTrue("recent" in writtenKeys)
        assertEquals(1, applyCalls)
        writtenKeys.clear()
        applyCalls = 0

        recorded.save(v, 15_000)
        assertFalse("recent" in writtenKeys)
        assertEquals(1, applyCalls)
        assertEquals(15_000L, recorded.load(v))
        writtenKeys.clear()
        applyCalls = 0

        recorded.save(v, 15_000)
        assertTrue(writtenKeys.isEmpty())
        assertEquals(0, applyCalls)
    }

    @Test
    fun twoInstancesSharingPrefsDoNotEvictEachOther() {
        val prefs = RuntimeEnvironment.getApplication().getSharedPreferences(PlaybackPositions.PREFS_NAME, Context.MODE_PRIVATE)
        val first = PlaybackPositions(prefs)
        val second = PlaybackPositions(prefs)
        val max = PlaybackPositions.MAX_ENTRIES

        for (i in 1..max) first.save(video(title = "Video $i"), 10_000L + i)

        // Second instance refreshes Video 1 and saves a new video, evicting Video 2.
        second.save(video(title = "Video 1"), 20_000)
        second.save(video(title = "From second"), 30_000)

        // First instance must not overwrite KEY_RECENT or evict Video 1 using stale state.
        first.save(video(title = "From first"), 40_000)

        assertEquals(max, first.recentKeys().size)
        assertEquals(20_000L, first.load(video(title = "Video 1")))
        assertEquals(30_000L, first.load(video(title = "From second")))
        assertEquals(40_000L, first.load(video(title = "From first")))
        assertNull(first.load(video(title = "Video 2")))
        assertNull(first.load(video(title = "Video 3")))
        assertTrue(PlaybackPositions.keyOf(video(title = "From second")) in second.recentKeys())
    }
}
