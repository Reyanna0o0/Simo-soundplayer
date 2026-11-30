@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
package io.github.reyanna.simo.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.reyanna.simo.data.*
import io.github.reyanna.simo.ui.LocalStrings
import io.github.reyanna.simo.ui.components.*
import io.github.reyanna.simo.ui.theme.SimoTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

internal data class WorkOrganizerActions(
    val reorder: suspend (List<String>, List<WorkMediaOrder>, List<String>, List<WorkMediaOrder>) -> Unit,
    val create: suspend (String) -> Unit,
    val rename: suspend (String, String) -> Unit,
    val remove: suspend (String) -> Unit,
)
private data class OrganizerDropRow(val category: String, val ref: MediaRef? = null, val footer: Boolean = false)

@Composable
internal fun WorkOrganizerScreen(work: WorkRecord, library: LibrarySnapshot, actions: WorkOrganizerActions,
    onBack: () -> Unit, onError: (String) -> Unit) {
    val t = LocalStrings.current
    val colors = SimoTheme.colors
    val density = LocalDensity.current
    val lifecycle = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val list = rememberLazyListState()
    var collapsed by remember(work.id) { mutableStateOf(setOf<String>()) }
    var groupMenu by remember(work.id) { mutableStateOf<String?>(null) }
    var editCategory by remember(work.id) { mutableStateOf<String?>(null) }
    var removeCategory by remember(work.id) { mutableStateOf<String?>(null) }
    var busy by remember(work.id) { mutableStateOf(false) }
    var drag by remember(work.id) { mutableStateOf<WorkDetailDragSession?>(null) }
    val tracks = library.tracks.filter { it.workId == work.id }.sortedWith(compareBy<TrackRecord> { it.sortOrder }.thenBy { it.trackIndex }.thenBy { it.id })
    val attachments = library.attachments.filter { it.workId == work.id }.sortedWith(compareBy<AttachmentRecord> { it.sortOrder }.thenBy { it.id })
    val categories = (listOf("main", "bonus", "voiceMessage", "talk", "soundEffect", "other", "attachments") +
        work.customCategories.sortedBy { it.sortOrder }.map { it.key } + tracks.map { it.effectiveCategoryKey } + attachments.map { it.categoryKey }).distinct()
        .sortedBy { work.categoryOrder.indexOf(it).let { index -> if (index < 0) Int.MAX_VALUE else index } }
    val media = tracks.map { WorkMediaOrder(it.mediaRef, it.effectiveCategoryKey, it.sortOrder) } + attachments.map { WorkMediaOrder(it.mediaRef, it.categoryKey, it.sortOrder) }
    val captured = WorkDetailOrderSnapshot(work.categoryOrder, categories, media)
    val currentSnapshot by rememberUpdatedState(captured)
    val currentActions by rememberUpdatedState(actions)
    val currentBusy by rememberUpdatedState(busy)
    val groups = categories.associateWith { key -> media.filter { it.categoryKey == key }.sortedBy { it.sortOrder } }
    val titles = categories.associateWith { key -> work.categoryTitleOverrides[key] ?: work.customCategories.firstOrNull { it.key == key }?.title ?: t.text(categoryName(key)) }
    val rows = buildMap {
        categories.forEach { category ->
            put("group:$category", OrganizerDropRow(category))
            if (category !in collapsed) groups.getValue(category).forEach { put("media:${it.ref.key}", OrganizerDropRow(category, it.ref)) }
            put("end:$category", OrganizerDropRow(category, footer = true))
        }
    }
    val currentRows by rememberUpdatedState(rows)
    fun runChange(block: suspend () -> Unit) {
        if (busy) return
        busy = true; drag = null
        scope.launch { try { block() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { onError(failure.localizedMessage ?: t.text("没有保存这次调整")) }
            finally { busy = false } }
    }
    fun save(session: WorkDetailDragSession) {
        if (session.snapshot != currentSnapshot) return
        val target = session.target ?: return
        val plan = runCatching { WorkDetailReorder.plan(session.snapshot, session.content, target) }.getOrNull() ?: return
        runChange { currentActions.reorder(session.snapshot.storedCategoryOrder, session.snapshot.items, plan.categories, plan.items) }
    }
    fun accessibleMove(content: WorkDetailDragContent, target: WorkDetailDropTarget) {
        save(WorkDetailDragSession(currentSnapshot, content, "", Offset.Zero, target))
    }
    fun hover(pointer: Offset) {
        val session = drag ?: return
        val contentY = pointer.y + list.layoutInfo.viewportStartOffset
        val item = list.layoutInfo.visibleItemsInfo.firstOrNull { contentY >= it.offset && contentY < it.offset + it.size }
        val row = currentRows[item?.key as? String] ?: run { drag = session.copy(pointer = pointer, target = null); return }
        val after = contentY >= item!!.offset + item.size / 2f
        val target = when (session.content) {
            is WorkDetailDragContent.Group -> WorkDetailDropTarget.GroupEdge(row.category, if (row.footer || row.ref != null) true else after)
            is WorkDetailDragContent.Item -> when {
                row.footer -> WorkDetailDropTarget.GroupEnd(row.category)
                row.ref != null -> WorkDetailDropTarget.Neighbor(row.category, row.ref, after)
                else -> WorkDetailDropTarget.GroupStart(row.category)
            }
        }
        drag = session.copy(pointer = pointer, target = target.takeIf { runCatching { WorkDetailReorder.plan(session.snapshot, session.content, it) }.getOrNull() != null })
    }
    SimoSheetDismissGuard(!busy)
    BackHandler(busy) { }
    LaunchedEffect(captured) { if (drag?.snapshot?.let { it != captured } == true) drag = null }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) drag = null }
        lifecycle.lifecycle.addObserver(observer)
        onDispose { lifecycle.lifecycle.removeObserver(observer); drag = null }
    }
    LaunchedEffect(drag != null) {
        while (isActive && drag != null) {
            withFrameNanos { }
            val session = drag ?: break
            val viewport = list.layoutInfo
            val step = WorkDetailReorder.scrollPixelsPerFrame(session.pointer.y, 0f, viewport.viewportSize.height.toFloat(), density.density)
            if (step != 0f) { list.scrollBy(step); hover(session.pointer) }
        }
    }
    @Composable fun DropRow(key: String, content: @Composable () -> Unit) {
        val row = rows.getValue(key)
        val target = drag?.target
        val before = when (target) {
            is WorkDetailDropTarget.GroupEdge -> row.ref == null && !row.footer && row.category == target.category && !target.after
            is WorkDetailDropTarget.GroupEnd -> row.footer && row.category == target.category
            is WorkDetailDropTarget.Neighbor -> row.ref == target.ref && !target.after
            else -> false
        }
        val after = when (target) {
            is WorkDetailDropTarget.GroupEdge -> row.footer && row.category == target.category && target.after
            is WorkDetailDropTarget.GroupStart -> row.ref == null && !row.footer && row.category == target.category
            is WorkDetailDropTarget.Neighbor -> row.ref == target.ref && target.after
            else -> false
        }
        Box(Modifier.fillMaxWidth()) {
            content()
            if (before || after) Box(Modifier.align(if (before) Alignment.TopCenter else Alignment.BottomCenter).fillMaxWidth().height(3.dp).background(colors.iconTint).testTag("organizerDropMarker"))
        }
    }
    SimoPage { Column {
        if (SimoDynamicType.isAccessibility) SimoControlText(t.text("整理分组与顺序"), Modifier.fillMaxWidth().padding(12.dp), style = SimoTheme.typography.headline)
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            SymbolButton(Icons.Outlined.CreateNewFolder, t.text("新建分组"), Modifier.testTag("organizerAddGroup")) { if (!busy) editCategory = "" }
            if (SimoDynamicType.isAccessibility) Spacer(Modifier.weight(1f)) else SimoControlText(t.text("整理分组与顺序"), Modifier.weight(1f), style = SimoTheme.typography.headline, maxLines = 1, overflow = TextOverflow.Ellipsis)
            SimoPillButton(t.text("完成"), onBack, enabled = !busy)
        }
        SimoText(t.text("点组名可展开或收起，拖右侧把手可调整分组顺序。拖动音轨或附件，看到插入线后松手即可。"), Modifier.padding(16.dp), style = SimoTheme.typography.caption, color = colors.secondary)
        LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("organizerScroll").pointerInput(work.id) {
            detectDirectReorderGestures(onDragStart = { pointer ->
                val contentY = pointer.y + list.layoutInfo.viewportStartOffset
                val item = list.layoutInfo.visibleItemsInfo.firstOrNull { contentY >= it.offset && contentY < it.offset + it.size }
                val row = currentRows[item?.key as? String]
                if (!currentBusy && row != null && !row.footer && (row.ref != null || pointer.x >= size.width - with(density) { 60.dp.toPx() })) {
                    val content = row.ref?.let { WorkDetailDragContent.Item(it) } ?: WorkDetailDragContent.Group(row.category)
                    drag = WorkDetailDragSession(currentSnapshot, content, "", pointer)
                    true
                } else false
            }, onDrag = { change, amount -> if (drag != null) { change.consume(); hover(drag!!.pointer + amount) } },
                onDragEnd = { val session = drag; drag = null; if (session != null && !currentBusy) save(session) }, onDragCancel = { drag = null })
        }, state = list, contentPadding = PaddingValues(bottom = 16.dp)) {
            categories.forEach { category ->
                val items = groups.getValue(category)
                item("group:$category") { DropRow("group:$category") {
                    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).background(colors.card).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Row(Modifier.weight(1f).heightIn(min = 52.dp).testTag("organizerGroup-$category").semantics { stateDescription = t.text(if (category in collapsed) "已收起" else "已展开") }
                            .combinedClickable(enabled = !busy, onClick = { collapsed = if (category in collapsed) collapsed - category else collapsed + category }, onLongClick = { groupMenu = category }),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Symbol(if (category in collapsed) Icons.Outlined.ChevronRight else Icons.Outlined.ExpandMore, null, Modifier.size(16.dp))
                            SimoControlText(titles.getValue(category), Modifier.weight(1f), style = SimoTheme.typography.headline)
                            SimoControlText(t.text(if (items.isEmpty()) "空分组" else "{#0} 项", items.size), style = SimoTheme.typography.caption, color = colors.secondary)
                        }
                        SymbolButton(Icons.Outlined.MoreHoriz, t.text("{#0}的分组操作", titles.getValue(category)), Modifier.testTag("organizerGroupOptions-$category")) { if (!busy) groupMenu = category }
                        Box(Modifier.size(44.dp, 48.dp).testTag("organizerGroupHandle-$category").semantics {
                            contentDescription = t.text("调整{#0}的分组顺序", titles.getValue(category))
                            customActions = buildList {
                                val index = categories.indexOf(category)
                                if (index > 0) add(CustomAccessibilityAction(t.text("上移")) { if (!busy) accessibleMove(WorkDetailDragContent.Group(category), WorkDetailDropTarget.GroupEdge(categories[index - 1], false)); true })
                                if (index < categories.lastIndex) add(CustomAccessibilityAction(t.text("下移")) { if (!busy) accessibleMove(WorkDetailDragContent.Group(category), WorkDetailDropTarget.GroupEdge(categories[index + 1], true)); true })
                            }
                        }, contentAlignment = Alignment.Center) { Symbol(Icons.Outlined.DragHandle, null, tint = colors.secondary) }
                    }
                } }
                if (category !in collapsed) items.forEachIndexed { index, entry -> item("media:${entry.ref.key}") { DropRow("media:${entry.ref.key}") {
                    val track = (entry.ref as? MediaRef.Track)?.let { ref -> tracks.firstOrNull { it.id == ref.id } }
                    val attachment = (entry.ref as? MediaRef.Attachment)?.let { ref -> attachments.firstOrNull { it.id == ref.id } }
                    Column {
                        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 8.dp).testTag("organizerMedia-${entry.ref.key}").semantics(mergeDescendants = true) {
                            customActions = buildList {
                                if (index > 0) add(CustomAccessibilityAction(t.text("上移")) { if (!busy) accessibleMove(WorkDetailDragContent.Item(entry.ref), WorkDetailDropTarget.Neighbor(category, items[index - 1].ref, false)); true })
                                if (index < items.lastIndex) add(CustomAccessibilityAction(t.text("下移")) { if (!busy) accessibleMove(WorkDetailDragContent.Item(entry.ref), WorkDetailDropTarget.Neighbor(category, items[index + 1].ref, true)); true })
                            }
                        }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Symbol(if (track != null) Icons.Outlined.MusicNote else Icons.Outlined.Description, null)
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                SimoControlText(track?.displayTitle ?: attachment?.fileName.orEmpty(), style = SimoTheme.typography.subheadline, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                SimoControlText(track?.fileType?.uppercase() ?: t.text("附件"), style = SimoTheme.typography.caption2, color = colors.secondary)
                            }
                            Symbol(Icons.Outlined.DragHandle, null, tint = colors.secondary)
                        }
                        SimoSeparator()
                    }
                } } }
                item("end:$category") { DropRow("end:$category") { Spacer(Modifier.fillMaxWidth().height(if (items.isEmpty()) 24.dp else 16.dp)) } }
            }
        }
    } }
    groupMenu?.let { category -> SimoChoiceDialog(titles.getValue(category), { groupMenu = null }) {
        ChoiceRow(t.text("重命名分组")) { groupMenu = null; editCategory = category }
        if (work.customCategories.any { it.key == category }) ChoiceRow(t.text("移除分组"), destructive = true) { groupMenu = null; removeCategory = category }
    } }
    editCategory?.let { category -> WorkCategoryNameSheet(if (category.isEmpty()) null else titles[category], titles.filterKeys { it != category }.values.toList(), busy,
        onCancel = { if (!busy) editCategory = null }, onSave = { name -> runChange {
            if (category.isEmpty()) currentActions.create(name) else currentActions.rename(category, name)
            editCategory = null
        } }) }
    removeCategory?.let { category -> SimoAlertDialog(t.text("移除这个分组？"), { if (!busy) removeCategory = null }) {
        SimoText(t.text("音轨回到原分类，附件回到作品附件。"), Modifier.padding(16.dp))
        ChoiceRow(t.text("取消")) { if (!busy) removeCategory = null }
        ChoiceRow(t.text("移除分组"), destructive = true) { runChange { currentActions.remove(category); removeCategory = null; collapsed = collapsed - category } }
    } }
}

@Composable
private fun WorkCategoryNameSheet(original: String?, otherTitles: List<String>, busy: Boolean, onCancel: () -> Unit, onSave: (String) -> Unit) {
    val t = LocalStrings.current
    var name by remember(original) { mutableStateOf(original.orEmpty()) }
    val trimmed = name.trim()
    val error = when { trimmed.isEmpty() -> "名称不能为空"; trimmed in otherTitles -> "已经有同名分组了"; else -> null }
    SimoSheet(onCancel, detent = SimoSheetDetent.Half, dismissEnabled = !busy) {
        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            SimoPillButton(t.text("取消"), onCancel, enabled = !busy)
            SimoControlText(t.text(if (original == null) "新建分组" else "重命名分组"), Modifier.weight(1f).padding(horizontal = 8.dp), style = SimoTheme.typography.headline)
            SimoPillButton(t.text(if (original == null) "创建" else "保存"), { onSave(trimmed) }, Modifier.testTag("organizerSaveCategory"), enabled = !busy && error == null)
        }
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SimoField(name, { if (!busy) name = it }, t.text("分组名称，例如「本篇」"), Modifier.testTag("organizerCategoryName"))
            SimoText(t.text(error ?: "创建后可以把曲目拖到这个分组里。"), style = SimoTheme.typography.footnote, color = SimoTheme.colors.secondary)
        }
    }
}
