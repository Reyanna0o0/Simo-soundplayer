package io.github.reyanna.simo.catalog

import android.app.Application
import android.net.Uri
import io.github.reyanna.simo.data.*
import io.github.reyanna.simo.network.*
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[29],application=Application::class)
class CatalogImportTest {
    private val app get()=RuntimeEnvironment.getApplication()
    private val spec=NetworkSource(name="测试",endpoint="smb://example.invalid/test",kind=SourceKind.SMB)
    private val code="RJ123456"
    private fun sample(s:NetworkSource)=NasWork(s.id,s.catalogScope(),code,code,code,listOf(
        NasFile("$code/WAV/01.wav",30),NasFile("$code/MP3/01.mp3",25),
        NasFile("$code/台本/01.txt",8),NasFile("$code/插画/图1.jpg",9),NasFile("$code/翻译/01.pdf",2),
        NasFile("$code/特典/unknown.aab",7)),true)

    @Test fun oneImportPreservesGroupsAndEveryAttachmentAfterReopen() = runBlocking<Unit> {
        val repo=SimoRepository(app)
        val s=repo.saveNetworkSource(spec)
        val item=sample(s)
        val id=repo.importCatalogWork(s,item,"$code/MP3",Purchase(code,"官网","社团",listOf("声优")))
        val work=repo.work(id)!!
        assertEquals("官网",work.title); assertEquals("WAV",work.customCategories.single().title)
        val tracks=repo.tracks(id)
        assertEquals(2,tracks.size)
        assertEquals("main",tracks.single { it.fileType=="mp3" }.effectiveCategoryKey)
        assertEquals(work.customCategories.single().key,tracks.single { it.fileType=="wav" }.effectiveCategoryKey)
        assertEquals(4,repo.attachments(id).size)
        assertTrue(runCatching { repo.importCatalogWork(s,item,"$code/MP3") }.isFailure)
        assertEquals(1,repo.works().size)
        repo.savePlaybackPosition(tracks.first().mediaRef,1350)
        val removed=repo.attachments(id).first()
        repo.removeMedia(id,removed.mediaRef)
        repo.importCatalogWork(s,item.copy(files=item.files+NasFile("$code/new/book.md",7)),null,existingId=id,attachmentsOnly=true)
        assertEquals(4,repo.attachments(id).size)
        assertFalse(repo.attachments(id).any { it.relativePath==removed.relativePath })
        repo.close()
        val again=SimoRepository(app)
        assertEquals(1350L,again.playbackPosition(tracks.first().mediaRef))
        assertEquals(tracks.map { it.id },again.tracks(id).map { it.id })
        val md=again.attachments(id).first { it.fileName=="book.md" }
        assertEquals(md.relativePath,again.networkAttachmentResource(md.id)?.relativePath)
        again.removeWork(id)
        assertNull(again.networkAttachmentResource(md.id))
        again.close()
    }
    @Test fun newFoldersAreGroupedWithoutMovingTheOriginalMainTracks() = runBlocking<Unit> {
        val repo=SimoRepository(app)
        val s=repo.saveNetworkSource(spec)
        val item=sample(s)
        val id=repo.importCatalogWork(s,item,"$code/MP3")
        val main=repo.tracks(id).single { it.fileType=="mp3" }
        val expanded=item.copy(files=item.files+listOf(NasFile("$code/SEなし/01.wav",33),NasFile("$code/MP3/02.mp3",55)))
        repo.importCatalogWork(s,expanded,null,existingId=id)
        val newKey=repo.work(id)!!.customCategories.single { it.title=="SEなし" }.key
        assertEquals(4,repo.tracks(id).size)
        assertEquals("main",repo.track(main.id)!!.effectiveCategoryKey)
        assertEquals("main",repo.tracks(id).single { it.fileName=="02.mp3" }.effectiveCategoryKey)
        assertEquals(newKey,repo.tracks(id).single { it.relativePath!!.contains("/SEなし/") }.effectiveCategoryKey)
        repo.close()
    }

    @Test fun oldAudioOnlyWorkIsBackfilledWithoutReimportAndStaleScansAreRejected() = runBlocking<Unit> {
        val repo=SimoRepository(app)
        val s=repo.saveNetworkSource(spec)
        val item=sample(s)
        val file=item.audio.first()
        val id=repo.importNetworkWork(s.id,s.revision,"自定义标题",LibraryKind.COLLECTION,
            listOf(NetworkImportTrack(file.name,file.path,file.type,file.size,null,file.resource(s))))
        val rows=CatalogMatch.project(repo.snapshot(),null,listOf(NasIndex(s.id,s.catalogScope(),"",listOf(item))),true)
        assertEquals(id,rows.single().works.single().id)
        repo.importCatalogWork(s,item,null,existingId=id,attachmentsOnly=true)
        assertEquals("自定义标题",repo.work(id)?.title)
        assertEquals(1,repo.tracks(id).size)
        assertEquals(4,repo.attachments(id).size)
        repo.disableNetworkSource(s.id)
        assertTrue(runCatching { repo.importCatalogWork(s,item,null,existingId=id,attachmentsOnly=true) }.isFailure)
        assertTrue(runCatching { repo.attachmentUri(repo.attachments(id).first().id) }.isFailure)
        repo.close()
    }
    @Test fun scansPersistOutsideBackupAndDisconnectDoesNotEraseNas() {
        val disk=CatalogDisk(app)
        val item=sample(spec)
        val index=NasIndex(spec.id,spec.catalogScope(),"",listOf(item))
        disk.save(index)
        val saved=Receipts("offline",listOf(Purchase(code,"正式作品"),Purchase("BJ000000","BJ000000")))
        disk.save(saved)
        assertEquals(saved,CatalogDisk(app).receipts())
        assertEquals(1,disk.receipts()!!.verified.size)
        disk.clearAccount()
        assertNull(disk.receipts())
        assertEquals(index,disk.index(spec.id))
        disk.forget(spec.id)
        assertNull(disk.index(spec.id))
    }
    @Test fun webDavListsBeforeImportAndOnlyReadsTheSelectedFileOnDemand() = runBlocking<Unit> {
        MockWebServer().use { server->
            server.start()
            val repo=SimoRepository(app)
            val s=repo.saveNetworkSource(NetworkSource(name="Dav",kind=SourceKind.WEBDAV,endpoint=server.url("/dav/").toString(),allowsInsecureHttp=true))
            fun list(path:String,files:List<Pair<String,Boolean>>) {
                val children=files.joinToString("") { (name,dir)->
                    val res=if(dir)"<d:collection/>" else ""
                    val detail=if(dir)"" else """<d:getcontentlength>5</d:getcontentlength><d:getetag>"v1"</d:getetag>"""
                    """<d:response><d:href>/dav/$path$name</d:href><d:propstat><d:prop><d:resourcetype>$res</d:resourcetype>$detail</d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>"""
                }
                server.enqueue(MockResponse().setResponseCode(207).setBody("""<d:multistatus xmlns:d="DAV:">$children</d:multistatus>"""))
            }
            list("",listOf("$code/" to true))
            list("$code/",listOf("one.wav" to false,"extra/" to true))
            list("$code/extra/",listOf("01.txt" to false,"art.png" to false))
            val access=NetworkResourceAccess(CredentialProvider {null})
            val item=access.withListing(s) { NasScanner(s,it).scan("",ScanMode.FULL,null,emptySet()) }.works.single()
            val id=repo.importCatalogWork(s,item,item.defaultVersion())
            assertEquals(3,server.requestCount)
            repeat(3) {assertEquals("PROPFIND",server.takeRequest().method)}
            assertEquals(2,repo.attachments(id).size)
            val txt=repo.attachments(id).single { it.kind=="text" }
            server.enqueue(MockResponse().setHeader("ETag","\"v1\"").setBody("hello"))
            val uri=repo.attachmentUri(txt.id)
            assertEquals("hello",File(Uri.parse(uri).path!!).readText())
            val request=server.takeRequest()
            assertEquals("GET",request.method)
            assertNull(request.getHeader("Range"))
            assertEquals("/dav/$code/extra/01.txt",request.path)
            assertEquals(uri,repo.attachmentUri(txt.id))
            assertEquals(4,server.requestCount)
            val image=repo.attachments(id).single { it.relativePath.endsWith(".png") }
            server.enqueue(MockResponse().setHeader("ETag","\"v2\"").setBody("other"))
            assertTrue(runCatching { repo.attachmentUri(image.id) }.isFailure)
            server.enqueue(MockResponse().setHeader("ETag","\"v1\"").setChunkedBody("hello",2))
            assertEquals("hello",File(Uri.parse(repo.attachmentUri(image.id)).path!!).readText())
            assertEquals(6,server.requestCount)
            repo.close()
        }
    }
}
