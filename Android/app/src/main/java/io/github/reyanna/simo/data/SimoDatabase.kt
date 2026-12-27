package io.github.reyanna.simo.data

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray

internal const val LIBRARY_SCHEMA_VERSION = 30

/** Mirrors iOS schema 1..30 with Android 10 compatible conflict clauses, split using sqlite3.complete_statement at generation time.
 * A CREATE TRIGGER is one array entry including all of its internal semicolons.
 * This database has no automatic fallback that destroys existing data.
 */
internal class SimoDatabase(private val context: Context) : SQLiteOpenHelper(context, "hibiki.db", null, LIBRARY_SCHEMA_VERSION) {
    init { setWriteAheadLoggingEnabled(true) }
    override fun onConfigure(db: SQLiteDatabase) { db.setForeignKeyConstraintsEnabled(true) }
    override fun onCreate(db: SQLiteDatabase) = migrate(db, 0, LIBRARY_SCHEMA_VERSION)
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = migrate(db, oldVersion, newVersion)
    override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        throw SimoDataException("资料库版本较新，请使用兼容版本。")
    }
    private fun migrate(db: SQLiteDatabase, from: Int, to: Int) {
        require(from >= 0 && to <= LIBRARY_SCHEMA_VERSION)
        for (version in (from + 1)..to) {
            val file = "database/migration-${version.toString().padStart(2, '0')}.json"
            val statements = JSONArray(context.assets.open(file).bufferedReader().use { it.readText() })
            for (index in 0 until statements.length()) db.execSQL(statements.getString(index))
        }
    }
}

internal fun Cursor.text(name: String): String? = getColumnIndex(name).let { if (it < 0 || isNull(it)) null else getString(it) }
internal fun Cursor.long(name: String): Long? = getColumnIndex(name).let { if (it < 0 || isNull(it)) null else getLong(it) }
internal fun Cursor.bool(name: String) = long(name) == 1L
internal fun <T> SQLiteDatabase.rows(sql: String, args: List<Any?> = emptyList(), map: (Cursor) -> T): List<T> =
    rawQuery(sql, args.map { it?.toString() ?: "" }.toTypedArray()).use { cursor ->
        buildList { while (cursor.moveToNext()) add(map(cursor)) }
    }
internal fun SQLiteDatabase.scalar(sql: String, vararg args: Any?): Long? =
    rawQuery(sql, args.map { it?.toString() ?: "" }.toTypedArray()).use { if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else null }
