package com.simplesoftware.browser.model

data class HomePageLink(
    val title: String,
    val url: String,
    val favoriteId: Long? = null,
    val order: Int? = null,
    val description: String? = null
) {
    val stableKey: String
        get() = favoriteId?.let { "fav:$it" } ?: "url:$url"

    companion object {
        fun fromHistoryItem(item: HistoryItem): HomePageLink =
            HomePageLink(title = item.title, url = item.url)

        /** @param order the place of the link on the home page */
        fun fromBookmarkItem(item: FavoriteItem, order: Int = item.order): HomePageLink =
            HomePageLink(
                title = item.title ?: "",
                url = item.url ?: "",
                favoriteId = item.id,
                order = order,
                description = item.description
            )
    }
}