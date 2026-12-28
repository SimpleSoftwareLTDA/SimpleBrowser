package com.simplesoftware.browser.model.dao

import androidx.room.*
import com.simplesoftware.browser.model.TabEntity

@Dao
interface TabsDao {
    @Query("SELECT * FROM tabs WHERE incognito=:incognito ORDER BY position ASC")
    suspend fun getAll(incognito: Boolean = false): List<TabEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(item: TabEntity): Long

    @Update
    suspend fun update(item: TabEntity)

    @Query("DELETE FROM tabs WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("DELETE FROM tabs WHERE incognito = :incognito")
    suspend fun deleteAll(incognito: Boolean = false)

    @Query("UPDATE tabs SET selected = 0 WHERE incognito = :incognito AND id != :exceptId AND selected = 1")
    suspend fun unselectOthers(incognito: Boolean = false, exceptId: Long)

    /**
     * Inserts (id 0) or updates the tab; a selected tab unselects the others without touching rows
     * when it is already the sole selected tab.
     * @return the id of the tab
     */
    @Transaction
    suspend fun save(tab: TabEntity): Long {
        if (tab.selected) {
            unselectOthers(tab.incognito, tab.id)
        }
        return if (tab.id != 0L) {
            update(tab)
            tab.id
        } else {
            insert(tab)
        }
    }

    @Query("UPDATE tabs SET position = :position WHERE id = :id")
    suspend fun updatePosition(position: Int, id: Long)

    /** @param positions positions by tab ids */
    @Transaction
    suspend fun updatePositions(positions: Map<Long, Int>) {
        positions.forEach { (id, position) -> updatePosition(position, id) }
    }
}
