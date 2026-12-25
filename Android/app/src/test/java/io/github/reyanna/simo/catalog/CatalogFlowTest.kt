package io.github.reyanna.simo.catalog

import io.github.reyanna.simo.data.*
import io.github.reyanna.simo.network.*
import io.github.reyanna.simo.ui.CatalogSort
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class CatalogFlowTest {
    private val code="RJ123456"
    private val dl=Purchase(code,"日本語作品","月",listOf("甲"))
    private val source=NetworkSource(name="test",endpoint="smb://example.invalid/test",kind=SourceKind.SMB)
    private val entries=listOf("RJ123456 本編/音声/WAV/01.wav","RJ123456 本編/音声/MP3/01.mp3",
        "RJ123456 本編/特典/插画.png","RJ123456 本編/特典/翻译.TXT","RJ123456 本編/特典/台本.pdf",
        "RJ123456 本編/特典/解说.xyz","RJ123456 本編/特典/archive.zip","RJ123456 本編/特典/.DS_Store",
        "sub/RJ654321/01.wav","sub/RJ654321/voice.flac","无编号/本篇/1.m4a")
    private val reads=mutableListOf<String>()
    private fun scan(paths:List<String> = entries)=NasScanner(source,Listing { dir->
        reads+=dir
        paths.filter { it.inside(dir) }.map { file->
            val name=file.removePrefix(dir.childPath("")).substringBefore('/')
            val path=dir.childPath(name)
            NetworkEntry(path,name,path!=file,ResourceRevision(5))
        }.distinctBy { it.name }
    })
    @Test fun checkingLooseRootTracksDoesNotIngestEveryNestedWork() {
        val mixed=entries+listOf("loose.wav","text.txt","bundle/RJ555555/a.mp3","bundle/BJ666666/b.wav")
        val loose=scan(mixed).one("","")
        assertEquals(listOf("loose.wav","text.txt"),loose.files.map { it.path })
        assertEquals(listOf(""),reads)
        assertTrue(runCatching { scan(mixed).one("bundle","") }.exceptionOrNull() is CatalogProblem)
        val full=scan(mixed).scan("",ScanMode.FULL,null,emptySet())
        assertEquals(2,full.works.count { it.root.startsWith("bundle/") })
        assertFalse(full.works.any { it.root=="bundle" })
    }

    @Test fun directoryOnlyReadsOneLevelAndKeepsCheckedFiles() {
        val quick=scan().scan("",ScanMode.QUICK,null,setOf(code))
        assertEquals(listOf(""),reads)
        assertFalse(quick.works.single().checked)
        val full=scan().scan("",ScanMode.FULL,quick,emptySet())
        assertEquals(3,full.works.size)
        val w=full.works.single { it.code==code }
        assertEquals(2,w.versions.size)
        assertEquals(7,w.files.size)
        assertEquals(setOf("pdf","text","image","other"),w.files.filterNot { it.audio }.map { it.kind }.toSet())
        reads.clear()
        val next=scan(entries+"RJ999999/1.mp3").scan("",ScanMode.NEW,full,emptySet())
        assertEquals(listOf(""),reads)
        assertEquals(w,next.works.single { it.code==code })
        assertFalse(next.works.single { it.code=="RJ999999" }.checked)
    }
    @Test fun failedScansAndMissingFoldersDoNotDestroyOldRecords() {
        val first=scan().scan("",ScanMode.FULL,null,emptySet())
        val missing=scan(emptyList()).scan("",ScanMode.FULL,first,emptySet())
        assertEquals(3,missing.missing.size)
        assertEquals(first.works,missing.works)
        assertTrue(CatalogMatch.project(LibrarySnapshot(),null,listOf(missing),true).isEmpty())
        assertFalse(first.matches(source.copy(endpoint="smb://other.invalid/test")))
        val bad=NasScanner(source,Listing { listOf(NetworkEntry("../a","a",true)) })
        assertThrows(NetworkAccessException::class.java) { bad.scan("",ScanMode.FULL,first,emptySet()) }
    }
    @Test fun sameNumberHasOneRowButDifferentEditionAndAmbiguityAreKeptSeparate() {
        val library=LibrarySnapshot(works=listOf(WorkRecord(1,"my work",1,rjCode=code),WorkRecord(2,"RJ123456 RJ654321",1)))
        val data=Receipts("offline",listOf(dl,dl.copy(code="RJ00123456"),Purchase("BJ999999","BJ999999")))
        val index=scan().scan("",ScanMode.FULL,null,emptySet())
        val all=CatalogMatch.project(library,data,listOf(index),true)
        val merged=all.single { it.code==code }
        assertTrue(merged.hasLocal && merged.onNas && merged.purchase==dl)
        assertEquals(1,all.count { it.inScope("missing") })
        assertEquals(2,all.count { it.inScope("purchases") })
        assertEquals(1,all.count { it.works.isNotEmpty() && it.code==null })
        assertEquals(2,CatalogMatch.project(library,data,listOf(index),false).count { it.code==code })
        assertEquals("日本語作品",CatalogData(data).decorate(library,all).works.first().title)
        val custom=library.copy(settings=mapOf("catalog.manual.1" to "title"))
        assertEquals("my work",CatalogData(data).decorate(custom,all).works.first().title)
        assertEquals("月",CatalogData(data).decorate(custom,all).works.first().circleName)
    }
    @Test fun listDetailsAndPlayerShareOfficialValuesAndRespectClearedLabels() {
        val raw=LibrarySnapshot(works=listOf(WorkRecord(1,"原名",1,rjCode=code)))
        val data=CatalogData(Receipts("offline",listOf(dl)))
        val (library,rows)=data.presentation(raw,true)
        assertSame(library.works.single(),rows.single().works.single())
        assertEquals(dl.title,rows.single().title)
        assertEquals(dl.circle,rows.single().circle)
        assertEquals(dl.voices,rows.single().voices)
        val manual=raw.copy(settings=mapOf("catalog.manual.1" to "title,voices,circle"))
        val cleared=data.presentation(manual,true).second.single()
        assertEquals("原名",cleared.title)
        assertNull(cleared.circle)
        assertTrue(cleared.voices.isEmpty())
        assertEquals(2,data.presentation(raw,false).second.size)
    }

    @Test fun accountSwitchPartialFeedOrMissingDetailsAreNotAZeroLibrary() = runBlocking {
        val old=Receipts("dlsite-"+"alice".fingerprint(),listOf(dl))
        suspend fun run(which:String):Receipts {
            var calls=0
            return DLsiteFeed.sync(old,{ endpoint,_ ->
                Json.parseToJsonElement(when(endpoint) {
                    DLsiteFeed.Endpoint.AUTH -> if(++calls==2 && which=="switch") """{"customer_id":"bob"}""" else """{"customer_id":"alice"}"""
                    DLsiteFeed.Endpoint.COUNT -> if(which=="short") """{"user":12}""" else """{"user":1}"""
                    DLsiteFeed.Endpoint.SALES -> if(which=="empty") "[]" else """[{"workno":"RJ123456"}]"""
                    DLsiteFeed.Endpoint.WORKS -> """{"works":[]}"""
                })
            })
        }
        for (which in listOf("short","switch","empty")) assertTrue(runCatching { run(which) }.exceptionOrNull() is CatalogProblem)
        assertEquals(dl,run("missing").entries.single())
    }
    @Test fun salesAreBatchedAndDeduplicatedWithRealDates() = runBlocking {
        val groups=mutableListOf<List<String>>()
        val data=DLsiteFeed.sync(null,{ e,ids->
            Json.parseToJsonElement(when(e) {
                DLsiteFeed.Endpoint.AUTH->"""{"customer_id":1234}"""
                DLsiteFeed.Endpoint.COUNT->"""{"user":2,"page_limit":1}"""
                DLsiteFeed.Endpoint.SALES->"""[{"workno":"RJ123456","sales_date":"2025-02-01 00:00:00"},{"workno":"rj123456","sales_date":"2024-02-01"},{"workno":"BJ999999"}]"""
                DLsiteFeed.Endpoint.WORKS->{
                    groups+=ids
                    """{"works":[{"workno":"RJ123456","name":{"en_US":"Work","ja_JP":"日文"},"original_maker":{"name":"月"},"tags":[{"classification":"voice_by","name":"甲"}],"images":{"main":"//img.dlsite.jp/modpub/demo.webp?v=1"}}]}"""
                }
            })
        })
        assertEquals(listOf(listOf(code),listOf("BJ999999")),groups)
        assertEquals(2,data.entries.size)
        val row=data.verified.values.single()
        assertEquals("日文",row.title);assertEquals("月",row.circle);assertEquals(listOf("甲"),row.voices)
        assertEquals(1738368000000L,row.purchased)
        assertEquals("https://img.dlsite.jp/modpub/demo.webp",row.cover)
        assertFalse(data.entries.last().confirmed)
    }
    @Test fun offlineAndOfficialDetailsAreValidatedAndBoundToExactCode() {
        val data=DLsiteFeed.offline("""{"purchases":[{"rjCode":"RJ123456","title":"原文","actors":["甲","甲"]}]}""".toByteArray())
        assertEquals(listOf("甲"),data.verified.values.single().voices)
        val result=DLsiteFeed.enrich(dl,Json.parseToJsonElement("""[{"workno":"RJ654321","work_name":"他","maker_id":"wrong"}]"""))
        assertEquals(dl,result)
        assertNull(CatalogIdentity.cover("https://img.dlsite.jp.evil.invalid/modpub/a.jpg"))
        assertNull(CatalogIdentity.cover("file:///tmp/a.png"))
        assertTrue(CatalogIdentity.browserUrl("https://www.dlsite.com/home/login",true))
        assertFalse(CatalogIdentity.browserUrl("https://login.dlsite.com@localhost",true))
        assertFalse(CatalogIdentity.browserUrl("intent://play.dlsite.com",true))
    }
    @Test fun datesWithoutValuesSortLastInEitherDirection() {
        val rows=listOf(null,13L,4L).map { date->CatalogItem(date.toString(),code,dl.copy(purchased=date),emptyList(),emptyList()) }
        assertEquals(listOf("4","13","null"),CatalogSort.PURCHASE_ASC.ordered(rows).map {it.key})
        assertEquals(listOf("13","4","null"),CatalogSort.PURCHASE.ordered(rows).map {it.key})
    }
}
