package io.github.reyanna.simo.ui.screens

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas as NativeCanvas
import android.graphics.Color as NativeColor
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.provider.Settings
import android.text.TextUtils
import android.text.TextPaint
import android.text.StaticLayout
import android.text.Layout as NativeTextLayout
import android.view.accessibility.AccessibilityManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.Icon
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import io.github.reyanna.simo.data.*
import io.github.reyanna.simo.ui.LocalStrings
import io.github.reyanna.simo.ui.Localizer
import io.github.reyanna.simo.ui.components.*
import io.github.reyanna.simo.ui.theme.SimoTheme
import io.github.reyanna.simo.ui.theme.AppPalette
import io.github.reyanna.simo.ui.theme.simoColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToInt

private enum class ReportRanking { WORKS, CREATORS, PERFORMERS, CIRCLES }
private data class ListeningReport(val period: ReportPeriod, val key: String, val kind: LibraryKind?, val statistics: StatisticsSnapshot) {
    fun ranks(type: ReportRanking): List<RankingEntry> = when (type) {
        ReportRanking.WORKS -> statistics.workRankings
        ReportRanking.CREATORS -> statistics.creatorRankings
        ReportRanking.PERFORMERS -> statistics.performerRankings
        ReportRanking.CIRCLES -> statistics.circleRankings
    }
    fun limit(type: ReportRanking) = if (period == ReportPeriod.Annual) if (type == ReportRanking.WORKS) 10 else 5 else if (type == ReportRanking.WORKS) 5 else 3
    fun rowHeight(type: ReportRanking) = if (period == ReportPeriod.Annual && type == ReportRanking.WORKS) 37f else if (period == ReportPeriod.Monthly && type != ReportRanking.WORKS) 94f else 67f
    fun groupCount(page: Int, sound: ReportRanking) = when (page) { 0 -> 2; 1 -> 5; else -> (if (page == 3) 3 else 2) + maxOf(1, minOf(ranks(if (page == 2) ReportRanking.WORKS else sound).size, limit(if (page == 2) ReportRanking.WORKS else sound))) }
}

@Stable
private class ReportRankingSelection(type: ReportRanking, report: ListeningReport) {
    var type by mutableStateOf(type)
    var range by mutableStateOf(if (report.period == ReportPeriod.Monthly) "month" else "year")
    var month by mutableStateOf(if (report.period == ReportPeriod.Monthly) report.key else minOf(YearMonth.now().toString(), report.key + "-12"))
    var year by mutableStateOf(report.key.take(4))
    var statistics by mutableStateOf(report.statistics)
    val list = LazyListState()
}

/** Same four story pages and completed continuous board as ListeningReportStory.swift. */
@Composable
fun ListeningReportScreen(repository: SimoRepository, library: LibrarySnapshot, period: ReportPeriod,
    onBack: () -> Unit, onError: (String) -> Unit, initialKind: LibraryKind? = null,
    loadStatistics: suspend (StatisticsQuery) -> StatisticsSnapshot = { repository.statistics(it) }) {
    val text = LocalStrings.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val today = remember { LocalDate.now() }
    val currentKey = if (period == ReportPeriod.Annual) today.year.toString() else YearMonth.from(today).toString()
    val keys = remember(period, library.statistics.dailySeconds, currentKey) {
        val length = if (period == ReportPeriod.Annual) 4 else 7
        val saved = library.statistics.dailySeconds.keys.map { it.take(length) }.toMutableSet()
        for (year in minOf(2026, today.year)..today.year) {
            if (period == ReportPeriod.Annual) saved += year.toString()
            else for (month in 1..12) YearMonth.of(year, month).toString().takeIf { it <= currentKey }?.let(saved::add)
        }
        (saved + currentKey).filter { it <= currentKey }.sortedDescending()
    }
    val personalEnabled = library.settings["stats.library.personalEnabled"] != "false"
    val collectionEnabled = library.settings["stats.library.collectionEnabled"] != "false"
    var key by remember(period) { mutableStateOf(currentKey) }
    var kind by remember { mutableStateOf<LibraryKind?>(initialKind ?: when { personalEnabled && !collectionEnabled -> LibraryKind.PERSONAL; collectionEnabled && !personalEnabled -> LibraryKind.COLLECTION; else -> null }) }
    var report by remember { mutableStateOf<ListeningReport?>(null) }
    var selecting by remember { mutableStateOf(false) }
    var selectingScope by remember { mutableStateOf(false) }
    var fullRanking by remember { mutableStateOf<ReportRanking?>(null) }
    var sound by remember(kind) { mutableStateOf(if (kind == LibraryKind.PERSONAL) ReportRanking.CREATORS else ReportRanking.PERFORMERS) }
    var showStory by remember { mutableStateOf(true) }
    var browserSeen by remember { mutableStateOf(false) }
    var exporting by remember { mutableStateOf(false) }
    var exportJob by remember { mutableStateOf<Job?>(null) }
    SimoSheetDismissGuard(!exporting)
    val closeReport = { if (!exporting) { if (showStory && browserSeen) showStory = false else onBack() } }
    var exportError by remember { mutableStateOf<String?>(null) }
    var readError by remember { mutableStateOf<String?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    LaunchedEffect(key, kind, library.revision, retry) {
        readError = null
        if (report?.let { it.key != key || it.kind != kind } == true) report = null
        try {
            val start = if (period == ReportPeriod.Annual) LocalDate.of(key.toInt(), 1, 1) else YearMonth.parse(key).atDay(1)
            val end = if (period == ReportPeriod.Annual) start.plusYears(1).minusDays(1) else start.plusMonths(1).minusDays(1)
            report = ListeningReport(period, key, kind, loadStatistics(StatisticsQuery(start.toString(), end.toString(), kind)))
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (e: Exception) { readError = e.message ?: e.toString() }
    }
    val snapshot = report
    if (!personalEnabled && !collectionEnabled) {
        FeaturePage(text.text("统计显示"), closeReport) { SimoText(text.text("两个媒体库的统计显示均已关闭。")) }
    } else if (readError != null) {
        FeaturePage(text.text(if (period == ReportPeriod.Annual) "年度报告" else "月度回顾"), closeReport) {
            SimoActionRow(key, onClick = { selecting = true }, trailing = { Symbol(Icons.Outlined.KeyboardArrowDown, null) })
            SimoControlText(text.text("报告读取失败"), Modifier.testTag("reportReadFailure"), style = SimoTheme.typography.headline)
            SimoText(readError.orEmpty(), color = SimoTheme.colors.secondary)
            SimoPillButton(text.text("重试"), { retry++ }, Modifier.testTag("reportReadRetry"))
        }
    } else if (snapshot == null) {
        FeaturePage(text.text(if (period == ReportPeriod.Annual) "年度报告" else "月度回顾"), closeReport) { SimoText(text.text("正在读取…")) }
    } else {
        val painter = remember(snapshot, sound, text) { ReportPainter(context, text, snapshot, sound) }
        val images by produceState<Map<String, Bitmap>>(emptyMap(), snapshot, library.revision) {
            value = withContext(Dispatchers.IO) { loadReportImages(repository, library, snapshot) }
        }
        val pager = rememberPagerState(pageCount = { 4 })
        val browserPager = rememberPagerState(pageCount = { browserRankingTypes(snapshot.kind).size + 1 })
        val browserExpanded = remember(snapshot.key, snapshot.kind) { mutableStateMapOf<ReportRanking, Boolean>() }
        val rankingSelections = remember(snapshot.key, snapshot.kind) { mutableMapOf<Int, ReportRankingSelection>() }
        var rankingPage by remember { mutableIntStateOf(2) }
        var elapsed by remember(snapshot, sound, pager.currentPage) { mutableFloatStateOf(0f) }
        var totalElapsed by remember { mutableFloatStateOf(0f) }
        val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
        val reduced = remember { Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }
        val talkback = remember { context.getSystemService(AccessibilityManager::class.java)?.isTouchExplorationEnabled == true }
        val active = showStory && lifecycle.isAtLeast(Lifecycle.State.RESUMED) && !pager.isScrollInProgress && !selecting && !selectingScope && fullRanking == null && !exporting
        LaunchedEffect(snapshot, sound, pager.currentPage, active) {
            if (!active) return@LaunchedEffect
            var previous = 0L
            while (true) {
                withFrameNanos { frame ->
                    if (previous != 0L) { val delta = ((frame - previous) / 1_000_000_000f).coerceIn(0f, .1f); elapsed += delta; totalElapsed += delta }
                    previous = frame
                }
                val duration = maxOf(if (pager.currentPage == 0 && !reduced) 4f else 0f, .4f + (snapshot.groupCount(pager.currentPage, sound) - 1) + .7f) + 2f
                if (!talkback && pager.currentPage < 3 && elapsed > duration) { pager.animateScrollToPage(pager.currentPage + 1, animationSpec = tween(if (reduced) 140 else 340)); break }
            }
        }
        fun share(browser: Boolean) {
            if (!exporting) {
                exporting = true; exportError = null
                exportJob = scope.launch {
                    var written: File? = null
                    try {
                        val output = withContext(Dispatchers.IO) {
                            val root = File(context.cacheDir, "exports").apply { mkdirs() }
                            val file = File(root, "simo-${snapshot.key}-${UUID.randomUUID()}.png"); written = file
                            val renderer = ReportPainter(context, text, snapshot, sound)
                            val bitmap = if (browser) renderer.exportBrowser(AppPalette.fromStored(library.settings["appAppearancePalette"])) else renderer.export(images)
                            try { currentCoroutineContext().ensureActive(); file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) } } finally { bitmap.recycle() }
                            file
                        }
                        val uri = FileProvider.getUriForFile(context, context.packageName + ".files", output)
                        context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), text.text(if (browser) "分享报告" else "生成长图分享")))
                    } catch (cancelled: CancellationException) { written?.delete(); throw cancelled }
                    catch (e: Exception) { written?.delete(); exportError = e.message; onError(e.message ?: e.toString()) }
                    finally { exporting = false; exportJob = null }
                }
            }
        }
        if (!showStory) ReportBrowser(repository, library, snapshot, browserPager, browserExpanded, onBack, { selecting = true }, { share(true) }, exporting) {
            browserSeen = true; showStory = true; elapsed = 0f; totalElapsed = 0f
            rankingSelections.clear(); fullRanking = null
            scope.launch { pager.scrollToPage(0) }
        }
        else BoxWithConstraints(Modifier.fillMaxSize().background(Color(ReportPainter.PAPER))) {
            val wide = maxWidth > maxHeight
            val scale = if (wide) minOf(1.2f, maxWidth.value / 428f) else minOf(maxWidth.value / 428f, maxHeight.value / 926f)
            val scrolling = if (wide) Modifier.fillMaxSize().verticalScroll(rememberScrollState()) else Modifier.fillMaxSize()
            Box(scrolling.then(if (fullRanking != null) Modifier.clearAndSetSemantics { } else Modifier), contentAlignment = if (wide) Alignment.TopCenter else Alignment.Center) {
                ScaledReportBoard(scale) {
                    HorizontalPager(pager, Modifier.fillMaxSize()) { page ->
                        Box(Modifier.fillMaxSize()) {
                            if (page == 0) LaunchArtworkSourceFrame(if (reduced || page != pager.currentPage) 1f else (totalElapsed / 4f).coerceIn(0f, 1f),
                                Modifier.offset((-5.288).dp, 131.494.dp).size((1086 * .449).dp, (1448 * .449).dp).graphicsLayer { alpha = .4f }, onError)
                            Canvas(Modifier.fillMaxSize().semantics { contentDescription = painter.pageDescription(page) }) {
                                drawIntoCanvas { canvas ->
                                    val native = canvas.nativeCanvas; val saved = native.save(); native.scale(size.width / 428f, size.height / 926f)
                                    painter.page(native, page, if (talkback || page != pager.currentPage) 100f else elapsed, reduced, images)
                                    native.restoreToCount(saved)
                                }
                            }
                            if (page >= 2) Box(Modifier.offset(28.dp, 600.dp).size(372.dp, 48.dp).testTag("reportOpenRanking").clickable {
                                val type = if (page == 2) ReportRanking.WORKS else sound
                                rankingSelections.getOrPut(page) { ReportRankingSelection(type, snapshot) }
                                rankingPage = page; fullRanking = type
                            }, contentAlignment = Alignment.CenterEnd) {
                                SimoText(text.text("查看完整排行") + " ↗", color = Color(ReportPainter.INK), style = SimoTheme.typography.footnote)
                            }
                            if (page == 3 && kind != LibraryKind.PERSONAL) Row(Modifier.offset(28.dp, 219.dp).height(44.dp), horizontalArrangement = Arrangement.spacedBy(15.dp), verticalAlignment = Alignment.CenterVertically) {
                                val types = if (kind == null) listOf(ReportRanking.PERFORMERS, ReportRanking.CIRCLES, ReportRanking.CREATORS) else listOf(ReportRanking.PERFORMERS, ReportRanking.CIRCLES)
                                types.forEach { type -> SimoText(text.text(rankTitle(type)), Modifier.clickable { sound = type }.padding(vertical = 8.dp), color = Color(if (sound == type) ReportPainter.ACCENT else ReportPainter.SUBTLE), style = SimoTheme.typography.subheadline) }
                            }
                        }
                    }
                    Canvas(Modifier.fillMaxSize()) {
                        drawIntoCanvas { canvas ->
                            val native = canvas.nativeCanvas; val saved = native.save(); native.scale(size.width / 428f, size.height / 926f)
                            painter.header(native, true); painter.record(native, 214f, 926f, if (reduced) 0f else totalElapsed / 22f * 360f); painter.tonearm(native, 304f, 729f)
                            native.restoreToCount(saved)
                        }
                    }
                    Row(Modifier.offset(24.dp, 40.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        repeat(4) { page -> Box(Modifier.size(90.dp, 26.dp).clickable { scope.launch { pager.animateScrollToPage(page, animationSpec = tween(if (reduced) 140 else 340)) } }, contentAlignment = Alignment.Center) {
                            Box(Modifier.fillMaxWidth().height(2.dp).background(Color(if (page == pager.currentPage) ReportPainter.ACCENT else ReportPainter.RULE)))
                        } }
                    }
                    ReportIcon(Icons.Outlined.Close, text.text("关闭报告"), Modifier.offset(10.dp, 62.dp).size(48.dp, 44.dp), closeReport)
                    Box(Modifier.offset(92.dp, 66.dp).size(310.dp, 40.dp).clickable { selecting = true })
                    Box(Modifier.offset(20.dp, 108.dp).size(200.dp, 44.dp).clickable { selectingScope = true })
                    if (pager.currentPage == 3) Box(Modifier.offset(230.dp, 106.dp).size(172.dp, 44.dp).clickable(enabled = !exporting, onClick = { share(false) }), contentAlignment = Alignment.CenterEnd) {
                        SimoText(text.text(if (exporting) "正在生成…" else "生成长图分享"), color = Color(ReportPainter.INK), style = SimoTheme.typography.footnote)
                    }
                    Row(Modifier.offset(12.dp, 649.dp).size(404.dp, 50.dp), verticalAlignment = Alignment.CenterVertically) {
                        SimoText("0${pager.currentPage + 1} / 04", Modifier.weight(1f).padding(start = 16.dp), color = Color(ReportPainter.SUBTLE), style = SimoTheme.typography.caption)
                        if (pager.currentPage > 0) ReportIcon(Icons.Outlined.ArrowBack, text.text("上一页"), Modifier.size(52.dp, 50.dp)) { scope.launch { pager.animateScrollToPage(pager.currentPage - 1, animationSpec = tween(340)) } }
                        if (pager.currentPage < 3) ReportIcon(Icons.Outlined.ArrowForward, text.text("下一页"), Modifier.size(52.dp, 50.dp)) { scope.launch { pager.animateScrollToPage(pager.currentPage + 1, animationSpec = tween(340)) } }
                        else Box(Modifier.size(58.dp, 50.dp).clickable(enabled = !exporting, onClick = { browserSeen = true; showStory = false }), contentAlignment = Alignment.Center) { SimoText(text.text("完成"), color = Color(ReportPainter.INK), style = SimoTheme.typography.subheadline) }
                    }
                    exportError?.let { SimoText(it, Modifier.offset(28.dp, 705.dp).width(372.dp), color = Color(ReportPainter.ACCENT), style = SimoTheme.typography.caption) }
                }
            }
            if (fullRanking != null) rankingSelections[rankingPage]?.let { selection ->
                ReportRankingOverlay(repository, library, snapshot, selection) { fullRanking = null }
            }
        }
    }
    if (exporting) SimoAlertDialog(text.text("正在生成长图…"), {}) {
        SimoText(text.text("正在生成分享图片"), Modifier.padding(20.dp), style = SimoTheme.typography.subheadline)
        ChoiceRow(text.text("取消")) { exportJob?.cancel() }
    }
    if (selecting) SimoChoiceDialog(text.text(if (period == ReportPeriod.Annual) "年度报告" else "月度回顾"), { selecting = false }) {
        keys.forEach { value -> ChoiceRow(value, value == key) { key = value; selecting = false } }
    }
    if (selectingScope) SimoChoiceDialog(text.text("统计范围"), { selectingScope = false }) {
        if (personalEnabled && collectionEnabled) ChoiceRow(text.text("合并统计"), kind == null) { kind = null; selectingScope = false }
        if (personalEnabled) ChoiceRow(text.text("个人音声"), kind == LibraryKind.PERSONAL) { kind = LibraryKind.PERSONAL; selectingScope = false }
        if (collectionEnabled) ChoiceRow(text.text("社团作品"), kind == LibraryKind.COLLECTION) { kind = LibraryKind.COLLECTION; selectingScope = false }
    }
}

/** The original story returns to a period browser; generating again restarts its four pages. */
@Composable
private fun ReportBrowser(repository: SimoRepository, library: LibrarySnapshot, report: ListeningReport, pager: PagerState, expandedPages: MutableMap<ReportRanking, Boolean>, onBack: () -> Unit, onPeriod: () -> Unit,
    onShare: () -> Unit, exporting: Boolean, onGenerate: () -> Unit) {
    val text = LocalStrings.current
    val colors = SimoTheme.colors
    val types = browserRankingTypes(report.kind)
    val pages = listOf("overview") + types.map { it.name }
    val selected = pages[pager.currentPage.coerceIn(pages.indices)]
    val scope = rememberCoroutineScope()
    SimoPage { Column(Modifier.fillMaxSize()) {
        NavigationBar(text.text(if (report.period == ReportPeriod.Annual) "年度报告" else "月度回顾"), onBack) {
            if (report.statistics.totalSeconds > 0) SymbolButton(Icons.Outlined.IosShare, text.text("分享报告")) { if (!exporting) onShare() }
        }
        SimoActionRow(report.key, onClick = onPeriod, trailing = { Symbol(Icons.Outlined.KeyboardArrowDown, null) })
        SimoControlText(text.text(when (report.kind) { LibraryKind.PERSONAL -> "统计范围：仅个人音声"; LibraryKind.COLLECTION -> "统计范围：仅社团作品"; else -> "统计范围：合并（个人音声 + 社团作品）" }),
            Modifier.padding(horizontal = 16.dp), style = SimoTheme.typography.caption, color = colors.secondary)
        SegmentedChoices(listOf("overview" to text.text("概览")) + types.map { it.name to text.text(rankTitle(it)) }, selected, Modifier.padding(16.dp).testTag("reportBrowserTabs")) { page ->
            scope.launch { pager.animateScrollToPage(pages.indexOf(page).coerceAtLeast(0)) }
        }
        HorizontalPager(pager, Modifier.weight(1f).fillMaxWidth().testTag("reportBrowserPager")) { page ->
        val pageKey = pages[page]
        LazyColumn(Modifier.fillMaxSize().testTag("reportBrowserPage$page"), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (pageKey == "overview") item {
                val stats = report.statistics
                if (stats.totalSeconds == 0L) SimoText(text.text(if (report.period == ReportPeriod.Annual) "这一年还没有收听记录" else "这个月还没有收听记录"), Modifier.padding(24.dp), color = colors.secondary)
                else Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(colors.statisticsSummaryGradient).padding(18.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Row { SimoControlText("厮磨", Modifier.weight(1f), style = SimoTheme.typography.headline); SimoControlText(report.key, style = SimoTheme.typography.subheadline) }
                    SimoControlText(text.text("总收听时长"), style = SimoTheme.typography.caption)
                    SimoText(listeningDuration(stats.totalSeconds), style = SimoTheme.typography.largeTitle.copy(fontWeight = FontWeight.Bold))
                    SimoSeparator()
                    val peak = stats.hourlySeconds.indices.maxByOrNull { stats.hourlySeconds[it] }
                    val facts = listOf(text.text("收听作品") to text.text("{#0} 部", stats.workCount), text.text("收听天数") to text.text("{#0} 天", stats.listeningDays),
                        text.text("最长连续收听") to text.text("{#0} 天", stats.longestStreak)) + listOfNotNull(peak?.let { text.text("最常收听时段") to "%02d:00–%02d:00".format(it, (it + 1) % 24) })
                    facts.forEach { (label, value) -> Row(Modifier.fillMaxWidth()) {
                        SimoControlText(label, Modifier.weight(1f), style = SimoTheme.typography.subheadline)
                        SimoControlText(value, style = SimoTheme.typography.headline)
                    } }
                    types.take(2).forEach { type -> report.ranks(type).firstOrNull()?.let { top ->
                        SimoText(text.text("最常听") + text.text(rankTitle(type)), style = SimoTheme.typography.caption)
                        SimoText(top.title, style = SimoTheme.typography.subheadline, maxLines = 1)
                    } }
                    stats.workRankings.firstOrNull()?.let { top ->
                        SimoControlText(text.text("听得最多的作品"), style = SimoTheme.typography.caption)
                        SimoText(top.title, style = SimoTheme.typography.headline)
                        SimoControlText(listeningDuration(top.seconds), style = SimoTheme.typography.subheadline)
                    }
                }
            } else {
                val type = types.firstOrNull { it.name == pageKey } ?: ReportRanking.WORKS
                val expanded = expandedPages[type] == true
                val ranks = report.ranks(type)
                item { SimoControlText(text.text("常听") + text.text(rankTitle(type)), style = SimoTheme.typography.headline) }
                if (ranks.isEmpty()) item { SimoText(text.text("这个期间没有收听记录"), color = colors.secondary) }
                itemsIndexed(ranks.take(if (expanded) ranks.size else report.limit(type))) { index, entry -> ReportRankRow(index, entry, type, repository, library) }
                if (ranks.size > report.limit(type)) item { SimoPillButton(text.text(if (expanded) "收起" else "展开全部"), { expandedPages[type] = !expanded }) }
            }
        }
        }
        SimoPillButton(text.text(if (report.period == ReportPeriod.Monthly) "生成月度报告" else "生成年度报告"), onGenerate,
            Modifier.padding(horizontal = 16.dp, vertical = 8.dp), enabled = !exporting)
    } }
}

@Composable
private fun ReportRankRow(index: Int, entry: RankingEntry, type: ReportRanking, repository: SimoRepository, library: LibrarySnapshot) {
    val colors = SimoTheme.colors
    val id = entry.id.substringAfter(':', entry.id).toLongOrNull()
    val asset = when (type) {
        ReportRanking.WORKS -> library.works.firstOrNull { it.id == id }?.let { it.coverAssetPath ?: it.coverPath }
        ReportRanking.CREATORS -> library.creators.firstOrNull { it.id == id }?.avatarAssetPath
        else -> null
    }
    val model = asset?.let { if (it.startsWith('/')) File(it) else repository.ownedAsset(it) }
    val badgeBaselineOffset = with(LocalDensity.current) { 5.dp.roundToPx() }
    Row(Modifier.fillMaxWidth().testTag("reportRankingRow$index"), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        SimoControlText((index + 1).toString(), Modifier.widthIn(min = 20.dp).alignByBaseline(), color = colors.secondary, style = SimoTheme.typography.subheadline)
        Cover(model, Modifier.size(32.dp).clip(RoundedCornerShape(6.dp)).alignBy { it.measuredHeight / 2 + badgeBaselineOffset }, androidx.compose.ui.layout.ContentScale.Crop)
        SimoControlText(entry.title, Modifier.weight(1f).alignByBaseline())
        SimoControlText(listeningDuration(entry.seconds), Modifier.widthIn(max = 110.dp).alignByBaseline(), color = colors.secondary,
            style = SimoTheme.typography.subheadline, textAlign = TextAlign.End)
    }
}

/** A report destination, not a second window: the board and each list keep their position. */
@Composable
private fun ReportRankingOverlay(repository: SimoRepository, library: LibrarySnapshot, report: ListeningReport,
    selection: ReportRankingSelection, onBack: () -> Unit) {
    val text = LocalStrings.current
    val colors = SimoTheme.colors
    val scope = rememberCoroutineScope()
    val statistics = selection.statistics
    var error by remember(selection) { mutableStateOf<String?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    var choosingPeriod by remember { mutableStateOf(false) }
    val types = when (report.kind) {
        LibraryKind.PERSONAL -> listOf(ReportRanking.WORKS, ReportRanking.CREATORS)
        LibraryKind.COLLECTION -> listOf(ReportRanking.WORKS, ReportRanking.CIRCLES, ReportRanking.PERFORMERS)
        null -> listOf(ReportRanking.WORKS, ReportRanking.CIRCLES, ReportRanking.PERFORMERS, ReportRanking.CREATORS)
    }
    val query = remember(selection.range, selection.month, selection.year, report.kind) {
        val today = LocalDate.now()
        when (selection.range) {
            "week" -> StatisticsQuery(today.minusDays(6).toString(), today.toString(), report.kind)
            "month" -> YearMonth.parse(selection.month).let { StatisticsQuery(it.atDay(1).toString(), it.atEndOfMonth().toString(), report.kind) }
            "year" -> StatisticsQuery(selection.year + "-01-01", selection.year + "-12-31", report.kind)
            else -> StatisticsQuery(libraryKind = report.kind)
        }
    }
    LaunchedEffect(query, library.revision, retry) {
        try { selection.statistics = repository.statistics(query); error = null }
        catch (failure: Exception) { if (failure is CancellationException) throw failure; error = failure.message ?: failure.toString() }
    }
    val rows = when (selection.type) {
        ReportRanking.WORKS -> statistics.workRankings; ReportRanking.CREATORS -> statistics.creatorRankings
        ReportRanking.PERFORMERS -> statistics.performerRankings; ReportRanking.CIRCLES -> statistics.circleRankings
    }
    fun resetPosition() { scope.launch { selection.list.scrollToItem(0) } }
    @Composable fun Filters() {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            SimoControlText(text.text("收听排行"), style = SimoTheme.typography.largeTitle.copy(fontWeight = FontWeight.Bold))
            SegmentedChoices(types.map { it.name to text.text(rankTitle(it)) }, selection.type.name, Modifier.testTag("reportRankingKind")) {
                selection.type = ReportRanking.valueOf(it); resetPosition()
            }
            SegmentedChoices(listOf("week" to text.text("七天"), "month" to text.text("一个月"), "year" to text.text("一年"), "all" to text.text("全部")),
                selection.range, Modifier.testTag("reportRankingRange")) { selection.range = it; resetPosition() }
            if (selection.range == "month" || selection.range == "year") Row(Modifier.heightIn(min = 44.dp).testTag("reportRankingPeriod").clickable { choosingPeriod = true }, verticalAlignment = Alignment.CenterVertically) {
                SimoControlText(if (selection.range == "month") selection.month else selection.year, color = colors.iconTint)
                Symbol(Icons.Outlined.KeyboardArrowDown, null)
            }
            SimoText(text.text(when (report.kind) { LibraryKind.PERSONAL -> "个人音声"; LibraryKind.COLLECTION -> "社团作品"; null -> "合并统计" }) + " · " + text.text("{#0} 项", rows.size),
                color = colors.secondary, style = SimoTheme.typography.caption)
        }
    }
    BackHandler(onBack = onBack)
    SimoPage(Modifier.fillMaxSize().testTag("reportRankingOverlay").pointerInput(Unit) { }) {
        BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            val scrollFilters = maxHeight < 480.dp || SimoDynamicType.isAccessibility
            Column(Modifier.widthIn(max = 740.dp).fillMaxSize().padding(horizontal = 20.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Row(Modifier.heightIn(min = 44.dp).testTag("reportRankingBack").clickable(onClick = onBack), verticalAlignment = Alignment.CenterVertically) {
                    Symbol(Icons.Outlined.ArrowBack, null)
                    SimoControlText(text.text("返回报告"), color = colors.iconTint)
                }
                if (!scrollFilters) Filters()
                LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("reportRankingList"), state = selection.list,
                    contentPadding = PaddingValues(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    if (scrollFilters) item("filters") { Filters() }
                    if (error != null) item("error") { Column {
                        SimoText(error.orEmpty(), color = colors.secondary)
                        SimoPillButton(text.text("重试"), { retry++ })
                    } }
                    else if (rows.isEmpty()) item("empty") { SimoText(text.text("这个期间没有收听记录"), color = colors.secondary) }
                    else itemsIndexed(rows, key = { _, entry -> entry.id }) { index, entry -> ReportRankRow(index, entry, selection.type, repository, library) }
                }
            }
        }
    }
    if (choosingPeriod) SimoChoiceDialog(text.text("统计期间"), { choosingPeriod = false }) {
        val monthly = selection.range == "month"
        val now = LocalDate.now()
        val periods = buildSet {
            add(if (monthly) selection.month else selection.year)
            library.statistics.dailySeconds.keys.forEach { add(it.take(if (monthly) 7 else 4)) }
            for (year in minOf(2026, now.year)..now.year) {
                if (monthly) for (month in 1..12) YearMonth.of(year, month).toString().takeIf { it <= YearMonth.now().toString() }?.let(::add)
                else add(year.toString())
            }
        }.sortedDescending()
        periods.forEach { value -> ChoiceRow(value, value == if (monthly) selection.month else selection.year) {
            if (monthly) selection.month = value else selection.year = value
            resetPosition(); choosingPeriod = false
        } }
    }
}

@Composable
private fun ScaledReportBoard(scale: Float, content: @Composable BoxScope.() -> Unit) {
    // The source report uses fixed point fonts on a 428 × 926 artboard. Keep
    // its live controls aligned with the painted text; sheets remain scalable.
    Layout(content = { ProvideSimoControlScale(maxScale = 1f) { Box(Modifier.fillMaxSize().clipToBounds(), content = content) } }) { measurables, _ ->
        val w = 428.dp.roundToPx(); val h = 926.dp.roundToPx()
        val child = measurables.single().measure(Constraints.fixed(w, h))
        layout((w * scale).roundToInt(), (h * scale).roundToInt()) {
            child.placeWithLayer(0, 0) { scaleX = scale; scaleY = scale; transformOrigin = TransformOrigin(0f, 0f) }
        }
    }
}

@Composable
private fun ReportIcon(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, modifier: Modifier, action: () -> Unit) {
    Box(modifier.clickable(onClick = action), contentAlignment = Alignment.Center) { Icon(icon, label, Modifier.size(22.dp), tint = Color(ReportPainter.INK)) }
}

private fun browserRankingTypes(kind: LibraryKind?) = if (kind == LibraryKind.PERSONAL)
    listOf(ReportRanking.WORKS, ReportRanking.CREATORS)
    else listOf(ReportRanking.WORKS, ReportRanking.CIRCLES, ReportRanking.PERFORMERS)

private fun rankTitle(type: ReportRanking) = when (type) { ReportRanking.WORKS -> "作品"; ReportRanking.CREATORS -> "创作者"; ReportRanking.PERFORMERS -> "声优"; ReportRanking.CIRCLES -> "社团" }

private fun loadReportImages(repository: SimoRepository, library: LibrarySnapshot, report: ListeningReport): Map<String, Bitmap> {
    val result = mutableMapOf<String, Bitmap>()
    for (type in ReportRanking.entries) for (entry in report.ranks(type).take(report.limit(type))) {
        val numeric = entry.id.substringAfter(':', entry.id).toLongOrNull()
        val path = when (type) {
            ReportRanking.WORKS -> library.works.firstOrNull { it.id == numeric }?.let { it.coverAssetPath ?: it.coverPath }
            ReportRanking.CREATORS -> library.creators.firstOrNull { it.id == numeric }?.avatarAssetPath
            else -> null
        } ?: continue
        try {
            val file = if (path.startsWith('/')) File(path) else repository.ownedAsset(path)
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }; BitmapFactory.decodeFile(file.path, options)
            var sample = 1; while (maxOf(options.outWidth, options.outHeight) / sample > 256) sample *= 2
            BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })?.let { result["$type|${entry.id}"] = it }
        } catch (_: Exception) { /* Missing/deleted artwork retains the source's rank badge fallback. */ }
    }
    return result
}

/** Canvas coordinates are the original 428-point board; export applies a 2× raster scale. */
private class ReportPainter(private val context: Context, private val strings: Localizer, private val report: ListeningReport, private val sound: ReportRanking) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val serif = Typeface.create("serif", Typeface.NORMAL)
    private val sans = Typeface.create("sans-serif", Typeface.NORMAL)
    private val medium = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private fun word(key: String) = strings.text(key)
    private fun clock(seconds: Long) = clockDuration(seconds * 1000)
    private fun unit(seconds: Long) = word(if (seconds >= 3600) "时:分:秒" else "分:秒")
    private val label: String get() {
        if (report.period == ReportPeriod.Annual) return report.key
        val locale = Locale.forLanguageTag(strings.language)
        return YearMonth.parse(report.key).atDay(1).format(DateTimeFormatter.ofPattern(if (strings.language == "en") "MMMM yyyy" else "yyyy MMMM", locale))
    }
    fun pageDescription(page: Int): String = when (page) {
        0 -> word("总收听时长") + " " + clock(report.statistics.totalSeconds) + " " + unit(report.statistics.totalSeconds)
        1 -> "${word("收听足迹")}, ${word("收听作品")} ${report.statistics.workCount}, ${word("收听天数")} ${report.statistics.listeningDays}, ${word("最长连续收听")} ${report.statistics.longestStreak}"
        else -> report.ranks(if (page == 2) ReportRanking.WORKS else sound).take(report.limit(if (page == 2) ReportRanking.WORKS else sound)).joinToString { "${it.title} ${clock(it.seconds)} ${unit(it.seconds)}" }
    }
    fun header(c: NativeCanvas, interactive: Boolean) {
        text(c, word(if (report.period == ReportPeriod.Annual) "年度报告" else "月度回顾") + " · " + label, 402f, 84f, 16f, INK, align = Paint.Align.RIGHT, maxWidth = 310f, bold = true)
        text(c, word(when (report.kind) { null -> "合并统计"; LibraryKind.PERSONAL -> "个人音声"; else -> "社团作品" }), 27f, 128f, 12f, SUBTLE)
    }
    fun page(c: NativeCanvas, page: Int, elapsed: Float, reduced: Boolean, images: Map<String, Bitmap>) {
        val saved = c.save(); c.translate(0f, 164f)
        val alpha: (Int) -> Float = { group -> ((elapsed - .4f - (group - 1)) / if (reduced) .001f else .7f).coerceIn(0f, 1f) }
        when (page) { 0 -> duration(c, alpha); 1 -> footprint(c, alpha); else -> ranking(c, if (page == 2) ReportRanking.WORKS else sound, images, alpha) }
        c.restoreToCount(saved)
    }
    private fun duration(c: NativeCanvas, alpha: (Int) -> Float) {
        text(c, word("总收听时长"), 214f, 136f, 24f, INK, alpha(1), Paint.Align.CENTER, bold = true)
        val value = clock(report.statistics.totalSeconds)
        textPaint.apply { typeface = serif; textSize = 100f }
        val size = minOf(100f, 100f * 380f / textPaint.measureText(value).coerceAtLeast(1f))
        text(c, value, 214f, 241f, size, INK, alpha(2), Paint.Align.CENTER, serif = true)
        text(c, unit(report.statistics.totalSeconds), 214f, 308f, 18f, ACCENT, alpha(2), Paint.Align.CENTER, bold = true)
    }
    private fun footprint(c: NativeCanvas, alpha: (Int) -> Float) {
        text(c, word("收听足迹"), 27f, 42f, 36f, INK, alpha(1), bold = true)
        metric(c, 28f, 127f, word("收听作品"), report.statistics.workCount.toString(), word("部"), alpha(2))
        metric(c, 222f, 127f, word("收听天数"), report.statistics.listeningDays.toString(), word("天"), alpha(3))
        metric(c, 28f, 278f, word("最长连续收听"), report.statistics.longestStreak.toString(), word("天"), alpha(4))
        val peak = report.statistics.hourlySeconds.maxOrNull()?.takeIf { it > 0 }?.let { report.statistics.hourlySeconds.indexOf(it) }
        metric(c, 222f, 278f, word("最常收听时段"), peak?.let { "%02d–%02d".format(it, (it + 1) % 24) } ?: "—", word("时"), alpha(5), 38f)
    }
    private fun metric(c: NativeCanvas, x: Float, y: Float, title: String, value: String, unit: String, alpha: Float, size: Float = 46f) {
        line(c, x, y, x + 177f, y, RULE, 1f, alpha)
        text(c, title, x, y + 25f, 15f, SUBTLE, alpha, maxWidth = 177f)
        text(c, value, x + 8f, y + 79f, size, INK, alpha, serif = true, maxWidth = 148f)
        text(c, unit, x + 173f, y + 88f, 14f, ACCENT, alpha, Paint.Align.RIGHT)
    }
    private fun ranking(c: NativeCanvas, type: ReportRanking, images: Map<String, Bitmap>, alpha: (Int) -> Float, export: Boolean = false) {
        val works = type == ReportRanking.WORKS
        text(c, word(if (works) "常听作品排行" else "常听声音排行"), 27f, 29f, 34f, INK, alpha(1), bold = true, maxWidth = 374f)
        if (!works && (export || report.kind == LibraryKind.PERSONAL)) text(c, word(rankTitle(type)), 28f, 77f, 15f, ACCENT, alpha(2), bold = true)
        val rows = report.ranks(type).take(report.limit(type)); val y = if (works) 74f else 111f
        if (rows.isEmpty()) text(c, word("这个期间没有收听记录"), 28f, y + 30, 15f, SUBTLE, alpha(if (works) 2 else 3), maxWidth = 372f)
        rows.forEachIndexed { index, row ->
            val top = y + index * report.rowHeight(type); val opacity = alpha(index + if (works) 2 else 3)
            line(c, 28f, top, 400f, top, RULE, .8f, opacity)
            rankRow(c, row, index, type, top, report.rowHeight(type), images["$type|${row.id}"], opacity)
        }
    }
    private fun rankRow(c: NativeCanvas, entry: RankingEntry, index: Int, type: ReportRanking, top: Float, height: Float, bitmap: Bitmap?, alpha: Float) {
        val compact = report.period == ReportPeriod.Annual && type == ReportRanking.WORKS
        val side = if (compact) 25f else 39f; val center = top + height / 2
        text(c, "%02d".format(index + 1), 28f, center, 14f, if (index == 0) ACCENT else SUBTLE, alpha, serif = true)
        val rect = RectF(61f, center - side / 2, 61f + side, center + side / 2)
        val save = c.save(); val shape = Path().apply { addRoundRect(rect, if (type == ReportRanking.WORKS) 4f else side / 2, if (type == ReportRanking.WORKS) 4f else side / 2, Path.Direction.CW) }; c.clipPath(shape)
        paint.apply { color = 0xFFD9BFB3.toInt(); this.alpha = (alpha * 255).roundToInt(); style = Paint.Style.FILL; shader = null }; c.drawRect(rect, paint)
        if (bitmap != null) {
            val sourceSide = minOf(bitmap.width, bitmap.height); val left = (bitmap.width - sourceSide) / 2; val y = (bitmap.height - sourceSide) / 2
            c.drawBitmap(bitmap, android.graphics.Rect(left, y, left + sourceSide, y + sourceSide), rect, paint)
        } else text(c, if (type == ReportRanking.WORKS) "♪" else entry.title.take(1), rect.centerX(), center, side * .48f, ACCENT, alpha, Paint.Align.CENTER)
        c.restoreToCount(save)
        text(c, entry.title, rect.right + 12f, center, if (compact) 15f else 18f, INK, alpha, maxWidth = 194f - side, bold = true)
        text(c, clock(entry.seconds), 400f, center - 6f, 14f, SUBTLE, alpha, Paint.Align.RIGHT)
        text(c, unit(entry.seconds), 400f, center + 10f, 11f, SUBTLE, alpha, Paint.Align.RIGHT)
    }
    fun record(c: NativeCanvas, x: Float, y: Float, angle: Float) {
        val save = c.save(); c.translate(x, y); c.rotate(angle)
        paint.apply { style = Paint.Style.FILL; alpha = 255; shader = android.graphics.RadialGradient(0f, 0f, 211f, intArrayOf(0xFF373737.toInt(), 0xFF232323.toInt(), 0xFF303030.toInt(), 0xFF181818.toInt()), floatArrayOf(0f, .42f, .78f, 1f), android.graphics.Shader.TileMode.CLAMP) }
        c.drawCircle(0f, 0f, 211f, paint); paint.shader = null
        val clip = c.save(); c.clipPath(Path().apply { addCircle(0f, 0f, 211f, Path.Direction.CW) })
        paint.shader = android.graphics.LinearGradient(-211f, -211f, 211f, -42f, intArrayOf(0x0AFFFFFF, 0x21FFFFFF, 0x00FFFFFF, 0x19FFFFFF, 0x00FFFFFF), floatArrayOf(0f, .42f, .52f, .75f, 1f), android.graphics.Shader.TileMode.CLAMP)
        c.drawRect(-211f, -211f, 211f, 211f, paint); paint.shader = null; c.restoreToCount(clip)
        for (r in 75..204 step 3) { paint.apply { color = if (r % 12 == 0) 0x7A808080 else 0x99000000.toInt(); style = Paint.Style.STROKE; strokeWidth = .75f }; c.drawCircle(0f, 0f, r.toFloat(), paint) }
        paint.style = Paint.Style.FILL; paint.color = 0xFFC9B29A.toInt(); c.drawCircle(0f, 0f, 69f, paint)
        paint.color = 0xFFE8DCC8.toInt(); c.drawCircle(0f, 0f, 64f, paint)
        line(c, -59f, -14f, 59f, -14f, 0xFFB5A591.toInt(), 1f)
        text(c, "厮磨", 0f, -32f, 14f, 0xFF584E40.toInt(), align = Paint.Align.CENTER, bold = true)
        paint.color = PAPER; paint.style = Paint.Style.FILL; c.drawCircle(0f, 0f, 5f, paint); c.restoreToCount(save)
    }
    fun tonearm(c: NativeCanvas, x: Float, y: Float) {
        val save = c.save(); c.translate(x, y)
        paint.apply { color = INK; style = Paint.Style.FILL; alpha = 255 }; c.drawCircle(84f, 15f, 9f, paint)
        paint.apply { color = 0xA6FAF8F2.toInt(); style = Paint.Style.STROKE; strokeWidth = 1f }; c.drawCircle(84f, 15f, 6.5f, paint)
        val arm = Path().apply { moveTo(84f, 15f); lineTo(76f, 39f); quadTo(74f, 44f, 69f, 46f); lineTo(31f, 58f) }
        paint.apply { color = ACCENT; strokeWidth = 5f; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }; c.drawPath(arm, paint)
        c.save(); c.translate(-.5f, -.8f); paint.color = 0x59FAF8F2; paint.strokeWidth = 1f; c.drawPath(arm, paint); c.restore()
        paint.color = ACCENT; paint.style = Paint.Style.FILL; c.drawCircle(84f, 15f, 3f, paint)
        c.translate(25f, 60f); c.rotate(-19f); line(c, -6f, 2f, -9f, 8f, PAPER, 1.5f)
        paint.style = Paint.Style.FILL; paint.color = ACCENT; c.drawRoundRect(RectF(-9f, -4f, 10f, 4f), 2f, 2f, paint); c.restoreToCount(save)
    }
    /** ReviewImage exports the summary and every applicable ranking at 360 pt + 18 pt margins. */
    fun exportBrowser(palette: AppPalette): Bitmap {
        fun browserDuration(seconds: Long): String {
            val value = seconds.coerceAtLeast(0)
            return when {
                value >= 3600 -> strings.text("{#0} 小时 {#1} 分", value / 3600, value % 3600 / 60)
                value >= 60 -> strings.text("{#0} 分 {#1} 秒", value / 60, value % 60)
                else -> strings.text("{#0} 秒", value)
            }
        }
        val colors = simoColors(palette, systemDark = false)
        val native = palette == AppPalette.native
        val ink = colors.ink.toArgb(); val secondary = colors.secondary.toArgb()
        val summaryInk = if (native) NativeColor.WHITE else ink
        val summarySecondary = if (native) NativeColor.WHITE else colors.emphasisInk.toArgb()
        val operations = mutableListOf<(NativeCanvas) -> Unit>()
        var y = 36f
        fun layout(value: String, width: Float, size: Float, color: Int, maxLines: Int = Int.MAX_VALUE, bold: Boolean = false,
            alignment: NativeTextLayout.Alignment = NativeTextLayout.Alignment.ALIGN_NORMAL): StaticLayout {
            val style = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color; textSize = size; typeface = if (bold) medium else sans }
            return StaticLayout.Builder.obtain(value, 0, value.length, style, width.roundToInt().coerceAtLeast(1))
                .setIncludePad(false).setAlignment(alignment).setMaxLines(maxLines).setEllipsize(TextUtils.TruncateAt.END).build()
        }
        fun drawText(block: StaticLayout, x: Float, top: Float) {
            operations += { canvas -> val saved = canvas.save(); canvas.translate(x, top); block.draw(canvas); canvas.restoreToCount(saved) }
        }
        fun paragraph(value: String, size: Float, color: Int, left: Float = 36f, width: Float = 324f, maxLines: Int = Int.MAX_VALUE, bold: Boolean = false, gap: Float = 20f) {
            val block = layout(value, width, size, color, maxLines, bold); drawText(block, left, y); y += block.height + gap
        }
        val reportTitle = label + " · " + word(if (report.period == ReportPeriod.Annual) "年度报告" else "月度回顾")
        val title = layout(reportTitle, 260f, 15f, summaryInk, 2, alignment = NativeTextLayout.Alignment.ALIGN_OPPOSITE)
        drawText(layout("厮磨", 60f, 15f, summaryInk, bold = true), 36f, y); drawText(title, 100f, y); y += maxOf(title.height, 18) + 20
        val scopeTitle = word(when (report.kind) { LibraryKind.PERSONAL -> "个人音声"; LibraryKind.COLLECTION -> "社团作品"; else -> "合并统计" })
        val badge = layout(scopeTitle, 308f, 12f, summaryInk, 1)
        val badgeTop = y; val badgeWidth = minOf(324f, badge.getLineWidth(0) + 16f)
        operations += { canvas -> paint.apply { style = Paint.Style.STROKE; strokeWidth = 1f; color = if (native) 0x99FFFFFF.toInt() else colors.separator.toArgb(); shader = null; alpha = 255 }; canvas.drawRoundRect(RectF(36f, badgeTop - 2f, 36f + badgeWidth, badgeTop + badge.height + 2f), 12f, 12f, paint) }
        drawText(badge, 44f, y); y += badge.height + 24f
        paragraph(word("总收听时长"), 12f, summarySecondary, gap = 4f)
        paragraph(browserDuration(report.statistics.totalSeconds), 34f, summaryInk, bold = true)
        val dividerY = y
        operations += { canvas -> line(canvas, 36f, dividerY, 360f, dividerY, if (native) 0x66FFFFFF else colors.separator.toArgb(), 1f) }
        y += 20f
        val stats = report.statistics
        val peak = stats.hourlySeconds.maxOrNull()?.takeIf { it > 0 }?.let { stats.hourlySeconds.indexOf(it) }
        val facts = listOf(word("收听作品") to strings.text("{#0} 部", stats.workCount), word("收听天数") to strings.text("{#0} 天", stats.listeningDays),
            word("最长连续收听") to strings.text("{#0} 天", stats.longestStreak)) + listOfNotNull(peak?.let { word("最常收听时段") to "%02d:00–%02d:00".format(it, (it + 1) % 24) })
        for ((name, value) in facts) {
            val left = layout(name, 184f, 15f, summaryInk); val right = layout(value, 140f, 17f, summaryInk, bold = true, alignment = NativeTextLayout.Alignment.ALIGN_OPPOSITE)
            val baseline = maxOf(left.getLineBaseline(0), right.getLineBaseline(0))
            drawText(left, 36f, y + baseline - left.getLineBaseline(0)); drawText(right, 220f, y + baseline - right.getLineBaseline(0))
            y += maxOf(left.height, right.height) + 20f
        }
        val types = browserRankingTypes(report.kind)
        val topRanks = types.take(2).mapNotNull { type -> report.ranks(type).firstOrNull()?.let { type to it } }
        if (topRanks.isNotEmpty()) {
            val width = (324f - 12f * (topRanks.size - 1)) / topRanks.size
            var height = 0f
            topRanks.forEachIndexed { index, (type, entry) ->
                val titleBlock = layout(word("最常听") + word(rankTitle(type)), width, 12f, summaryInk, 1)
                val nameBlock = layout(entry.title, width, 15f, summaryInk, 1)
                val left = 36f + index * (width + 12f); drawText(titleBlock, left, y); drawText(nameBlock, left, y + titleBlock.height + 2)
                height = maxOf(height, titleBlock.height + nameBlock.height + 2f)
            }
            y += height + 20f
        }
        report.ranks(ReportRanking.WORKS).firstOrNull()?.let { top ->
            paragraph(word("听得最多的作品"), 12f, summaryInk, gap = 4f)
            paragraph(top.title, 17f, summaryInk, bold = true, gap = 4f)
            paragraph(browserDuration(top.seconds), 15f, summaryInk, gap = 0f)
        }
        val summaryBottom = y + 18f
        y = summaryBottom + 18f
        paragraph(word(when (report.kind) { LibraryKind.PERSONAL -> "统计范围：仅个人音声"; LibraryKind.COLLECTION -> "统计范围：仅社团作品"; else -> "统计范围：合并（个人音声 + 社团作品）" }),
            12f, secondary, left = 18f, width = 360f, gap = 18f)
        for (type in types) {
            val rows = report.ranks(type).take(report.limit(type))
            if (rows.isEmpty()) continue
            paragraph(word("常听") + word(rankTitle(type)), 17f, colors.titleInk.toArgb(), left = 18f, width = 360f, bold = true, gap = 18f)
            rows.forEachIndexed { index, entry ->
                val rank = layout((index + 1).toString(), 20f, 15f, secondary, 1)
                val name = layout(entry.title, 224f, 17f, ink, 2)
                val duration = layout(browserDuration(entry.seconds), 88f, 15f, secondary, 2, alignment = NativeTextLayout.Alignment.ALIGN_OPPOSITE)
                val baseline = maxOf(rank.getLineBaseline(0), name.getLineBaseline(0), duration.getLineBaseline(0))
                drawText(rank, 18f, y + baseline - rank.getLineBaseline(0)); drawText(name, 48f, y + baseline - name.getLineBaseline(0)); drawText(duration, 290f, y + baseline - duration.getLineBaseline(0))
                y += maxOf(rank.height, name.height, duration.height) + 18f
            }
        }
        val bitmap = Bitmap.createBitmap(792, (y * 2f).roundToInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        try {
            val canvas = NativeCanvas(bitmap); canvas.scale(2f, 2f); canvas.drawColor(if (native) NativeColor.WHITE else colors.background.toArgb())
            paint.apply {
                style = Paint.Style.FILL; alpha = 255
                shader = android.graphics.LinearGradient(18f, 18f, 378f, summaryBottom,
                    if (native) 0xFF385270.toInt() else colors.statisticsStart.toArgb(), if (native) 0xFF29264A.toInt() else colors.statisticsEnd.toArgb(), android.graphics.Shader.TileMode.CLAMP)
            }
            canvas.drawRoundRect(RectF(18f, 18f, 378f, summaryBottom), 20f, 20f, paint); paint.shader = null
            operations.forEach { it(canvas) }
            return bitmap
        } catch (failure: Throwable) { bitmap.recycle(); throw failure }
    }

    fun export(images: Map<String, Bitmap>): Bitmap {
        fun rankHeight(type: ReportRanking): Float { val rows = report.ranks(type).take(report.limit(type)); return if (rows.isEmpty()) 180f else (if (type == ReportRanking.WORKS) 74f else 111f) + rows.size * report.rowHeight(type) + 16f }
        val workHeight = rankHeight(ReportRanking.WORKS); val soundHeight = rankHeight(sound)
        val height = (154 + 300 + 410 + 48 + workHeight + soundHeight + 250).roundToInt()
        val bitmap = Bitmap.createBitmap(856, height * 2, Bitmap.Config.ARGB_8888)
        val c = NativeCanvas(bitmap); c.scale(2f, 2f); c.drawColor(PAPER); header(c, false)
        var y = 154f
        c.save(); c.translate(0f, y); c.clipRect(0f, 0f, 428f, 300f)
        val artwork = context.assets.open("original/splash-original.png").use { BitmapFactory.decodeStream(it) }
        if (artwork != null) {
            val layer = c.saveLayer(RectF(0f, 0f, 428f, 300f), null)
            paint.apply { alpha = 102; style = Paint.Style.FILL; shader = null }
            c.drawBitmap(artwork, null, RectF(-5.288f, -60f, -5.288f + 1086 * .449f, -60f + 1448 * .449f), paint)
            paint.apply { alpha = 255; shader = android.graphics.LinearGradient(0f, 0f, 0f, 300f, intArrayOf(NativeColor.BLACK, NativeColor.BLACK, NativeColor.TRANSPARENT), floatArrayOf(0f, .6f, 1f), android.graphics.Shader.TileMode.CLAMP); xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_IN) }
            c.drawRect(0f, 0f, 428f, 300f, paint); paint.shader = null; paint.xfermode = null; c.restoreToCount(layer); artwork.recycle()
        }
        c.translate(0f, -100f); duration(c) { 1f }; c.restore()
        y += 300f; c.save(); c.translate(0f, y); footprint(c) { 1f }; c.restore(); y += 410f + 24f
        c.save(); c.translate(0f, y); ranking(c, ReportRanking.WORKS, images, { 1f }, true); c.restore(); y += workHeight + 24f
        c.save(); c.translate(0f, y); ranking(c, sound, images, { 1f }, true); c.restore(); y += soundHeight
        c.save(); c.translate(0f, y); c.clipRect(0f, 0f, 428f, 250f); record(c, 214f, 250f, 0f); tonearm(c, 304f, 53f); c.restore()
        return bitmap
    }
    private fun text(c: NativeCanvas, value: String, x: Float, centerY: Float, size: Float, color: Int, alpha: Float = 1f,
        align: Paint.Align = Paint.Align.LEFT, maxWidth: Float = Float.MAX_VALUE, serif: Boolean = false, bold: Boolean = false) {
        textPaint.apply { this.color = color; this.alpha = (alpha * 255).roundToInt(); textSize = size; typeface = if (serif) this@ReportPainter.serif else if (bold) medium else sans; textAlign = align }
        val fitted = if (maxWidth.isFinite() && maxWidth < Float.MAX_VALUE) TextUtils.ellipsize(value, textPaint, maxWidth, TextUtils.TruncateAt.END).toString() else value
        c.drawText(fitted, x, centerY - (textPaint.ascent() + textPaint.descent()) / 2, textPaint)
    }
    private fun line(c: NativeCanvas, x1: Float, y1: Float, x2: Float, y2: Float, color: Int, width: Float, alpha: Float = 1f) {
        paint.apply { this.color = color; this.alpha = (alpha * NativeColor.alpha(color)).roundToInt(); strokeWidth = width; style = Paint.Style.STROKE; shader = null }
        c.drawLine(x1, y1, x2, y2, paint)
    }
    companion object { const val PAPER = 0xFFFAF8F2.toInt(); const val INK = 0xFF292924.toInt(); const val SUBTLE = 0xFF666456.toInt(); const val ACCENT = 0xFF9A322A.toInt(); const val RULE = 0xFFD9D5C8.toInt() }
}
