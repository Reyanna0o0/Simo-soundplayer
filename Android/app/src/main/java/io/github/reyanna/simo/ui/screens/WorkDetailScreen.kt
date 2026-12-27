@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
package io.github.reyanna.simo.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.github.reyanna.simo.data.*
import io.github.reyanna.simo.ui.LocalStrings
import io.github.reyanna.simo.ui.components.*
import io.github.reyanna.simo.ui.theme.SimoTheme
import kotlinx.coroutines.isActive
import org.json.JSONObject
import kotlin.math.roundToInt

private data class DetailDropRow(val key: String, val category: String, val ref: MediaRef? = null, val footer: Boolean = false)

@Composable
fun WorkDetailScreen(work: WorkRecord, snapshot: LibrarySnapshot, actions: WorkDetailActions, modifier: Modifier = Modifier,
    directLinks: List<WorkDirectLink> = emptyList(),onCatalogFiles:(()->Unit)?=null,
    updateFlag: Boolean? = null, onUpdate: (() -> Unit)? = null, onRetryMatch: (() -> Unit)? = null) {
    val text = LocalStrings.current
    val context = LocalContext.current
    val colors = SimoTheme.colors
    val density = LocalDensity.current
    val lifecycle = LocalLifecycleOwner.current
    val list = rememberLazyListState()
    val personal = work.libraryKind == LibraryKind.PERSONAL
    var fileRevision by remember(work.id) { mutableIntStateOf(0) }
    DisposableEffect(lifecycle,work.id) {
        val observer = LifecycleEventObserver { _,event -> if (event == Lifecycle.Event.ON_RESUME) fileRevision++ }
        lifecycle.lifecycle.addObserver(observer)
        onDispose { lifecycle.lifecycle.removeObserver(observer) }
    }
    val fileStates by produceState<Map<MediaRef,io.github.reyanna.simo.importing.LocalFileAvailability>>(emptyMap(),work.id,snapshot.revision,fileRevision) {
        value = try { actions.probeFiles() } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled } catch (_: Exception) { emptyMap() }
    }
    val localFiles = snapshot.sources.firstOrNull { it.id == work.sourceId }?.kind !in setOf(SourceKind.SMB,SourceKind.HTTP,SourceKind.WEBDAV)
    var options by remember(work.id) { mutableStateOf(false) }
    var removal by remember(work.id) { mutableStateOf(false) }
    var mediaMenu by remember(work.id) { mutableStateOf<MediaRef?>(null) }
    var moveMedia by remember(work.id) { mutableStateOf<MediaRef?>(null) }
    var removeMedia by remember(work.id) { mutableStateOf<MediaRef?>(null) }
    var categoryMenu by remember(work.id) { mutableStateOf<String?>(null) }
    var categoryEditor by remember(work.id) { mutableStateOf<String?>(null) }
    var orderingCategories by remember(work.id) { mutableStateOf(false) }
    var problem by remember(work.id) { mutableStateOf<String?>(null) }
    var drag by remember(work.id) { mutableStateOf<WorkDetailDragSession?>(null) }
    val tracks = snapshot.tracks.filter { it.workId == work.id }.sortedWith(compareBy<TrackRecord> { it.sortOrder }.thenBy { it.trackIndex }.thenBy { it.id })
    val attachments = snapshot.attachments.filter { it.workId == work.id }.sortedWith(compareBy<AttachmentRecord> { it.sortOrder }.thenBy { it.id })
    val creator = snapshot.creators.firstOrNull { it.id == work.creatorId }
    val categories = (listOf("main", "bonus", "voiceMessage", "talk", "soundEffect", "other", "attachments") +
        work.customCategories.sortedBy { it.sortOrder }.map { it.key } + tracks.map { it.effectiveCategoryKey } + attachments.map { it.categoryKey }).distinct()
        .sortedBy { work.categoryOrder.indexOf(it).let { index -> if (index < 0) Int.MAX_VALUE else index } }
    val media = tracks.map { WorkMediaOrder(it.mediaRef, it.effectiveCategoryKey, it.sortOrder) } +
        attachments.map { WorkMediaOrder(MediaRef.Attachment(it.id), it.categoryKey, it.sortOrder) }
    val orderSnapshot = WorkDetailOrderSnapshot(work.categoryOrder, categories, media)
    val currentSnapshot by rememberUpdatedState(orderSnapshot)
    val currentActions by rememberUpdatedState(actions)
    fun categoryTitle(key: String) = work.categoryTitleOverrides[key] ?: work.customCategories.firstOrNull { it.key == key }?.title ?: text.text(categoryName(key))
    fun mediaTitle(ref: MediaRef) = when (ref) {
        is MediaRef.Track -> tracks.firstOrNull { it.id == ref.id }?.displayTitle
        is MediaRef.Attachment -> attachments.firstOrNull { it.id == ref.id }?.fileName
        else -> null
    }.orEmpty()
    val currentCategoryTitles by rememberUpdatedState(categories.associateWith(::categoryTitle))
    val currentMediaTitles by rememberUpdatedState(media.associate { it.ref to mediaTitle(it.ref) })
    val grouped = categories.associateWith { category -> media.filter { entry ->
        entry.categoryKey == category && (entry.ref !is MediaRef.Attachment || entry.ref.id !in snapshot.mountedSubtitles)
    }.sortedBy { it.sortOrder } }
    val shownCategories = categories.filter { grouped.getValue(it).isNotEmpty() || work.customCategories.any { custom -> custom.key == it } || orderingCategories }
    var closedGroups by remember(work.id) { mutableStateOf(emptySet<String>()) }
    LaunchedEffect(categories) { closedGroups = closedGroups.intersect(categories.toSet()) }
    @Composable fun groupVisibility(onDone: () -> Unit) {
        if (!personal && shownCategories.size > 1) {
            if (shownCategories.any { it !in closedGroups }) ChoiceRow(text.text("收起所有分组")) {
                closedGroups = closedGroups + shownCategories; onDone()
            }
            if (shownCategories.any { it in closedGroups }) ChoiceRow(text.text("展开所有分组")) {
                closedGroups = closedGroups - shownCategories.toSet(); onDone()
            }
        }
    }
    val dropRows = buildList {
        shownCategories.forEach { category ->
            add(DetailDropRow("group:$category", category))
            if (category !in closedGroups) grouped.getValue(category).forEach { add(DetailDropRow("media:${it.ref.key}", category, it.ref)) }
            add(DetailDropRow("end:$category", category, footer = true))
        }
    }.associateBy { it.key }
    val currentRows by rememberUpdatedState(dropRows)
    fun hover(pointer: Offset) {
        val session = drag ?: return
        val contentY = pointer.y + list.layoutInfo.viewportStartOffset
        val hit = list.layoutInfo.visibleItemsInfo.firstOrNull { contentY >= it.offset && contentY < it.offset + it.size }
        val row = currentRows[hit?.key as? String] ?: run { drag = session.copy(pointer = pointer, target = null); return }
        val after = contentY >= hit!!.offset + hit.size / 2f
        val target = when (session.content) {
            is WorkDetailDragContent.Group -> WorkDetailDropTarget.GroupEdge(row.category, if (row.ref != null || row.footer) true else after)
            is WorkDetailDragContent.Item -> when {
                row.footer -> WorkDetailDropTarget.GroupEnd(row.category)
                row.ref != null -> WorkDetailDropTarget.Neighbor(row.category, row.ref, after)
                else -> WorkDetailDropTarget.GroupStart(row.category)
            }
        }
        val changed = runCatching { WorkDetailReorder.plan(session.snapshot, session.content, target) }.getOrNull() != null
        drag = session.copy(pointer = pointer, target = target.takeIf { changed })
    }
    fun commit(content: WorkDetailDragContent, destination: WorkDetailDropTarget) {
        val captured = currentSnapshot
        val planned = runCatching { WorkDetailReorder.plan(captured, content, destination) }.getOrNull() ?: return
        currentActions.onReorderMedia(captured.storedCategoryOrder, captured.items, planned.categories, planned.items)
    }
    LaunchedEffect(orderSnapshot) { if (drag?.snapshot?.let { it != orderSnapshot } == true) drag = null }
    DisposableEffect(lifecycle, work.id) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) drag = null }
        lifecycle.lifecycle.addObserver(observer)
        onDispose { lifecycle.lifecycle.removeObserver(observer); drag = null }
    }
    LaunchedEffect(drag != null) {
        while (isActive && drag != null) {
            withFrameNanos { }
            val session = drag ?: break
            val info = list.layoutInfo
            val step = WorkDetailReorder.scrollPixelsPerFrame(session.pointer.y, 0f, info.viewportSize.height.toFloat(), density.density)
            if (step != 0f) { list.scrollBy(step); hover(session.pointer) }
        }
    }
    val dragModifier = if (personal) Modifier else Modifier.pointerInput(work.id) {
        detectDirectReorderGestures(onDragStart = { point ->
            val contentY = point.y + list.layoutInfo.viewportStartOffset
            val hit = list.layoutInfo.visibleItemsInfo.firstOrNull { contentY >= it.offset && contentY < it.offset + it.size }
            val row = currentRows[hit?.key as? String]
            if (row != null && !row.footer) {
                val content = row.ref?.let { WorkDetailDragContent.Item(it) } ?: WorkDetailDragContent.Group(row.category)
                drag = WorkDetailDragSession(currentSnapshot, content, if (row.ref == null) currentCategoryTitles[row.category].orEmpty() else currentMediaTitles[row.ref].orEmpty(), point)
                true
            } else false
        }, onDrag = { change, movement -> if (drag != null) { change.consume(); hover(drag!!.pointer + movement) } },
            onDragEnd = {
                val session = drag
                drag = null
                if (session != null && session.snapshot == currentSnapshot && session.target != null) {
                    runCatching { WorkDetailReorder.plan(session.snapshot, session.content, session.target) }.getOrNull()?.let { plan ->
                        currentActions.onReorderMedia(session.snapshot.storedCategoryOrder, session.snapshot.items, plan.categories, plan.items)
                    }
                }
            }, onDragCancel = { drag = null })
    }
    fun lineFor(row: DetailDropRow): Pair<Boolean, Boolean> {
        val target = drag?.target
        return when (target) {
            is WorkDetailDropTarget.GroupStart -> false to (row.ref == null && !row.footer && row.category == target.category)
            is WorkDetailDropTarget.GroupEnd -> (row.footer && row.category == target.category) to false
            is WorkDetailDropTarget.Neighbor -> (row.ref == target.ref && !target.after) to (row.ref == target.ref && target.after)
            is WorkDetailDropTarget.GroupEdge -> (row.ref == null && !row.footer && row.category == target.category && !target.after) to (row.footer && row.category == target.category && target.after)
            null -> false to false
        }
    }
    @Composable fun DropLines(row: DetailDropRow, content: @Composable () -> Unit) {
        val (before, after) = lineFor(row)
        Box(Modifier.fillMaxWidth()) {
            content()
            if (before) Box(Modifier.align(Alignment.TopCenter).fillMaxWidth().height(3.dp).background(colors.iconTint).testTag("workDropMarker"))
            if (after) Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(3.dp).background(colors.iconTint).testTag("workDropMarker"))
        }
    }
    @Composable fun MediaRow(ref: MediaRef, index: Int, category: String, first: Boolean, last: Boolean, reorderable: Boolean) {
        val groupItems = grouped.getValue(category)
        val position = groupItems.indexOfFirst { it.ref == ref }
        val moveActions = buildList {
            if (position > 0) add(CustomAccessibilityAction(text.text("上移")) { commit(WorkDetailDragContent.Item(ref), WorkDetailDropTarget.Neighbor(category, groupItems[position - 1].ref, false)); true })
            if (position + 1 < groupItems.size) add(CustomAccessibilityAction(text.text("下移")) { commit(WorkDetailDragContent.Item(ref), WorkDetailDropTarget.Neighbor(category, groupItems[position + 1].ref, true)); true })
            add(CustomAccessibilityAction(text.text("移到分组")) { moveMedia = ref; true })
        }
        val shape = RoundedCornerShape(topStart = if (first) 13.dp else 0.dp, topEnd = if (first) 13.dp else 0.dp,
            bottomStart = if (last) 13.dp else 0.dp, bottomEnd = if (last) 13.dp else 0.dp)
        Column(Modifier.fillMaxWidth().clip(shape).background(colors.groupedCard)
            .then(if (drag?.content == WorkDetailDragContent.Item(ref)) Modifier.border(1.dp, colors.iconTint, shape) else Modifier)
            .testTag("workTrack-${ref.key}").semantics { if (reorderable) customActions = moveActions }) {
            Row(Modifier.fillMaxWidth().heightIn(min = 61.dp), verticalAlignment = Alignment.CenterVertically) {
                val track = (ref as? MediaRef.Track)?.let { tracks.firstOrNull { row -> row.id == it.id } }
                val attachment = (ref as? MediaRef.Attachment)?.let { attachments.firstOrNull { row -> row.id == it.id } }
                Row(Modifier.weight(1f).clickable { if (track != null) actions.onPlayTrack(track.id) else attachment?.let { actions.onOpenAttachment(it.id) } }
                    .padding(start = 12.dp, end = 4.dp, top = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (track != null) {
                        SimoControlText((index + 1).toString(), Modifier.width(22.dp), color = colors.tertiary, style = SimoTheme.typography.caption)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            SimoControlText(track.displayTitle, style = SimoTheme.typography.subheadline, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            SimoControlText(listOfNotNull(track.fileType.uppercase(), track.durationMs?.let(::clockDuration), text.text("单独添加").takeIf { track.assetRelativePath != null }).joinToString(" · "),
                                style = SimoTheme.typography.caption2, color = colors.secondary)
                        }
                    } else if (attachment != null) {
                        Symbol(if (attachment.kind == "video") Icons.Outlined.Videocam else Icons.Outlined.Description, null)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            SimoControlText(attachment.fileName, style = SimoTheme.typography.subheadline, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            SimoControlText(android.text.format.Formatter.formatShortFileSize(context, attachment.byteCount), style = SimoTheme.typography.caption2, color = colors.secondary)
                        }
                    }
                }
                if (fileStates[ref] == io.github.reyanna.simo.importing.LocalFileAvailability.MISSING) {
                    SymbolButton(Icons.Outlined.LinkOff,text.text("文件失联，重新关联") + ": " + mediaTitle(ref),Modifier.testTag("mediaFileLinkFailure-${ref.key}")) { actions.onRelinkFile(ref) }
                }
                SymbolButton(Icons.Outlined.MoreHoriz, text.text(if (ref is MediaRef.Track) "{#0}的音轨操作" else "{#0}的附件操作", mediaTitle(ref)), Modifier.testTag("workMediaOptions-${ref.key}")) { mediaMenu = ref }
            }
            if (!last) SimoSeparator(Modifier.padding(start = 15.dp))
        }
    }
    SimoPage(modifier) { Column {
        NavigationBar(text.text(if (personal) "作品资料" else "作品详情"), actions.onBack) {
            SymbolButton(if (work.favorite) Icons.Outlined.Favorite else Icons.Outlined.FavoriteBorder, text.text("管理收藏"), onClick = actions.onToggleFavorite)
            SymbolButton(Icons.Outlined.MoreHoriz, text.text("作品菜单")) { options = true }
        }
        Box(Modifier.weight(1f)) {
            LazyColumn(Modifier.fillMaxSize().then(dragModifier).testTag("workDetailScroll"), state = list,
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 5.dp)) {
                item(key = "header") {
                    Column(Modifier.fillMaxWidth().padding(bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        val asset = if (personal) creator?.effectiveCoverAssetPath ?: creator?.avatarAssetPath else work.coverAssetPath ?: work.coverPath
                        Box(Modifier.fillMaxWidth().padding(bottom = 12.dp), contentAlignment = Alignment.Center) { MediaCover(actions.imageModel(asset), Modifier.width(if (personal) 194.dp else 220.dp).aspectRatio(4f / 3f), contentScale = ContentScale.Fit) }
                        SimoText(work.title, style = SimoTheme.typography.title2.copy(fontSize = 20.sp, fontWeight = FontWeight.Bold))
                        if (personal) {
                            if (creator != null) ProvideSimoControlScale { SimoActionRow(creator.name, onClick = { actions.onOpenCreator(creator.id) }, leading = { CreatorAvatar(creator, actions.imageModel, Modifier.size(28.dp)) }, trailing = { Symbol(Icons.Outlined.ChevronRight, null) }) }
                            else SimoControlText(text.text("创作者待填写"), color = colors.secondary, style = SimoTheme.typography.subheadline)
                        } else {
                            work.circleName?.takeIf { it.isNotBlank() }?.let { SimoControlText(it, color = colors.secondary, style = SimoTheme.typography.subheadline) }
                            if (work.seiyuuNames.isNotEmpty()) SimoControlText(work.seiyuuNames.joinToString("/"), color = colors.secondary, style = SimoTheme.typography.subheadline)
                        }
                        if (onUpdate != null && updateFlag != null) SimoPillButton(
                            text.text(if (updateFlag) "有更新" else "待核对"), onUpdate, Modifier.testTag("workUpdateFlag"))
                        if(onCatalogFiles!=null) SimoControlText(text.text("作品文件与来源"),
                            Modifier.padding(vertical=8.dp).clip(RoundedCornerShape(24.dp))
                                .border(1.dp,colors.iconTint,RoundedCornerShape(24.dp)).clickable(onClick=onCatalogFiles)
                                .padding(horizontal=14.dp,vertical=8.dp),color=colors.iconTint,style=SimoTheme.typography.subheadline)
                        SimoControlText(listOfNotNull(work.rjCode, workFacts(work)).joinToString(" · "), color = colors.secondary, style = SimoTheme.typography.caption)
                        if (personal) Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            SimoPillButton(text.text("编辑资料"), actions.onEditWork, Modifier.weight(1f).testTag("personalInfoEditMetadata"))
                            SimoPillButton(text.text("导入台本"), actions.onImportScript, Modifier.weight(1f).testTag("personalInfoImportScript"))
                        }
                    }
                }
                if (personal) {
                    item { SimoControlText(text.text("作品内容"), Modifier.padding(bottom = 10.dp), style = SimoTheme.typography.headline) }
                    val all = categories.flatMap { grouped.getValue(it) }
                    all.forEachIndexed { index, entry -> item(key = "media:${entry.ref.key}") { MediaRow(entry.ref, index, entry.categoryKey, index == 0, index == all.lastIndex, false) } }
                } else {
                    if (orderingCategories) item { SimoPillButton(text.text("完成"), { orderingCategories = false }, Modifier.padding(bottom = 10.dp)) }
                    shownCategories.forEach { category ->
                        val contents = grouped.getValue(category)
                        val closed = category in closedGroups
                        item(key = "group:$category") {
                            val row = dropRows.getValue("group:$category")
                            DropLines(row) {
                                Row(Modifier.fillMaxWidth().heightIn(min = 40.dp).testTag("workGroup-$category")
                                    .semantics { customActions = buildList {
                                        val index = categories.indexOf(category)
                                        if (index > 0) add(CustomAccessibilityAction(text.text("上移")) { commit(WorkDetailDragContent.Group(category), WorkDetailDropTarget.GroupEdge(categories[index - 1], false)); true })
                                        if (index < categories.lastIndex) add(CustomAccessibilityAction(text.text("下移")) { commit(WorkDetailDragContent.Group(category), WorkDetailDropTarget.GroupEdge(categories[index + 1], true)); true })
                                    } }, verticalAlignment = Alignment.CenterVertically) {
                                    val state = text.text(if (closed) "已收起" else "已展开")
                                    Row(Modifier.weight(1f).heightIn(min = 48.dp).testTag("workGroupToggle-$category")
                                        .semantics { stateDescription = state }
                                        .clickable { closedGroups = if (closed) closedGroups - category else closedGroups + category }
                                        .padding(vertical = 8.dp, horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Symbol(if (closed) Icons.Outlined.ChevronRight else Icons.Outlined.ExpandMore,
                                            null, Modifier.size(21.dp), colors.secondary)
                                        Symbol(Icons.Outlined.Folder, null, Modifier.size(20.dp), colors.secondary)
                                        Spacer(Modifier.width(8.dp))
                                        SimoControlText(categoryTitle(category), Modifier.weight(1f),
                                            color = colors.secondary, style = SimoTheme.typography.subheadline)
                                        SimoControlText(contents.size.toString(), Modifier.padding(start = 8.dp),
                                            color = colors.secondary, style = SimoTheme.typography.caption)
                                    }
                                    if (orderingCategories) CollectionOrderHandle(categories.indexOf(category), categories.size) { offset -> actions.onReorderCategories(categories.moving(categories.indexOf(category), offset)) }
                                    SymbolButton(Icons.Outlined.MoreHoriz, text.text("{#0}的分组操作", categoryTitle(category)), Modifier.testTag("workGroupOptions-$category")) { categoryMenu = category }
                                }
                            }
                        }
                        if (!closed) contents.forEachIndexed { index, entry -> item(key = "media:${entry.ref.key}") {
                            DropLines(dropRows.getValue("media:${entry.ref.key}")) { MediaRow(entry.ref, index, category, index == 0, index == contents.lastIndex, true) }
                        } }
                        item(key = "end:$category") { DropLines(dropRows.getValue("end:$category")) {
                            if (closed) Spacer(Modifier.fillMaxWidth().height(8.dp))
                            else if (contents.isEmpty()) SimoControlText(text.text("空分组 · 可拖入音轨"), Modifier.fillMaxWidth().clip(RoundedCornerShape(13.dp)).background(colors.groupedCard).padding(horizontal = 16.dp, vertical = 14.dp), style = SimoTheme.typography.caption, color = colors.secondary)
                            else Spacer(Modifier.fillMaxWidth().height(16.dp))
                        } }
                    }
                    item(key = "path") {
                        val zipCopy = snapshot.settings.any { (key, value) -> key.startsWith("importedZIP") && work.sourceId.toString() in value.split(',') }
                        val displayPath = if (zipCopy) text.text("App 内的 ZIP 副本") else Uri.parse(work.folderPath).lastPathSegment?.substringAfterLast('/')?.ifBlank { work.folderPath } ?: work.folderPath
                        Column(Modifier.padding(top = 8.dp, bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            SimoControlText(text.text("文件位置"), Modifier.padding(horizontal = 16.dp), style = SimoTheme.typography.footnote, color = colors.secondary)
                            SimoGroupedCard { SelectionContainer { SimoText(displayPath, Modifier.fillMaxWidth().padding(16.dp).testTag("workPathValue"), style = SimoTheme.typography.caption.copy(fontFamily = FontFamily.Monospace), color = colors.secondary) } }
                        }
                    }
                }
                if (tracks.isEmpty() && attachments.isEmpty()) item { SimoText(text.text("还没有音频、台本或附件，可从作品菜单添加文件。"), Modifier.padding(16.dp), color = colors.secondary) }
                if (directLinks.isNotEmpty()) item(key = "sources") {
                    Column(Modifier.padding(bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        SimoControlText(text.text("导入来源"), style = SimoTheme.typography.headline)
                        directLinks.forEach { link -> WorkImportSourceDetails(link) { problem = it }; SimoSeparator() }
                    }
                }
            }
            drag?.let { session -> ProvideSimoControlScale {
                SimoControlText(session.label, Modifier.offset { IntOffset((session.pointer.x + 12.dp.toPx()).roundToInt(), (session.pointer.y - 42.dp.toPx()).roundToInt()) }
                    .widthIn(max = 230.dp).clip(RoundedCornerShape(10.dp)).background(colors.card.copy(alpha = .94f)).border(1.dp, colors.iconTint, RoundedCornerShape(10.dp)).padding(10.dp),
                    style = SimoTheme.typography.subheadline, maxLines = 1, overflow = TextOverflow.Ellipsis)
            } }
        }
    } }
    mediaMenu?.let { ref -> SimoChoiceDialog(mediaTitle(ref), { mediaMenu = null }) {
        if (localFiles) ChoiceRow(text.text("重新关联单个文件")) { mediaMenu = null; actions.onRelinkFile(ref) }
        if (ref is MediaRef.Track) ChoiceRow(text.text("导入字幕文件…")) { mediaMenu = null; actions.onImportSubtitle(ref.id) }
        ChoiceRow(text.text("移到分组")) { mediaMenu = null; moveMedia = ref }
        ChoiceRow(text.text("新建分组…")) { mediaMenu = null; categoryEditor = "" }
        ChoiceRow(text.text(if (ref is MediaRef.Track) "移除音轨" else "从作品移除"), destructive = true) { mediaMenu = null; removeMedia = ref }
    } }
    moveMedia?.let { ref -> SimoChoiceDialog(text.text("移到分组"), { moveMedia = null }) {
        val current = if (ref is MediaRef.Track) tracks.firstOrNull { it.id == ref.id }?.effectiveCategoryKey else attachments.firstOrNull { it.id == ref.id }?.categoryKey
        categories.forEach { category -> ChoiceRow(categoryTitle(category), category == current) { moveMedia = null; actions.onMoveMedia(ref, category) } }
        if (ref is MediaRef.Track && tracks.firstOrNull { it.id == ref.id }?.categoryOverride != null) ChoiceRow(text.text("恢复自动分组")) { moveMedia = null; actions.onMoveMedia(ref, null) }
    } }
    removeMedia?.let { ref -> SimoAlertDialog(text.text("从作品移除「%@」？", mediaTitle(ref)), { removeMedia = null }) {
        SimoText(text.text(if (ref is MediaRef.Track) "保留原文件和独立保存的摘选。" else "保留文件 App 中的原文件。"), Modifier.padding(16.dp), style = SimoTheme.typography.footnote, color = SimoTheme.colors.secondary)
        ChoiceRow(text.text("取消")) { removeMedia = null }
        ChoiceRow(text.text(if (ref is MediaRef.Track) "移除音轨" else "移除附件"), destructive = true) { removeMedia = null; actions.onRemoveMedia(ref) }
    } }
    categoryMenu?.let { category -> SimoChoiceDialog(categoryTitle(category), { categoryMenu = null }) {
        groupVisibility { categoryMenu = null }
        ChoiceRow(text.text("重命名分组")) { categoryMenu = null; categoryEditor = category }
        ChoiceRow(text.text("新建分组…")) { categoryMenu = null; categoryEditor = "" }
        ChoiceRow(text.text("调整分组顺序")) { categoryMenu = null; orderingCategories = true }
        ChoiceRow(text.text("整理分组与顺序…")) { categoryMenu = null; actions.onOrganize() }
    } }
    categoryEditor?.let { category -> CollectionNameDialog(text.text(if (category.isEmpty()) "新建分组" else "重命名分组"), { categoryEditor = null }, initial = if (category.isEmpty()) "" else categoryTitle(category)) { name ->
        categoryEditor = null
        if (category.isEmpty()) actions.onCreateCategory(name) else actions.onRenameCategory(category, name)
    } }
    if (options) SimoChoiceDialog(text.text("作品菜单"), { options = false }) {
        if (onUpdate != null) ChoiceRow(text.text("更新作品内容")) { options = false; onUpdate() }
        if (onRetryMatch != null) ChoiceRow(text.text("重新匹配字幕和台本")) { options = false; onRetryMatch() }
        listOf("添加音轨或附件…" to actions.onAddMedia, "编辑作品资料…" to actions.onEditWork,
            "导入作品台本…" to actions.onImportScript,
            (if (snapshot.sources.firstOrNull { it.id == work.sourceId }?.kind in setOf(SourceKind.SMB, SourceKind.HTTP, SourceKind.WEBDAV)) "管理网络来源…" to actions.onManageNetwork else "重新关联文件夹…" to actions.onRelink),
            (if (personal) "整理分类与顺序…" else "整理分组与顺序…") to actions.onOrganize, "通话显示" to actions.onCallProfile).forEach { (title, action) -> ChoiceRow(text.text(title)) { options = false; action() } }
        groupVisibility { options = false }
        if (!personal) ChoiceRow(text.text("新建分组")) { options = false; categoryEditor = "" }
        ChoiceRow(text.text("从媒体库移除"), destructive = true) { options = false; removal = true }
    }
    problem?.let { message -> SimoAlertDialog(text.text("提示"), { problem = null }) {
        SimoText(message, Modifier.padding(16.dp))
        ChoiceRow(text.text("好")) { problem = null }
    } }
    if (removal) SimoAlertDialog(text.text("从媒体库移除作品？"), { removal = false }) {
        ChoiceRow(text.text("取消")) { removal = false }
        ChoiceRow(text.text("从媒体库移除"), destructive = true) { removal = false; actions.onRemove() }
    }
}


@Composable
private fun WorkImportSourceDetails(link: WorkDirectLink, onError: (String) -> Unit) {
    val t = LocalStrings.current
    val context = LocalContext.current
    val metadata = remember(link.metadataJson) { runCatching { JSONObject(link.metadataJson) }.getOrNull() }
    val title = metadata?.optString("title").orEmpty()
    val uploader = metadata?.let { it.optString("uploadAccount").ifBlank { it.optString("uploader") } }.orEmpty()
    val credits = metadata?.optString("explicitCredits").orEmpty()
    val description = metadata?.optString("description").orEmpty()
    Column(Modifier.fillMaxWidth().testTag("workImportSource-${link.site}"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (title.isNotBlank()) SimoControlText(title, style = SimoTheme.typography.headline)
        if (uploader.isNotBlank()) SimoControlText(t.text("网页上传账号") + "：" + uploader, style = SimoTheme.typography.subheadline)
        val uri = remember(link.sourceUrl) { Uri.parse(link.sourceUrl).takeIf { it.scheme in setOf("https", "http") && !it.host.isNullOrBlank() } }
        if (uri != null) SimoPillButton(t.text("查看原网页"), {
            try { context.startActivity(Intent(Intent.ACTION_VIEW, uri)) }
            catch (failure: Exception) { onError(t.text(failure.localizedMessage ?: "无法打开原网页。")) }
        }, Modifier.testTag("workOriginalWebpage-${link.site}"))
        SelectionContainer { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (credits.isNotBlank()) SimoText(credits)
            if (description.isNotBlank()) SimoText(description, style = SimoTheme.typography.footnote)
        } }
    }
}
