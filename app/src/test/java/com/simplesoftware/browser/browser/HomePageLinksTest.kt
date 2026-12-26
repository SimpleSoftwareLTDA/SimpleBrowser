package com.simplesoftware.browser.browser

import androidx.room.Room
import com.simplesoftware.browser.AppContext
import com.simplesoftware.browser.Config
import com.simplesoftware.browser.SimpleBrowser
import com.simplesoftware.browser.model.FavoriteItem
import com.simplesoftware.browser.model.HistoryItem
import com.simplesoftware.browser.singleton.AppDatabase
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.util.Date

@RunWith(RobolectricTestRunner::class)
class HomePageLinksTest {
    private lateinit var db: AppDatabase
    private val config get() = AppContext.provideConfig()
    private lateinit var links: HomePageLinks

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), AppDatabase::class.java)
            .allowMainThreadQueries().build()
        AppDatabase.setInstanceForTests(db)
        links = HomePageLinks(config, SimpleBrowser.container.data.history, SimpleBrowser.container.data.favorites)
    }

    @After
    fun tearDown() {
        AppDatabase.setInstanceForTests(null)
        db.close()
    }

    private fun bookmark(title: String, order: Int, validUntil: Date? = null) = FavoriteItem().apply {
        this.title = title
        url = "https://$title.com/"
        this.order = order
        homePageBookmark = true
        this.validUntil = validUntil
    }

    private fun visit(url: String, time: Long) = runBlocking {
        db.historyDao().insert(HistoryItem().apply { this.url = url; title = url; this.time = time })
    }

    @Test
    fun firstStartSuggestsBookmarks() = runBlocking {
        links.load()
        assertEquals(6, links.links.value.size)
        assertTrue(config.initialBookmarksSuggestionsLoaded)
        assertEquals(6, db.favoritesDao().getHomePageBookmarks().size)
        assertEquals((0 until 6).toList(), links.links.value.map { it.order })
    }

    @Test
    fun suggestionsAreNotRepeatedAfterTheUserRemovedThem() = runBlocking {
        config.initialBookmarksSuggestionsLoaded = true
        links.load()
        assertTrue(links.links.value.isEmpty())
    }

    @Test
    fun savedBookmarksAreLoaded() = runBlocking {
        db.favoritesDao().insert(bookmark("a", 0))
        db.favoritesDao().insert(bookmark("b", 1))
        links.load()
        assertEquals(listOf("https://a.com/", "https://b.com/"), links.links.value.map { it.url })
    }

    @Test
    fun latestHistoryIsLoaded() = runBlocking {
        config.homePageLinksMode = Config.HomePageLinksMode.LATEST_HISTORY
        visit("https://old.com/", 1)
        visit("https://new.com/", 2)
        links.load()
        assertEquals(listOf("https://new.com/", "https://old.com/"), links.links.value.map { it.url })
    }

    @Test
    fun nothingIsLoadedForOtherHomePagesAndOldLinksAreCleared() = runBlocking {
        links.load()
        assertTrue(links.links.value.isNotEmpty())
        config.homePageMode = Config.HomePageMode.SEARCH_ENGINE
        links.load()
        assertTrue(links.links.value.isEmpty())
    }

    @Test
    fun nothingIsLoadedInitiallyForOtherHomePages() = runBlocking {
        config.homePageMode = Config.HomePageMode.SEARCH_ENGINE
        links.load()
        assertTrue(links.links.value.isEmpty())
        assertFalse(config.initialBookmarksSuggestionsLoaded)
    }

    @Test
    fun editedAndNewBookmarksUpdateTheLinks() = runBlocking {
        val a = bookmark("a", 0)
        a.id = db.favoritesDao().insert(a)
        links.load()

        a.title = "renamed"
        links.onBookmarkEdited(a)
        assertEquals(listOf("renamed"), links.links.value.map { it.title })
        assertEquals("renamed", db.favoritesDao().getById(a.id)!!.title)

        val b = bookmark("b", 1)
        links.onBookmarkEdited(b)
        assertTrue(b.id != 0L)
        assertEquals(listOf("renamed", "b"), links.links.value.map { it.title })
    }

    @Test
    fun linksTakeThePlacesOfTheFolderOrder() = runBlocking {
        db.favoritesDao().insert(bookmark("a", 0))
        //a gap left by an empty tile of older versions
        db.favoritesDao().insert(bookmark("c", 5))
        links.load()
        assertEquals(listOf(0, 1), links.links.value.map { it.order })

        //a new bookmark goes after the others
        links.onBookmarkEdited(FavoriteItem().apply { title = "new"; url = "https://new.com/" })
        assertEquals(listOf("a", "c", "new"), links.links.value.map { it.title })
        assertEquals(listOf(0, 1, 2), links.links.value.map { it.order })

        links.remove(links.links.value[0])
        assertEquals(listOf("c", "new"), links.links.value.map { it.title })
        assertEquals(listOf(0, 1), links.links.value.map { it.order })
    }

    @Test
    fun removedLinkDeletesItsBookmark() = runBlocking {
        db.favoritesDao().insert(bookmark("a", 0))
        db.favoritesDao().insert(bookmark("b", 1))
        links.load()
        links.remove(links.links.value[0])
        assertEquals(listOf("https://b.com/"), links.links.value.map { it.url })
        assertEquals(listOf("https://b.com/"), db.favoritesDao().getHomePageBookmarks().map { it.url })
    }

    @Test
    fun moveReordersHomePageBookmarks() = runBlocking {
        db.favoritesDao().insert(bookmark("a", 0))
        db.favoritesDao().insert(bookmark("b", 1))
        db.favoritesDao().insert(bookmark("c", 2))
        links.load()

        assertTrue(links.move(links.links.value[0], 1))
        assertEquals(listOf("b", "a", "c"), links.links.value.map { it.title })
        assertFalse(links.move(links.links.value[0], -1))
        assertFalse(links.move(links.links.value[2], 1))
    }

    @Test
    fun defaultSuggestionsDoNotUseExternalFaviconUrls() = runBlocking {
        links.load()
        assertEquals(6, links.links.value.size)
        assertTrue(links.links.value.all { it.favoriteId != null })
        assertTrue(db.favoritesDao().getHomePageBookmarks().all { it.favicon == null })
    }
}
