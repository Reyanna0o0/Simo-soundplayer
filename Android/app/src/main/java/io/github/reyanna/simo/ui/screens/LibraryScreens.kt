@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package io.github.reyanna.simo.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import coil3.compose.AsyncImage
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.reyanna.simo.data.*
import io.github.reyanna.simo.ui.LocalStrings
import io.github.reyanna.simo.ui.components.*
import io.github.reyanna.simo.ui.theme.SimoTheme
import kotlinx.coroutines.launch
import kotlinx.coroutines.isActive
import java.text.Collator
import java.util.Locale

enum class WorkAction { Edit, Relink, ImportScript, Favorites, Remove }

data class LibraryActions(
    val onImport: (LibraryKind) -> Unit,
    val onOpenWork: (Long) -> Unit,
    val onPlayWork: (Long) -> Unit,
    val onWorkAction: (WorkRecord, WorkAction) -> Unit,
    val onOpenCreator: (Long) -> Unit,
    val onCreateCreator: () -> Unit,
    val onCreateFavoriteGroup: (String) -> Unit,
    val onSettingChanged: (String, String) -> Unit,
    val imageModel: (String?) -> Any?,
    val onFavoriteGroupAction: (FavoriteGroup, CollectionAction) -> Unit = { _, _ -> },
    val onReorderFavoriteGroups: (List<Long>) -> Unit = {},
)

data class WorkDetailActions(
    val onBack: () -> Unit,
    val onPlayTrack: (Long) -> Unit,
    val onPlayWork: (Long) -> Unit,
    val onEditWork: () -> Unit,
    val onToggleFavorite: () -> Unit,
    val onOpenAttachment: (Long) -> Unit,
    val onAddMedia: () -> Unit,
    val onImportScript: () -> Unit,
    val onRelink: () -> Unit,
    val onOrganize: () -> Unit,
    val onRemove: () -> Unit,
    val onOpenCreator: (Long) -> Unit,
    val imageModel: (String?) -> Any?,
    val onRelinkFile: (MediaRef) -> Unit = {},
    val probeFiles: suspend () -> Map<MediaRef,io.github.reyanna.simo.importing.LocalFileAvailability> = { emptyMap() },
    val onCallProfile: () -> Unit = {},
    val onManageNetwork: () -> Unit = {},
    val onImportSubtitle: (Long) -> Unit = {},
    val onMoveMedia: (MediaRef, String?) -> Unit = { _, _ -> },
    val onCreateCategory: (String) -> Unit = {},
    val onRenameCategory: (String, String) -> Unit = { _, _ -> },
    val onReorderCategories: (List<String>) -> Unit = {},
    val onRemoveMedia: (MediaRef) -> Unit = {},
    val onReorderMedia: (List<String>, List<WorkMediaOrder>, List<String>, List<WorkMediaOrder>) -> Unit = { _, _, _, _ -> },
)

@Composable
fun LibraryScreen(snapshot: LibrarySnapshot, actions: LibraryActions, modifier: Modifier = Modifier) {
    val text = LocalStrings.current
    var kind by rememberSaveable { mutableStateOf(LibraryKind.from(snapshot.settings["library.current"])) }
    var section by rememberSaveable { mutableStateOf("works") }
    var searchVisible by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var sort by rememberSaveable { mutableStateOf(enumValues<WorkSort>().firstOrNull { it.name == snapshot.settings["library.sort"] } ?: WorkSort.ADDED_RECENTLY) }
    var filter by rememberSaveable { mutableStateOf(enumValues<WorkFilter>().firstOrNull { it.name == snapshot.settings["library.filter"] } ?: WorkFilter.ALL) }
    var covers by rememberSaveable { mutableStateOf(snapshot.settings["library.display"] != "list") }
    var popup by remember { mutableStateOf<String?>(null) }
    var selectedTag by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedGroup by rememberSaveable { mutableStateOf<Long?>(null) }
    var menuWork by remember { mutableStateOf<WorkRecord?>(null) }
    var newGroup by remember { mutableStateOf(false) }
    var managingGroups by remember(kind, section) { mutableStateOf(false) }
    var favoriteMenu by remember { mutableStateOf<FavoriteGroup?>(null) }
    var orderingDirectory by remember(kind, section) { mutableStateOf(false) }
    var directoryOverrides by remember { mutableStateOf<Map<String, List<String>>>(emptyMap()) }
    fun <T> orderedDirectory(key: String, values: List<T>, id: (T) -> String): List<T> {
        val order = directoryOverrides[key] ?: runCatching {
            val array = org.json.JSONArray(snapshot.settings["library.directoryOrder.$key"] ?: "[]")
            (0 until array.length()).map { array.getString(it) }
        }.getOrDefault(emptyList())
        val positions = order.withIndex().associate { it.value to it.index }
        return values.sortedBy { positions[id(it)] ?: Int.MAX_VALUE }
    }
    fun saveDirectory(key: String, ids: List<String>) {
        val prior = directoryOverrides[key] ?: runCatching {
            val array = org.json.JSONArray(snapshot.settings["library.directoryOrder.$key"] ?: "[]")
            (0 until array.length()).map { array.getString(it) }
        }.getOrDefault(emptyList())
        val visible = ids.toSet(); val next = ids.iterator()
        val merged = prior.map { if (it in visible && next.hasNext()) next.next() else it }.toMutableList()
        while (next.hasNext()) merged += next.next()
        directoryOverrides = directoryOverrides + (key to merged)
        actions.onSettingChanged("library.directoryOrder.$key", org.json.JSONArray(merged).toString())
    }
    var orderOverride by remember(kind) { mutableStateOf<List<Long>?>(null) }
    var preferencesLoaded by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(snapshot.loading) {
        if (!snapshot.loading && !preferencesLoaded) {
            kind = LibraryKind.from(snapshot.settings["library.current"])
            sort = WorkSort.entries.firstOrNull { it.name == snapshot.settings["library.sort"] } ?: WorkSort.ADDED_RECENTLY
            filter = WorkFilter.entries.firstOrNull { it.name == snapshot.settings["library.filter"] } ?: WorkFilter.ALL
            covers = snapshot.settings["library.display"] != "list"
            preferencesLoaded = true
        }
    }
    val customOrder = orderOverride ?: snapshot.settings["library.order.${kind.raw}"]?.split(',')?.mapNotNull(String::toLongOrNull).orEmpty()
    val visible = remember(snapshot.works, snapshot.creators, snapshot.favoriteMembership, kind, query, sort, filter, selectedTag, selectedGroup, customOrder, section) {
        val creators = snapshot.creators.associateBy { it.id }
        val q = query.trim()
        val candidates = snapshot.works.filter { work ->
            work.libraryKind == kind && matchesSearch(work, creators[work.creatorId]?.name, q) && when (filter) {
                WorkFilter.ALL -> true
                WorkFilter.FAVORITE -> work.favorite
                WorkFilter.LISTENING -> work.hasResumePoint && !work.listened
                WorkFilter.UNLISTENED -> !work.listened && !work.hasResumePoint
                WorkFilter.LISTENED -> work.listened
            } && (selectedTag == null || when (section) {
                "circles" -> (work.circleName?.takeIf { it.isNotBlank() } ?: "") == selectedTag
                "performers" -> if (selectedTag == "") work.seiyuuNames.isEmpty() else selectedTag in work.seiyuuNames
                else -> true
            }) && (selectedGroup == null || snapshot.favoriteMembership[work.id]?.contains(selectedGroup) == true)
        }
        val positions = customOrder.withIndex().associate { it.value to it.index }
        when (sort) {
            WorkSort.RECENTLY_PLAYED -> candidates.sortedByDescending { it.lastPlayedAtMs ?: 0 }
            WorkSort.ADDED_RECENTLY -> candidates.sortedByDescending { it.createdAtMs }
            WorkSort.TITLE -> candidates.sortedWith { a, b -> naturalCompare(a.title, b.title) }
            WorkSort.CUSTOM -> candidates.sortedWith(compareBy<WorkRecord> { positions[it.id] ?: Int.MAX_VALUE }.thenByDescending { it.createdAtMs })
        }
    }
    fun switchLibrary(next: LibraryKind) {
        kind = next; section = "works"; selectedTag = null; selectedGroup = null
        actions.onSettingChanged("library.current", next.raw)
    }
    val isPersonal = kind == LibraryKind.PERSONAL
    val sections = if (isPersonal) listOf("works" to "所有作品", "creators" to "创作者", "favorites" to "收藏")
        else listOf("works" to "作品", "circles" to "社团", "performers" to "声优", "favorites" to "收藏")
    SimoPage(modifier) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 20.dp, top = 8.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f).heightIn(min = 44.dp).clickable { popup = "library" }, horizontalAlignment = Alignment.Start) {
                    SimoControlText(text.text(if (isPersonal) "个人音声" else "社团作品"), color = SimoTheme.colors.titleInk,
                        style = SimoTheme.typography.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Symbol(Icons.Outlined.KeyboardArrowDown, text.text("切换媒体库"), Modifier.size(14.dp).padding(start = 2.dp))
                }
                Row(Modifier.clip(CircleShape).background(SimoTheme.colors.surface.copy(alpha = 0.8f))) {
                    SymbolButton(Icons.Outlined.Search, text.text("搜索作品")) { searchVisible = !searchVisible; if (!searchVisible) query = "" }
                    if (section != "favorites") SymbolButton(Icons.Outlined.FilterList, text.text("排序与筛选")) { popup = "sort" }
                    if (!isPersonal && section == "works") SymbolButton(if (covers) Icons.Outlined.ViewList else Icons.Outlined.GridView,
                        text.text(if (covers) "切换为横向列表" else "切换为封面卡片")) {
                        covers = !covers; actions.onSettingChanged("library.display", if (covers) "covers" else "list")
                    }
                    SymbolButton(Icons.Outlined.Add, text.text("导入作品")) { actions.onImport(kind) }
                }
            }
            if (searchVisible) SimoField(query, { query = it; section = "works"; selectedTag = null; selectedGroup = null },
                text.text(if (isPersonal) "搜索作品 / 创作者" else "搜索标题 / 声优 / 社团 / 作品编号"), Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            if (isPersonal && query.isEmpty()) {
                val recentIds = snapshot.works.filter { it.libraryKind == kind && it.lastPlayedAtMs != null }
                    .sortedByDescending { it.lastPlayedAtMs }.mapNotNull { it.creatorId }.distinct().take(8)
                val recent = recentIds.mapNotNull { id -> snapshot.creators.firstOrNull { it.id == id } }
                if (recent.isNotEmpty()) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    recent.forEach { creator -> Column(Modifier.width(64.dp).clickable { actions.onOpenCreator(creator.id) }, horizontalAlignment = Alignment.CenterHorizontally) {
                        CreatorAvatar(creator, actions.imageModel, Modifier.size(46.dp))
                        SimoText(creator.name, Modifier.padding(top = 5.dp), style = SimoTheme.typography.caption2, maxLines = 1)
                    } }
                }
            }
            SegmentedChoices(sections.map { it.first to text.text(it.second) }, section, Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                section = it; selectedTag = null; selectedGroup = null
            }
            if (query.isNotBlank()) {
                val otherCount = snapshot.works.count { it.libraryKind != kind && matchesSearch(it, snapshot.creators.firstOrNull { c -> c.id == it.creatorId }?.name, query) }
                if (otherCount > 0) SimoActionRow(text.text("%@还有 %lld 个匹配作品", text.text(if (isPersonal) "社团作品" else "个人音声"), otherCount),
                    onClick = { switchLibrary(if (isPersonal) LibraryKind.COLLECTION else LibraryKind.PERSONAL) },
                    trailing = { Symbol(Icons.Outlined.ArrowForward, null) })
            }
            if (selectedTag != null || selectedGroup != null) SimoActionRow(selectedTag?.takeIf { it.isNotEmpty() }
                ?: snapshot.favoriteGroups.firstOrNull { it.id == selectedGroup }?.name ?: text.text("待填写"),
                onClick = { selectedTag = null; selectedGroup = null }, leading = { Symbol(Icons.Outlined.ArrowBack, text.text("返回")) })
            when {
                snapshot.loading -> EmptyLibraryState(text.text("正在读取作品…"))
                snapshot.error != null -> EmptyLibraryState(snapshot.error)
                section == "creators" -> {
                    val creators = orderedDirectory("creator", snapshot.creators) { it.id.toString() }
                    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp)) {
                        item { Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            SimoPillButton(text.text("新建创作者"), actions.onCreateCreator, enabled = !orderingDirectory)
                            Spacer(Modifier.weight(1f))
                            SimoPillButton(text.text(if (orderingDirectory) "完成" else "调整顺序"), { orderingDirectory = !orderingDirectory }, enabled = orderingDirectory || creators.size > 1)
                        } }
                        items(creators, key = { it.id }) { creator ->
                            SimoActionRow(creator.name, subtitle = creator.note.takeIf { it.isNotBlank() }, onClick = { actions.onOpenCreator(creator.id) },
                                leading = { CreatorAvatar(creator, actions.imageModel, Modifier.size(48.dp)) }, trailing = {
                                    if (orderingDirectory) CollectionOrderHandle(creators.indexOf(creator), creators.size) { offset -> saveDirectory("creator", creators.moving(creators.indexOf(creator), offset).map { it.id.toString() }) }
                                    else Symbol(Icons.Outlined.ChevronRight, null)
                                })
                            SimoSeparator(Modifier.padding(start = 68.dp))
                        }
                    }
                }
                section == "favorites" && selectedGroup == null -> {
                    val groups = snapshot.favoriteGroups.sortedBy { it.sortOrder }
                    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp)) {
                        item { Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            SimoPillButton(text.text("新建收藏夹"), { newGroup = true })
                            Spacer(Modifier.weight(1f))
                            SimoPillButton(text.text(if (managingGroups) "完成" else "管理分类"), { managingGroups = !managingGroups })
                        } }
                        items(groups, key = { it.id }) { group ->
                            val works = snapshot.works.filter { it.libraryKind == kind && snapshot.favoriteMembership[it.id]?.contains(group.id) == true }
                            Box(Modifier.combinedClickable(onClick = { if (managingGroups) favoriteMenu = group else selectedGroup = group.id }, onLongClick = { favoriteMenu = group })) {
                                SimoActionRow(group.name, subtitle = text.text("{#0} 部", works.size),
                                    leading = { MediaCover(works.firstOrNull()?.let { work -> actions.imageModel(if (isPersonal) snapshot.creators.firstOrNull { it.id == work.creatorId }?.effectiveCoverAssetPath else work.coverAssetPath ?: work.coverPath) }, Modifier.size(80.dp, 60.dp)) },
                                    trailing = {
                                        if (managingGroups) {
                                            if (group.id != 1L) SymbolButton(Icons.Outlined.RemoveCircleOutline, text.text("删除")) { actions.onFavoriteGroupAction(group, CollectionAction.Remove) }
                                            CollectionOrderHandle(groups.indexOf(group), groups.size) { offset -> actions.onReorderFavoriteGroups(groups.moving(groups.indexOf(group), offset).map { it.id }) }
                                        } else Symbol(Icons.Outlined.ChevronRight, null)
                                    })
                            }
                            SimoSeparator()
                        }
                    }
                }
                section in listOf("circles", "performers") && selectedTag == null -> {
                    val directoryKey = if (section == "circles") "circle" else "seiyuu"
                    val alphabetical = visible.flatMap { if (section == "circles") listOf(it.circleName?.takeIf(String::isNotBlank) ?: "") else it.seiyuuNames.ifEmpty { listOf("") } }.distinct()
                        .sortedWith { a, b -> if (a.isEmpty()) 1 else if (b.isEmpty()) -1 else naturalCompare(a, b) }
                    val names = orderedDirectory(directoryKey, alphabetical) { it }
                    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp)) {
                        item { Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) { SimoPillButton(text.text(if (orderingDirectory) "完成" else "调整顺序"), { orderingDirectory = !orderingDirectory }, enabled = orderingDirectory || names.size > 1) } }
                        items(names, key = { it }) { name ->
                            val count = visible.count { if (section == "circles") (it.circleName?.takeIf(String::isNotBlank) ?: "") == name else if (name.isEmpty()) it.seiyuuNames.isEmpty() else name in it.seiyuuNames }
                            SimoActionRow(name.ifEmpty { text.text("待填写") }, onClick = { selectedTag = name },
                                leading = { Symbol(if (section == "circles") Icons.Outlined.Groups else Icons.Outlined.Mic, null) },
                                trailing = { Row(verticalAlignment = Alignment.CenterVertically) { SimoControlText(text.text("{#0} 部", count), color = SimoTheme.colors.secondary)
                                    if (orderingDirectory) CollectionOrderHandle(names.indexOf(name), names.size) { offset -> saveDirectory(directoryKey, names.moving(names.indexOf(name), offset)) }
                                    else Symbol(Icons.Outlined.ChevronRight, null) } })
                            SimoSeparator()
                        }
                    }
                }
                visible.isEmpty() -> EmptyLibraryState(text.text(if (query.isNotBlank() || filter != WorkFilter.ALL) "没有符合条件的作品" else "还没有导入作品"),
                    action = { SimoPillButton(text.text("导入作品"), { actions.onImport(kind) }) })
                else -> WorkCollection(visible, snapshot, isPersonal, covers, actions.imageModel, reorderEnabled = sort == WorkSort.CUSTOM,
                    onOpen = { if (isPersonal) actions.onPlayWork(it.id) else actions.onOpenWork(it.id) }, onMenu = { menuWork = it },
                    onReorder = { ids ->
                        val visibleIds = ids.toSet()
                        val positions = customOrder.withIndex().associate { it.value to it.index }
                        val all = snapshot.works.filter { it.libraryKind == kind }
                            .sortedWith(compareBy<WorkRecord> { positions[it.id] ?: Int.MAX_VALUE }.thenByDescending { it.createdAtMs })
                        val replacement = ids.iterator()
                        val merged = all.map { if (it.id in visibleIds && replacement.hasNext()) replacement.next() else it.id }
                        orderOverride = merged; sort = WorkSort.CUSTOM
                        actions.onSettingChanged("library.sort", sort.name)
                        actions.onSettingChanged("library.order.${kind.raw}", merged.joinToString(","))
                    })
            }
        }
    }
    when (popup) {
        "library" -> SimoChoiceDialog(text.text("切换媒体库"), { popup = null }) {
            LibraryKind.entries.forEach { value -> ChoiceRow(text.text(if (value == LibraryKind.PERSONAL) "个人音声" else "社团作品"), value == kind) { switchLibrary(value); popup = null } }
        }
        "sort" -> SimoChoiceDialog(text.text("排序与筛选"), { popup = null }) {
            WorkSort.entries.forEach { value -> ChoiceRow(text.text(sortTitle(value)), sort == value) { sort = value; actions.onSettingChanged("library.sort", value.name); popup = null } }
            SimoSeparator()
            WorkFilter.entries.forEach { value -> ChoiceRow(text.text(filterTitle(value)), filter == value) { filter = value; actions.onSettingChanged("library.filter", value.name); popup = null } }
        }
    }
    menuWork?.let { work -> SimoChoiceDialog(work.title, { menuWork = null }) {
        ChoiceRow(text.text("作品信息、字幕与附件")) { menuWork = null; actions.onOpenWork(work.id) }
        listOf(WorkAction.Edit to "编辑作品资料", WorkAction.Relink to "重新关联文件", WorkAction.ImportScript to "导入作品台本",
            WorkAction.Favorites to if (work.favorite) "管理收藏" else "收藏作品", WorkAction.Remove to "从库中移除").forEach { (action, title) ->
            ChoiceRow(text.text(title), destructive = action == WorkAction.Remove) { menuWork = null; actions.onWorkAction(work, action) }
        }
    } }
    favoriteMenu?.let { group -> SimoChoiceDialog(group.name, { favoriteMenu = null }) {
        ChoiceRow(text.text("重命名")) { favoriteMenu = null; actions.onFavoriteGroupAction(group, CollectionAction.Rename) }
        if (group.id != 1L) ChoiceRow(text.text("删除"), destructive = true) { favoriteMenu = null; actions.onFavoriteGroupAction(group, CollectionAction.Remove) }
    } }
    if (newGroup) NameDialog(text.text("新建收藏夹"), { newGroup = false }) { name -> actions.onCreateFavoriteGroup(name); newGroup = false }
}

@Composable
internal fun WorkCollection(
    works: List<WorkRecord>, snapshot: LibrarySnapshot, personal: Boolean, covers: Boolean,
    imageModel: (String?) -> Any?, onOpen: (WorkRecord) -> Unit, onMenu: (WorkRecord) -> Unit,
    onReorder: (List<Long>) -> Unit,
    reorderEnabled: Boolean,
    header: (@Composable () -> Unit)? = null,
) {
    val text = LocalStrings.current
    val density = LocalDensity.current
    val grid = rememberLazyGridState()
    val lifecycle = LocalLifecycleOwner.current
    var drag by remember { mutableStateOf<WorkCollectionDrag?>(null) }
    val ids = works.map { it.id }
    val currentIds by rememberUpdatedState(ids)
    val currentEnabled by rememberUpdatedState(reorderEnabled)
    val commit by rememberUpdatedState(onReorder)
    val privacy = snapshot.settings["obscureWorkCovers"] == "true"
    fun hover(pointer: Offset) {
        val session = drag ?: return
        val contentX = pointer.x - with(density) { 16.dp.toPx() }
        val contentY = pointer.y + grid.layoutInfo.viewportStartOffset
        val item = grid.layoutInfo.visibleItemsInfo.firstOrNull { contentX >= it.offset.x && contentX < it.offset.x + it.size.width && contentY >= it.offset.y && contentY < it.offset.y + it.size.height }
        val target = item?.key as? Long
        val after = item != null && contentY >= item.offset.y + item.size.height / 2f
        drag = session.copy(pointer = pointer, target = target?.takeIf { reorderWorkIds(session.ids, session.moving, it, after) != null }, after = after)
    }
    LaunchedEffect(ids, reorderEnabled) { if (!reorderEnabled || drag?.ids?.let { it != ids } == true) drag = null }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) drag = null }
        lifecycle.lifecycle.addObserver(observer)
        onDispose { lifecycle.lifecycle.removeObserver(observer); drag = null }
    }
    LaunchedEffect(drag != null) {
        while (isActive && drag != null) {
            withFrameNanos { }
            val session = drag ?: break
            val viewport = grid.layoutInfo
            val step = WorkDetailReorder.scrollPixelsPerFrame(session.pointer.y, 0f, viewport.viewportSize.height.toFloat(), density.density)
            if (step != 0f) { grid.scrollBy(step); hover(session.pointer) }
        }
    }
    val reorderModifier = if (!reorderEnabled) Modifier else Modifier.pointerInput(reorderEnabled) {
        detectDirectReorderGestures(onDragStart = { point ->
            val contentX = point.x - with(density) { 16.dp.toPx() }
            val contentY = point.y + grid.layoutInfo.viewportStartOffset
            val item = grid.layoutInfo.visibleItemsInfo.firstOrNull { contentX >= it.offset.x && contentX < it.offset.x + it.size.width && contentY >= it.offset.y && contentY < it.offset.y + it.size.height }
            val id = item?.key as? Long
            if (id != null && id in currentIds) { drag = WorkCollectionDrag(currentIds, id, point); true } else false
        }, onDrag = { change, amount -> if (drag != null) { change.consume(); hover(drag!!.pointer + amount) } },
            onDragEnd = {
                val session = drag; drag = null
                if (session != null && currentEnabled && session.ids == currentIds) session.target?.let { target ->
                    reorderWorkIds(session.ids, session.moving, target, session.after)?.let(commit)
                }
            }, onDragCancel = { drag = null })
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val columns = when {
            personal || !covers || SimoDynamicType.isAccessibility -> GridCells.Fixed(1)
            maxWidth < 600.dp -> GridCells.Fixed(2)
            else -> GridCells.Adaptive(168.dp)
        }
        LazyVerticalGrid(columns, Modifier.fillMaxSize().then(reorderModifier).testTag("workCollectionScroll"), state = grid, contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            if (header != null) item(key = "header", span = { GridItemSpan(maxLineSpan) }) { header() }
            if (reorderEnabled) item(key = "orderingHint", span = { GridItemSpan(maxLineSpan) }) { SimoControlText(text.text("长按作品卡片拖动排序"), Modifier.testTag("mediaWorkOrderingHint"), style = SimoTheme.typography.caption, color = SimoTheme.colors.secondary) }
            items(works, key = { it.id }) { work ->
                val updateTag = snapshot.catalogUpdates[work.id]?.let { text.text(if (it) "有更新" else "待核对") + " · " }.orEmpty()
                val creator = snapshot.creators.firstOrNull { it.id == work.creatorId }
                val cover = imageModel(if (personal) creator?.effectiveCoverAssetPath ?: creator?.avatarAssetPath else work.coverAssetPath ?: work.coverPath)
                val highlighted = if (drag?.moving == work.id) Modifier.border(2.dp, SimoTheme.colors.iconTint, RoundedCornerShape(14.dp)) else Modifier
                Box(Modifier.fillMaxWidth().testTag("workCard-${work.id}").semantics {
                    if (reorderEnabled) customActions = buildList {
                        val index = ids.indexOf(work.id)
                        if (index > 0) add(CustomAccessibilityAction(text.text("上移")) { reorderWorkIds(currentIds, work.id, ids[index - 1], false)?.let(commit); true })
                        if (index < ids.lastIndex) add(CustomAccessibilityAction(text.text("下移")) { reorderWorkIds(currentIds, work.id, ids[index + 1], true)?.let(commit); true })
                    }
                }) {
                if (personal) Row(highlighted.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(SimoTheme.colors.groupedCard).heightIn(min = 116.dp)) {
                    Column(Modifier.weight(1f).clickable { onOpen(work) }.padding(start = 16.dp, end = 13.dp, top = 12.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            CreatorAvatar(creator, imageModel, Modifier.size(34.dp))
                            SimoText(creator?.name ?: text.text("创作者待填写"), color = SimoTheme.colors.secondary, style = SimoTheme.typography.subheadline, maxLines = 2)
                        }
                        SimoText(work.title, style = SimoTheme.typography.headline)
                        SimoText(updateTag + workFacts(work), color = SimoTheme.colors.secondary, style = SimoTheme.typography.caption)
                    }
                    SymbolButton(Icons.Outlined.MoreHoriz, text.text("作品菜单"), Modifier.padding(top = 8.dp, end = 8.dp)) { onMenu(work) }
                } else if (covers) Column(highlighted.clickable(onClick = { onOpen(work) }), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Box(Modifier.fillMaxWidth().aspectRatio(4f / 3f), contentAlignment = Alignment.Center) {
                        MediaCover(cover, Modifier.fillMaxSize(0.97f), privacy)
                        if (work.favorite) Symbol(Icons.Outlined.Favorite, text.text("已收藏"), Modifier.align(Alignment.BottomEnd).padding(8.dp).size(18.dp))
                        if (work.hasResumePoint) SimoText(text.text("续播"), Modifier.align(Alignment.BottomStart).padding(8.dp)
                            .clip(CircleShape).background(Color.Black.copy(alpha = 0.55f)).padding(horizontal = 6.dp, vertical = 3.dp), color = Color.White, style = SimoTheme.typography.caption2)
                        SymbolButton(Icons.Outlined.MoreHoriz, text.text("作品菜单"), Modifier.align(Alignment.TopEnd)) { onMenu(work) }
                    }
                    SimoText(work.title, style = SimoTheme.typography.footnote.copy(fontWeight = FontWeight.Medium), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    SimoText(work.subtitle.replace("、", "/").ifEmpty { " " }, color = SimoTheme.colors.secondary, style = SimoTheme.typography.caption2, maxLines = 1)
                    SimoText(updateTag + workFacts(work), color = SimoTheme.colors.tertiary, style = SimoTheme.typography.caption2, maxLines = 1)
                } else SimoActionRow(work.title, highlighted, subtitle = updateTag + work.subtitle, onClick = { onOpen(work) },
                    leading = { MediaCover(cover, Modifier.size(80.dp, 60.dp), privacy) }, trailing = { SymbolButton(Icons.Outlined.MoreHoriz, text.text("作品菜单")) { onMenu(work) } })
                if (drag?.target == work.id) Box(Modifier.align(if (drag?.after == true) Alignment.BottomCenter else Alignment.TopCenter).fillMaxWidth().height(3.dp).background(SimoTheme.colors.iconTint).testTag("mediaWorkDropMarker"))
                }
            }
        }
    }
}

@Composable
fun WorkEditorScreen(
    work: WorkRecord, creators: List<CreatorRecord>, onSave: suspend (WorkRecord) -> Unit,
    onCancel: () -> Unit, onChooseImage: ((String) -> Unit) -> Unit,
    imageModel: (String?) -> Any?, modifier: Modifier = Modifier,
    onChooseWorkImage: (((String) -> Unit) -> Unit)? = null,
    onChoosePhoto: (((String) -> Unit) -> Unit)? = null,
    onRecropImage: ((String, (String) -> Unit) -> Unit)? = null,
    onCreateCreator: (((Long) -> Unit) -> Unit)? = null,
    callProfileContent: (@Composable (WorkRecord) -> Unit)? = null,
    canSaveProfile: Boolean = true,
    official: io.github.reyanna.simo.catalog.Purchase? = null,
) {
    val text = LocalStrings.current
    var title by remember(work.id) { mutableStateOf(work.title) }
    var rj by remember(work.id) { mutableStateOf(work.rjCode.orEmpty()) }
    var circle by remember(work.id) { mutableStateOf(work.circleName.orEmpty()) }
    var actors by remember(work.id) { mutableStateOf(work.seiyuuNames.ifEmpty { listOf("") }) }
    var cover by remember(work.id) { mutableStateOf(work.coverAssetPath) }
    var coverMode by remember(work.id) { mutableStateOf(work.playerCoverMode) }
    var creatorId by remember(work.id) { mutableStateOf(work.creatorId) }
    var chooseCreator by remember { mutableStateOf(false) }
    var coverActions by remember { mutableStateOf(false) }
    var chooseCoverMode by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    EditorPage(text.text("编辑作品资料"), onCancel, saving, title.isNotBlank() && canSaveProfile, {
        saving = true; error = null
        scope.launch { try { onSave(work.copy(title = title.trim(), rjCode = rj.trim().ifEmpty { null }, circleName = circle.trim().ifEmpty { null },
            seiyuuNames = actors.map(String::trim).filter(String::isNotEmpty), coverAssetPath = cover, playerCoverMode = coverMode, creatorId = creatorId)) }
            catch (failure: Exception) { error = failure.message } finally { saving = false } }
    }, modifier) {
        if (official!=null) SimoActionRow(text.text("恢复官网资料"),subtitle=official.code,onClick={
            title=official.title; rj=official.code; official.circle?.let {circle=it}
            if(official.voices.isNotEmpty()) actors=official.voices
            if(official.cover!=null) cover=null
        })
        EditorSection(text.text("作品名称")) { SimoField(title, { title = it }, text.text("作品名称"), singleLine = false) }
        EditorSection(text.text("封面")) {
            if (work.libraryKind == LibraryKind.COLLECTION) {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    MediaCover(imageModel(cover ?: work.coverPath), Modifier.size(220.dp, 165.dp)
                        .combinedClickable(enabled = !saving, onClick = { coverActions = true }, onLongClick = { coverActions = true }), contentScale = ContentScale.Fit)
                }
                SimoText(text.text("长按封面选择图片或调整裁剪；取消编辑会保留现有封面。"),
                    Modifier.padding(horizontal = 12.dp, vertical = 8.dp), style = SimoTheme.typography.footnote, color = SimoTheme.colors.secondary)
            }
            SimoActionRow(text.text("播放器封面"), subtitle = text.text(playerCoverModeTitle(coverMode)),
                onClick = if (saving) null else ({ chooseCoverMode = true }), trailing = { Symbol(Icons.Outlined.UnfoldMore, null) })
        }
        if (work.libraryKind == LibraryKind.PERSONAL) {
            callProfileContent?.invoke(work.copy(title = title, creatorId = creatorId, coverAssetPath = cover, playerCoverMode = coverMode, circleName = circle, seiyuuNames = actors))
            EditorSection(text.text("作品归属")) {
                SimoActionRow(text.text("创作者"), subtitle = creators.firstOrNull { it.id == creatorId }?.name ?: text.text("待填写"),
                    onClick = if (saving) null else ({ chooseCreator = true }), trailing = { Symbol(Icons.Outlined.UnfoldMore, null) })
                if (onCreateCreator != null) SimoActionRow(text.text("新建创作者"), onClick = if (saving) null else ({ onCreateCreator { creatorId = it } }), leading = { Symbol(Icons.Outlined.PersonAdd, null) })
            }
            SimoText(text.text("头像和封面统一在创作者资料中设置。修改作品归属会保留音轨、字幕、分类和阅读位置。"),
                style = SimoTheme.typography.footnote, color = SimoTheme.colors.secondary)
        } else {
            EditorSection(text.text("发布社团")) { SimoField(circle, { circle = it }, text.text("社团名称")) }
            EditorSection(text.text("声优")) {
                actors.forEachIndexed { index, name -> Row(verticalAlignment = Alignment.CenterVertically) {
                    SimoField(name, { value -> actors = actors.toMutableList().apply { set(index, value) } }, text.text("声优名称"), Modifier.weight(1f))
                    SymbolButton(Icons.Outlined.RemoveCircleOutline, text.text("移除声优 %@", name)) { actors = actors.toMutableList().apply { removeAt(index) } }
                } }
                SimoActionRow(text.text("添加一位声优"), onClick = { actors = actors + "" }, leading = { Symbol(Icons.Outlined.AddCircleOutline, null) })
            }
            SimoText(text.text("每位声优单独填写一行。名称、封面和其他资料会在点保存后一起生效，重新扫描也会保留。"),
                style = SimoTheme.typography.footnote, color = SimoTheme.colors.secondary)
            EditorSection(text.text("作品编号（选填）")) { SimoField(rj, { rj = it }, text.text("例如 RJ344468 或 BJ123456")) }
            callProfileContent?.invoke(work.copy(title = title, creatorId = creatorId, coverAssetPath = cover, playerCoverMode = coverMode, circleName = circle, seiyuuNames = actors))
        }
        error?.let { SimoText(it, color = Color(0xFFC63535), style = SimoTheme.typography.footnote) }
    }
    if (coverActions) SimoChoiceDialog(text.text("封面操作"), { coverActions = false }) {
        if (onChoosePhoto != null) ChoiceRow(text.text("从照片选择")) { coverActions = false; onChoosePhoto { cover = it } }
        ChoiceRow(text.text("从文件选择")) { coverActions = false; onChooseImage { cover = it } }
        if (onChooseWorkImage != null) ChoiceRow(text.text("从作品内选择")) { coverActions = false; onChooseWorkImage { cover = it } }
        val current = cover ?: work.coverPath
        if (current != null && onRecropImage != null) ChoiceRow(text.text("调整裁剪")) { coverActions = false; onRecropImage(current) { cover = it } }
        if (cover != null) ChoiceRow(text.text("恢复原封面")) { coverActions = false; cover = null }
    }
    if (chooseCoverMode) SimoChoiceDialog(text.text("播放器封面"), { chooseCoverMode = false }) {
        PlayerCoverMode.entries.forEach { mode -> ChoiceRow(text.text(playerCoverModeTitle(mode)), mode == coverMode) { coverMode = mode; chooseCoverMode = false } }
    }
    if (chooseCreator) SimoChoiceDialog(text.text("创作者"), { chooseCreator = false }) {
        ChoiceRow(text.text("待填写"), creatorId == null) { creatorId = null; chooseCreator = false }
        creators.forEach { creator -> ChoiceRow(creator.name, creator.id == creatorId) { creatorId = creator.id; chooseCreator = false } }
    }
}

private fun playerCoverModeTitle(mode: PlayerCoverMode) = when (mode) {
    PlayerCoverMode.ORIGINAL -> "原图比例"
    PlayerCoverMode.FIT_4_3 -> "4:3 完整显示（留边）"
    PlayerCoverMode.FILL_4_3 -> "4:3 居中裁切铺满"
}

enum class CreatorImageTarget { Avatar, Cover }

@Composable
fun CreatorEditorScreen(
    creator: CreatorRecord?, onSave: suspend (CreatorRecord) -> Unit, onCancel: () -> Unit,
    onChooseImage: (CreatorImageTarget, (String) -> Unit) -> Unit, imageModel: (String?) -> Any?,
    modifier: Modifier = Modifier,
    onChooseWorkImage: ((CreatorImageTarget, (String) -> Unit) -> Unit)? = null,
    onCallProfile: (() -> Unit)? = null,
    onChoosePhoto: ((CreatorImageTarget, (String) -> Unit) -> Unit)? = null,
    callProfileContent: (@Composable (CreatorRecord) -> Unit)? = null,
    canSaveProfile: Boolean = true,
) {
    val text = LocalStrings.current
    var name by remember(creator?.id) { mutableStateOf(creator?.name.orEmpty()) }
    var note by remember(creator?.id) { mutableStateOf(creator?.note.orEmpty()) }
    var avatar by remember(creator?.id) { mutableStateOf(creator?.avatarAssetPath) }
    var cover by remember(creator?.id) { mutableStateOf(creator?.coverAssetPath) }
    var coverMode by remember(creator?.id) { mutableStateOf(creator?.coverMode ?: "none") }
    var chooseCoverMode by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    EditorPage(text.text(if (creator == null) "新建创作者" else "编辑创作者"), onCancel, saving,
        name.isNotBlank() && (coverMode != "image" || cover != null) && canSaveProfile, {
            saving = true; error = null
            scope.launch { try { onSave((creator ?: CreatorRecord(name = name)).copy(name = name.trim(), note = note,
                avatarAssetPath = avatar, coverAssetPath = cover, coverMode = coverMode)) }
                catch (failure: Exception) { error = failure.message } finally { saving = false } }
        }, modifier) {
        EditorSection(text.text("头像")) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { CreatorAvatar(CreatorRecord(name = name, avatarAssetPath = avatar), imageModel, Modifier.size(96.dp)) }
            if (onChoosePhoto != null) SimoActionRow(text.text("从照片选择头像"), onClick = if (saving) null else ({ onChoosePhoto(CreatorImageTarget.Avatar) { avatar = it } }), leading = { Symbol(Icons.Outlined.Photo, null) })
            SimoActionRow(text.text("从文件选择头像"), onClick = if (saving) null else ({ onChooseImage(CreatorImageTarget.Avatar) { avatar = it } }), leading = { Symbol(Icons.Outlined.Photo, null) })
            if (onChooseWorkImage != null) SimoActionRow(text.text("从作品内选择"), onClick = if (saving) null else ({ onChooseWorkImage(CreatorImageTarget.Avatar) { avatar = it } }), leading = { Symbol(Icons.Outlined.Folder, null) })
            if (avatar != null) SimoActionRow(text.text("移除头像"), onClick = if (saving) null else ({ avatar = null }))
        }
        EditorSection(text.text("创作者名字")) { SimoField(name, { name = it }, text.text("名字")) }
        EditorSection(text.text("简介")) { SimoField(note, { note = it }, text.text("简介（选填）"), Modifier.heightIn(min = 120.dp), singleLine = false) }
        callProfileContent?.invoke((creator ?: CreatorRecord(name = name)).copy(name = name, note = note, avatarAssetPath = avatar, coverAssetPath = cover, coverMode = coverMode))
        EditorSection(text.text("封面")) {
            SimoActionRow(text.text("作品封面"), subtitle = text.text(when (coverMode) { "avatar" -> "使用头像"; "image" -> "自选图片"; else -> "无封面" }),
                onClick = if (saving) null else ({ chooseCoverMode = true }), trailing = { Symbol(Icons.Outlined.UnfoldMore, null) })
            if (coverMode == "image") {
                cover?.let { MediaCover(imageModel(it), Modifier.fillMaxWidth().height(170.dp), contentScale = ContentScale.Fit) }
                if (onChoosePhoto != null) SimoActionRow(text.text("从照片选择封面"), onClick = if (saving) null else ({ onChoosePhoto(CreatorImageTarget.Cover) { cover = it } }), leading = { Symbol(Icons.Outlined.Photo, null) })
                SimoActionRow(text.text("从文件选择封面"), onClick = if (saving) null else ({ onChooseImage(CreatorImageTarget.Cover) { cover = it } }), leading = { Symbol(Icons.Outlined.Photo, null) })
                if (onChooseWorkImage != null) SimoActionRow(text.text("从作品内选择"), onClick = if (saving) null else ({ onChooseWorkImage(CreatorImageTarget.Cover) { cover = it } }), leading = { Symbol(Icons.Outlined.Folder, null) })
                if (cover == null) SimoText(text.text("请选择一张封面图片。"), style = SimoTheme.typography.caption, color = SimoTheme.colors.secondary)
            }
        }
        SimoText(text.text("封面设置应用到这位创作者的全部作品。无封面时，播放器使用头像；作品列表仍显示头像。"), color = SimoTheme.colors.secondary, style = SimoTheme.typography.footnote)
        error?.let { SimoText(it, color = Color(0xFFC63535), style = SimoTheme.typography.footnote) }
    }
    if (chooseCoverMode) SimoChoiceDialog(text.text("作品封面"), { chooseCoverMode = false }) {
        listOf("none" to "无封面", "avatar" to "使用头像", "image" to "自选图片").forEach { (value, title) ->
            ChoiceRow(text.text(title), value == coverMode) { coverMode = value; chooseCoverMode = false }
        }
    }
}

@Composable
fun CreatorProfileScreen(creator: CreatorRecord, snapshot: LibrarySnapshot, actions: LibraryActions,
    onBack: () -> Unit, onEdit: () -> Unit, modifier: Modifier = Modifier, onCallProfile: (() -> Unit)? = null) {
    val text = LocalStrings.current
    var choosingSort by remember { mutableStateOf(false) }
    val sort = WorkSort.entries.firstOrNull { it.name == snapshot.settings["library.sort"] } ?: WorkSort.ADDED_RECENTLY
    val customOrder = snapshot.settings["library.order.personal"]?.split(',')?.mapNotNull(String::toLongOrNull).orEmpty()
    val positions = customOrder.withIndex().associate { it.value to it.index }
    val all = snapshot.works.filter { it.libraryKind == LibraryKind.PERSONAL }
    val candidates = all.filter { it.creatorId == creator.id }
    val works = when (sort) {
        WorkSort.RECENTLY_PLAYED -> candidates.sortedByDescending { it.lastPlayedAtMs ?: 0 }
        WorkSort.ADDED_RECENTLY -> candidates.sortedByDescending { it.createdAtMs }
        WorkSort.TITLE -> candidates.sortedWith { a, b -> naturalCompare(a.title, b.title) }
        WorkSort.CUSTOM -> candidates.sortedWith(compareBy<WorkRecord> { positions[it.id] ?: Int.MAX_VALUE }.thenByDescending { it.createdAtMs })
    }
    SimoPage(modifier) { Column {
        NavigationBar(creator.name, onBack) {
            SymbolButton(Icons.Outlined.SwapVert, text.text("作品排序")) { choosingSort = true }
            SymbolButton(Icons.Outlined.Edit, text.text("编辑创作者"), onClick = onEdit)
        }
        WorkCollection(works, snapshot, true, false, actions.imageModel, reorderEnabled = sort == WorkSort.CUSTOM,
            onOpen = { actions.onPlayWork(it.id) }, onMenu = { actions.onOpenWork(it.id) },
            onReorder = { ids ->
                val next = ids.iterator(); val visible = ids.toSet()
                val merged = all.sortedWith(compareBy<WorkRecord> { positions[it.id] ?: Int.MAX_VALUE }.thenByDescending { it.createdAtMs })
                    .map { if (it.id in visible && next.hasNext()) next.next() else it.id }
                actions.onSettingChanged("library.sort", WorkSort.CUSTOM.name)
                actions.onSettingChanged("library.order.personal", merged.joinToString(","))
            }, header = {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    creator.effectiveCoverAssetPath?.let { MediaCover(actions.imageModel(it), Modifier.fillMaxWidth().heightIn(max = 240.dp).height(240.dp), contentScale = ContentScale.Fit) }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        CreatorAvatar(creator, actions.imageModel, Modifier.size(72.dp))
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            SimoControlText(creator.name, style = SimoTheme.typography.title2.copy(fontWeight = FontWeight.Bold))
                            SimoControlText(text.text("{#0} 个作品", works.size), style = SimoTheme.typography.caption, color = SimoTheme.colors.secondary)
                        }
                    }
                    if (creator.note.isNotEmpty()) androidx.compose.foundation.text.selection.SelectionContainer { SimoText(creator.note, style = SimoTheme.typography.subheadline) }
                    if (works.isEmpty()) {
                        SimoText(text.text("还没有关联作品"), style = SimoTheme.typography.headline)
                        SimoText(text.text("导入个人音声时选择这位创作者，或在作品资料中修改归属。"), color = SimoTheme.colors.secondary, style = SimoTheme.typography.subheadline)
                    }
                }
            })
    } }
    if (choosingSort) SimoChoiceDialog(text.text("作品排序"), { choosingSort = false }) {
        WorkSort.entries.forEach { option -> ChoiceRow(text.text(sortTitle(option)), option == sort) { choosingSort = false; actions.onSettingChanged("library.sort", option.name) } }
    }
}

@Composable
fun Symbol(icon: ImageVector, description: String?, modifier: Modifier = Modifier, tint: Color = SimoTheme.colors.iconTint) {
    Image(icon, description, modifier.size(22.dp), colorFilter = ColorFilter.tint(tint))
}

@Composable
fun SymbolButton(icon: ImageVector, description: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(modifier.size(44.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onClick), contentAlignment = Alignment.Center) { Symbol(icon, description) }
}

@Composable
fun MediaCover(model: Any?, modifier: Modifier = Modifier, obscured: Boolean = LocalCoverPrivacy.current, contentScale: ContentScale = ContentScale.Crop) {
    if(model is io.github.reyanna.simo.catalog.Artwork) {
        val context=androidx.compose.ui.platform.LocalContext.current
        val loaded by produceState<Any?>(null,model,obscured) {
            value=null
            if(!obscured) try { value=io.github.reyanna.simo.catalog.CatalogArtwork.get(context,model) }
            catch(e:kotlinx.coroutines.CancellationException){throw e} catch(_:Exception){value=null}
        }
        MediaCover(loaded,modifier,obscured,contentScale)
        return
    }
    Box(modifier.clip(RoundedCornerShape(10.dp)).background(SimoTheme.colors.surface), contentAlignment = Alignment.Center) {
        if (model != null && obscured) key(model) { ObscuredArtwork(model, Modifier.fillMaxSize(), contentScale) }
        else if (model != null) AsyncImage(model, null, Modifier.fillMaxSize(), contentScale = contentScale)
        else Symbol(Icons.Outlined.MusicNote, null, Modifier.size(32.dp), SimoTheme.colors.secondary.copy(alpha = 0.55f))
    }
}

@Composable
fun CreatorAvatar(creator: CreatorRecord?, imageModel: (String?) -> Any?, modifier: Modifier = Modifier) {
    Box(modifier.clip(CircleShape).background(SimoTheme.colors.iconTint.copy(alpha = 0.12f)), contentAlignment = Alignment.Center) {
        if (creator?.avatarAssetPath != null && LocalCoverPrivacy.current) ObscuredArtwork(imageModel(creator.avatarAssetPath), Modifier.fillMaxSize())
        else if (creator?.avatarAssetPath != null) AsyncImage(imageModel(creator.avatarAssetPath), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Symbol(Icons.Outlined.Person, null, Modifier.fillMaxSize(0.45f), SimoTheme.colors.secondary)
    }
}

@Composable
fun NavigationBar(title: String, onBack: () -> Unit, modifier: Modifier = Modifier, trailing: @Composable RowScope.() -> Unit = {}) {
    val text = LocalStrings.current
    Row(modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        SymbolButton(Icons.Outlined.ChevronLeft, text.text("返回"), onClick = onBack)
        SimoControlText(title, Modifier.weight(1f), style = SimoTheme.typography.headline, maxLines = 1, overflow = TextOverflow.Ellipsis)
        trailing()
    }
}

@Composable
fun SimoField(value: String, onValueChange: (String) -> Unit, placeholder: String, modifier: Modifier = Modifier, singleLine: Boolean = true) {
    val colors = SimoTheme.colors
    BasicTextField(value, onValueChange, modifier.fillMaxWidth().heightIn(min = 44.dp).clip(RoundedCornerShape(10.dp))
        .background(colors.groupedCard).padding(horizontal = 12.dp, vertical = 12.dp),
        textStyle = SimoTheme.typography.body.copy(color = colors.ink), singleLine = singleLine,
        cursorBrush = SolidColor(colors.iconTint), decorationBox = { inner ->
            Box { if (value.isEmpty()) SimoText(placeholder, color = colors.tertiary); inner() }
        })
}

@Composable
fun SegmentedChoices(choices: List<Pair<String, String>>, selection: String, modifier: Modifier = Modifier, onSelect: (String) -> Unit) {
    Row(modifier.fillMaxWidth().clip(RoundedCornerShape(9.dp)).background(SimoTheme.colors.surface).padding(3.dp)) {
        choices.forEach { (key, title) -> Box(Modifier.weight(1f).heightIn(min = 30.dp).clip(RoundedCornerShape(7.dp))
            .background(if (selection == key) SimoTheme.colors.groupedCard else Color.Transparent)
            .semantics { selected = selection == key }.clickable { onSelect(key) }.padding(horizontal = 4.dp, vertical = 5.dp), contentAlignment = Alignment.Center) {
            SimoControlText(title, style = SimoTheme.typography.footnote.copy(fontWeight = if (selection == key) FontWeight.SemiBold else FontWeight.Normal), maxLines = 2)
        } }
    }
}

@Composable
fun SimoChoiceDialog(title: String, onDismiss: () -> Unit, detent: SimoSheetDetent = SimoSheetDetent.Content, content: @Composable ColumnScope.() -> Unit) {
    SimoSheet(onDismiss, detent = detent) {
        SimoSheetHeader(title, onDismiss, LocalStrings.current.text("关闭"))
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(bottom = 10.dp), content = content)
    }
}

/** Alerts remain centered; action lists and editor pages use sheets. */
@Composable
fun SimoAlertDialog(title: String, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Dialog(onDismissRequest = onDismiss, properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
        BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(24.dp), contentAlignment = Alignment.Center) {
            Column(Modifier.widthIn(max = 320.dp).fillMaxWidth().heightIn(max = maxHeight)
                .clip(RoundedCornerShape(18.dp)).background(SimoTheme.colors.groupedCard)
                .verticalScroll(rememberScrollState()).padding(vertical = 10.dp)) {
                if (title.isNotEmpty()) SimoControlText(title, Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp), style = SimoTheme.typography.headline,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                content()
            }
        }
    }
}

@Composable
fun ChoiceRow(title: String, selected: Boolean = false, destructive: Boolean = false, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.width(18.dp)) { if (selected) Symbol(Icons.Outlined.Check, null, Modifier.size(18.dp)) }
        SimoControlText(title, Modifier.weight(1f), color = if (destructive) Color(0xFFC63535) else SimoTheme.colors.ink)
    }
}

@Composable
private fun NameDialog(title: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    CollectionNameDialog(title, onDismiss, onSave = onSave)
}

@Composable
private fun EmptyLibraryState(message: String, action: (@Composable () -> Unit)? = null) {
    Column(Modifier.fillMaxSize().then(if (SimoDynamicType.isAccessibility) Modifier.verticalScroll(rememberScrollState()) else Modifier).padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Symbol(Icons.Outlined.LibraryMusic, null, Modifier.size(48.dp), SimoTheme.colors.secondary)
        SimoText(message, Modifier.padding(vertical = 16.dp), style = SimoTheme.typography.headline, color = SimoTheme.colors.secondary)
        action?.invoke()
    }
}

@Composable
private fun EditorPage(title: String, onCancel: () -> Unit, saving: Boolean, valid: Boolean, onSave: () -> Unit,
    modifier: Modifier, content: @Composable ColumnScope.() -> Unit) {
    val text = LocalStrings.current
    SimoSheetDismissGuard(!saving)
    SimoPage(modifier) { Column {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
            if (SimoDynamicType.isAccessibility) SimoControlText(title, Modifier.fillMaxWidth().padding(bottom = 8.dp),
                style = SimoTheme.typography.headline, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                SimoPillButton(text.text("取消"), onCancel, enabled = !saving)
                if (SimoDynamicType.isAccessibility) Spacer(Modifier.weight(1f))
                else SimoControlText(title, Modifier.weight(1f).padding(horizontal = 12.dp), style = SimoTheme.typography.headline, maxLines = 2)
                SimoPillButton(text.text(if (saving) "正在保存…" else "保存"), onSave, enabled = !saving && valid)
            }
        }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
    } }
}

@Composable
private fun EditorSection(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column { SimoSectionLabel(title); SimoGroupedCard(Modifier.padding(bottom = 4.dp)) {
        Column(Modifier.padding(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp), content = content)
    } }
}

private fun matchesSearch(work: WorkRecord, creator: String?, query: String): Boolean = query.isBlank() ||
    (listOfNotNull(work.title, work.rjCode, work.circleName, creator) + work.seiyuuNames).any { it.contains(query.trim(), ignoreCase = true) }

private fun naturalCompare(a: String, b: String): Int {
    val parts = Regex("\\d+|\\D+")
    val left = parts.findAll(a).map { it.value }.toList()
    val right = parts.findAll(b).map { it.value }.toList()
    val collator = Collator.getInstance()
    for (i in 0 until minOf(left.size, right.size)) {
        val x = left[i]; val y = right[i]
        val result = if (x.first().isDigit() && y.first().isDigit()) {
            val xx = x.trimStart('0').ifEmpty { "0" }; val yy = y.trimStart('0').ifEmpty { "0" }
            if (xx.length != yy.length) xx.length.compareTo(yy.length) else xx.compareTo(yy)
        } else collator.compare(x, y)
        if (result != 0) return result
    }
    return left.size.compareTo(right.size)
}

private fun sortTitle(value: WorkSort): String = when (value) {
    WorkSort.RECENTLY_PLAYED -> "最近播放"; WorkSort.ADDED_RECENTLY -> "最近添加"; WorkSort.TITLE -> "标题"; WorkSort.CUSTOM -> "自定义顺序"
}
private fun filterTitle(value: WorkFilter): String = when (value) {
    WorkFilter.ALL -> "全部"; WorkFilter.FAVORITE -> "已收藏"; WorkFilter.LISTENING -> "正在收听"; WorkFilter.UNLISTENED -> "未收听"; WorkFilter.LISTENED -> "已听完"
}
internal fun categoryName(value: String): String = when (value) {
    "main" -> "本編"; "bonus" -> "特典"; "voice", "voiceMessage" -> "语音消息"; "talk" -> "闲聊"; "soundEffect" -> "效果音"; "other" -> "其它"; "video" -> "视频"; "attachments" -> "作品附件"; else -> value
}
fun clockDuration(milliseconds: Long): String {
    val seconds = (milliseconds.coerceAtLeast(0) + 500) / 1000
    return if (seconds >= 3600) String.format(Locale.ROOT, "%d:%02d:%02d", seconds / 3600, seconds % 3600 / 60, seconds % 60)
        else String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)
}
@Composable
internal fun workFacts(work: WorkRecord): String {
    val text = LocalStrings.current
    val parts = mutableListOf<String>()
    if (work.trackCount > 0) parts += text.text("{#0} 首音轨", work.trackCount)
    if (work.videoCount > 0) parts += text.text("{#0} 个视频", work.videoCount)
    if (work.totalDurationMs > 0) parts += clockDuration(work.totalDurationMs)
    return parts.joinToString(" · ")
}
