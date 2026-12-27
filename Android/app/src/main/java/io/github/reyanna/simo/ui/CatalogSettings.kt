package io.github.reyanna.simo.ui

import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import io.github.reyanna.simo.catalog.*
import io.github.reyanna.simo.data.*
import io.github.reyanna.simo.ui.components.*
import io.github.reyanna.simo.ui.screens.*
import io.github.reyanna.simo.ui.theme.*
import kotlinx.coroutines.*
import java.time.*
import java.time.format.DateTimeFormatter

@Composable
internal fun CatalogSettings(c:CatalogController,library:LibrarySnapshot,back:()->Unit,connect:()->Unit,save:(String,String)->Unit) {
    val t=LocalStrings.current
    val context=LocalContext.current
    var mode by rememberSaveable { mutableStateOf("") }
    var menu by remember { mutableStateOf("") }
    var selected by rememberSaveable { mutableStateOf("") }
    var path by rememberSaveable { mutableStateOf("") }
    val login=rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode==Activity.RESULT_OK) c.afterLogin(mode=="disconnect") else c.load()
    }
    fun enter(action:String) {
        mode=action; menu=""
        login.launch(DLsiteActivity.start(context,action,library.settings))
    }
    val load=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri->uri?.let(c::importList) }
    val account=c.data.receipts
    val pending=remember(account) { account?.entries.orEmpty().filterNot { it.confirmed } }
    val connected=account?.account?.startsWith("dlsite-")==true
    val link=library.settings["catalog.link"]!="false"
    val covers=library.settings["catalog.art"] ?: "visible"
    val coverNames=mapOf("never" to t.text("不加载"),"visible" to t.text("浏览时加载"),"cached" to t.text("加载并缓存"))
    fun label(mb:Int)=if(mb>=1024) "${mb/1024} GB" else "$mb MB"
    val sources=library.networkSources.filter { it.kind==SourceKind.SMB || it.kind==SourceKind.WEBDAV }
    val source=sources.firstOrNull { it.id==selected }
    val index=c.data.indices.firstOrNull { it.sourceId==selected }
    fun action(block:()->Unit): (()->Unit)? = if(c.busy || !c.ready) null else block
    if(menu=="pending") {
        BackHandler { menu="" }
        SimoPage { Column {
            NavigationBar(t.text("待核实编号"),{menu=""})
            SimoText(t.text("缺少有效详情的编号不计入已购作品和缺少文件的数量。"),Modifier.padding(16.dp))
            CatalogProgress(c)
            LazyColumn { items(pending,key={it.code}) { p-> SimoActionRow(p.code,subtitle=dateLabel(p.purchased,true),
                onClick=action { c.enrich(p.code) },trailing={ SimoControlText(t.text("补充资料")) }) } }
        } }
        return
    }
    if(menu=="choose" && source!=null) {
        var children by remember(path,source) { mutableStateOf<List<String>?>(null) }
        var error by remember(path,source) { mutableStateOf<String?>(null) }
        LaunchedEffect(path,source) {
            try { children=c.folders(source,path).map { it.relativePath } }
            catch(e:CancellationException){throw e}
            catch(e:Exception){error=e.message}
        }
        fun up(){if(path.isEmpty())menu="" else path=path.parentPath()}
        BackHandler { up() }
        SimoPage { Column {
            NavigationBar(t.text("选择作品文件夹"),::up)
            SimoControlText(source.name+" / "+path,Modifier.padding(horizontal=18.dp))
            SimoPillButton(t.text("使用当前目录"),{menu="scan"},Modifier.padding(14.dp),children!=null)
            if(children==null) SimoText(t.text(error ?: "正在读取…"),Modifier.padding(16.dp))
            LazyColumn { items(children.orEmpty(),key={it}) { folder->
                SimoActionRow(folder.substringAfterLast('/'),leading={Symbol(Icons.Outlined.Folder,null)},onClick={path=folder})
            } }
        } }
        return
    }
    SimoPage { Column(Modifier.fillMaxSize()) {
        NavigationBar(t.text("目录设置"),back)
        CatalogProgress(c)
        LazyColumn(contentPadding=PaddingValues(horizontal=16.dp,vertical=8.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
            item { SimoSectionLabel("DLsite") }
            item { SimoGroupedCard {
                if(account!=null) {
                    SimoActionRow(t.text(if(connected)"DLsite 已购" else "离线清单"),
                        subtitle="${account.verified.size} · ${dateLabel(account.synced,true)}")
                    SimoActionRow(t.text("待核实编号"),subtitle=pending.size.toString(),onClick={ menu="pending" })
                }
                if(connected) SimoActionRow(t.text("同步已购作品"),Modifier.testTag("catalogSync"),onClick=action {enter("sync")})
                SimoActionRow(t.text(if(connected)"重新登录" else "登录 DLsite"),Modifier.testTag("catalogLogin"),onClick=action {enter("login")})
                if (!connected) SimoActionRow(t.text("导入离线清单"),onClick=action {load.launch(arrayOf("application/json","text/plain","application/octet-stream"))})
                if(account!=null) SimoActionRow(t.text("补充缺失的官网资料"),onClick=action {c.enrich()})
                SimoActionRow(t.text("按编号关联 DLsite 作品"),trailing={
                    SimoSwitch(link,{save("catalog.link",it.toString())},enabled=!c.busy)
                })
                SimoActionRow(t.text("断开并清除账号资料"),onClick=action {menu="disconnect"})
            } }
            item { SimoText(t.text("仅同步作品资料。登录失效时保留上次结果。关闭关联会分开显示已购清单。"),
                style=SimoTheme.typography.footnote,color=SimoTheme.colors.secondary) }
            item { SimoSectionLabel(t.text("官网封面")) }
            item { SimoGroupedCard {
                SimoActionRow(t.text("封面加载方式"),subtitle=coverNames[covers],onClick=action {menu="art"})
                if (covers=="cached") {
                    SimoActionRow(t.text("封面缓存上限"),subtitle=label(library.settings["catalog.limit"]?.toIntOrNull() ?: 100),onClick=action { menu="limit" })
                    SimoActionRow(t.text("缓存已购作品封面"),onClick=action { c.prefetch() })
                }
                SimoActionRow(t.text("清除封面缓存"),onClick=action {c.clearCovers()})
            } }
            item { SimoSectionLabel(t.text("NAS 作品索引")) }
            items(sources,key={it.id}) { src->
                val existing=c.data.indices.firstOrNull { it.matches(src) }
                SimoGroupedCard {
                    SimoActionRow(src.name,subtitle=if(!src.enabled) t.text("来源已停用") else existing?.let {
                        listOf(it.root.ifEmpty { "/" },t.text("作品")+" "+(it.works.size-it.missing.size),t.text("附件")+" "+
                            it.works.filterNot { w->w.root in it.missing }.sumOf { w->w.files.size-w.audio.size },
                            dateLabel(it.updated,true)).joinToString(" · ")
                    } ?: t.text("选择作品文件夹"),onClick=action {
                        selected=src.id;path=existing?.root.orEmpty()
                        menu=if(existing==null && src.enabled) "choose" else "scan"
                    },leading={Symbol(Icons.Outlined.Dns,null)})
                }
            }
            item { SimoGroupedCard { SimoActionRow(t.text("NAS 与网络来源"),onClick=connect,leading={Symbol(Icons.Outlined.Add,null)}) } }
            item { SimoText(t.text("每个 SMB 或 WebDAV 来源可选一个目录。索引只读，查看附件时才下载临时副本。"),
                style=SimoTheme.typography.footnote,color=SimoTheme.colors.secondary) }
        }
    } }
    when(menu) {
        "disconnect" -> SimoChoiceDialog(t.text("断开并清除账号资料"),{menu=""}) {
            SimoText(t.text("此操作清除本机的 DLsite 登录状态、已购清单和封面缓存，保留已入库作品和 NAS 文件。"),Modifier.padding(16.dp))
            ChoiceRow(t.text("确认断开"),destructive=true){enter("disconnect")}
        }
        "art" -> SimoChoiceDialog(t.text("封面加载方式"),{menu=""}) {
            coverNames.forEach { (k,name)->ChoiceRow(name,k==covers){save("catalog.art",k);menu=""} }
        }
        "limit" -> SimoChoiceDialog(t.text("封面缓存上限"),{menu=""}) {
            limits.forEach { mb->ChoiceRow(label(mb),mb==(library.settings["catalog.limit"]?.toIntOrNull() ?: 100)){
                save("catalog.limit",mb.toString());c.clearCovers(mb*1048576L);menu=""
            } }
        }
        "scan" -> if (source!=null) SimoChoiceDialog(source.name,{menu=""}) {
            SimoControlText(path.ifEmpty { "/" },Modifier.padding(horizontal=16.dp))
            fun run(mode:ScanMode) { menu="";c.scan(source,path,mode) }
            if(source.enabled) {
                if (account!=null && link) ChoiceRow(t.text("快速索引已购作品")){run(ScanMode.QUICK)}
                ChoiceRow(t.text("检查新增作品")){run(ScanMode.NEW)}
                ChoiceRow(t.text("完整刷新")){run(ScanMode.FULL)}
                SimoText(t.text("快速索引和检查新增只看当前层。完整刷新会标记已有作品的变化，确认后再更新。"),
                    Modifier.padding(16.dp),style=SimoTheme.typography.footnote)
                ChoiceRow(t.text("选择作品文件夹")) { path="";menu="choose" }
            }
            val updates = c.plans.filter { it.source.id == source.id && it.flagged }
            if (updates.isNotEmpty()) ChoiceRow(t.text("更新作品内容") + " · " + updates.size) {
                menu = ""
                c.selectUpdates(updates.map { it.workId }.toSet())
            }
            if(index!=null) ChoiceRow(t.text("移除目录索引"),destructive=true){ menu="forget" }
        }
        "forget" -> SimoChoiceDialog(t.text("移除目录索引"),{menu=""}) {
            SimoText(t.text("只移除本机目录索引，保留已入库作品和 NAS 文件。"),Modifier.padding(16.dp))
            ChoiceRow(t.text("确认移除"),destructive=true){menu="";c.forget(selected)}
        }
    }
}
