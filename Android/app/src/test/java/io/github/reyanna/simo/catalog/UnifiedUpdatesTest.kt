package io.github.reyanna.simo.catalog

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import io.github.reyanna.simo.data.*
import io.github.reyanna.simo.network.*
import io.github.reyanna.simo.playback.*
import io.github.reyanna.simo.ui.*
import kotlinx.coroutines.*
import okhttp3.mockwebserver.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[29,36], application=Application::class)
class UnifiedUpdatesTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val root = "demo"
    private val source = NetworkSource(name="SMB",kind=SourceKind.SMB,endpoint="smb://example.invalid/audio")
    private fun files(s: NetworkSource, name: String = root) = NasWork(s.id,s.catalogScope(),name,name,null,listOf(
        NasFile("$name/WAV/SEあり/01.wav",100), NasFile("$name/MP3/01.mp3",70),
        NasFile("$name/cover.png",10)),true)
    private fun updater(repo:SimoRepository) = ContentUpdater(repo, NetworkResourceAccess(CredentialProvider { null }))
    private fun plans(repo:SimoRepository, s:NetworkSource, items:List<NasWork>, missing:List<String> = emptyList()) =
        ContentUpdates.plans(repo.snapshot(),listOf(NasIndex(s.id,s.catalogScope(),"",items,missing=missing)))

    @Test fun betaFiveUpgradeAndLocalAndNasPositionsSurviveReopening() = runBlocking<Unit> {
        val repo = SimoRepository(app)
        val s = repo.saveNetworkSource(source)
        val nas = repo.importCatalogWork(s, files(s), "$root/WAV/SEあり")
        val tracks = repo.tracks(nas)
        val local = repo.importWork(WorkRecord(title="Local",sourceId=repo.saveSource(LibrarySource(name="Local")),folderPath="/tmp/demo"),
            listOf("a.wav","b.wav").map { TrackRecord(fileName=it,filePath="/tmp/demo/$it",fileType="wav",relativePath=it,durationMs=120000) })
        val own = repo.tracks(local)
        repo.savePlaybackPosition(tracks[0].mediaRef, 46_000)
        repo.savePlaybackPosition(own[0].mediaRef, 24_000)
        val file = repo.databaseFile
        repo.close()
        // Reconstruct the previous on-disk schema, retaining work.last_played_* as the only legacy bookmark.
        SQLiteDatabase.openDatabase(file.path,null,SQLiteDatabase.OPEN_READWRITE).use { db ->
            for (name in listOf("save_audio_playback_position","catalog_tag_insert","catalog_tag_update","catalog_code_changed"))
                db.execSQL("DROP TRIGGER $name")
            for (name in listOf("audio_playback_position","catalog_link","catalog_favorite","catalog_wanted","catalog_tag_pending","catalog_tag"))
                db.execSQL("DROP TABLE $name")
            db.version=28
        }
        SimoRepository(app).use { updated ->
            assertEquals(46_000L,updated.playbackPosition(tracks[0].mediaRef))
            assertEquals(24_000L,updated.playbackPosition(own[0].mediaRef))
            for (pair in listOf(tracks,own)) {
                updated.savePlaybackPosition(pair[0].mediaRef,51_000)
                updated.savePlaybackPosition(pair[1].mediaRef,76_000)
            }
        }
        SimoRepository(app).use { again ->
            for (pair in listOf(tracks,own)) {
                assertEquals(listOf(51_000L,76_000L),again.queueItems(pair.map { it.mediaRef }).map { it.savedPositionMs })
                again.savePlaybackPosition(pair[0].mediaRef,0)
                assertEquals(0L,again.playbackPosition(pair[0].mediaRef))
                assertEquals(76_000L,again.playbackPosition(pair[1].mediaRef))
                again.removeMedia(pair[1].workId,pair[1].mediaRef)
                assertEquals(0L,again.playbackPosition(pair[1].mediaRef))
            }
        }
    }

    @Test fun previewBlocksChangesAndPreservesEditsAcrossTwoWorks() = runBlocking<Unit> {
        SimoRepository(app).use { repo ->
            val s = repo.saveNetworkSource(source)
            val original = listOf(files(s),files(s,"alt"))
            val ids = original.map { repo.importCatalogWork(s,it,it.root+"/WAV/SEあり") }
            assertTrue(plans(repo,s,original).none { it.flagged })
            val audio=repo.tracks(ids.first())
            val group=repo.createWorkCategory(ids.first(),"我的顺序")
            repo.moveMedia(ids.first(),listOf(audio.first().mediaRef),group.key)
            repo.reorderMedia(ids.first(),audio.map { it.mediaRef },audio.map { it.mediaRef }.reversed())
            repo.removeMedia(ids.first(),repo.attachments(ids.first()).single().mediaRef)
            repo.savePlaybackPosition(audio.first().mediaRef,43_210)
            val cue=SubtitleCue(text="manual",startMs=1000,endMs=2000)
            val sid=repo.importScripts(listOf(ScriptAssignment(audio.first().id,"选定",listOf(cue)))).single()
            val changed=original.map { w-> w.copy(files=w.files + NasFile(w.root+"/WAV/SEあり/02.wav",110) + NasFile(w.root+"/bonus.jpg",200)) }
            val pending=plans(repo,s,changed)
            assertEquals(2,pending.size)
            assertTrue(pending.all { it.added.size==2 && it.review.isEmpty() })
            val updater=updater(repo)
            assertTrue(runCatching { updater.apply(pending.first(),original.first()) }.isFailure)
            assertEquals(2,repo.tracks(ids.first()).size)
            for (plan in pending) updater.apply(plan,plan.item)
            assertTrue(plans(repo,s,changed).none { it.flagged })
            val after=repo.tracks(ids.first())
            assertEquals(audio.reversed().map { it.id },after.take(2).map { it.id })
            assertEquals(group.key,repo.track(audio.first().id)!!.effectiveCategoryKey)
            assertEquals("main",after.single { it.fileName=="02.wav" }.effectiveCategoryKey)
            assertEquals(43_210L,repo.playbackPosition(audio.first().mediaRef))
            assertEquals(sid,repo.subtitleTracks(audio.first().id).single { it.isActive }.id)
            assertEquals(listOf("bonus.jpg"),repo.attachments(ids.first()).map { it.fileName })
            assertFalse(plans(repo,s,changed,listOf(root)).single { it.item.root==root }.applicable)
            val replaced=changed.first().copy(files=changed.first().files.map { if(it.audio) it.copy(size=300) else it })
            val review=plans(repo,s,listOf(replaced)).single()
            assertFalse(review.applicable)
            assertEquals(3,review.review.size)
            assertTrue(runCatching { updater.apply(review,replaced) }.isFailure)
        }
    }

    @Test fun webDavVttMatchesMainRetainsManualEditsAndReappearsOnDeletion() = runBlocking<Unit> {
        MockWebServer().use { server ->
            server.start()
            SimoRepository(app).use { repo ->
                val s=repo.saveNetworkSource(NetworkSource(name="Fixture",kind=SourceKind.WEBDAV,endpoint=server.url("/dav/").toString(),allowsInsecureHttp=true))
                fun work(v:Int):NasWork {
                    val body="WEBVTT\n\n00:00:01.000 --> 00:00:02.000\nLine $v\n\n"
                    server.enqueue(MockResponse().setHeader("ETag","\"v$v\"").setBody(body))
                    return files(s).copy(files=files(s).files+NasFile("$root/WAV/SEあり/01.ja.vtt",body.toByteArray().size.toLong(),etag="\"v$v\""))
                }
                val initial=work(1)
                val id=repo.importCatalogWork(s,initial,"$root/WAV/SEあり")
                val matcher=NasCompanions(app,repo)
                val track=repo.tracks(id).single { it.fileType=="wav" }
                val attachment=repo.attachments(id).single { it.fileName.endsWith(".vtt") }
                matcher.match(id)
                assertEquals("Line 1",repo.activeSubtitleCues(track.id).single().text)
                assertTrue(repo.subtitleTracks(repo.tracks(id).single { it.fileType=="mp3" }.id).isEmpty())
                assertEquals(setOf(attachment.id),repo.snapshot().mountedSubtitles)
                assertEquals(2,repo.attachments(id).size)
                matcher.match(id)
                assertEquals(1,server.requestCount)
                val updated=work(2)
                updater(repo).apply(plans(repo,s,listOf(updated)).single(),updated)
                assertTrue(repo.snapshot().mountedSubtitles.isEmpty())
                matcher.match(id)
                assertEquals("Line 2",repo.activeSubtitleCues(track.id).single().text)
                val sub=repo.subtitleTracks(track.id).single()
                repo.saveSubtitleVersion(sub.id,listOf(SubtitleCue(startMs=500,endMs=1500,text="手动修改")))
                val third=work(3)
                updater(repo).apply(plans(repo,s,listOf(third)).single(),third)
                matcher.match(id)
                assertEquals("手动修改",repo.activeSubtitleCues(track.id).single().text)
                assertTrue(repo.snapshot().mountedSubtitles.isEmpty())
                repo.removeSubtitleTrack(sub.id)
                assertTrue(repo.snapshot().mountedSubtitles.isEmpty())
                assertEquals(3,server.requestCount)
            }
        }
    }
}
