package com.juice.data

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/** How a task, or one occurrence of a Routine, ended: ticked, crossed by the person, or its due day passed. */
enum class TaskOutcome { Ticked, Crossed, Missed }

/**
 * One line of the history of tasks: a finished one-off, or one occurrence of a Routine. It copies the names as they were,
 * so renaming or deleting the task, its category or its coach later leaves the history as it is.
 */
@Entity(tableName = "task_history", indices = [Index(value = ["itemId", "occurrenceDay"], unique = true)])
data class TaskHistoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val itemId: String,
    /** The epoch day a Routine's occurrence was due; null for a one-off, which has one line at most. */
    val occurrenceDay: Long?,
    val title: String,
    /** The item's type, e.g. "Task" or "Routine". */
    val type: String,
    val categoryId: String,
    val categoryName: String,
    /** The coach the task belongs to; null for the player's own. */
    val characterId: String?,
    /** When the task was made; null for rows from before it was recorded. */
    val createdAtMillis: Long?,
    val deadlineMillis: Long?,
    /** A [TaskOutcome] name. */
    val status: String,
    /** When it was ticked or crossed; null when missed, or crossed before this was recorded. */
    val finishedAtMillis: Long?,
    /** When this line was written. */
    val loggedAtMillis: Long,
) {
    val ticked: Boolean get() = status == TaskOutcome.Ticked.name
}
