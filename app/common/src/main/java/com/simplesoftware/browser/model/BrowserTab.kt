package com.simplesoftware.browser.model

import android.graphics.Bitmap
import com.simplesoftware.browser.webengine.WebEngine
import com.simplesoftware.browser.webengine.WebEngineFactory


/**
 * A browser tab in memory: its engine, thumbnail and page state. [toEntity] gives what is kept in the database.
 * Not a data class: a tab is identified by the object, not by its (changing) fields.
 * Read and changed on the main thread only.
 */
class BrowserTab(var id: Long = 0,
                 var url: String = "",
                 var title: String = "",
                 var selected: Boolean = false,
                 var thumbnailHash: String? = null,
                 var incognito: Boolean = false,
                 var position: Int = 0,
                 var wvStateFileName: String? = null) {
    companion object {
        val TAG: String = BrowserTab::class.java.simpleName

        fun fromEntity(entity: TabEntity) = BrowserTab(entity.id, entity.url, entity.title, entity.selected,
            entity.thumbnailHash, entity.incognito, entity.position, entity.wvStateFileName)
    }

    fun toEntity() = TabEntity(id, url, title, selected, thumbnailHash, incognito, position, wvStateFileName)

    /** The picture of the page; the file is written when the tab is saved */
    var thumbnail: Bitmap? = null
    /** [thumbnail] was updated and is not saved yet */
    private var thumbnailChanged = false
    var savedState: Any? = null
    /**
     * The url of the page the tab shows: [url] once its page started (or was restored), null before its first
     * page. [url] is already the next one while a navigation starts, and a navigation that becomes a download
     * gives it back (not kept: a restored tab shows its [url])
     */
    var pageUrl: String? = null
    private val webEngineHolder = lazy { WebEngineFactory.createWebEngine(this) }
    /** Created on the first access (usually when the tab is shown for the first time) */
    val webEngine: WebEngine get() = webEngineHolder.value
    val isWebEngineCreated: Boolean get() = webEngineHolder.isInitialized()
    var blockedAds = 0
    var blockedPopups = 0
    /**
     * The host whose certificate was refused on this tab: its pages stay insecure (also after the user
     * went on despite the error) until the user navigates somewhere or the tab shows another host
     */
    var certificateErrorHost: String? = null
    /** A page is loading; known only while the tab is the current one (other tabs' engines report nothing) */
    var loading = false
    /** The user navigated to a web page from the native home screen (Back past the first page returns to it) */
    var homeBehindEngine = false
    /** The user navigated to the native home screen from a live web page (Back returns to that page) */
    var engineBackFromHome = false
    /** The user went Back from a web page to the native home screen (Forward returns to that page) */
    var engineForwardFromHome = false

    fun trimMemory(releaseWebView: Boolean = true, releaseThumbnail: Boolean = true) {
        if (releaseWebView && isWebEngineCreated) {
            webEngine.trimMemory()
        }
        if (releaseWebView) {
            savedState = null
        }
        // Keep an unsaved thumbnail until the pending write takes it
        if (releaseThumbnail && !thumbnailChanged) {
            thumbnail = null
        }
    }

    fun onPause() {
        if (isWebEngineCreated) {
            webEngine.let {
                savedState = it.saveState()
            }
        }
    }

    fun updateThumbnail(thumbnail: Bitmap) {
        this.thumbnail = thumbnail
        thumbnailChanged = true
    }

    /**
     * @return the thumbnail to save if it was updated since the last call
     */
    fun takeChangedThumbnail(): Bitmap? {
        if (!thumbnailChanged) return null
        thumbnailChanged = false
        return thumbnail
    }
}
