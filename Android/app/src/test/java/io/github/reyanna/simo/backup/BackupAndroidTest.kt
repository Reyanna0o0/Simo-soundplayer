package io.github.reyanna.simo.backup

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import io.github.reyanna.simo.data.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29, 36], application = Application::class, shadows = [DirectorySyncLinuxShadow::class])
class BackupAndroidTest {
    @Test fun realDatabaseSchemaMatchesPackagedMigrationsAndRejectsExtraTrigger() = runBlocking<Unit> {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val repository = SimoRepository(context)
        try {
            repository.awaitReady()
            val candidate = File(context.cacheDir, "candidate.db")
            repository.readDomain { db ->
                db.rawQuery("PRAGMA wal_checkpoint(FULL)", null).use { assertTrue(it.moveToFirst()); assertEquals(0, it.getInt(0)) }
                repository.databaseFile.copyTo(candidate)
            }
            val beforeValidation = candidate.readBytes()
            val siblings = candidate.parentFile!!.listFiles()!!.map { it.name }.toSet()
            BackupDatabase.validate(context, candidate, LIBRARY_SCHEMA_VERSION)
            assertArrayEquals(beforeValidation, candidate.readBytes())
            assertEquals(siblings, candidate.parentFile!!.listFiles()!!.map { it.name }.toSet())
            SQLiteDatabase.openDatabase(candidate.path, null, SQLiteDatabase.OPEN_READWRITE).use {
                it.execSQL("CREATE TRIGGER unexpected AFTER UPDATE ON work BEGIN DELETE FROM work; END")
            }
            assertThrows(IllegalArgumentException::class.java) { BackupDatabase.validate(context, candidate, LIBRARY_SCHEMA_VERSION) }
        } finally { repository.close() }
    }

    @Test fun exportPrepareAndColdStartRestorePreserveAssetsAndOriginalRollbackCopy() = runBlocking<Unit> {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val repository = SimoRepository(context)
        try {
            repository.awaitReady()
            repository.setPreference("backup-smoke", "archived")
            val source = repository.saveSource(LibrarySource(name = "外部来源"))
            val workId = repository.importWork(WorkRecord(title = "备份作品",sourceId = source),
                listOf(TrackRecord(fileName = "external.wav",filePath = "/old.wav",fileType = "wav")))
            val ref = repository.tracks(workId).single().mediaRef
            val cover = SubtitleCoverProfile(inheritedCrop = SubtitleCoverCrop(2f,.2f,-.3f))
            repository.saveWorkWithCallProfile(repository.work(workId)!!,CallProfile(),cover)
            repository.saveIndividualFileLink(repository.individualFileLinkSnapshot(workId,ref),"content://external/audio","external.wav")
            val asset = File(repository.assetsDirectory, "notes/example.txt").apply { parentFile!!.mkdirs(); writeText("archived asset") }
            val archive = File(context.cacheDir, "smoke.simobackup")
            val manager = AndroidBackupManager(context, repository)
            manager.export(Uri.fromFile(archive))
            repository.setPreference("backup-smoke", "current")
            asset.writeText("current asset")
            val prepared = manager.prepareRestore(Uri.fromFile(archive))
            manager.scheduleRestore(prepared)
            repository.close()
            val result = AndroidBackupManager.applyPendingBeforeDatabaseOpen(context)
            assertTrue(result.orEmpty(), result.orEmpty().startsWith("整库恢复完成"))
            assertFalse(File(context.noBackupFilesDir, "library-restore/pending.json").exists())
            assertEquals("archived asset", asset.readText())
            assertEquals("current asset", File(context.noBackupFilesDir, "library-restore/rollback-${prepared.token}/WorkAssets/notes/example.txt").readText())
            SimoRepository(context).use { restored ->
                restored.awaitReady()
                assertEquals("archived", restored.preferences()["backup-smoke"])
                assertEquals(cover,restored.subtitleCover(workId))
                assertEquals("content://external/audio",restored.queueItems(listOf(ref)).single().uri)
            }
        } finally { repository.close() }
    }
    @Test fun preparedRestoreCanBeCancelledWithoutChangingTheLiveLibrary() = runBlocking<Unit> {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val repository = SimoRepository(context)
        try {
            repository.awaitReady()
            repository.setPreference("cancel-restore", "archived")
            val archive = File(context.cacheDir, "cancel.simobackup")
            val manager = AndroidBackupManager(context, repository)
            manager.export(Uri.fromFile(archive))
            repository.setPreference("cancel-restore", "current")
            val prepared = manager.prepareRestore(Uri.fromFile(archive))
            manager.scheduleRestore(prepared)
            assertTrue(AndroidBackupManager.canCancelPendingRestoreBeforeStart(context))
            AndroidBackupManager.cancelPendingRestoreBeforeStart(context)
            assertFalse(AndroidBackupManager.canCancelPendingRestoreBeforeStart(context))
            assertFalse(File(context.noBackupFilesDir, "library-restore/prepared-${prepared.token}").exists())
            assertEquals("current", repository.preferences()["cancel-restore"])
            assertNull(AndroidBackupManager.applyPendingBeforeDatabaseOpen(context))
        } finally { repository.close() }
    }

    @Test fun interruptedSwapCannotBeCancelledAsIfItHadNotStarted() = runBlocking<Unit> {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val state = File(context.noBackupFilesDir, "library-restore").apply { mkdirs() }
        val token = java.util.UUID.randomUUID().toString()
        val marker = File(state, "pending.json")
        marker.writeText(org.json.JSONObject().put("token", token).put("phase", "installing").toString())
        val before = marker.readBytes()
        assertFalse(AndroidBackupManager.canCancelPendingRestoreBeforeStart(context))
        assertNotNull(runCatching { AndroidBackupManager.cancelPendingRestoreBeforeStart(context) }.exceptionOrNull())
        assertArrayEquals(before, marker.readBytes())
        marker.writeText(org.json.JSONObject().put("token", token).put("phase", "prepared").toString())
        File(state, "rollback-$token").mkdirs()
        assertFalse(AndroidBackupManager.canCancelPendingRestoreBeforeStart(context))
    }

}
