package io.github.reyanna.simo.smoke

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import io.github.reyanna.simo.catalog.*
import io.github.reyanna.simo.data.*
import io.github.reyanna.simo.ui.*
import io.github.reyanna.simo.ui.theme.AppPalette
import kotlinx.coroutines.*
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.MockResponse
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[29],application=Application::class,qualifiers="zh-rCN-w360dp-h800dp-port-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class UiHostCatalogTest {
    @get:Rule val compose=createAndroidComposeRule<ComponentActivity>()
    private val code="RJ123456"
    private fun capture(name:String) {
        compose.waitForIdle()
        compose.runOnUiThread { captureHostLayout(compose.activity,"catalog-"+name,1f,"Synthetic account and NAS. No external requests.") }
    }
    private fun setup(settings:Boolean=false):SimoRepository {
        val repo=SimoRepository(compose.activity)
        val source=runBlocking { repo.saveNetworkSource(NetworkSource(name="测试音声库",kind=SourceKind.SMB,endpoint="smb://example.invalid/music")) }
        val purchase=Purchase(code,"朝の散歩","月明社",listOf("音羽"),purchased=1738368000000L)
        val work=NasWork(source.id,source.catalogScope(),code,code,code,listOf(
            NasFile("$code/WAV/01.wav",60),NasFile("$code/MP3/01.mp3",30),NasFile("$code/插画/画集.png",9),
            NasFile("$code/台本/01.txt",12),NasFile("$code/台本/02.pdf",25)),true)
        val disk=CatalogDisk(compose.activity)
        disk.save(NasIndex(source.id,source.catalogScope(),"",listOf(work)))
        disk.save(Receipts("offline",listOf(purchase,purchase.copy(code="RJ777777",title="夜の音"),Purchase("BJ000000","BJ000000"))))
        compose.runOnUiThread { configureHostViewport(compose.activity,1f) }
        compose.setContent { UiHostSurface(compose.activity,1f,palette=AppPalette.purple) {
            val scope=rememberCoroutineScope()
            val c=remember { CatalogController(compose.activity,repo,scope) }
            val raw by repo.state.collectAsState()
            LaunchedEffect(Unit){ c.load() }
            val rows=CatalogMatch.project(raw,c.data.receipts,c.data.indices,true)
            var item by remember { mutableStateOf<String?>(null) }
            val entry=rows.firstOrNull { it.key==item }
            if(settings) CatalogSettings(c,raw,{},{},{_,_->})
            else if(entry==null) CatalogScreen(c,raw,rows,{item=it},{},{null})
            else CatalogDetail(c,raw,entry,{item=null},{item=null},{},{},{null})
        } }
        compose.waitUntil(10000) { compose.onAllNodesWithText(if(settings)"待核实编号" else "朝の散歩").fetchSemanticsNodes().isNotEmpty() }
        return repo
    }
    @Test fun refreshPreviewSelectionAndApplyTwoWorks() {
        val repo = SimoRepository(compose.activity)
        MockWebServer().use { server ->
            server.start()
            val source = runBlocking { repo.saveNetworkSource(NetworkSource(name="WebDAV", kind=SourceKind.WEBDAV,
                endpoint=server.url("/dav/").toString(),allowsInsecureHttp=true)) }
            val codes = listOf("RJ100001","RJ100002")
            val ids = codes.mapIndexed { i,folder ->
                val original=NasWork(source.id, source.catalogScope(), folder, folder, folder, listOf(NasFile("$folder/01.wav",50,etag="\"v1\"")), true)
                runBlocking {
                    val id=repo.importCatalogWork(source, original, folder, Purchase(folder,"テスト $i","社団",listOf(if(i==0)"藍" else "空")))
                    repo.setFavoriteMembership(id, setOf(1L))
                    id
                }
            }
            server.dispatcher=object:okhttp3.mockwebserver.Dispatcher() {
                override fun dispatch(request:okhttp3.mockwebserver.RecordedRequest):MockResponse {
                    if (request.method!="PROPFIND") return MockResponse().setResponseCode(403)
                    val base=request.path!!.trimEnd('/')+"/"
                    val names=if (base=="/dav/") codes.map { it+"/" } else listOf("01.wav","02.wav","extra.png")
                    val rows=names.joinToString("") {
                        val type=if(it.endsWith("/")) "<d:collection/>" else ""
                        val size=if(type.isEmpty()) """<d:getcontentlength>50</d:getcontentlength><d:getetag>"v1"</d:getetag>""" else ""
                        """<d:response><d:href>$base$it</d:href><d:propstat><d:prop><d:resourcetype>$type</d:resourcetype>$size</d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>"""
                    }
                    return MockResponse().setResponseCode(207).setBody("""<d:multistatus xmlns:d="DAV:">$rows</d:multistatus>""")
                }
            }
            compose.runOnUiThread { configureHostViewport(compose.activity,1f) }
            lateinit var controller: CatalogController
            compose.setContent { UiHostSurface(compose.activity,1f,palette=AppPalette.purple) {
                val scope=rememberCoroutineScope()
                val c=remember { CatalogController(compose.activity,repo,scope).also { controller=it } }
                val raw by repo.state.collectAsState()
                LaunchedEffect(Unit) { c.scan(source,"",ScanMode.FULL) }
                LaunchedEffect(raw.revision,c.data.indices) { c.computePlans(raw,c.data.indices) }
                CatalogScreen(c,raw,CatalogMatch.project(raw,null,c.data.indices,true),{},{},{io.github.reyanna.simo.R.drawable.app_icon})
                c.review?.let { ContentUpdatesSheet(c,it) }
            } }
            try {
                compose.waitUntil(12000) { controller.ready && !controller.busy && controller.plans.count { it.applicable } == 2 }
                assertEquals(2,repo.snapshot().tracks.size)
                assertTrue(repo.snapshot().attachments.isEmpty())
                compose.onNodeWithText("声优").performClick()
                compose.onNodeWithTag("directoryOrder").performClick()
                compose.onAllNodesWithContentDescription("调整顺序")[0].performClick()
                compose.onNodeWithText("下移").performClick()
                compose.waitUntil(6000) { repo.snapshot().settings["library.directoryOrder.seiyuu"]?.isNotEmpty()==true }
                compose.onNodeWithTag("directoryOrder").performClick()
                compose.onNodeWithText("收藏").performClick()
                compose.onNodeWithTag("catalogFavorite-1").assertIsDisplayed()
                capture("favorites")
                compose.onNodeWithText("作品").performClick()
                compose.onNodeWithTag("batchUpdates").performClick()
                compose.onNodeWithTag("applyContent").performClick()
                compose.waitUntil(10000) { controller.checked && !controller.busy }
                assertTrue(repo.snapshot().attachments.isEmpty())
                compose.onAllNodesWithText("新增文件",substring=true)[0].performClick()
                compose.onNodeWithText("extra.png").assertIsDisplayed()
                capture("update-preview")
                compose.onNodeWithTag("applyContent").performClick()
                compose.waitUntil(10000) { controller.review==null && !controller.busy && repo.snapshot().tracks.size==4 }
                assertEquals(2,repo.snapshot().attachments.size)
                assertEquals(7,server.requestCount)
                assertTrue(controller.plans.none { it.flagged })
                assertEquals(ids.toSet(),repo.snapshot().works.map { it.id }.toSet())
            } finally { repo.close() }
        }
    }

    @Test fun scopeCreatorFileTreeAndMainEdition() {
        val repo=setup()
        try {
            capture("home")
            compose.onNodeWithText("声优").performClick()
            compose.onNodeWithText("音羽").performClick()
            compose.onNodeWithText("DLsite 已购").performClick()
            compose.onNodeWithText("仅看未入库").performClick()
            compose.onNodeWithText("朝の散歩").assertIsDisplayed()
            compose.onNodeWithText("朝の散歩").performClick()
            compose.onNodeWithTag("catalogFiles").performScrollTo().performClick()
            compose.onAllNodesWithText("台本").onLast().performClick()
            compose.onNodeWithText("01.txt").assertIsDisplayed()
            compose.onNodeWithText("02.pdf").assertIsDisplayed()
            capture("files")
            compose.onNodeWithContentDescription("加入媒体库").performClick()
            compose.onNodeWithText("MP3",substring=true).performClick()
            capture("versions")
            compose.onNodeWithTag("catalogConfirm").performClick()
            compose.waitUntil(8000) { repo.snapshot().works.size==1 }
            val snapshot=repo.snapshot()
            assertEquals(2,snapshot.tracks.size)
            assertEquals(3,snapshot.attachments.size)
            assertEquals("main",snapshot.tracks.single { it.fileType=="mp3" }.effectiveCategoryKey)
            assertEquals("朝の散歩",snapshot.works.single().title)
        } finally {repo.close()}
    }
    @Test fun pendingCounterIsSeparateAndAccountActionsAreReachable() {
        val repo=setup(true)
        try {
            compose.onNodeWithTag("catalogLogin").assertIsDisplayed()
            capture("settings")
            compose.onNodeWithText("待核实编号").performClick()
            compose.onNodeWithText("BJ000000").assertExists()
            compose.onNodeWithText("朝の散歩").assertDoesNotExist()
        } finally { repo.close() }
    }
}
