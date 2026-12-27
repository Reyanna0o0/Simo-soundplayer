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
internal fun CatalogDetail(c:CatalogController, library:LibrarySnapshot, row:CatalogItem, back:()->Unit, open:(Long)->Unit,
                           play:(Long)->Unit, settings:()->Unit, image:(String?)->Any?, startFiles:String?=null) {
    val context=LocalContext.current
    val t=LocalStrings.current
    val p=row.purchase
    var selected by rememberSaveable(row.key) { mutableStateOf(startFiles) }
    val active=row.nas.firstOrNull { it.id==selected } ?: row.nas.firstOrNull()
    val source=active?.let { a->library.networkSources.singleOrNull { a.matches(it) } }
    val index=source?.let { src->c.data.indices.singleOrNull { it.matches(src) } }
    val first=row.works.firstOrNull()
    var browser by rememberSaveable(row.key) { mutableStateOf(startFiles!=null && active?.id==startFiles && active.checked) }
    var versions by remember { mutableStateOf(false) }
    var path by rememberSaveable(active?.id) { mutableStateOf(active?.root.orEmpty()) }
    var filter by rememberSaveable(active?.id) { mutableStateOf("folder") }
    var query by rememberSaveable(active?.id) { mutableStateOf("") }
    var preview by remember(active?.id) { mutableStateOf<NasFile?>(null) }
    val existing=if(active!=null && source!=null) row.works.singleOrNull { w->
        w.sourceId==source.librarySourceId && library.settings["catalog.root."+w.id]==active.id
    } else null
    val tracks=remember(existing?.id,library.tracks) {
        library.tracks.filter { it.workId==existing?.id }.associateBy { it.relativePath }
    }
    fun goBack() {
        when {
            preview!=null -> preview=null
            query.isNotEmpty() -> query=""
            filter!="folder" -> filter="folder"
            browser && path!=active?.root -> path=path.parentPath()
            browser && startFiles!=null -> back()
            browser -> browser=false
            else -> back()
        }
    }
    BackHandler { goBack() }
    fun inspect(showFiles:Boolean) {
        if(source==null || index==null || active==null) return
        c.scan(source,index.root,ScanMode.FULL,active.root) {
            path=active.root; query="";filter="folder";browser=showFiles
        }
    }
    val viewed=preview
    if(viewed!=null && source!=null && active!=null) {
        val attachment=library.attachments.singleOrNull { it.workId==existing?.id && it.relativePath==viewed.path }
        val temp=AttachmentRecord(workId=0,relativePath=viewed.path,kind=viewed.kind,byteCount=viewed.size ?: 0)
        var failure by remember(viewed) { mutableStateOf<String?>(null) }
        key(viewed.path) {
            if(failure==null) AttachmentScreen(c.repo,library,attachment?.id ?: 0,::goBack,{failure=it},temporary=temp.takeIf { attachment==null },
                resolve=if(attachment!=null)null else ({NasFiles.local(context,source,viewed.resource(source))}))
            else SimoPage { Column {
                NavigationBar(viewed.name,::goBack)
                SimoText(t.text(failure.orEmpty()),Modifier.padding(16.dp))
                SimoPillButton(t.text("重试"),{failure=null},Modifier.padding(16.dp))
            } }
        }
        return
    }
    if(versions && active!=null && source!=null) {
        var main by remember(active) { mutableStateOf(active.defaultVersion()) }
        SimoChoiceDialog(t.text(if(existing==null)"选择本篇版本" else "补入新增文件"),{versions=false},SimoSheetDetent.Large) {
            SimoText(t.text(if(existing==null)"所有版本和附件都会加入媒体库。其余音轨按原文件夹分组，文件留在 NAS。" else "只补入新文件，保留现有分组和播放进度。"),Modifier.padding(16.dp))
            if (existing==null) active.versions.forEach { dir ->
                ChoiceRow(active.versionTitle(dir)+" · "+active.audio.count { it.folder==dir },dir==main) { main=dir }
            }
            SimoPillButton(t.text(if(existing==null)"加入媒体库" else "补入新增文件"),{
                versions=false
                c.add(source,active,main.takeIf { existing==null },p,existing?.id,open)
            },Modifier.padding(16.dp).testTag("catalogConfirm"),enabled=!c.busy && active.files.isNotEmpty())
        }
    }
    if(browser && active!=null && source!=null) {
        val filtered=filter!="folder" || query.isNotBlank()
        val dirs=remember(active,path,filtered) {
            if(filtered) emptyList() else active.files.filter { it.path.inside(path) && it.folder!=path }
                .map { it.path.removePrefix(path.ifEmpty { "" }).trimStart('/').substringBefore('/') }.distinct()
        }
        val files=remember(active,path,query,filter) {
            active.files.filter { f ->
                (if(filtered) f.path.contains(query,true) else f.folder==path) && when(filter) {
                    "audio"->f.audio
                    "docs"->f.kind in listOf("pdf","text","document") || f.type in io.github.reyanna.simo.core.MediaClassification.subtitleTypes
                    "art"->f.kind=="image"
                    "other"->!f.audio && f.kind !in listOf("pdf","text","document","image") && f.type !in io.github.reyanna.simo.core.MediaClassification.subtitleTypes
                    else->true
                }
            }
        }
        SimoPage { Column {
            NavigationBar(t.text("作品文件"),::goBack) {
                if(existing==null) SymbolButton(Icons.Outlined.LibraryAdd,t.text("加入媒体库")) { versions=true }
            }
            SimoField(query,{query=it},t.text("搜索作品内全部文件"),Modifier.padding(horizontal=16.dp))
            SegmentedChoices(listOf("folder" to t.text("目录"),"audio" to t.text("音频"),"docs" to t.text("台本"),
                "art" to t.text("图片"),"other" to t.text("其他")),filter,Modifier.padding(12.dp)){filter=it}
            if(!filtered) Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal=12.dp)) {
                SimoControlText(active.name,Modifier.clickable { path=active.root }.padding(6.dp),style=SimoTheme.typography.footnote)
                val pieces=path.removePrefix(active.root).trimStart('/').split('/').filter { it.isNotEmpty() }
                pieces.forEachIndexed { i,part->SimoControlText("› "+part, Modifier.clickable {
                    path=active.root.childPath(pieces.take(i+1).joinToString("/"))
                }.padding(6.dp),style=SimoTheme.typography.footnote) }
            }
            CatalogProgress(c)
            key(path,query,filter) {
                LazyColumn {
                    items(dirs,key={ "d:"+it }) { dir->SimoActionRow(dir,leading={ Symbol(Icons.Outlined.Folder,null) },
                        onClick={path=path.childPath(dir)}) }
                    items(files,key={ "f:"+it.path }) { file->
                        val track=tracks[file.path]
                        SimoActionRow(file.name,subtitle=listOfNotNull(if(filtered) file.folder else null,
                            file.size?.let { android.text.format.Formatter.formatShortFileSize(context,it) },
                            if(file.audio && track==null) t.text("入库后播放") else null).joinToString(" · "),
                            leading={ Symbol(when {file.audio->Icons.Outlined.Audiotrack; file.kind=="image"->Icons.Outlined.Image
                                else->Icons.Outlined.Description},null) },
                            onClick=when {
                                !file.audio -> ({ preview=file })
                                track!=null -> ({ play(track.id) })
                                else -> ({ versions=true })
                            })
                    }
                    if(dirs.isEmpty() && files.isEmpty()) item { SimoText(t.text("没有匹配的文件"),Modifier.padding(20.dp)) }
                }
            }
        } }
        return
    }
    SimoPage { Column {
        NavigationBar(t.text("作品详情"),back)
        CatalogProgress(c)
        LazyColumn(contentPadding=PaddingValues(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
            item { Column(horizontalAlignment=Alignment.CenterHorizontally,modifier=Modifier.fillMaxWidth()) {
                MediaCover(image(first?.coverAssetPath ?: first?.coverPath) ?: c.artwork(p,library.settings),Modifier.size(220.dp,165.dp))
                SimoControlText(row.title,Modifier.padding(top=14.dp),style=SimoTheme.typography.headline)
                SimoControlText(listOfNotNull(row.code,row.circle,row.voices.joinToString(" / ").ifBlank { null }).joinToString(" · "),
                    Modifier.padding(top=6.dp),color=SimoTheme.colors.secondary,style=SimoTheme.typography.subheadline)
            } }
            if(p!=null) item { SimoGroupedCard {
                SimoActionRow(t.text("DLsite 已购"),subtitle=listOfNotNull(
                    dateLabel(p.purchased,true)?.let {t.text("购买日期")+" "+it},
                    dateLabel(p.released)?.let {t.text("发售日")+" "+it},
                    dateLabel(p.updated)?.let {t.text("更新日")+" "+it}).joinToString("\n"))
                SimoActionRow(t.text("补充官网资料"),onClick=if(c.busy)null else ({c.enrich(p.code)}))
            } }
            if(row.works.isNotEmpty()) item { SimoGroupedCard {
                row.works.forEach { work->SimoActionRow(t.text("在媒体库中打开"),subtitle=work.title,onClick={open(work.id)},
                    leading={Symbol(Icons.Outlined.LibraryMusic,null)}) }
            } }
            if(active!=null && source!=null) item { SimoGroupedCard {
                row.nas.forEach { n->
                    val src=library.networkSources.firstOrNull { it.id==n.sourceId }
                    ChoiceRow((src?.name ?: "NAS")+" / "+n.root,active.id==n.id) { selected=n.id }
                }
                if(active.checked) {
                    SimoActionRow(t.text("作品文件"),Modifier.testTag("catalogFiles"),subtitle=t.text("音轨")+" "+active.audio.size+" · "+t.text("附件")+" "+(active.files.size-active.audio.size),
                        leading={Symbol(Icons.Outlined.Folder,null)},onClick={ browser=true })
                    val plan = c.plans.singleOrNull { it.item.id == active.id }
                    if (active.files.isNotEmpty()) SimoPillButton(t.text(if (plan != null || existing != null) "更新作品内容" else "加入媒体库"),
                        { if (plan != null) c.checkUpdates(listOf(plan)) else if (existing == null) versions=true else inspect(false) },Modifier.padding(14.dp).testTag("catalogAdd"),!c.busy && source.enabled)
                }
                SimoActionRow(t.text(if(!source.enabled)"来源已停用" else if(active.checked)"重新核对音轨与附件" else "核对音轨与附件"),
                    Modifier.testTag("catalogCheck"),onClick=if(c.busy || !source.enabled)null else ({inspect(false)}))
            } }
            if (row.nas.isEmpty() && row.works.isEmpty()) item {
                SimoText(t.text("尚未找到文件。同步购买记录不会下载音频，请先加入作品文件或核对 NAS 目录。"))
            }
            item { SimoActionRow(t.text("目录设置"),onClick=settings,leading={Symbol(Icons.Outlined.Settings,null)}) }
        }
    } }
}
