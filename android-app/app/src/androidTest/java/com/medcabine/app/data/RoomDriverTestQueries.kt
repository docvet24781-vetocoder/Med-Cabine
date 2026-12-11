package com.medcabine.app.data

import androidx.room.RoomDatabase
import androidx.room.useReaderConnection
import androidx.room.usePrepared
import androidx.sqlite.SQLiteStatement

/**
 * Small test-only query helpers that exercise Room's driver connection APIs.
 * Statements and connections never escape their owning Room callback.
 */
internal suspend fun <T> RoomDatabase.readRows(
    sql: String,
    bind: (SQLiteStatement) -> Unit = {},
    read: (SQLiteStatement) -> T
): List<T> = useReaderConnection { connection ->
    connection.usePrepared(sql) { statement ->
        bind(statement)
        buildList {
            while (statement.step()) add(read(statement))
        }
    }
}

internal suspend fun RoomDatabase.readInt(
    sql: String,
    bind: (SQLiteStatement) -> Unit = {}
): Int = readRows(sql, bind) { it.getInt(0) }.single()

internal suspend fun RoomDatabase.readLong(
    sql: String,
    bind: (SQLiteStatement) -> Unit = {}
): Long = readRows(sql, bind) { it.getLong(0) }.single()

internal suspend fun RoomDatabase.readString(
    sql: String,
    bind: (SQLiteStatement) -> Unit = {}
): String = readRows(sql, bind) { it.getText(0) }.single()

internal suspend fun RoomDatabase.hasRow(
    sql: String,
    bind: (SQLiteStatement) -> Unit = {}
): Boolean = readRows(sql, bind) { true }.isNotEmpty()

internal suspend fun RoomDatabase.assertNoForeignKeyViolations(message: String) {
    check(!hasRow("PRAGMA foreign_key_check")) { message }
}

internal suspend fun RoomDatabase.assertIndexExists(name: String) {
    check(
        hasRow(
            "SELECT name FROM sqlite_master WHERE type = 'index' AND name = ?",
            bind = { it.bindText(1, name) }
        )
    ) { "Expected index $name" }
}
