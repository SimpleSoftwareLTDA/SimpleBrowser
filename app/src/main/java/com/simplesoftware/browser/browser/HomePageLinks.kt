package com.simplesoftware.browser.browser

import android.util.Log
import com.simplesoftware.browser.Config
import com.simplesoftware.browser.data.FavoritesRepository
import com.simplesoftware.browser.data.HistoryRepository
import com.simplesoftware.browser.model.FavoriteItem
import com.simplesoftware.browser.model.HomePageLink
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Links shown on the native built-in home screen: bookmarks, latest or most visited history items.
 * The bookmarks are those of the Home page folder, in its order, with no fixed tile count limit.
 */
class HomePageLinks(
    private val config: Config,
    private val history: HistoryRepository,
    private val favorites: FavoritesRepository
) {
    companion object {
        private const val TAG = "HomePageLinks"
        private const val HISTORY_LINKS_LIMIT = 8

        private val DEFAULT_BOOKMARKS = listOf(
            "Reddit - Dive into anything" to "https://www.reddit.com",
            "My Tuner" to "https://mytuner-radio.com/",
            "Mises Institute" to "https://mises.org",
            "X" to "https://x.com",
            "YouTube" to "https://www.youtube.com",
            "Medium" to "https://medium.com",
        )
    }

    private val _links = MutableStateFlow<List<HomePageLink>>(emptyList())
    val links: StateFlow<List<HomePageLink>> = _links.asStateFlow()

    suspend fun load() {
        Log.d(TAG, "load")
        if (config.homePageMode != Config.HomePageMode.HOME_PAGE) {
            _links.value = emptyList()
            return
        }
        when (config.homePageLinksMode) {
            Config.HomePageLinksMode.MOST_VISITED -> {
                _links.value = history.mostVisited()
                    .map { HomePageLink.fromHistoryItem(it) }
            }
            Config.HomePageLinksMode.LATEST_HISTORY -> {
                _links.value = history.last(HISTORY_LINKS_LIMIT)
                    .map { HomePageLink.fromHistoryItem(it) }
            }
            Config.HomePageLinksMode.BOOKMARKS -> {
                val bookmarks = favorites.homePageBookmarks()
                if (bookmarks.isEmpty() && !config.initialBookmarksSuggestionsLoaded) {
                    val suggestions = initialBookmarksSuggestions()
                    for (s in suggestions) {
                        favorites.save(s)
                    }
                    config.initialBookmarksSuggestionsLoaded = true
                    _links.value = suggestions.mapIndexed { i, item -> HomePageLink.fromBookmarkItem(item, i) }
                } else {
                    _links.value = bookmarks.mapIndexed { i, item -> HomePageLink.fromBookmarkItem(item, i) }
                }
            }
        }
    }

    /** The links that follow the removed one move up a place */
    suspend fun remove(link: HomePageLink) {
        _links.update { it - link }
        link.favoriteId?.let {
            favorites.delete(it)
        }
        load()
    }

    /** Moves a home page bookmark by [offset] places in the Home page folder. */
    suspend fun move(link: HomePageLink, offset: Int): Boolean {
        val id = link.favoriteId ?: return false
        val item = favorites.get(id) ?: return false
        if (!favorites.move(item, offset)) return false
        load()
        return true
    }

    /**
     * Saves the bookmark edited (or created, if its id is 0: it goes after the others) by the user and
     * updates the links.
     */
    suspend fun onBookmarkEdited(item: FavoriteItem) {
        if (item.id == 0L) {
            item.homePageBookmark = true
            item.order = favorites.nextHomePageOrder()
        }
        favorites.save(item)
        load()
    }

    private fun initialBookmarksSuggestions(): List<FavoriteItem> =
        DEFAULT_BOOKMARKS.mapIndexed { index, (title, url) ->
            FavoriteItem().apply {
                this.title = title
                this.url = url
                this.order = index
                this.homePageBookmark = true
            }
        }
}
