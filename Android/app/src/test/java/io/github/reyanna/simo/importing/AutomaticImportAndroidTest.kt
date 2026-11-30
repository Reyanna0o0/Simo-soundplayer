package io.github.reyanna.simo.importing

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import androidx.test.core.app.ApplicationProvider
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import io.github.reyanna.simo.data.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class AutomaticImportAndroidTest {
    private val context get() = ApplicationProvider.getApplicationContext<Application>()
    private suspend fun repository(): SimoRepository { context.deleteDatabase("hibiki.db"); return SimoRepository(context).also { it.awaitReady() } }
    private fun directory() = File(context.cacheDir, "auto-import-${UUID.randomUUID()}").apply { mkdirs() }
    private fun file(root: File, name: String, text: String) = File(root, name).apply { parentFile?.mkdirs(); writeText(text) }
    private fun pdf(root: File, name: String, vararg lines: String): File {
        PDFBoxResourceLoader.init(context)
        val result = File(root, name).apply { parentFile?.mkdirs() }
        PDDocument().use { document ->
            val page = PDPage(); document.addPage(page)
            PDPageContentStream(document, page).use { content ->
                content.beginText(); content.setFont(PDType1Font.HELVETICA, 12f); content.newLineAtOffset(60f, 720f)
                lines.forEach { content.showText(it); content.newLineAtOffset(0f, -18f) }; content.endText()
            }
            document.save(result)
        }
        return result
    }
    private fun preview(root: File) = ImportPreview(UUID.randomUUID().toString(), "作品", LibraryKind.COLLECTION,
        root.walkTopDown().filter { it.isFile }.map { file ->
            val relative = file.relativeTo(root).invariantSeparatorsPath
            val uri = Uri.Builder().scheme("content").authority("automatic-import").appendPath(root.name).appendPath(relative).build()
            shadowOf(context.contentResolver).registerInputStreamSupplier(uri) { file.inputStream() }
            ImportCandidate(file.name, relative, uri.toString(), file.length(), file.extension.lowercase())
        }.toList(), externalTree = "content://automatic-import/tree/${root.name}")

    @Test fun folderPlanReadsActualPdfAndMergesTwoSidecarsWithoutDroppingAttachments() = runBlocking<Unit> {
        val root = directory()
        try { repository().use { repo ->
            TestAudioFiles.wave(File(root, "disc/01.wav"))
            file(root, "disc/01.ja.srt", "1\n00:00:01,000 --> 00:00:02,000\n原文\n")
            file(root, "disc/01.zh.srt", "1\n00:00:01,050 --> 00:00:01,950\n译文\n")
            pdf(root, "disc/script.pdf", "Track 1", "00:03.000 --> 00:04.000", "Printed dialogue")
            val importer = ImportCoordinator(context, repo); val preview = preview(root)
            val report = importer.scriptPreview(preview, ImportGrouping.WHOLE_FOLDER)
            assertEquals(1, report.sidecarMatchedTracks); assertEquals(1, report.pdfMatchedTracks)
            assertTrue(report.pdfNeedsReview.isEmpty()); assertTrue(report.unmatchedSubtitleFiles.isEmpty())
            assertTrue(repo.works().isEmpty())
            val work = importer.commit(preview, ImportGrouping.WHOLE_FOLDER).single(); val track = repo.tracks(work).single()
            val sources = repo.subtitleTracks(track.id)
            assertEquals(setOf("disc/01.ja.srt", "disc/script.pdf · 第1轨"), sources.map { it.label }.toSet())
            assertEquals("sidecar", sources.single { it.isActive }.kind)
            val cue = repo.activeSubtitleCues(track.id).single(); assertEquals("原文", cue.text); assertEquals("译文", cue.translatedText); assertEquals(1000L, cue.startMs)
            val pdfSource = sources.single { it.kind == "script" }; val pdfCue = repo.subtitleCues(repo.subtitleVersions(pdfSource.id).single().id).single()
            assertEquals("Printed dialogue", pdfCue.text); assertEquals(3000L, pdfCue.startMs); assertEquals(4000L, pdfCue.endMs)
            assertEquals(setOf("disc/01.ja.srt", "disc/01.zh.srt", "disc/script.pdf"), repo.attachments(work).map { it.relativePath }.toSet())
        } } finally { root.deleteRecursively() }
    }

    @Test fun zipCommitUsesPromotedFilesAndMalformedScriptIsReviewableWithoutBlockingAudio() = runBlocking<Unit> {
        val root = directory(); var imported: File? = null
        try { repository().use { repo ->
            val original = pdf(root, "script.pdf", "Track 1", "First dialogue")
            val archive = File(root, "album.zip")
            ZipOutputStream(archive.outputStream()).use { zip ->
                for ((name, bytes) in listOf("01.wav" to TestAudioFiles.wave(File(root, "01.wav")).readBytes(), "script.pdf" to original.readBytes(), "broken-script.pdf" to "not a PDF".toByteArray())) {
                    zip.putNextEntry(ZipEntry(name)); zip.write(bytes); zip.closeEntry()
                }
            }
            val importer = ImportCoordinator(context, repo)
            val staged = importer.prepareDocuments(listOf(Uri.fromFile(archive)), LibraryKind.COLLECTION)
            imported = File(context.filesDir, "WorkAssets/Imported/${staged.id}")
            val report = importer.scriptPreview(staged, ImportGrouping.WHOLE_FOLDER)
            assertEquals(1, report.pdfMatchedTracks); assertEquals(listOf("album-unpacked/broken-script.pdf"), report.pdfNeedsReview)
            val work = importer.commit(staged, ImportGrouping.WHOLE_FOLDER).single(); val track = repo.tracks(work).single()
            assertFalse(staged.stagingDirectory!!.exists()); assertTrue(File(track.filePath).isFile)
            assertEquals("album-unpacked/script.pdf · 第1轨", repo.subtitleTracks(track.id).single().label)
            assertEquals("First dialogue", repo.activeSubtitleCues(track.id).single().text)
            assertEquals(10_000L, track.durationMs)
            assertEquals(2, repo.attachments(work).count { it.kind == "pdf" })
        } } finally { imported?.deleteRecursively(); root.deleteRecursively() }
    }

    @Test fun invalidOwnedAudioAbortsWholeCommitAndRemovesOnlyItsNewCopy() = runBlocking<Unit> {
        val root = directory(); var imported: File? = null
        try { repository().use { repo ->
            val good = TestAudioFiles.wave(File(root, "01.wav")); val bad = file(root, "02.wav", "not audio")
            val original = good.readBytes()
            val importer = ImportCoordinator(context, repo)
            val staged = importer.prepareDocuments(listOf(Uri.fromFile(good), Uri.fromFile(bad)), LibraryKind.COLLECTION)
            imported = File(context.filesDir, "WorkAssets/Imported/${staged.id}")
            assertNotNull(runCatching { importer.commit(staged, ImportGrouping.WHOLE_FOLDER) }.exceptionOrNull())
            assertTrue(repo.works().isEmpty()); assertTrue(repo.sources().isEmpty()); assertFalse(imported!!.exists())
            assertArrayEquals(original, good.readBytes()); assertEquals("not audio", bad.readText())
        } } finally { imported?.deleteRecursively(); root.deleteRecursively() }
    }

    @Test fun pcmProbeReadsRealFramesAndRejectsTruncatedOrEmptyWaveData() = runBlocking<Unit> {
        val root = directory()
        try {
            val good = TestAudioFiles.wave(File(root, "valid.wav"))
            assertEquals(10_000L, LocalAudioImportProbe.durationMs(good))
            val broken = File(root, "truncated.wav").apply { writeBytes(good.readBytes().copyOf(45)) }
            assertNotNull(runCatching { LocalAudioImportProbe.durationMs(broken) }.exceptionOrNull())
            val empty = File(root, "empty.wav").apply { writeBytes(good.readBytes().copyOf(44).also { bytes ->
                java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN).apply { putInt(4, 36); putInt(40, 0) }
            }) }
            assertNotNull(runCatching { LocalAudioImportProbe.durationMs(empty) }.exceptionOrNull())
        } finally { root.deleteRecursively() }
    }

    @Test fun originalImageAndVideoExtensionsSurviveDiscoveryAndCommitEvenWhenCodecIsUnavailable() = runBlocking<Unit> {
        val root = directory(); var imported: File? = null
        val images = listOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "tiff", "tif", "heic", "heif", "avif", "ico")
        val videos = listOf("mp4", "m4v", "mkv", "webm", "avi", "mov", "mpg", "mpeg", "m2ts", "mts", "3gp", "3g2", "flv", "wmv", "ogv", "rmvb", "vob", "ts")
        try { repository().use { repo ->
            val archive = File(root, "formats.zip")
            ZipOutputStream(archive.outputStream()).use { zip ->
                (images + videos).forEach { extension -> zip.putNextEntry(ZipEntry("sample.$extension")); zip.write("unavailable fixture codec".toByteArray()); zip.closeEntry() }
            }
            val importer = ImportCoordinator(context, repo)
            val staged = importer.prepareDocuments(listOf(Uri.fromFile(archive)), LibraryKind.COLLECTION)
            imported = File(context.filesDir, "WorkAssets/Imported/${staged.id}")
            val work = importer.commit(staged, ImportGrouping.WHOLE_FOLDER).single()
            assertEquals(videos.toSet(), repo.tracks(work).map { it.fileType }.toSet())
            assertTrue(repo.tracks(work).all { it.isVideo })
            assertEquals(images.toSet(), repo.attachments(work).map { it.fileName.substringAfterLast('.') }.toSet())
            assertTrue(repo.attachments(work).all { it.kind == "image" })
        } } finally { imported?.deleteRecursively(); root.deleteRecursively() }
    }

    @Test fun externalFolderDiscoversAllOriginalAudioExtensionsAndImportsWebvttAndSamiAliases() = runBlocking<Unit> {
        val root = directory()
        val audio = listOf("mp3", "m4a", "m4b", "aac", "wav", "wave", "aiff", "aif", "flac", "caf", "ogg", "oga", "opus", "wma", "amr", "ape", "wv", "mid", "midi", "mka", "tak", "tta")
        try { repository().use { repo ->
            audio.forEach { extension -> file(root, "format_$extension.$extension", "discovery fixture, not a codec assertion") }
            TestAudioFiles.wave(File(root, "web.wav")); TestAudioFiles.wave(File(root, "sami.wav"))
            file(root, "web.webvtt", "WEBVTT\n\n00:00:01.000 --> 00:00:02.000\nWebVTT 原文\n")
            file(root, "sami.sami", "<SAMI><BODY><SYNC Start=1000><P>SAMI 原文<SYNC Start=2000><P>&nbsp;</BODY></SAMI>")
            val authority = "automatic-folder"
            val provider = FixtureFolderProvider(root).also { it.attachInfo(context, ProviderInfo().apply { this.authority = authority }) }
            ShadowContentResolver.registerProviderInternal(authority, provider)
            val importer = ImportCoordinator(context, repo)
            val scanned = importer.prepareFolder(DocumentsContract.buildTreeDocumentUri(authority, "root"), LibraryKind.COLLECTION)
            assertEquals(audio.toSet(), scanned.candidates.filter { it.name.startsWith("format_") }.map { it.type }.toSet())
            assertEquals(24, importer.grouped(scanned, ImportGrouping.WHOLE_FOLDER).values.single().size)
            val report = importer.scriptPreview(scanned, ImportGrouping.WHOLE_FOLDER)
            assertEquals(2, report.sidecarMatchedTracks); assertTrue(report.notes.toString(), report.notes.isEmpty())
            val work = importer.commit(scanned, ImportGrouping.WHOLE_FOLDER).single()
            val tracks = repo.tracks(work)
            assertEquals(24, tracks.size)
            assertEquals("WebVTT 原文", repo.activeSubtitleCues(tracks.single { it.fileName == "web.wav" }.id).single().text)
            assertEquals("SAMI 原文", repo.activeSubtitleCues(tracks.single { it.fileName == "sami.wav" }.id).single().text)
            assertEquals(setOf("web.webvtt", "sami.sami"), repo.attachments(work).map { it.fileName }.toSet())
        } } finally { root.deleteRecursively() }
    }

    /** A real DocumentFile tree/query boundary; fake media bytes assert discovery, never decoding. */
    private class FixtureFolderProvider(private val folder: File) : ContentProvider() {
        override fun onCreate() = true
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
            val columns = projection ?: arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_SIZE, DocumentsContract.Document.COLUMN_FLAGS)
            val rows = if (uri.lastPathSegment == "children") folder.listFiles().orEmpty().toList()
                else listOf(if (DocumentsContract.getDocumentId(uri) == "root") folder else File(folder, DocumentsContract.getDocumentId(uri)))
            return MatrixCursor(columns).apply { rows.forEach { file -> addRow(columns.map { column -> when (column) {
                DocumentsContract.Document.COLUMN_DOCUMENT_ID -> if (file == folder) "root" else file.name
                DocumentsContract.Document.COLUMN_DISPLAY_NAME -> file.name
                DocumentsContract.Document.COLUMN_MIME_TYPE -> if (file.isDirectory) DocumentsContract.Document.MIME_TYPE_DIR else "application/octet-stream"
                DocumentsContract.Document.COLUMN_SIZE -> file.length()
                DocumentsContract.Document.COLUMN_FLAGS -> 0
                else -> null
            } }.toTypedArray()) } }
        }
        override fun getType(uri: Uri) = "application/octet-stream"
        override fun openFile(uri: Uri, mode: String) = ParcelFileDescriptor.open(File(folder, DocumentsContract.getDocumentId(uri)), ParcelFileDescriptor.MODE_READ_ONLY)
        override fun insert(uri: Uri, values: ContentValues?): Uri? = error("read only")
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = error("read only")
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = error("read only")
    }

    private val source = LibrarySource(name = "来源", rootPath = "content://automatic-test/tree/source", grouping = "wholeFolder")
    private fun plan(scripts: Map<String, List<ScriptAssignment>>, attachments: List<AttachmentRecord> = emptyList()): SourceScanWork =
        SourceScanWork(WorkRecord(title = "作品", sourceId = 0, folderPath = source.rootPath!!, folderRelativePath = ""), listOf(
            TrackRecord(fileName = "01.wav", filePath = "content://automatic-test/01.wav", relativePath = "01.wav", fileType = "wav")), attachments = attachments, scriptsByFile = scripts)
    private fun pdfAssignment(text: String, label: String = "script.pdf · 第1轨") = ScriptAssignment(0, label,
        listOf(SubtitleCue(text = text, status = CueStatus.UNTIMED)), kind = "script", prefersTimedSidecar = true)
    private fun sidecar(text: String, label: String = "01.ja.srt") = ScriptAssignment(0, label,
        listOf(SubtitleCue(text = text, startMs = 1000, endMs = 2000)), kind = "sidecar")

    @Test fun rescanAddsSourcesToExistingTrackAndUntouchedPdfYieldsToSidecar() = runBlocking<Unit> {
        repository().use { repo ->
            val work = repo.commitSourceScan(source, listOf(plan(emptyMap()))).single(); val track = repo.tracks(work).single()
            repo.savePlaybackPosition(track.mediaRef, 4567)
            repo.commitSourceScan(source, listOf(plan(mapOf("01.wav" to listOf(pdfAssignment("Original"))))))
            val pdf = repo.subtitleTracks(track.id).single(); val baseline = repo.subtitleVersions(pdf.id).single()
            assertTrue(pdf.isActive); assertTrue(pdf.prefersTimedSidecar)
            repo.commitSourceScan(source, listOf(plan(mapOf("01.wav" to listOf(pdfAssignment("Refreshed"))))))
            assertEquals(baseline.id, repo.subtitleVersions(pdf.id).single().id); assertEquals("Refreshed", repo.subtitleCues(baseline.id).single().text)
            repo.commitSourceScan(source, listOf(plan(mapOf("01.wav" to listOf(sidecar("Timed"), pdfAssignment("Refreshed"))))))
            val timed = repo.subtitleTracks(track.id).single { it.kind == "sidecar" }
            assertTrue(timed.isActive); assertEquals(2, repo.subtitleTracks(track.id).size)
            repo.commitSourceScan(source, listOf(plan(mapOf("01.wav" to listOf(sidecar("Changed file"), pdfAssignment("Refreshed"))))))
            assertEquals("Timed", repo.activeSubtitleCues(track.id).single().text); assertEquals(1, repo.subtitleVersions(timed.id).size)
            assertEquals(track.id, repo.tracks(work).single().id); assertEquals(4567L, repo.playbackPosition(track.mediaRef))
        }
    }

    @Test fun rescanPreservesEditedPdfHistoryManualSelectionAndPinnedBaseline() = runBlocking<Unit> {
        repository().use { repo ->
            val work = repo.commitSourceScan(source, listOf(plan(mapOf("01.wav" to listOf(pdfAssignment("Original")))))).single()
            val track = repo.tracks(work).single(); val pdf = repo.subtitleTracks(track.id).single(); val baseline = repo.subtitleVersions(pdf.id).single()
            val edited = repo.saveSubtitleVersion(pdf.id, listOf(SubtitleCue(text = "My edit", status = CueStatus.UNTIMED)), "人工编辑")
            repo.saveSubtitleReadingPosition(pdf.id, "{\"index\":2}")
            repo.commitSourceScan(source, listOf(plan(mapOf("01.wav" to listOf(sidecar("Timed"), pdfAssignment("Changed PDF"))))))
            assertEquals(pdf.id, repo.subtitleTracks(track.id).single { it.isActive }.id)
            assertEquals(listOf(baseline.id, edited), repo.subtitleVersions(pdf.id).map { it.id }); assertEquals("Original", repo.subtitleCues(baseline.id).single().text)
            assertEquals("My edit", repo.activeSubtitleCues(track.id).single().text); assertEquals("{\"index\":2}", repo.subtitleReadingPosition(pdf.id))
            val pinned = repo.importScripts(listOf(pdfAssignment("Pinned", "another.pdf · 第1轨").copy(trackId = track.id)), activate = true).single()
            val pinnedVersion = repo.subtitleVersions(pinned).single(); repo.pinSubtitleVersion(pinnedVersion.id, true)
            // Explicit user selection clears automatic replacement preference, even for an unchanged first version.
            repo.activateSubtitleTrack(track.id, pinned)
            repo.commitSourceScan(source, listOf(plan(mapOf("01.wav" to listOf(sidecar("New language", "01.en.srt"), pdfAssignment("Changed pinned", "another.pdf · 第1轨"))))))
            assertEquals(pinned, repo.subtitleTracks(track.id).single { it.isActive }.id)
            assertEquals("Pinned", repo.subtitleCues(pinnedVersion.id).single().text); assertTrue(repo.subtitleVersions(pinned).single().isPinned)
        }
    }

    @Test fun automaticPinnedBaselineAndManualChosenUneditedPdfStayIntact() = runBlocking<Unit> {
        repository().use { repo ->
            val work = repo.commitSourceScan(source, listOf(plan(mapOf("01.wav" to listOf(pdfAssignment("Original")))))).single()
            val track = repo.tracks(work).single(); val pdf = repo.subtitleTracks(track.id).single(); val baseline = repo.subtitleVersions(pdf.id).single()
            repo.pinSubtitleVersion(baseline.id, true)
            repo.activateSubtitleTrack(track.id, pdf.id)
            repo.commitSourceScan(source, listOf(plan(mapOf("01.wav" to listOf(sidecar("Timed"), pdfAssignment("Revised"))))))
            assertEquals(pdf.id, repo.subtitleTracks(track.id).single { it.isActive }.id); assertEquals("Original", repo.subtitleCues(baseline.id).single().text)
            assertEquals(1, repo.subtitleVersions(pdf.id).size)
        }
    }

    @Test fun legacyBasenameReuseRequiresUniqueAttachmentInEntireWork() = runBlocking<Unit> {
        repository().use { repo ->
            val work = repo.commitSourceScan(source, listOf(plan(emptyMap()))).single(); val track = repo.tracks(work).single()
            val old = repo.importScripts(listOf(sidecar("Old", "01.ja.srt").copy(trackId = track.id))).single()
            val unique = listOf(AttachmentRecord(relativePath = "subs/01.ja.srt", kind = "other"))
            repo.commitSourceScan(source, listOf(plan(mapOf("01.wav" to listOf(sidecar("New bytes", "subs/01.ja.srt"))), unique)))
            assertEquals(listOf(old), repo.subtitleTracks(track.id).map { it.id }); assertEquals("Old", repo.activeSubtitleCues(track.id).single().text)
            val ambiguous = unique + AttachmentRecord(relativePath = "other/01.ja.srt", kind = "other")
            repo.commitSourceScan(source, listOf(plan(mapOf("01.wav" to listOf(sidecar("New source", "other/01.ja.srt"))), ambiguous)))
            assertEquals(2, repo.subtitleTracks(track.id).size); assertEquals(old, repo.subtitleTracks(track.id).single { it.isActive }.id)
        }
    }
}
