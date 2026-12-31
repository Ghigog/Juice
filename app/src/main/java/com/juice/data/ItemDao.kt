package com.juice.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface ItemDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(item: ItemEntity)

    @Query("SELECT * FROM items WHERE id = :id")
    suspend fun get(id: String): ItemEntity?

    @Query("SELECT MAX(position) FROM items")
    suspend fun maxPosition(): Int?

    @Query("SELECT MIN(position) FROM items")
    suspend fun minPosition(): Int?

    @Query("UPDATE items SET position = :position WHERE id = :id")
    suspend fun setPosition(id: String, position: Int)

    @Query("SELECT MIN(position) FROM items WHERE categoryId = :categoryId")
    suspend fun minPosition(categoryId: String): Int?

    @Query("UPDATE items SET categoryId = :categoryId, position = :position WHERE id = :id")
    suspend fun setCategory(id: String, categoryId: String, position: Int)

    @Query("SELECT * FROM items WHERE characterId = :characterId ORDER BY starredAtMillis IS NULL, starredAtMillis, position, rowid")
    suspend fun byCharacter(characterId: String): List<ItemEntity>

    @Query("DELETE FROM items WHERE characterId = :characterId")
    suspend fun deleteByCharacter(characterId: String)

    @Query("DELETE FROM items WHERE id = :id")
    suspend fun delete(id: String)

    @Query("SELECT * FROM items WHERE status = 'Active' AND (nextDueOn IS NULL OR nextDueOn <= :todayEpochDay) ORDER BY starredAtMillis IS NULL, starredAtMillis, position, rowid")
    suspend fun active(todayEpochDay: Long): List<ItemEntity>

    @Query("SELECT * FROM items WHERE status = 'Active' AND (nextDueOn IS NULL OR nextDueOn <= :todayEpochDay) ORDER BY starredAtMillis IS NULL, starredAtMillis, position, rowid")
    fun observeActive(todayEpochDay: Long): Flow<List<ItemEntity>>

    @Query("SELECT * FROM items WHERE status = 'Active' AND categoryId = :categoryId AND (nextDueOn IS NULL OR nextDueOn <= :todayEpochDay) ORDER BY starredAtMillis IS NULL, starredAtMillis, position, rowid")
    fun observeActive(todayEpochDay: Long, categoryId: String): Flow<List<ItemEntity>>

    /** Main's cards: its own Active items, and every Routine due by [todayEpochDay] whatever its category. */
    @Query("SELECT * FROM items WHERE status = 'Active' AND (categoryId = :mainId OR cadence IS NOT NULL) AND (nextDueOn IS NULL OR nextDueOn <= :todayEpochDay) ORDER BY starredAtMillis IS NULL, starredAtMillis, position, rowid")
    fun observeMain(todayEpochDay: Long, mainId: String): Flow<List<ItemEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun log(entry: CoachLogEntity)

    /** Logs [entry] unless its occurrence is already there, so a tick is never turned into a miss. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun logIfAbsent(entry: CoachLogEntity)

    @Query("SELECT * FROM coach_log WHERE characterId = :characterId AND atMillis >= :sinceMillis")
    suspend fun coachLog(characterId: String, sinceMillis: Long): List<CoachLogEntity>

    @Query("DELETE FROM coach_log WHERE itemId = :itemId AND day = :day")
    suspend fun unlog(itemId: String, day: Long)

    @Query("DELETE FROM coach_log WHERE characterId = :characterId")
    suspend fun deleteCoachLog(characterId: String)

    @Query("SELECT * FROM items WHERE status = 'Active'")
    suspend fun allActive(): List<ItemEntity>

    @Query("SELECT * FROM items WHERE status = 'Active' AND type = 'List'")
    suspend fun activeLists(): List<ItemEntity>

    @Query("SELECT * FROM items WHERE status = 'Active' AND cadence IS NOT NULL ORDER BY starredAtMillis IS NULL, starredAtMillis, position, rowid")
    suspend fun routines(): List<ItemEntity>

    @Query("SELECT * FROM items WHERE status = 'Active' AND cadence IS NOT NULL ORDER BY starredAtMillis IS NULL, starredAtMillis, position, rowid")
    fun observeRoutines(): Flow<List<ItemEntity>>

    @Query("SELECT * FROM items WHERE status != 'Archived' AND (status = 'Active' OR completedAtMillis >= :sinceMillis) ORDER BY starredAtMillis IS NULL, starredAtMillis, position, rowid")
    suspend fun recapItems(sinceMillis: Long): List<ItemEntity>

    @Query("SELECT * FROM items WHERE status != 'Archived' AND (status = 'Active' OR completedAtMillis >= :sinceMillis) ORDER BY starredAtMillis IS NULL, starredAtMillis, position, rowid")
    fun observeRecapItems(sinceMillis: Long): Flow<List<ItemEntity>>
}
