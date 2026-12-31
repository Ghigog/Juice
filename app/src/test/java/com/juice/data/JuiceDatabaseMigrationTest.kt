package com.juice.data

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
class JuiceDatabaseMigrationTest {
    private val clock = Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC)
    private var helper: SupportSQLiteOpenHelper? = null

    @After
    fun tearDown() {
        helper?.close()
    }

    /** An in-memory items table with [columns] and the rows [rows] as (id, type, title, status). */
    private fun database(columns: String, vararg rows: List<String>): SupportSQLiteDatabase {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val created = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context).name(null)
                .callback(object : SupportSQLiteOpenHelper.Callback(1) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL("CREATE TABLE items ($columns)")
                        rows.forEach { db.execSQL("INSERT INTO items (id, type, title, status) VALUES (?, ?, ?, ?)", it.toTypedArray()) }
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                }).build(),
        )
        helper = created
        return created.writableDatabase
    }

    private fun SupportSQLiteDatabase.column(sql: String): List<String?> =
        query(sql).use { c ->
            buildList { while (c.moveToNext()) add(if (c.isNull(0)) null else c.getString(0)) }
        }

    private val base = "id TEXT NOT NULL PRIMARY KEY, type TEXT NOT NULL, title TEXT NOT NULL, deadlineMillis INTEGER, status TEXT NOT NULL"
    private val task = listOf("a", "Task", "A", "Active")

    @Test
    fun addEditedFieldsDefaultsToEmpty() {
        val db = database("$base, parentId TEXT", task)
        JuiceDatabase.addEditedFields.migrate(db)
        assertEquals(listOf<String?>(""), db.column("SELECT editedFields FROM items"))
    }

    @Test
    fun addCompletionConditionStartsNull() {
        val db = database("$base, parentId TEXT, editedFields TEXT NOT NULL DEFAULT ''", task)
        JuiceDatabase.addCompletionCondition.migrate(db)
        assertEquals(listOf<String?>(null), db.column("SELECT completionCondition FROM items"))
    }

    @Test
    fun addPositionNumbersRowsInInsertionOrder() {
        val db = database(
            "id TEXT NOT NULL, type TEXT NOT NULL, title TEXT NOT NULL, deadlineMillis INTEGER, status TEXT NOT NULL, PRIMARY KEY(id)",
            task, listOf("b", "Task", "B", "Active"),
        )
        JuiceDatabase.addPosition.migrate(db)
        assertEquals(listOf<String?>("a", "b"), db.column("SELECT id FROM items ORDER BY position"))
        assertEquals(listOf<String?>("1", "2"), db.column("SELECT position FROM items ORDER BY position"))
    }

    @Test
    fun addCategoriesPutsEveryCardInMainWithItsPositionAndCreatesOnlyMain() {
        val db = database(
            "$base, position INTEGER NOT NULL DEFAULT 0",
            task, listOf("b", "Task", "B", "Active"), listOf("c", "Task", "C", "Active"),
        )
        db.execSQL("UPDATE items SET position = CASE id WHEN 'c' THEN 1 WHEN 'a' THEN 2 ELSE 3 END")
        JuiceDatabase.addCategories.migrate(db)
        assertEquals(listOf<String?>("main"), db.column("SELECT id FROM categories"))
        assertEquals(listOf<String?>("Main"), db.column("SELECT name FROM categories"))
        assertEquals(listOf<String?>("main", "main", "main"), db.column("SELECT categoryId FROM items"))
        assertEquals(listOf<String?>("c", "a", "b"), db.column("SELECT id FROM items ORDER BY position"))
    }

    @Test
    fun addCategoryColourKeepsCategoriesAndStartsNull() {
        val db = database("$base, position INTEGER NOT NULL DEFAULT 0", task)
        JuiceDatabase.addCategories.migrate(db)
        db.execSQL("INSERT INTO categories (id, name, position) VALUES ('g', 'Games', 1)")
        JuiceDatabase.addCategoryColour.migrate(db)
        assertEquals(listOf<String?>("main", "g"), db.column("SELECT id FROM categories ORDER BY position"))
        assertEquals(listOf<String?>(null, null), db.column("SELECT colour FROM categories ORDER BY position"))
        assertEquals(listOf<String?>("a"), db.column("SELECT id FROM items"))
    }

    @Test
    fun addTimesAndCharacterIdAddsAllThreeColumnsAndStampsCompletedRows() {
        val db = database("$base", task, listOf("c", "Task", "C", "Completed"))
        JuiceDatabase.addTimesAndCharacterId(clock).migrate(db)
        assertEquals(listOf<String?>(null, null), db.column("SELECT characterId FROM items ORDER BY id"))
        val stamp = clock.millis().toString()
        assertEquals(listOf<String?>(null, stamp), db.column("SELECT completedAtMillis FROM items ORDER BY id"))
        assertEquals(listOf<String?>(null, stamp), db.column("SELECT createdAtMillis FROM items ORDER BY id"))
    }

    @Test
    fun addTaskHistoryTakesInFinishedOneOffsOnly() {
        val db = database(
            "$base, cadence TEXT, createdAtMillis INTEGER, completedAtMillis INTEGER, characterId TEXT",
            task, listOf("t", "Task", "Bank", "Completed"), listOf("x", "Task", "Gym", "Archived"),
            listOf("r", "Routine", "Run", "Completed"), listOf("meet-jim", "Task", "Meet Jim", "Completed"),
            listOf("own", "Task", "Buy shoes", "Completed"), listOf("creator", "Task", "Summon", "Archived"),
        )
        JuiceDatabase.addCategories.migrate(db)
        db.execSQL("INSERT INTO categories (id, name, position) VALUES ('g', 'Games', 1)")
        db.execSQL("UPDATE items SET completedAtMillis = 20, createdAtMillis = 10, categoryId = 'g' WHERE id = 't'")
        db.execSQL("UPDATE items SET completedAtMillis = 30 WHERE id = 'own'")
        db.execSQL("UPDATE items SET cadence = 'MON' WHERE id = 'r'")
        db.execSQL("UPDATE items SET characterId = 'jim' WHERE id IN ('meet-jim', 'own')")
        JuiceDatabase.addTaskHistory(clock).migrate(db)
        assertEquals(
            listOf<String?>("x Gym Main Crossed - -", "t Bank Games Ticked 10 20", "own Buy shoes Main Ticked - 30"),
            db.column(
                "SELECT itemId || ' ' || title || ' ' || categoryName || ' ' || status || ' ' || COALESCE(createdAtMillis, '-') || ' ' || " +
                    "COALESCE(finishedAtMillis, '-') FROM task_history ORDER BY id",
            ),
        )
        assertEquals(7, db.column("SELECT id FROM items").size)
    }
}
