package com.juice.data

import androidx.room.Entity

/** What became of one occurrence of a coach's Routine: [done], or missed (skipped or let pass). */
@Entity(tableName = "coach_log", primaryKeys = ["itemId", "day"])
data class CoachLogEntity(
    val itemId: String,
    /** The epoch day the occurrence was due. */
    val day: Long,
    val characterId: String,
    val done: Boolean,
    /** When it was ticked, skipped or found missed. */
    val atMillis: Long,
)
