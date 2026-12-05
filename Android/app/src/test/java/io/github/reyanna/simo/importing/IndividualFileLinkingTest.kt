package io.github.reyanna.simo.importing

import android.app.Application
import android.content.*
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.test.core.app.ApplicationProvider
import io.github.reyanna.simo.data.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import java.io.File
import java.io.FileNotFoundException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29],application = Application::class)
class IndividualFileLinkingTest {
    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private val uri = Uri.parse("content://individual-link/first.wav")
    private fun provider(): FixtureProvider = FixtureProvider(File(app.cacheDir,"external.wav").apply { writeBytes(byteArrayOf(1,2,3)) }).also {
        it.attachInfo(app,ProviderInfo().apply { authority = "individual-link" })
        ShadowContentResolver.registerProviderInternal("individual-link",it)
    }
    @Test fun unavailableProviderAndDeniedPermissionDoNotMeanDeleted() {
        val p = provider()
        assertEquals(LocalFileAvailability.AVAILABLE,LocalFileProbe.inspect(app,uri.toString()))
        p.behavior = "denied"; assertEquals(LocalFileAvailability.UNKNOWN,LocalFileProbe.inspect(app,uri.toString()))
        p.behavior = "offline"; assertEquals(LocalFileAvailability.UNKNOWN,LocalFileProbe.inspect(app,uri.toString()))
        p.behavior = "gone"; assertEquals(LocalFileAvailability.MISSING,LocalFileProbe.inspect(app,uri.toString()))
        p.behavior = "empty"; assertEquals(LocalFileAvailability.MISSING,LocalFileProbe.inspect(app,uri.toString()))
    }
    @Test fun commitPersistsPermissionAndReferenceWithoutCreatingOwnedMedia() = runBlocking<Unit> {
        val p = provider(); app.deleteDatabase("hibiki.db")
        SimoRepository(app).use { repo ->
            repo.awaitReady(); val source = repo.saveSource(LibrarySource(name = "来源"))
            val work = repo.importWork(WorkRecord(title = "作品",sourceId = source),listOf(TrackRecord(fileName = "original.wav",filePath = "/gone.wav",fileType = "wav")))
            val ref = repo.tracks(work).single().mediaRef
            val selected = SelectedExternalFile.read(app,uri)
            val before = repo.assetsDirectory.walkTopDown().filter(File::isFile).map { it.path }.toSet()
            commitIndividualFileLink(app,repo,repo.individualFileLinkSnapshot(work,ref),selected)
            assertEquals(uri.toString(),repo.queueItems(listOf(ref)).single().uri)
            assertTrue(app.contentResolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission })
            assertEquals(before,repo.assetsDirectory.walkTopDown().filter(File::isFile).map { it.path }.toSet())
            assertTrue(p.file.isFile)
            p.file.delete(); assertEquals(LocalFileAvailability.MISSING,LocalFileProbe.inspect(app,uri.toString()))
        }
    }
    @Test fun failedStaleCommitReleasesNewPermissionAndKeepsOriginalReference() = runBlocking<Unit> {
        provider(); app.deleteDatabase("hibiki.db")
        SimoRepository(app).use { repo ->
            repo.awaitReady(); val source = repo.saveSource(LibrarySource(name = "来源"))
            val work = repo.importWork(WorkRecord(title = "作品",sourceId = source),listOf(TrackRecord(fileName = "original.wav",filePath = "/original.wav",fileType = "wav")))
            val track = repo.tracks(work).single(); val snapshot = repo.individualFileLinkSnapshot(work,track.mediaRef)
            repo.saveTrack(track.copy(title = "期间更改"))
            assertTrue(runCatching { commitIndividualFileLink(app,repo,snapshot,SelectedExternalFile.read(app,uri)) }.isFailure)
            assertFalse(app.contentResolver.persistedUriPermissions.any { it.uri == uri })
            assertNull(repo.individualFileLinkSnapshot(work,track.mediaRef).previousUri)
        }
    }
    private class FixtureProvider(val file: File): ContentProvider() {
        var behavior = "available"
        override fun onCreate() = true
        override fun query(uri: Uri,projection: Array<out String>?,selection: String?,selectionArgs: Array<out String>?,sortOrder: String?): Cursor? {
            when(behavior) { "denied" -> throw SecurityException(); "offline" -> return null; "gone" -> throw FileNotFoundException() }
            val columns = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE)
            return MatrixCursor(columns).apply { if (behavior != "empty" && file.isFile) addRow(columns.map { if (it == OpenableColumns.DISPLAY_NAME) "first.wav" else file.length() }.toTypedArray()) }
        }
        override fun openFile(uri: Uri,mode: String) = ParcelFileDescriptor.open(file,ParcelFileDescriptor.MODE_READ_ONLY)
        override fun getType(uri: Uri) = "audio/wav"
        override fun insert(uri: Uri,values: ContentValues?): Uri? = error("read only")
        override fun update(uri: Uri,values: ContentValues?,selection: String?,selectionArgs: Array<out String>?) = error("read only")
        override fun delete(uri: Uri,selection: String?,selectionArgs: Array<out String>?) = error("read only")
    }
}
