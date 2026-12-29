package com.simplesoftware.browser.data

import androidx.room.withTransaction
import com.simplesoftware.browser.singleton.AppDatabase
import com.simplesoftware.browser.sync.SyncKeyStore

/**
 * Repositories of one database: the app and the UI get the stored data only through them.
 */
class DataRepositories(val database: AppDatabase) {
    val hostConfigs = HostConfigRepository(database.hostsDao())
    val tabs = TabsRepository(database.tabsDao())
    val history = HistoryRepository(database.historyDao())
    val favorites = FavoritesRepository(database.favoritesDao()) { block -> database.withTransaction(block) }
    val downloads = DownloadsRepository(database.downloadDao())
    val pairedDevices = PairedDevicesRepository(database.pairedDevicesDao()) { SyncKeyStore.instance }
}
