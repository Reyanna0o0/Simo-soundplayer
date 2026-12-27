package io.github.reyanna.simo.backup

import io.github.reyanna.simo.data.LIBRARY_SCHEMA_VERSION

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import org.json.JSONArray
import java.io.File
import java.util.UUID

internal object BackupDatabase {
    fun validate(context: Context, file: File, declaredVersion: Int) {
        // Even a read-only SQLite connection may create WAL/SHM sidecars for a WAL
        // database. Validate a disposable copy so the staged archive remains byte
        // identical for the mandatory second checksum check on cold start.
        val directory = File(context.cacheDir, "backup-validation-${UUID.randomUUID()}")
        check(directory.mkdirs()) { "无法建立备份校验目录。" }
        try {
            require(directory.usableSpace > file.length() + 16L * 1024 * 1024) { "空间不足，无法校验备份数据库。" }
            val candidate = File(directory, "candidate.db")
            file.copyTo(candidate)
            SQLiteDatabase.openDatabase(candidate.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            require(db.version in 1..LIBRARY_SCHEMA_VERSION && db.version == declaredVersion) { "备份数据库版本不受支持。" }
            SQLiteDatabase.create(null).use { reference ->
                for (version in 1..db.version) {
                    val statements = JSONArray(context.assets.open("database/migration-${version.toString().padStart(2, '0')}.json").bufferedReader().use { it.readText() })
                    for (index in 0 until statements.length()) reference.execSQL(statements.getString(index))
                }
                requireBackupSchema(snapshot(reference), snapshot(db))
            }
            db.rawQuery("PRAGMA integrity_check", null).use { require(it.moveToFirst() && it.getString(0) == "ok" && !it.moveToNext()) { "备份数据库损坏。" } }
            db.rawQuery("PRAGMA foreign_key_check", null).use { require(!it.moveToFirst()) { "备份数据库引用不完整。" } }
            }
        } finally { directory.deleteRecursively() }
    }

    private fun snapshot(db: SQLiteDatabase): Set<SchemaObject> = buildSet {
        db.rawQuery("SELECT type,name,tbl_name,sql FROM sqlite_master WHERE NOT (type='table' AND name IN ('sqlite_sequence','android_metadata')) AND NOT (type='index' AND name LIKE 'sqlite_autoindex_%' AND sql IS NULL)", null).use { cursor ->
            while (cursor.moveToNext()) {
                require(!cursor.isNull(3)) { "备份数据库结构不完整。" }
                add(SchemaObject(cursor.getString(0), cursor.getString(1), cursor.getString(2), schemaSqlTokens(cursor.getString(3))))
            }
        }
    }
}
