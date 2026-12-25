@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package io.github.reyanna.simo.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.layout.AlignmentLine
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.constrainHeight
import io.github.reyanna.simo.BuildConfig
import io.github.reyanna.simo.data.*
import io.github.reyanna.simo.ui.LocalStrings
import io.github.reyanna.simo.ui.components.*
import io.github.reyanna.simo.ui.theme.*
import java.time.LocalDate
import java.time.format.DateTimeFormatter

enum class PlaylistAction { Rename, Move, Export, Remove }
enum class CollectionAction { Rename, Remove }
enum class ReportPeriod { Monthly, Annual }

@Composable
fun PlaylistScreen(
    snapshot: LibrarySnapshot,
    onPlayEntry: (PlaylistEntry) -> Unit,
    onEntryAction: (PlaylistEntry, PlaylistAction) -> Unit,
    onCreateGroup: (Boolean, String) -> Unit,
    onReorder: (Long, List<Long>) -> Unit,
    onGroupAction: (PlaylistGroup, CollectionAction) -> Unit,
    imageModel: (String?) -> Any? = { it },
    modifier: Modifier = Modifier,
    onMerge: ((List<Long>) -> Unit)? = null,
    onReorderGroups: (Boolean, List<Long>) -> Unit = { _, _ -> },
) {
    val text = LocalStrings.current
    var clips by rememberSaveable { mutableStateOf(false) }
    var managing by rememberSaveable { mutableStateOf(false) }
    var selectedGroup by rememberSaveable { mutableStateOf<Long?>(null) }
    var create by remember { mutableStateOf(false) }
    var groupMenu by remember { mutableStateOf<PlaylistGroup?>(null) }
    var entryMenu by remember { mutableStateOf<PlaylistEntry?>(null) }
    var selectingMerge by remember(selectedGroup) { mutableStateOf(false) }
    var mergeIds by remember(selectedGroup) { mutableStateOf<List<Long>>(emptyList()) }
    val groups = snapshot.playlistGroups.filter { it.isClips == clips }.sortedBy { it.sortOrder }
    val currentGroup = groups.firstOrNull { it.id == selectedGroup }
    val colors = SimoTheme.colors
    val palette = SimoTheme.palette
    val playlistNative = palette == AppPalette.native
    val ink = if (playlistNative) Color.White else colors.ink
    val secondary = if (playlistNative) Color.White.copy(alpha = 0.68f) else colors.secondary
    SimoPage(modifier) {
        if (palette != AppPalette.purple) Box(Modifier.fillMaxSize().background(Brush.linearGradient(
            if (playlistNative) listOf(Color(0xFF7D4F87), Color(0xFF1D224A), Color(0xFF080B18))
            else listOf(colors.background, colors.card, colors.surface))))
        Column(Modifier.fillMaxSize()) {
            if (currentGroup != null) NavigationBar(currentGroup.name, { selectedGroup = null }) {
                if (currentGroup.isClips && onMerge != null) SimoControlText(text.text(if (selectingMerge) "取消" else "拼接摘选"),
                    Modifier.clickable { selectingMerge = !selectingMerge; mergeIds = emptyList() }.padding(10.dp), style = SimoTheme.typography.subheadline)
                SymbolButton(Icons.Outlined.MoreHoriz, text.text("管理分类")) { groupMenu = currentGroup }
            } else {
                Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp)) {
                    listOf(false to "播放列表", true to "摘选").forEach { (value, label) ->
                        Column(Modifier.weight(1f).clickable { clips = value; managing = false; selectedGroup = null }, horizontalAlignment = Alignment.CenterHorizontally) {
                            Box(Modifier.heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
                                SimoControlText(text.text(label), color = if (value == clips) ink else secondary, style = SimoTheme.typography.headline)
                            }
                            Box(Modifier.fillMaxWidth().height(2.dp).background(if (value == clips) (if (playlistNative) Color.White else colors.accent) else Color.Transparent))
                        }
                    }
                }
                Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, top = 10.dp, bottom = 2.dp), horizontalArrangement = Arrangement.End) {
                    SimoControlText(text.text(if (managing) "完成" else "管理分类"), Modifier.heightIn(min = 44.dp).clickable { managing = !managing }.padding(vertical = 12.dp),
                        color = if (playlistNative) Color.White else colors.emphasisInk)
                }
            }
            if (currentGroup != null) {
                val entries = snapshot.playlistEntries.filter { it.groupId == currentGroup.id }.sortedBy { it.sortOrder }
                if (selectingMerge) {
                    SimoText(text.text("依次点选要拼接的片段，圆圈中的数字是播放顺序。成品将保存在「%@」。", currentGroup.name),
                        Modifier.padding(horizontal = 18.dp, vertical = 8.dp), color = secondary, style = SimoTheme.typography.footnote)
                    SimoPillButton(text.text("合并（%lld）", mergeIds.size), { onMerge?.invoke(mergeIds) }, Modifier.padding(horizontal = 18.dp), enabled = mergeIds.size >= 2)
                }
                PlaylistEntries(entries, snapshot, currentGroup, onPlayEntry, { entryMenu = it }, onReorder, imageModel, ink, secondary,
                    if (selectingMerge) mergeIds else null) { id -> mergeIds = if (id in mergeIds) mergeIds - id else mergeIds + id }
            } else if (groups.isEmpty()) {
                Column(Modifier.fillMaxSize().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                    Symbol(if (clips) Icons.Outlined.ContentCut else Icons.Outlined.QueueMusic, null, Modifier.size(48.dp), secondary)
                    SimoText(text.text(if (clips) "还没有摘选集" else "还没有播放列表"), Modifier.padding(vertical = 12.dp), color = ink, style = SimoTheme.typography.headline)
                    SimoText(text.text("点右下角的加号创建。"), color = secondary, style = SimoTheme.typography.subheadline)
                }
            } else LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 18.dp, end = 18.dp, bottom = 82.dp)) {
                items(groups, key = { it.id }) { group ->
                    val entries = snapshot.playlistEntries.filter { it.groupId == group.id }
                    val cover = entries.firstOrNull()?.workId?.let { id -> snapshot.works.firstOrNull { it.id == id } }?.let { imageModel(it.coverAssetPath ?: it.coverPath) }
                    Row(Modifier.fillMaxWidth().combinedClickable(onClick = { if (managing) groupMenu = group else selectedGroup = group.id }, onLongClick = { groupMenu = group })
                        .padding(vertical = 9.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        CollectionCover(cover, group.isClips)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            SimoControlText(group.name, color = ink, style = SimoTheme.typography.headline, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            SimoControlText(text.text(if (group.isClips) "{#0} 个摘选" else "{#0} 首曲目", entries.size), color = secondary, style = SimoTheme.typography.caption)
                        }
                        if (managing) {
                            SymbolButton(Icons.Outlined.MoreHoriz, text.text("管理分类")) { groupMenu = group }
                            CollectionOrderHandle(groups.indexOf(group), groups.size) { offset -> onReorderGroups(clips, groups.moving(groups.indexOf(group), offset).map { it.id }) }
                        }
                        else Symbol(Icons.Outlined.ChevronRight, null, tint = secondary)
                    }
                }
            }
        }
        if (currentGroup == null) Box(Modifier.align(Alignment.BottomEnd).padding(20.dp).size(54.dp).shadow(7.dp, CircleShape)
            .clip(CircleShape).background(if (playlistNative || palette == AppPalette.purple) Color.White else colors.card)
            .clickable { create = true }, contentAlignment = Alignment.Center) {
            Symbol(Icons.Outlined.Add, text.text(if (clips) "新建摘选集" else "新建播放列表"), Modifier.size(30.dp),
                if (playlistNative || palette == AppPalette.purple) Color(0xFF363063) else colors.iconTint)
        }
    }
    if (create) CollectionNameDialog(text.text(if (clips) "新建摘选集" else "新建播放列表"), { create = false }) {
        onCreateGroup(clips, it); create = false
    }
    groupMenu?.let { group -> SimoChoiceDialog(group.name, { groupMenu = null }) {
        ChoiceRow(text.text("重命名")) { groupMenu = null; onGroupAction(group, CollectionAction.Rename) }
        ChoiceRow(text.text("删除"), destructive = true) { groupMenu = null; onGroupAction(group, CollectionAction.Remove) }
    } }
    entryMenu?.let { entry -> SimoChoiceDialog(entry.title, { entryMenu = null }) {
        ChoiceRow(text.text("播放")) { entryMenu = null; onPlayEntry(entry) }
        ChoiceRow(text.text("重命名")) { entryMenu = null; onEntryAction(entry, PlaylistAction.Rename) }
        ChoiceRow(text.text("更改分类")) { entryMenu = null; onEntryAction(entry, PlaylistAction.Move) }
        ChoiceRow(text.text("导出音频")) { entryMenu = null; onEntryAction(entry, PlaylistAction.Export) }
        ChoiceRow(text.text("移除"), destructive = true) { entryMenu = null; onEntryAction(entry, PlaylistAction.Remove) }
    } }
}

@Composable
private fun PlaylistEntries(entries: List<PlaylistEntry>, snapshot: LibrarySnapshot, group: PlaylistGroup,
    onPlay: (PlaylistEntry) -> Unit, onMenu: (PlaylistEntry) -> Unit, onReorder: (Long, List<Long>) -> Unit,
    imageModel: (String?) -> Any?, ink: Color, secondary: Color, selectedIds: List<Long>? = null, onToggleSelection: (Long) -> Unit = {}) {
    val text = LocalStrings.current
    val list = rememberLazyListState()
    var draft by remember(group.id) { mutableStateOf<List<PlaylistEntry>?>(null) }
    var dragId by remember { mutableStateOf<Long?>(null) }
    var y by remember { mutableFloatStateOf(0f) }
    val shown = draft ?: entries
    val latest by rememberUpdatedState(shown)
    if (entries.isEmpty()) Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
        SimoText(text.text(if (group.isClips) "还没有摘选" else "还没有曲目"), color = secondary)
    } else LazyColumn(Modifier.fillMaxSize().pointerInput(group.id, entries.map { it.id }, selectedIds != null) {
        if (selectedIds != null) return@pointerInput
        detectDragGesturesAfterLongPress(onDragStart = { point ->
            list.layoutInfo.visibleItemsInfo.firstOrNull { point.y >= it.offset && point.y <= it.offset + it.size }?.let {
                dragId = it.key as? Long; y = point.y; draft = latest.toList()
            }
        }, onDrag = { change, amount ->
            if (dragId != null) {
                change.consume(); y += amount.y
                val target = list.layoutInfo.visibleItemsInfo.firstOrNull { y >= it.offset && y <= it.offset + it.size }?.key as? Long
                if (target != null && target != dragId) {
                    val next = latest.toMutableList(); val from = next.indexOfFirst { it.id == dragId }; val to = next.indexOfFirst { it.id == target }
                    if (from >= 0 && to >= 0) { next.add(to, next.removeAt(from)); draft = next }
                }
            }
        }, onDragEnd = { draft?.let { onReorder(group.id, it.map(PlaylistEntry::id)) }; draft = null; dragId = null },
            onDragCancel = { draft = null; dragId = null })
    }, state = list, contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp)) {
        items(shown, key = { it.id }) { entry ->
            val work = snapshot.works.firstOrNull { it.id == entry.workId }
            Row(Modifier.fillMaxWidth().clickable { if (selectedIds != null) onToggleSelection(entry.id) else onPlay(entry) }.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (selectedIds != null) {
                    val index = selectedIds.indexOf(entry.id)
                    Box(Modifier.size(28.dp).clip(CircleShape).background(if (index >= 0) colorsForSelection() else Color.Transparent), contentAlignment = Alignment.Center) {
                        if (index >= 0) SimoControlText((index + 1).toString(), color = Color.White, style = SimoTheme.typography.caption)
                        else Symbol(Icons.Outlined.RadioButtonUnchecked, text.text("选择"), tint = secondary)
                    }
                }
                CollectionCover(imageModel(work?.coverAssetPath ?: work?.coverPath), entry.isClip)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    SimoControlText(entry.title, color = ink, style = SimoTheme.typography.headline, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    SimoControlText(entry.workTitle, color = secondary, style = SimoTheme.typography.caption, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    entry.clipDurationMs?.let { SimoControlText(clockDuration(it), color = secondary, style = SimoTheme.typography.caption2) }
                }
                if (selectedIds == null) SymbolButton(Icons.Outlined.MoreHoriz, text.text("更多")) { onMenu(entry) }
            }
            SimoSeparator(Modifier.padding(start = 92.dp))
        }
    }
}

@Composable private fun colorsForSelection() = SimoTheme.colors.iconTint

@Composable
private fun CollectionCover(model: Any?, clips: Boolean) {
    if (model != null) MediaCover(model, Modifier.size(80.dp, 60.dp))
    else Box(Modifier.size(80.dp, 60.dp).clip(RoundedCornerShape(6.dp)).background(SimoTheme.colors.surface.copy(alpha = 0.75f)), contentAlignment = Alignment.Center) {
        Symbol(if (clips) Icons.Outlined.ContentCut else Icons.Outlined.QueueMusic, null, Modifier.size(28.dp))
    }
}

@Composable
fun StatisticsScreen(
    snapshot: LibrarySnapshot,
    onHistory: () -> Unit,
    onReport: (ReportPeriod) -> Unit,
    onConfigure: () -> Unit,
    onQueryChanged: (StatisticsQuery) -> Unit,
    statistics: StatisticsSnapshot = snapshot.statistics,
    trendStatistics: StatisticsSnapshot = snapshot.statistics,
    modifier: Modifier = Modifier,
    onSettingChanged: (String, String) -> Unit = { _, _ -> },
) {
    val text = LocalStrings.current
    var period by rememberSaveable { mutableStateOf("7") }
    var library by rememberSaveable { mutableStateOf("all") }
    var ranking by rememberSaveable { mutableStateOf("works") }
    var showPeriods by remember { mutableStateOf(false) }
    var customDates by remember { mutableStateOf(false) }
    var start by rememberSaveable { mutableStateOf(LocalDate.now().minusDays(6).toString()) }
    var end by rememberSaveable { mutableStateOf(LocalDate.now().toString()) }
    var dateError by remember { mutableStateOf<String?>(null) }
    var expandRanking by remember { mutableStateOf(false) }
    var arranging by remember { mutableStateOf(false) }
    val modules = statisticsModuleOrder(snapshot.settings)
    val personalEnabled = snapshot.settings["stats.library.personalEnabled"] != "false"
    val collectionEnabled = snapshot.settings["stats.library.collectionEnabled"] != "false"
    val scopes = when {
        personalEnabled && collectionEnabled && snapshot.settings["stats.library.displayMode"] == "separate" -> listOf("personal" to "个人音声", "collection" to "社团作品")
        personalEnabled && collectionEnabled -> listOf("all" to "合并统计")
        personalEnabled -> listOf("personal" to "个人音声")
        collectionEnabled -> listOf("collection" to "社团作品")
        else -> emptyList()
    }
    LaunchedEffect(scopes) { if (scopes.isNotEmpty() && scopes.none { it.first == library }) { library = scopes.first().first; ranking = "works" } }
    val colors = SimoTheme.colors
    val today = LocalDate.now()
    val libraryKind = when (library) { "personal" -> LibraryKind.PERSONAL; "collection" -> LibraryKind.COLLECTION; else -> null }
    LaunchedEffect(period, library, start, end) {
        val from = when (period) { "today" -> today; "7" -> today.minusDays(6); "30" -> today.minusDays(29); "year" -> today.withDayOfYear(1); "custom" -> runCatching { LocalDate.parse(start) }.getOrNull(); else -> null }
        val through = if (period == "custom") runCatching { LocalDate.parse(end) }.getOrNull() else null
        onQueryChanged(StatisticsQuery(from?.toString(), through?.toString(), libraryKind))
    }
    val periodLabel = text.text(when (period) { "today" -> "今天"; "7" -> "最近 7 天"; "30" -> "最近 30 天"; "year" -> "今年"; "custom" -> "自定义统计周期"; else -> "全部" })
    val enabled = snapshot.settings["stats.library.personalEnabled"] != "false" || snapshot.settings["stats.library.collectionEnabled"] != "false"
    SimoPage(modifier) { Column {
        SimoNavigationTitle(text.text("统计")) {
            if (arranging) SimoPillButton(text.text("完成"), { arranging = false })
            else SymbolButton(Icons.Outlined.Tune, text.text("统计设置"), onClick = onConfigure)
        }
        if (!enabled) Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) { SimoPillButton(text.text("统计显示已关闭"), onConfigure) }
        else LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            item {
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (snapshot.settings["stats.review.monthly"] != "false") SimoPillButton(text.text("月度回顾"), { onReport(ReportPeriod.Monthly) })
                    if (snapshot.settings["stats.review.annual"] != "false") SimoPillButton(text.text("年度报告"), { onReport(ReportPeriod.Annual) })
                }
            }
            item {
                if (scopes.size > 1) SegmentedChoices(scopes.map { it.first to text.text(it.second) }, library) { library = it; ranking = "works" }
                SimoControlText(text.text(when (library) { "personal" -> "统计范围：仅个人音声"; "collection" -> "统计范围：仅社团作品"; else -> "统计范围：合并（个人音声 + 社团作品）" }),
                    style = SimoTheme.typography.caption, color = colors.secondary)
            }
            item { SimoActionRow(text.text(if (arranging) "正在整理组件" else "调整组件顺序与显示"), onClick = { arranging = !arranging }, leading = { Symbol(Icons.Outlined.SwapVert, null) }) }
            modules.filter { arranging || it.pinned || snapshot.settings["stats.widgets.${it.key}"] != "false" }.forEach { module ->
                item(key = module.key) {
                    Column(Modifier.fillMaxWidth().combinedClickable(onClick = {}, onLongClick = { arranging = true }), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (arranging) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            SimoControlText(text.text(module.title), Modifier.weight(1f), style = SimoTheme.typography.headline)
                            if (!module.pinned) SimoPillButton(text.text(if (snapshot.settings["stats.widgets.${module.key}"] == "false") "显示" else "隐藏"), {
                                onSettingChanged("stats.widgets.${module.key}", (snapshot.settings["stats.widgets.${module.key}"] == "false").toString())
                            })
                            CollectionOrderHandle(modules.indexOf(module), modules.size) { offset ->
                                onSettingChanged("stats.widgets.order", org.json.JSONArray(modules.moving(modules.indexOf(module), offset).map { it.key }).toString())
                            }
                        }
                        if (arranging && !module.pinned && snapshot.settings["stats.widgets.${module.key}"] == "false") {
                            SimoText(text.text("%@已隐藏，可点「显示」恢复", text.text(module.title)), Modifier.fillMaxWidth().padding(24.dp), color = colors.secondary)
                        } else when (module) {
                            StatisticsModule.Summary -> {
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(colors.statisticsSummaryGradient).padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    StatisticsSummaryHeader(text.text("总收听时长"), periodLabel) { showPeriods = true }
                    if (period == "custom") SimoText("$start – $end", style = SimoTheme.typography.caption, color = colors.secondary)
                    SimoText(listeningDuration(statistics.totalSeconds), style = SimoTheme.typography.largeTitle.copy(fontWeight = FontWeight.SemiBold))
                    SimoSeparator()
                    val metrics = listOf(text.text("收听作品") to text.text("{#0} 部", statistics.workCount),
                        text.text("收听天数") to text.text("{#0} 天", statistics.listeningDays),
                        text.text("每个收听日平均") to listeningDuration(statistics.averagePerListeningDaySeconds),
                        text.text("最长连续收听") to text.text("{#0} 天", statistics.longestStreak))
                    BoxWithConstraints(Modifier.fillMaxWidth().testTag("statsMetrics")) {
                        val columns = ((maxWidth + 12.dp) / 138.dp).toInt().coerceIn(1, metrics.size)
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            metrics.chunked(columns).forEach { row -> Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                row.forEach { (label, value) -> Metric(label, value, Modifier.weight(1f)) }
                                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                            } }
                        }
                    }
                }
            }
                            StatisticsModule.Trend -> ListeningTrend(trendStatistics.dailySeconds)
                            StatisticsModule.Hours -> ListeningHours(statistics.hourlySeconds)
                            StatisticsModule.Rankings -> {
                StatisticsCard {
                    SimoControlText(text.text("收听排行"), color = colors.titleInk, style = SimoTheme.typography.headline)
                    SegmentedChoices(if (library == "personal") listOf("works" to text.text("作品"), "creators" to text.text("创作者"))
                        else listOf("works" to text.text("作品"), "circles" to text.text("社团"), "performers" to text.text("声优")), ranking) { ranking = it; expandRanking = false }
                    val rows = when (ranking) { "creators" -> statistics.creatorRankings; "circles" -> statistics.circleRankings; "performers" -> statistics.performerRankings; else -> statistics.workRankings }
                    if (rows.isEmpty()) SimoText(text.text("这个期间没有收听记录"), color = colors.secondary, style = SimoTheme.typography.subheadline)
                    rows.take(if (expandRanking) rows.size else 10).forEachIndexed { index, row ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            SimoControlText((index + 1).toString().padStart(2, '0'), Modifier.width(34.dp), color = colors.iconTint, style = SimoTheme.typography.caption)
                            SimoText(row.title, Modifier.weight(1f), maxLines = 2, style = SimoTheme.typography.subheadline)
                            SimoControlText(listeningDuration(row.seconds), Modifier.padding(start = 10.dp), color = colors.secondary, style = SimoTheme.typography.caption)
                        }
                    }
                    if (rows.size > 10) SimoPillButton(text.text(if (expandRanking) "收起" else "展开全部"), { expandRanking = !expandRanking })
                }
            }
                        }
                    }
                }
            }
            item { SimoActionRow(text.text("收听明细"), onClick = onHistory, leading = { Symbol(Icons.Outlined.History, null) }, trailing = { Symbol(Icons.Outlined.ChevronRight, null) }) }
        }
    } }
    if (showPeriods) SimoChoiceDialog(text.text("统计周期"), { showPeriods = false }) {
        listOf("today" to "今天", "7" to "最近 7 天", "30" to "最近 30 天", "year" to "今年", "all" to "全部").forEach { (key, title) ->
            ChoiceRow(text.text(title), period == key) { period = key; showPeriods = false }
        }
        ChoiceRow(text.text("自定义统计周期"), period == "custom") { customDates = true; showPeriods = false }
    }
    if (customDates) CollectionFormSheet(text.text("自定义统计周期"), { customDates = false }, text.text("应用"), onConfirm = {
            try { require(!LocalDate.parse(start).isAfter(LocalDate.parse(end))); period = "custom"; dateError = null; customDates = false }
            catch (_: Exception) { dateError = text.text("请检查日期范围") }
        }) {
        SimoField(start, { start = it }, "YYYY-MM-DD")
        SimoField(end, { end = it }, "YYYY-MM-DD")
        dateError?.let { SimoText(it, color = Color(0xFFC63535)) }
    }
}

/** The original ViewThatFits checks measured width, including localization, before stacking. */
@Composable
private fun StatisticsSummaryHeader(title: String, period: String, onPeriod: () -> Unit) {
    val colors = SimoTheme.colors
    Layout(modifier = Modifier.fillMaxWidth().testTag("statisticsSummaryHeader"), content = {
        SimoControlText(title, Modifier.testTag("statisticsSummaryTitle"), color = colors.emphasisInk, style = SimoTheme.typography.subheadline)
        Row(Modifier.testTag("statisticsSummaryPeriod").clickable(onClick = onPeriod), verticalAlignment = Alignment.CenterVertically) {
            SimoControlText(period, color = colors.emphasisInk, style = SimoTheme.typography.subheadline.copy(fontWeight = FontWeight.SemiBold))
            Symbol(Icons.Outlined.KeyboardArrowDown, null, Modifier.size(16.dp))
        }
    }) { children, constraints ->
        val widths = children.map { it.maxIntrinsicWidth(Constraints.Infinity) }
        val horizontal = widths.sumOf(Int::toLong) + 8.dp.roundToPx() <= constraints.maxWidth
        val places = children.mapIndexed { index, measurable -> measurable.measure(Constraints(maxWidth = if (horizontal) widths[index] else constraints.maxWidth)) }
        if (horizontal) {
            val baselines = places.map { it[FirstBaseline].takeUnless { baseline -> baseline == AlignmentLine.Unspecified } ?: it.height / 2 }
            val baseline = baselines.max()
            val height = constraints.constrainHeight(baseline + places.indices.maxOf { places[it].height - baselines[it] })
            layout(constraints.maxWidth, height) {
                places[0].placeRelative(0, baseline - baselines[0])
                places[1].placeRelative(constraints.maxWidth - places[1].width, baseline - baselines[1])
            }
        } else {
            val gap = 6.dp.roundToPx()
            layout(constraints.maxWidth, constraints.constrainHeight(places.sumOf { it.height } + gap)) {
                places[0].placeRelative(0, 0); places[1].placeRelative(0, places[0].height + gap)
            }
        }
    }
}

@Composable
private fun Metric(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        SimoText(label, color = SimoTheme.colors.secondary, style = SimoTheme.typography.caption)
        SimoText(value, style = SimoTheme.typography.subheadline.copy(fontWeight = FontWeight.SemiBold))
    }
}

@Composable
private fun StatisticsCard(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(SimoTheme.colors.groupedCard).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
}

@Composable
private fun ListeningTrend(daily: Map<String, Long>) {
    val text = LocalStrings.current
    val today = LocalDate.now()
    val dates = remember(today) { (6 downTo 0).map { today.minusDays(it.toLong()) } }
    val values = dates.map { daily[it.toString()] ?: 0L }
    var selected by remember { mutableStateOf<Int?>(null) }
    val colors = SimoTheme.colors
    StatisticsCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SimoControlText(text.text("收听趋势"), Modifier.weight(1f), color = colors.titleInk, style = SimoTheme.typography.headline)
            SimoControlText(text.text("最近 7 天 · 分钟"), color = colors.secondary, style = SimoTheme.typography.caption)
        }
        SimoText(selected?.let { "${dates[it]} · ${listeningDuration(values[it])}" } ?: text.text("点按或横向滑动查看时长"),
            color = if (selected == null) colors.secondary else colors.accent, style = SimoTheme.typography.subheadline)
        val description = dates.zip(values).joinToString("; ") { "${it.first}: ${it.second}" }
        Canvas(Modifier.fillMaxWidth().height(150.dp).semantics { contentDescription = description }
            .pointerInput(values) { detectTapGestures { point -> selected = (point.x / (size.width / 7f)).toInt().coerceIn(0, 6) } }
            .pointerInput(values) { detectHorizontalDragGestures { change, _ -> change.consume(); selected = (change.position.x / (size.width / 7f)).toInt().coerceIn(0, 6) } }) {
            val maximum = (values.maxOrNull() ?: 0L).coerceAtLeast(60)
            val column = size.width / 7
            repeat(3) { i -> val y = size.height * i / 2; drawLine(colors.separator.copy(alpha = 0.4f), Offset(0f, y), Offset(size.width, y), 0.5.dp.toPx()) }
            values.forEachIndexed { index, seconds ->
                val h = size.height * seconds.toFloat() / maximum
                if (h > 0) drawRoundRect(if (selected == index) colors.accent else colors.iconTint.copy(alpha = 0.7f),
                    Offset(column * index + column * 0.22f, size.height - h), Size(column * 0.56f, h), CornerRadius(3.dp.toPx()))
            }
        }
        Row(Modifier.fillMaxWidth()) { dates.forEach { date -> Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
            SimoControlText(date.format(DateTimeFormatter.ofPattern("M/d")), color = colors.secondary, style = SimoTheme.typography.caption2)
        } } }
    }
}

@Composable
private fun ListeningHours(hours: List<Long>) {
    val text = LocalStrings.current
    val values = (0..23).map { hours.getOrElse(it) { 0L } }
    var selected by remember { mutableStateOf<Int?>(null) }
    val colors = SimoTheme.colors
    val maximum = (values.maxOrNull() ?: 0L).coerceAtLeast(1)
    StatisticsCard {
        SimoControlText(text.text("24 小时收听时段"), color = colors.titleInk, style = SimoTheme.typography.headline)
        selected?.let { SimoText("${it.toString().padStart(2, '0')}:00 · ${listeningDuration(values[it])}", style = SimoTheme.typography.caption, color = colors.secondary) }
        repeat(4) { row -> Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            repeat(6) { column ->
                val hour = row * 6 + column
                val fraction = values[hour].toFloat() / maximum
                val fill = androidx.compose.ui.graphics.lerp(colors.emptyListeningHour, colors.peakListeningHour, fraction)
                Box(Modifier.weight(1f).aspectRatio(1.35f).clip(RoundedCornerShape(6.dp)).background(fill).clickable { selected = hour }, contentAlignment = Alignment.Center) {
                    SimoControlText(hour.toString(), color = if (fraction > 0.6f) colors.onAccent else colors.secondary, style = SimoTheme.typography.caption2)
                }
            }
        } }
    }
}

@Composable
fun SettingsScreen(
    snapshot: LibrarySnapshot,
    onSettingChanged: (String, String) -> Unit,
    onNetwork: () -> Unit,
    onBackup: () -> Unit,
    onLaunch: () -> Unit,
    onPrivacy: () -> Unit,
    cacheContent: @Composable () -> Unit,
    onAbout: () -> Unit,
    onCallProfile: () -> Unit,
    onStatistics: () -> Unit,
    modifier: Modifier = Modifier,
    onCatalog: (() -> Unit)? = null,
) {
    val text = LocalStrings.current
    var languageChooser by remember { mutableStateOf(false) }
    val languages = listOf("system" to "跟随系统", "zh-Hans" to "简体中文", "zh-Hant" to "繁體中文", "en" to "English", "ja" to "日本語", "ko" to "한국어")
    val chosenLanguage = snapshot.settings["appInterfaceLanguage"] ?: "system"
    val palette = AppPalette.fromStored(snapshot.settings["appAppearancePalette"])
    SimoPage(modifier) { Column {
        SimoNavigationTitle(text.text("设置"))
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            item {
                SimoGroupedCard { SimoActionRow(text.text("App 语言"), onClick = { languageChooser = true }, trailing = {
                    SimoText(languages.firstOrNull { it.first == chosenLanguage }?.second ?: chosenLanguage, color = SimoTheme.colors.secondary, style = SimoTheme.typography.subheadline)
                }) }
                SettingFootnote(text.text("语言已内置，无需下载。仅更改界面文字，不改动作品、台本和字幕。"))
            }
            item {
                SimoSectionLabel(text.text("外观"))
                SimoGroupedCard { AppearancePicker(palette) { onSettingChanged("appAppearancePalette", it.name) } }
            }
            item { SimoGroupedCard { SimoActionRow(text.text("启动与图标"), onClick = onLaunch, leading = { Symbol(Icons.Outlined.AutoAwesome, null) }, trailing = { Symbol(Icons.Outlined.ChevronRight, null) }) } }
            item {
                SimoGroupedCard { SettingToggle(text.text("防偷窥"), snapshot.settings["obscureWorkCovers"] == "true") { onSettingChanged("obscureWorkCovers", it.toString()) } }
                SettingFootnote(text.text("浏览作品时模糊封面，播放页显示原图。锁屏和控制中心使用模糊封面，音轨显示为「%@」。", "厮磨"), onPrivacy)
            }
            item {
                SimoGroupedCard { SettingToggle(text.text("外放保护"), snapshot.settings["hibiki.playback.speakerProtection"] != "false") { onSettingChanged("hibiki.playback.speakerProtection", it.toString()) } }
                SettingFootnote(text.text("使用设备扬声器时默认静音。播放时调节系统音量可允许本次外放，连接耳机也会解除静音。重新开始播放或切回扬声器时再次保护。解除静音不会自动播放已暂停的内容。"))
            }
            item {
                SimoSectionLabel(text.text("统计"))
                SimoGroupedCard { SimoActionRow(text.text("统计显示"), onClick = onStatistics, leading = { Symbol(Icons.Outlined.BarChart, null) }, trailing = { Symbol(Icons.Outlined.ChevronRight, null) }) }
            }
            item {
                SimoSectionLabel(text.text("媒体与数据"))
                SimoGroupedCard {
                    if(onCatalog!=null) SimoActionRow(text.text("作品目录与 DLsite"),onClick=onCatalog,
                        leading={ Symbol(Icons.Outlined.LibraryBooks,null) },trailing={Symbol(Icons.Outlined.ChevronRight,null)})
                    SimoActionRow(text.text("NAS 与网络来源"), onClick = onNetwork, leading = { Symbol(Icons.Outlined.Dns, null) }, trailing = { Symbol(Icons.Outlined.ChevronRight, null) })
                    SimoSeparator(Modifier.padding(start = 52.dp))
                    SimoActionRow(text.text("整库备份与恢复"), onClick = onBackup, leading = { Symbol(Icons.Outlined.Backup, null) }, trailing = { Symbol(Icons.Outlined.ChevronRight, null) })
                }
            }
            item {
                SimoSectionLabel(text.text("通话"))
                SimoGroupedCard {
                    SettingToggle(text.text("完全模拟通话按键名称"), snapshot.settings["hibiki.call.realisticControlLabels"] == "true") { onSettingChanged("hibiki.call.realisticControlLabels", it.toString()) }
                    SimoSeparator(Modifier.padding(start = 16.dp))
                    SimoActionRow(text.text("我的头像"), onClick = onCallProfile, leading = { Symbol(Icons.Outlined.AccountBox, null) }, trailing = { Symbol(Icons.Outlined.ChevronRight, null) })
                }
                SettingFootnote(text.text("关闭时显示暂停、继续和我的头像；开启后显示麦克风、打开摄像头等通话名称。实际功能仍是播放控制和显示已选图片。"))
            }
            item {
                SimoSectionLabel(text.text("App 缓存"))
                cacheContent()
            }
            item {
                SimoGroupedCard {
                    SimoActionRow(text.text("应用名称"), trailing = { SimoText("厮磨", color = SimoTheme.colors.secondary) })
                    SimoSeparator(Modifier.padding(start = 16.dp))
                    SimoActionRow(text.text("版本"), trailing = { SimoText(BuildConfig.VERSION_NAME, color = SimoTheme.colors.secondary, style = SimoTheme.typography.caption) })
                    SimoSeparator(Modifier.padding(start = 16.dp))
                    SimoActionRow(text.text("开源许可"), onClick = onAbout, trailing = { Symbol(Icons.Outlined.ChevronRight, null) })
                }
            }
        }
    } }
    if (languageChooser) SimoChoiceDialog(text.text("App 语言"), { languageChooser = false }) {
        languages.forEach { (code, title) -> ChoiceRow(if (code == "system") text.text(title) else title, chosenLanguage == code) {
            onSettingChanged("appInterfaceLanguage", code); languageChooser = false
        } }
    }
}

@Composable
private fun AppearancePicker(palette: AppPalette, onSelect: (AppPalette) -> Unit) {
    val text = LocalStrings.current
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp)) {
        val cellWidth = maxWidth / 3
        val scroll = rememberScrollState()
        LaunchedEffect(Unit) { if (palette == AppPalette.purple) scroll.scrollTo(scroll.maxValue) }
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(SimoTheme.colors.surface.copy(alpha = 0.65f)).horizontalScroll(scroll)) {
            AppPalette.entries.forEach { value ->
                Box(Modifier.width(cellWidth).height(44.dp).padding(horizontal = 3.dp, vertical = 5.dp).clip(RoundedCornerShape(7.dp))
                    .background(if (palette == value) SimoTheme.colors.card else Color.Transparent).clickable { onSelect(value) }, contentAlignment = Alignment.Center) {
                    SimoControlText(text.text(when (value) { AppPalette.native -> "原生"; AppPalette.porcelain -> "米白"; AppPalette.graphite -> "浅黑色"; AppPalette.purple -> "紫色" }),
                        color = if (palette == value) SimoTheme.colors.ink else SimoTheme.colors.secondary,
                        style = SimoTheme.typography.subheadline.copy(fontWeight = if (palette == value) FontWeight.SemiBold else FontWeight.Normal), maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun SettingToggle(title: String, value: Boolean, onChange: (Boolean) -> Unit) {
    SimoActionRow(title, trailing = { SimoSwitch(value, onChange, label = title) })
}

@Composable
private fun SettingFootnote(text: String, onClick: (() -> Unit)? = null) {
    SimoText(text, Modifier.padding(horizontal = 16.dp, vertical = 6.dp).then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
        color = SimoTheme.colors.secondary, style = SimoTheme.typography.footnote)
}

@Composable
internal fun CollectionNameDialog(title: String, onDismiss: () -> Unit, initial: String = "", onSave: (String) -> Unit) {
    val text = LocalStrings.current
    var value by remember(initial) { mutableStateOf(initial) }
    CollectionFormSheet(title, onDismiss, text.text("保存"), value.isNotBlank(), { onSave(value.trim()) }) {
        SimoField(value, { value = it }, text.text("分类名称"))
    }
}

/** CollectionNameEditor and ListeningDatePicker both use medium/large form sheets. */
@Composable
private fun CollectionFormSheet(title: String, onDismiss: () -> Unit, confirm: String, enabled: Boolean = true,
    onConfirm: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val text = LocalStrings.current
    SimoSheet(onDismiss, detent = SimoSheetDetent.Half) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
            if (SimoDynamicType.isAccessibility) SimoControlText(title, Modifier.fillMaxWidth().padding(bottom = 8.dp),
                style = SimoTheme.typography.headline, textAlign = TextAlign.Center)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                SimoPillButton(text.text("取消"), onDismiss)
                if (SimoDynamicType.isAccessibility) Spacer(Modifier.weight(1f))
                else SimoControlText(title, Modifier.weight(1f).padding(horizontal = 12.dp), style = SimoTheme.typography.headline, maxLines = 2)
                SimoPillButton(confirm, onConfirm, enabled = enabled)
            }
        }
        SimoSeparator()
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
    }
}

@Composable
fun listeningDuration(seconds: Long): String {
    val text = LocalStrings.current
    val value = seconds.coerceAtLeast(0)
    return when {
        value >= 3600 -> text.text("{#0} 小时 {#1} 分", value / 3600, value % 3600 / 60)
        value >= 60 -> text.text("{#0} 分 {#1} 秒", value / 60, value % 60)
        else -> text.text("{#0} 秒", value)
    }
}
