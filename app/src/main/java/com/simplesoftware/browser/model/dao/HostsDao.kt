package com.simplesoftware.browser.model.dao

import androidx.room.*
import com.simplesoftware.browser.model.HostConfig

/**
 * Each setting has its own update, so writers of different settings do not overwrite each other.
 */
@Dao
interface HostsDao {
    /** The ads blocking setting of a host that has one */
    data class AdBlockSetting(
        @ColumnInfo(name = "host_name") val hostName: String,
        val adblock: Boolean
    )

    /** The site view setting of a host that has one */
    data class SiteViewSetting(
        @ColumnInfo(name = "host_name") val hostName: String,
        /** [com.simplesoftware.browser.webengine.SiteView.code] */
        @ColumnInfo(name = "desktop_view") val siteView: Int
    )

    /** Both ads blocking and site view settings of a host that has either */
    data class SiteSetting(
        @ColumnInfo(name = "host_name") val hostName: String,
        val adblock: Boolean?,
        /** [com.simplesoftware.browser.webengine.SiteView.code] */
        @ColumnInfo(name = "desktop_view") val siteView: Int?
    )

    @Query("SELECT * FROM hosts WHERE host_name = :name")
    suspend fun findByHostName(name: String): HostConfig?

    @Query("SELECT host_name, adblock, desktop_view FROM hosts WHERE adblock IS NOT NULL OR desktop_view IS NOT NULL")
    suspend fun siteSettings(): List<SiteSetting>

    @Query("SELECT host_name, adblock FROM hosts WHERE adblock IS NOT NULL")
    suspend fun adBlockSettings(): List<AdBlockSetting>

    @Query("SELECT host_name, desktop_view FROM hosts WHERE desktop_view IS NOT NULL")
    suspend fun siteViewSettings(): List<SiteViewSetting>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfAbsent(item: HostConfig): Long

    @Query("UPDATE hosts SET popup_block_level = :level WHERE host_name = :host")
    suspend fun updatePopupBlockLevel(host: String, level: Int?)

    @Query("UPDATE hosts SET favicon = :favicon WHERE host_name = :host")
    suspend fun updateFavicon(host: String, favicon: String?)

    @Query("UPDATE hosts SET adblock = :adblock WHERE host_name = :host")
    suspend fun updateAdBlock(host: String, adblock: Boolean?)

    @Query("UPDATE hosts SET desktop_view = :siteView WHERE host_name = :host")
    suspend fun updateSiteView(host: String, siteView: Int?)

    @Transaction
    suspend fun setPopupBlockLevel(host: String, level: Int?): Long {
        val insertedId = insertIfAbsent(HostConfig(host))
        updatePopupBlockLevel(host, level)
        return insertedId
    }

    @Transaction
    suspend fun setFavicon(host: String, favicon: String?): Long {
        val insertedId = insertIfAbsent(HostConfig(host))
        updateFavicon(host, favicon)
        return insertedId
    }

    @Transaction
    suspend fun setAdBlock(host: String, adblock: Boolean?): Long {
        val insertedId = insertIfAbsent(HostConfig(host))
        updateAdBlock(host, adblock)
        return insertedId
    }

    @Transaction
    suspend fun setSiteView(host: String, siteView: Int?): Long {
        val insertedId = insertIfAbsent(HostConfig(host))
        updateSiteView(host, siteView)
        return insertedId
    }
}
