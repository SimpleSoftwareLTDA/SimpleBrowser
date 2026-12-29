package com.simplesoftware.browser.data

import android.util.LruCache
import com.simplesoftware.browser.model.HostConfig
import com.simplesoftware.browser.model.dao.HostsDao
import com.simplesoftware.browser.webengine.SiteView
import java.util.concurrent.ConcurrentHashMap

/**
 * Settings of hosts: the popup blocking level, the ads blocking, the site view and the favicon file. The looked up
 * configs are kept in memory (also the absence of one), so the main thread reads them without the database.
 * Each setting is written to its own column: one writer does not overwrite another's setting.
 */
class HostConfigRepository(private val dao: HostsDao) {
    /** [config] is null if the host has no config */
    private class Entry(val config: HostConfig?)

    private val cache = LruCache<String, Entry>(CACHE_SIZE)

    /**
     * Ads blocking and site view settings of all hosts that have one. Engines ask for them on their own
     * threads when requests start, before a config of the page's host could be loaded, so all are in memory.
     */
    private val adBlockSettings = ConcurrentHashMap<String, Boolean>()
    private val siteViewSettings = ConcurrentHashMap<String, SiteView>()
    @Volatile
    private var siteSettingsLoaded = false

    /**
     * The config if it was looked up already; null if it was not or the host has none.
     */
    fun cached(host: String): HostConfig? = cache.get(host)?.config

    /** True when [host] has already been looked up (including a cached absence). */
    fun isCached(host: String): Boolean = cache.get(host) != null

    suspend fun find(host: String): HostConfig? {
        cache.get(host)?.let { return it.config }
        return reload(host)
    }

    suspend fun setPopupBlockLevel(host: String, level: Int?) {
        val insertedId = dao.setPopupBlockLevel(host, level)
        updateCache(host, insertedId) { it.popupBlockLevel = level }
    }

    suspend fun setFavicon(host: String, fileName: String?) {
        val insertedId = dao.setFavicon(host, fileName)
        updateCache(host, insertedId) { it.favicon = fileName }
    }

    /** Loads [adBlockSetting]s and [siteViewSetting]s in a single query, once */
    suspend fun loadSiteSettings() {
        if (siteSettingsLoaded) return
        //settings changed while loading are newer
        dao.siteSettings().forEach { setting ->
            setting.adblock?.let { adBlockSettings.putIfAbsent(setting.hostName, it) }
            //a view of a newer version is no setting
            setting.siteView?.let(SiteView::ofCode)?.let { siteViewSettings.putIfAbsent(setting.hostName, it) }
        }
        siteSettingsLoaded = true
    }

    /**
     * The ads blocking setting of the host; null if it has none (or [loadSiteSettings] was not done yet).
     * Can be called from any thread.
     */
    fun adBlockSetting(host: String): Boolean? = adBlockSettings[host]

    /**
     * Sets the ads blocking of the host, null to follow the global setting. [adBlockSetting] gives
     * the new value right away, before the write is done.
     */
    suspend fun setAdBlock(host: String, adblock: Boolean?) {
        if (adblock == null) adBlockSettings.remove(host) else adBlockSettings[host] = adblock
        val insertedId = dao.setAdBlock(host, adblock)
        updateCache(host, insertedId) { it.adblock = adblock }
    }

    /**
     * The site view setting of the host; null if it has none (or [loadSiteSettings] was not done yet).
     * Can be called from any thread.
     */
    fun siteViewSetting(host: String): SiteView? = siteViewSettings[host]

    /**
     * Sets the site view of the host, null to follow the default. [siteViewSetting] gives the new value
     * right away, before the write is done.
     */
    suspend fun setSiteView(host: String, siteView: SiteView?) {
        if (siteView == null) siteViewSettings.remove(host) else siteViewSettings[host] = siteView
        val code = siteView?.code
        val insertedId = dao.setSiteView(host, code)
        updateCache(host, insertedId) { it.siteView = code }
    }

    private suspend fun updateCache(host: String, insertedId: Long, apply: (HostConfig) -> Unit) {
        val existing = cache.get(host)?.config
        when {
            existing != null -> {
                cache.put(host, Entry(copyConfig(existing).also(apply)))
            }
            insertedId != -1L -> {
                val created = HostConfig(host).also {
                    it.id = insertedId
                    apply(it)
                }
                cache.put(host, Entry(created))
            }
            else -> {
                // Row already existed outside our cache (e.g. written by another session/repository).
                reload(host)
            }
        }
    }

    private fun copyConfig(source: HostConfig): HostConfig = HostConfig(source.hostName).also {
        it.id = source.id
        it.popupBlockLevel = source.popupBlockLevel
        it.favicon = source.favicon
        it.adblock = source.adblock
        it.siteView = source.siteView
    }

    private suspend fun reload(host: String): HostConfig? {
        val config = dao.findByHostName(host)
        cache.put(host, Entry(config))
        return config
    }

    companion object {
        private const val CACHE_SIZE = 500
    }
}
