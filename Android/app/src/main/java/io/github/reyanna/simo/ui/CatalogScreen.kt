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

internal fun dateLabel(value:Long?,purchase:Boolean=false):String? = value?.let {
    Instant.ofEpochMilli(it).atZone(if(purchase) ZoneId.systemDefault() else ZoneId.of("Asia/Tokyo"))
        .format(DateTimeFormatter.ofPattern("yyyy.MM.dd"))
}
enum class CatalogSort(val title:String) {
    DEFAULT("默认顺序"),PURCHASE("购买日期 · 最新在前"),PURCHASE_ASC("购买日期 · 最旧在前"),
    RELEASE("发售日 · 最新在前"),RELEASE_ASC("发售日 · 最旧在前"),
    UPDATE("更新日 · 最新在前"),UPDATE_ASC("更新日 · 最旧在前"),
    NAME("作品名 · 升序"),NAME_DESC("作品名 · 降序"),CODE("作品编号"),UNADDED("未入库优先");
    fun date(info:Purchase?)=when(this) {
        PURCHASE,PURCHASE_ASC -> info?.purchased
        RELEASE,RELEASE_ASC -> info?.released
        UPDATE,UPDATE_ASC -> info?.updated
        else -> null
    }
    fun ordered(rows:List<CatalogItem>):List<CatalogItem> = when(this) {
        DEFAULT->rows
        NAME,NAME_DESC -> rows.sortedWith { a,b->io.github.reyanna.simo.importing.MediaImportRules.naturalCompare(a.title,b.title) *
            (if(this==NAME) 1 else -1) }
        CODE -> rows.sortedBy { it.code ?: "\uffff" }
        UNADDED -> rows.sortedBy { it.works.isNotEmpty() }
        else -> rows.sortedWith(compareBy<CatalogItem> { date(it.purchase)==null }.thenBy {
            val v=date(it.purchase) ?: 0L
            if (this in listOf(PURCHASE_ASC,RELEASE_ASC,UPDATE_ASC)) v else -v
        })
    }
}

@Composable internal fun CatalogProgress(c:CatalogController) {
    val t=LocalStrings.current
    if(c.busy) Row(Modifier.fillMaxWidth().padding(horizontal=16.dp),verticalAlignment=Alignment.CenterVertically) {
        SimoControlText(t.text("正在处理…")+" "+c.progress,Modifier.weight(1f),style=SimoTheme.typography.footnote)
        SimoPillButton(t.text("取消"),{ c.cancel() })
    } else if(c.notice.isNotBlank()) SimoText(t.text(c.notice),Modifier.padding(horizontal=18.dp,vertical=6.dp),
        style=SimoTheme.typography.footnote,color=SimoTheme.colors.secondary)
}

internal fun directoryOrder(names: List<String>, prior: List<String>): List<String> {
    val rank = prior.withIndex().associate { it.value to it.index }
    return names.distinct().sortedWith(compareBy<String> { rank[it] ?: Int.MAX_VALUE }
        .thenBy { it.lowercase() }.thenBy { it })
}

internal fun mergingDirectoryOrder(prior: List<String>, moved: List<String>): List<String> {
    val visible = moved.toSet()
    val next = moved.iterator()
    val merged = prior.distinct().map { if (it in visible) next.next() else it }.toMutableList()
    while (next.hasNext()) merged += next.next()
    return merged
}

internal fun catalogFavorites(rows: List<CatalogItem>, library: LibrarySnapshot): Map<Long,List<CatalogItem>> {
    val result = mutableMapOf<Long,MutableList<CatalogItem>>()
    for (row in rows) {
        // A merged card can contain several language editions in the same or different folders.
        val folders = row.works.flatMap { work -> library.favoriteMembership[work.id].orEmpty()
            .ifEmpty { if (work.favorite) setOf(1L) else emptySet() } }.toSet()
        for (folder in folders) result.getOrPut(folder) { mutableListOf() }.add(row)
    }
    return result
}

@Composable internal fun CatalogScreen(c:CatalogController, library:LibrarySnapshot,items:List<CatalogItem>,
        onOpen:(String)->Unit,onSettings:()->Unit,image:(String?)->Any?) {
    val t=LocalStrings.current
    val scopes=listOf("all" to t.text("所有来源"),"library" to t.text("媒体库"),"local" to t.text("本机作品"),
        "nas" to "NAS","purchases" to t.text("DLsite 已购"),"available" to t.text("NAS 未入库"),"missing" to t.text("已购未找到文件"))
    val tabs=listOf("works" to t.text("作品"),"circle" to t.text("社团"),"voice" to t.text("声优"),"favorite" to t.text("收藏"))
    var range by rememberSaveable { mutableStateOf(library.settings["catalog.range"] ?: "all") }
    var sort by rememberSaveable { mutableStateOf(CatalogSort.entries.firstOrNull { it.name==library.settings["catalog.sort"] } ?: CatalogSort.DEFAULT) }
    var list by rememberSaveable { mutableStateOf(library.settings["catalog.list"]=="true") }
    val scope=rememberCoroutineScope()
    fun preference(key:String,v:String) { scope.launch { c.repo.setPreference(key,v) } }
    var tab by rememberSaveable { mutableStateOf("works") }
    var query by rememberSaveable { mutableStateOf("") }
    var menu by remember { mutableStateOf("") }
    var named by rememberSaveable { mutableStateOf<String?>(null) }
    var co by rememberSaveable { mutableStateOf<String?>(null) }
    var section by rememberSaveable { mutableStateOf("library") }
    var notAdded by rememberSaveable { mutableStateOf(false) }
    var favoriteId by rememberSaveable { mutableStateOf<Long?>(null) }
    val folder=library.favoriteGroups.firstOrNull { it.id == favoriteId && tab == "favorite" }
    val visibleScope=if(named==null) range else section
    val label=scopes.firstOrNull { it.first==visibleScope }?.second ?: scopes.first().second
    fun back() { if(co!=null) co=null else { named=null;notAdded=false } }
    BackHandler(named!=null || folder!=null) { if (folder!=null) favoriteId=null else back() }
    val tagged=remember(items,tab,named) {
        items.filter { row-> when(tab) {
            "favorite" -> row.favorite
            "voice" -> named==null || named in row.voices
            "circle" -> named==null || row.circle==named
            else -> true
        } }
    }
    val listing=named==null && tab in listOf("circle","voice")
    val filtered=remember(tagged,visibleScope,sort,query,notAdded,co,listing,tab) {
        val q=CatalogIdentity.normal(query)
        sort.ordered(tagged.filter { row ->
            row.inScope(visibleScope) && (!notAdded || row.works.isEmpty()) &&
                (co==null || if(tab=="voice") row.circle==co else co in row.voices) &&
                (listing || q.isBlank() || (listOfNotNull(row.title,row.code,row.circle)+row.voices+row.nas.map { it.name })
                    .any { q in CatalogIdentity.normal(it) })
        })
    }
    val favoriteRows = remember(filtered, tab, library.favoriteMembership) {
        if (tab == "favorite") catalogFavorites(filtered, library) else emptyMap()
    }
    val visible = if (folder == null) filtered else favoriteRows[folder.id].orEmpty()
    val keyName = if (tab == "voice") "library.directoryOrder.seiyuu" else "library.directoryOrder.circle"
    var arranging by remember(tab, named) { mutableStateOf(false) }
    var custom by remember(keyName) { mutableStateOf<List<String>?>(null) }
    val prior = custom ?: remember(keyName, library.settings[keyName]) {
        runCatching {
            val a = org.json.JSONArray(library.settings[keyName] ?: "[]")
            List(a.length()) { a.getString(it) }
        }.getOrDefault(emptyList())
    }
    val counts=remember(visible,listing,query,tab) {
        if(!listing) emptyMap() else visible.flatMap { if(tab=="voice") it.voices.distinct() else listOfNotNull(it.circle) }
            .filter { CatalogIdentity.normal(query) in CatalogIdentity.normal(it) }.groupingBy { it }.eachCount()
    }
    val groups = remember(counts.keys,prior) { directoryOrder(counts.keys.toList(),prior) }
    val flags=remember(c.plans) { c.plans.filter { it.flagged }.associate { it.workId to it.applicable } }
    val updates=remember(visible,flags) { visible.flatMap { it.works }.map { it.id }.filter { it in flags }.toSet() }
    val partners=remember(named,tagged,tab) {
        if(named==null) emptyList() else tagged.flatMap { if(tab=="circle") it.voices else listOfNotNull(it.circle) }.distinct().sorted()
    }
    val choices=remember(tagged,named,t) { listOf("library" to t.text("媒体库"),"nas" to "NAS","purchases" to t.text("DLsite 已购")) }
    fun model(item:CatalogItem):Any? {
        val w=item.works.firstOrNull { it.coverAssetPath != null || it.coverPath != null }
        return image(w?.coverAssetPath ?: w?.coverPath) ?: c.artwork(item.purchase,library.settings)
    }
    fun summary(row:CatalogItem):String = listOfNotNull(
        row.works.mapNotNull { flags[it.id] }.takeIf { it.isNotEmpty() }?.let { values -> t.text(if (true in values) "有更新" else "待核对") },
        if(row.works.isNotEmpty()) t.text("已入库") else null,
        if(row.hasLocal) t.text("本机") else null,if(row.onNas) "NAS" else null, if(row.purchase!=null) t.text("已购") else null,
        dateLabel(sort.date(row.purchase),sort==CatalogSort.PURCHASE || sort==CatalogSort.PURCHASE_ASC)).joinToString(" · ")
    SimoPage { Column(Modifier.fillMaxSize()) {
        if(folder!=null) NavigationBar(folder.name, { favoriteId=null }) {
            SymbolButton(Icons.Outlined.Sort,t.text("排序与显示")) { menu="sort" }
        } else if(named==null) SimoNavigationTitle(t.text("作品目录")) {
            SymbolButton(Icons.Outlined.Settings,t.text("目录设置"),Modifier.testTag("catalogSettings"),onSettings)
            SymbolButton(Icons.Outlined.Sort,t.text("排序与显示"),Modifier.testTag("catalogSort")) { menu="sort" }
            SymbolButton(Icons.Outlined.FilterAlt,t.text("作品范围"),Modifier.testTag("catalogScope")) { menu="range" }
        } else NavigationBar(named.orEmpty(),::back) {
            if(partners.isNotEmpty()) SymbolButton(Icons.Outlined.People,t.text("合作作品")) { menu="partner" }
            SymbolButton(Icons.Outlined.Sort,t.text("排序与显示")) { menu="sort" }
        }
        SegmentedChoices(if(named==null) tabs else choices,if(named==null) tab else section,Modifier.padding(horizontal=16.dp)) {
            if(named==null) { tab=it;query="";favoriteId=null } else { section=it;notAdded=false }
        }
        SimoField(query,{query=it},t.text("搜索作品、编号、社团或声优"),Modifier.padding(horizontal=16.dp,vertical=6.dp))
        Row(Modifier.fillMaxWidth().padding(horizontal=16.dp),verticalAlignment=Alignment.CenterVertically) {
            SimoControlText(listOfNotNull(label,co,(if(listing) groups.size else visible.size).toString()).joinToString(" · "),
                Modifier.weight(1f).clickable { menu=if(named==null) "range" else "partner" }.padding(vertical=7.dp),
                color=SimoTheme.colors.secondary,style=SimoTheme.typography.footnote)
            if (tab=="works" && updates.isNotEmpty()) SimoControlText(t.text("更新作品内容")+" · "+updates.size,
                Modifier.testTag("batchUpdates").clickable(enabled=!c.busy) { c.selectUpdates(updates) }.padding(6.dp),
                color=SimoTheme.colors.iconTint,style=SimoTheme.typography.footnote)
            if (listing && (groups.size>1 || arranging)) SimoPillButton(t.text(if(arranging) "完成" else "调整顺序"),
                { arranging = !arranging }, Modifier.testTag("directoryOrder"))
            if (named!=null && section!="library") SimoControlText((if(notAdded)"✓ " else "")+t.text("仅看未入库"),
                Modifier.clickable { notAdded=!notAdded }.padding(6.dp),color=SimoTheme.colors.iconTint,style=SimoTheme.typography.footnote)
        }
        CatalogProgress(c)
        key(tab,visibleScope,named,query,co,sort,folder?.id) {
            when {
                !c.ready -> SimoText(t.text("正在读取…"),Modifier.padding(20.dp))
                tab == "favorite" && folder == null -> LazyColumn(Modifier.weight(1f)) {
                    items(library.favoriteGroups.sortedBy { it.sortOrder }, key={ it.id }) { group ->
                        val members = favoriteRows[group.id].orEmpty()
                        val cover = members.firstNotNullOfOrNull { model(it) }
                        SimoActionRow(group.name, Modifier.testTag("catalogFavorite-"+group.id),
                            subtitle=members.size.toString(), leading={ MediaCover(cover,Modifier.size(80.dp,60.dp)) },
                            onClick={ favoriteId=group.id })
                        SimoSeparator()
                    }
                }
                visible.isEmpty() || listing && groups.isEmpty() -> Column(Modifier.padding(20.dp)) {
                    SimoText(t.text(if(items.isEmpty()) "连接 DLsite 或选择 NAS 文件夹，也可以直接浏览媒体库作品。" else "当前范围内没有匹配的作品。"))
                    SimoPillButton(t.text("目录设置"),onSettings,Modifier.padding(vertical=14.dp))
                }
                listing -> LazyColumn(Modifier.weight(1f)) {
                    itemsIndexed(groups,key={ _, name -> name }) { index, name ->
                        SimoActionRow(name,Modifier.testTag("catalogDirectory-"+name),subtitle=counts[name].toString(),
                            trailing={
                                if (arranging) CollectionOrderHandle(index, groups.size) { offset ->
                                    val target=index+offset
                                    if (target in groups.indices) {
                                        val moved=groups.toMutableList().apply { add(target,removeAt(index)) }
                                        val merged=mergingDirectoryOrder(prior,moved)
                                        custom=merged
                                        preference(keyName, org.json.JSONArray(merged).toString())
                                    }
                                } else Symbol(Icons.Outlined.ChevronRight,null)
                            }, onClick=if(arranging) null else ({
                        named=name;query=""
                        section=when(range) {
                            "nas","available" -> "nas"
                            "purchases","missing" -> "purchases"
                            else -> if(items.any { it.works.isNotEmpty() && (if(tab=="voice") name in it.voices else name==it.circle) }) "library"
                                else if(items.any { it.onNas && (if(tab=="voice") name in it.voices else name==it.circle) }) "nas" else "purchases"
                        }
                    })) }
                }
                list -> LazyColumn(Modifier.weight(1f)) {
                    items(visible,key={it.key}) { row ->
                        SimoActionRow(row.title,Modifier.testTag("catalogItem-"+row.key),subtitle=listOfNotNull(row.code,summary(row)).joinToString(" · "),
                            leading={MediaCover(model(row),Modifier.size(76.dp,57.dp))},onClick={onOpen(row.key)})
                    }
                }
                else -> LazyVerticalGrid(GridCells.Adaptive(148.dp),Modifier.weight(1f),contentPadding=PaddingValues(14.dp),
                        horizontalArrangement=Arrangement.spacedBy(12.dp),verticalArrangement=Arrangement.spacedBy(16.dp)) {
                    items(visible,key={it.key}) { row ->
                        Column(Modifier.clip(RoundedCornerShape(10.dp)).clickable { onOpen(row.key) }.testTag("catalogItem-"+row.key)) {
                            MediaCover(model(row),Modifier.fillMaxWidth().aspectRatio(4f/3))
                            SimoControlText(row.title,Modifier.padding(top=6.dp),maxLines=3,style=SimoTheme.typography.subheadline)
                            SimoControlText(summary(row),style=SimoTheme.typography.caption2,color=SimoTheme.colors.secondary)
                        }
                    }
                }
            }
        }
    } }
    if(menu=="sort") SimoChoiceDialog(t.text("排序与显示"),{menu=""}) {
        ChoiceRow(t.text(if(list)"切换为封面" else "切换为列表")) { list=!list;preference("catalog.list",list.toString());menu="" }
        CatalogSort.entries.forEach { order-> ChoiceRow(t.text(order.title),sort==order) {
            sort=order;preference("catalog.sort",order.name);menu=""
        } }
    }
    if(menu=="range") SimoChoiceDialog(t.text("作品范围"),{menu=""}) {
        scopes.forEach { (k,v)->ChoiceRow(v,k==range) { range=k;preference("catalog.range",k);menu="" } }
    }
    if(menu=="partner") SimoChoiceDialog(t.text("合作作品"),{menu=""}) {
        ChoiceRow(t.text("不限合作对象"),co==null){co=null;menu=""}
        partners.forEach { partner->ChoiceRow(partner,partner==co){co=partner;menu=""} }
    }
}
