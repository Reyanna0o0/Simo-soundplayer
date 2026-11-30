@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package io.github.reyanna.simo.ui.screens

import android.content.Intent
import android.net.Uri
import android.text.format.Formatter
import android.media.MediaMetadataRetriever
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaController
import io.github.reyanna.simo.SimoApplication
import io.github.reyanna.simo.data.*
import io.github.reyanna.simo.playback.*
import io.github.reyanna.simo.spatial.SpatialDepthEngine
import io.github.reyanna.simo.mediaexport.LocalMediaCompatibility
import io.github.reyanna.simo.ui.LocalStrings
import io.github.reyanna.simo.ui.components.*
import io.github.reyanna.simo.ui.theme.SimoTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
fun GeneralFeatureScreen(route: String, repository: SimoRepository, library: LibrarySnapshot,
    playback: PlaybackSnapshot, controller: MediaController?, period: ReportPeriod,
    onBack: () -> Unit, onPip: () -> Unit, onError: (String) -> Unit,
    imageModel: (String?) -> Any?, chooseImage: ((String) -> Unit) -> Unit) {
    when (route) {
        "call" -> SimulatedCallScreen(repository, library, playback, controller, onBack, onPip, onError, imageModel)
        "history" -> ListeningHistoryScreen(repository, library.revision, onBack, onError)
        "statsSettings" -> StatisticsSettingsScreen(repository, library, onBack, onError)
        "report" -> ListeningReportScreen(repository, library, period, onBack, onError)
        "launchSettings" -> LaunchSettingsScreen(repository, library, playback, onBack, onError)
        "callProfile" -> CallProfileScreen(repository, ProfileOwner("localUser", 0), onBack, onError, imageModel, chooseImage)
        "cache" -> CacheSettingsScreen(repository, onBack, onError)
        "about" -> AboutScreen(onBack)
        else -> FeaturePage(LocalStrings.current.text("设置"), onBack) {
            SimoText(LocalStrings.current.text("页面不可用"))
        }
    }
}

@Composable
fun FeaturePage(title: String, onBack: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    SimoPage { Column {
        NavigationBar(title, onBack)
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp), content = content)
    } }
}

@Composable
private fun ListeningHistoryScreen(repository: SimoRepository, revision: Long, onBack: () -> Unit, onError: (String) -> Unit) {
    val text = LocalStrings.current
    var rows by remember { mutableStateOf<List<ListeningSessionDelta>?>(null) }
    var limit by remember { mutableIntStateOf(200) }
    LaunchedEffect(revision, limit) { try { rows = repository.listeningHistory(limit = limit) } catch (e: Exception) { onError(e.message ?: e.toString()) } }
    SimoPage { Column {
        NavigationBar(text.text("收听明细"), onBack)
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp)) {
            rows?.groupBy { it.startDateKey }?.forEach { (date, records) ->
                item { SimoSectionLabel(date) }
                items(records, key = { it.sessionId }) { row ->
                    SimoActionRow(row.trackTitle, subtitle = row.workTitle, trailing = {
                        Column(horizontalAlignment = Alignment.End) {
                            SimoText(listeningDuration(row.seconds), style = SimoTheme.typography.subheadline)
                            SimoText(Instant.ofEpochMilli(row.startedAtMs).atZone(ZoneId.of(row.startTimeZoneId)).format(DateTimeFormatter.ofPattern("HH:mm")),
                                style = SimoTheme.typography.caption, color = SimoTheme.colors.secondary)
                        }
                    })
                    SimoSeparator()
                }
            }
            if (rows?.isEmpty() == true) item { SimoText(text.text("这个期间没有收听记录"), Modifier.padding(24.dp), color = SimoTheme.colors.secondary) }
            if (rows?.size == limit) item { SimoPillButton(text.text("显示更早的记录"), { limit += 200 }) }
        }
    } }
}

@Composable
private fun StatisticsSettingsScreen(repository: SimoRepository, library: LibrarySnapshot, onBack: () -> Unit, onError: (String) -> Unit) {
    val text = LocalStrings.current
    val scope = rememberCoroutineScope()
    fun set(key: String, value: String) { scope.launch { try { repository.setPreference(key, value) } catch (e: Exception) { onError(e.message ?: e.toString()) } } }
    FeaturePage(text.text("统计显示"), onBack) {
        SimoSectionLabel(text.text("两个库的统计"))
        SimoGroupedCard {
            PreferenceSwitch("个人音声", "stats.library.personalEnabled", library, ::set)
            PreferenceSwitch("社团作品", "stats.library.collectionEnabled", library, ::set)
        }
        SimoText(text.text("关闭后只影响统计页的显示，不会删除任何记录，也不会停止继续记录播放。"), style = SimoTheme.typography.footnote, color = SimoTheme.colors.secondary)
        SegmentedChoices(listOf("combined" to text.text("合并统计"), "separate" to text.text("分开")), library.settings["stats.library.displayMode"] ?: "combined") { set("stats.library.displayMode", it) }
        StatisticsModuleSettings(library.settings, ::set)
        SimoGroupedCard {
            PreferenceSwitch("月度回顾入口", "stats.review.monthly", library, ::set)
            PreferenceSwitch("年度报告", "stats.review.annual", library, ::set)
        }
        SimoPillButton(text.text("恢复默认"), {
            scope.launch { try {
                listOf("stats.library.personalEnabled", "stats.library.collectionEnabled", "stats.widgets.trend", "stats.widgets.hours", "stats.review.monthly", "stats.review.annual").forEach { repository.setPreference(it, "true") }
                repository.setPreference("stats.library.displayMode", "combined")
                repository.setPreference("stats.widgets.order", "[\"summary\",\"trend\",\"hours\",\"rankings\"]")
            } catch (e: Exception) { onError(e.message ?: e.toString()) } }
        })
    }
}

@Composable
private fun PreferenceSwitch(label: String, key: String, library: LibrarySnapshot, setter: (String, String) -> Unit) {
    val text = LocalStrings.current
    SimoActionRow(text.text(label), trailing = { SimoSwitch(library.settings[key] != "false", { setter(key, it.toString()) }, label = text.text(label)) })
}

@Composable
private fun LaunchSettingsScreen(repository: SimoRepository, library: LibrarySnapshot, playback: PlaybackSnapshot, onBack: () -> Unit, onError: (String) -> Unit) {
    val text = LocalStrings.current
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    var previewArtwork by remember { mutableStateOf(false) }
    var choosing by remember { mutableStateOf(false) }
    var checkingSource by remember { mutableStateOf(false) }
    var search by remember { mutableStateOf("") }
    var selectedWorkId by remember { mutableStateOf<Long?>(null) }
    val playing = playback.launchVoicePlaying
    val selection = library.settings["launch.voice.media"]
    val selectionTitle = library.settings["launch.voice.title"] ?: text.text("无声")
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) PlaybackRuntime.stopLaunchVoice() }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); PlaybackRuntime.stopLaunchVoice() }
    }
    FeaturePage(text.text("启动与图标"), onBack) {
        SimoSectionLabel(text.text("应用图标"))
        SimoGroupedCard { SimoActionRow("厮磨 · 米白", leading = { MediaCover("file:///android_asset/original/app-icon-1024.png", Modifier.size(72.dp), obscured = false) }) }
        SimoGroupedCard { SimoActionRow(text.text("预览开屏动画"), onClick = { PlaybackRuntime.stopLaunchVoice(); previewArtwork = true }) }
        SimoText(text.text("开屏动画仅在冷启动时播放，返回 App 时不会重播。动画预览不播放语音。"), color = SimoTheme.colors.secondary, style = SimoTheme.typography.footnote)
        SimoSectionLabel(text.text("开屏语音"))
        SimoGroupedCard {
            SimoActionRow(text.text("开屏语音"), subtitle = selectionTitle, onClick = { search = ""; selectedWorkId = null; choosing = true })
            if (selection != null) {
                SimoActionRow(text.text(if (playing) "停止试听" else "试听（最多 10 秒）"), onClick = {
                    if (playing) PlaybackRuntime.stopLaunchVoice()
                    else if (playback.playing || playback.buffering) onError(text.text("请先暂停当前播放"))
                    else scope.launch { try {
                        val ref = parseMediaRef(selection) ?: error("Invalid launch audio")
                        PlaybackRuntime.launchVoice(ref)
                    } catch (e: Exception) { onError(e.message ?: e.toString()) } }
                })
                if (playing && playback.speakerMuted) SimoActionRow(text.text("允许本次外放"), onClick = { PlaybackRuntime.allowSpeaker() })
                SimoActionRow(text.text("设为无声"), onClick = { PlaybackRuntime.stopLaunchVoice(); scope.launch { repository.setPreference("launch.voice.media", null); repository.setPreference("launch.voice.title", null) } })
            }
        }
        SimoText(text.text("默认无声。可选择媒体库音频或已保存的摘选，从开头播放最多 10 秒；不会计入收听记录。播放作品、进入后台或耳机断开时停止。其他 App 正在播放声音时，冷启动保持无声。"), color = SimoTheme.colors.secondary, style = SimoTheme.typography.footnote)
    }
    if (choosing) SimoChoiceDialog(text.text(if (selectedWorkId == null) "选择开屏语音" else "选择曲目"), { if (!checkingSource) choosing = false }, SimoSheetDetent.Large) {
        SimoSheetDismissGuard(!checkingSource)
        fun choose(ref: MediaRef, title: String) {
            if (checkingSource) return
            checkingSource = true; PlaybackRuntime.stopLaunchVoice()
            scope.launch {
                try {
                    val item = repository.queueItems(listOf(ref)).first()
                    require(!item.isVideo && !item.isNetworkAudio) { text.text("请选择完整的本地音频或摘选。") }
                    withContext(Dispatchers.IO) {
                        val uri = Uri.parse(item.uri ?: error(text.text("无法读取音频文件。")))
                        require(uri.scheme in setOf("content", "file")) { text.text("请选择完整的本地音频或摘选。") }
                        context.contentResolver.openInputStream(uri)?.use { input ->
                            require(input.read() >= 0) { text.text("音频文件为空。") }
                        } ?: error(text.text("无法读取音频文件。"))
                        val playable = LocalMediaCompatibility(context).resolvePlayable(uri)
                        val probe = MediaMetadataRetriever()
                        try {
                            probe.setDataSource(context, playable)
                            require((probe.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0) > 0) {
                                text.text("无法读取音频时长，请重新选择文件。")
                            }
                        } finally { probe.release() }
                    }
                    repository.setPreference("launch.voice.media", ref.key)
                    repository.setPreference("launch.voice.title", title)
                    choosing = false
                } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                catch (e: Exception) { onError(e.message ?: e.toString()) }
                finally { checkingSource = false }
            }
        }
        if (checkingSource) SimoText(text.text("正在检查音频…"), Modifier.padding(16.dp), color = SimoTheme.colors.secondary)
        else {
            if (selectedWorkId != null) ChoiceRow(text.text("返回作品列表")) { selectedWorkId = null; search = "" }
            SimoField(search, { search = it }, text.text(if (selectedWorkId == null) "搜索作品或摘选" else "搜索曲目"), Modifier.padding(12.dp))
            val query = search.trim()
            val localTracks = library.tracks.filter { track -> !track.isVideo && library.settings["networkTrack.${track.id}"] == null }
            if (selectedWorkId == null) {
                val clips = library.playlistEntries.filter { it.isClip && (query.isEmpty() || it.title.contains(query, true) || it.workTitle.contains(query, true)) }
                SimoSectionLabel(text.text("已保存的摘选"))
                clips.forEach { entry -> SimoActionRow(entry.title, subtitle = listOf(entry.workTitle, entry.clipDurationMs?.let(::clockTime)).filterNotNull().filter(String::isNotBlank).joinToString(" · "),
                    onClick = { choose(MediaRef.Clip(entry.id), entry.title) }) }
                SimoSectionLabel(text.text("媒体库音频"))
                val works = library.works.filter { work -> localTracks.any { it.workId == work.id } && (query.isEmpty() || work.title.contains(query, true)) }
                works.forEach { work -> SimoActionRow(work.title, subtitle = text.text("{#0} 首", localTracks.count { it.workId == work.id }),
                    onClick = { selectedWorkId = work.id; search = "" }) }
                if (clips.isEmpty() && works.isEmpty()) SimoText(text.text("没有可选择的音频"), Modifier.padding(16.dp), color = SimoTheme.colors.secondary)
            } else {
                val tracks = localTracks.filter { it.workId == selectedWorkId && (query.isEmpty() || it.displayTitle.contains(query, true)) }
                tracks.forEach { track -> SimoActionRow(track.displayTitle, subtitle = track.durationMs?.let(::clockTime),
                    onClick = { choose(track.mediaRef, track.displayTitle) }) }
                if (tracks.isEmpty()) SimoText(text.text("没有可选择的音频"), Modifier.padding(16.dp), color = SimoTheme.colors.secondary)
            }
        }
    }
    if (previewArtwork) LaunchArtwork(onCompletion = { previewArtwork = false }, onAssetError = onError)
}

@Composable
private fun CacheSettingsScreen(repository: SimoRepository, onBack: () -> Unit, onError: (String) -> Unit) {
    FeaturePage(LocalStrings.current.text("App 缓存"), onBack) { CacheSettingsSection(repository, onError) }
}

@Composable
fun CacheSettingsSection(repository: SimoRepository, onError: (String) -> Unit) {
    val text = LocalStrings.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var preview by remember { mutableStateOf<SubtitleCleanupSummary?>(null) }
    var confirm by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var spatialBytes by remember { mutableStateOf<Long?>(null) }
    var clearingSpatial by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { try { preview = repository.subtitleCleanupPreview(); spatialBytes = SpatialDepthEngine.cacheBytes(context) } catch (e: Exception) { onError(text.text(e.message ?: e.toString())) } }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SimoGroupedCard {
            SimoActionRow(text.text("字幕历史缓存"), subtitle = preview?.let { text.text("{#0} 个版本", it.versionCount) },
                trailing = { SimoText(preview?.let { Formatter.formatFileSize(context, it.estimatedContentBytes) } ?: "—", style = SimoTheme.typography.caption) })
            SimoPillButton(text.text("清理字幕历史缓存"), { confirm = true }, Modifier.padding(12.dp), enabled = !busy && (preview?.versionCount ?: 0) > 0)
        }
        SimoText(text.text("字幕容量按可清理版本的文本内容估算，清理后数据库空间可供后续编辑复用。原始、当前、固定及草稿引用的版本保留；图片原图和取景设置保留。"), color = SimoTheme.colors.secondary, style = SimoTheme.typography.footnote)
        SimoGroupedCard {
            SimoActionRow(text.text("图片空间效果"), trailing = {
                SimoText(spatialBytes?.let { Formatter.formatFileSize(context, it) } ?: "—", style = SimoTheme.typography.caption)
            })
            SimoPillButton(text.text(if (clearingSpatial) "正在清理…" else "清理空间效果缓存"), {
                clearingSpatial = true
                scope.launch {
                    try { SpatialDepthEngine.clearCache(context); spatialBytes = SpatialDepthEngine.cacheBytes(context) }
                    catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                    catch (e: Exception) { onError(text.text(e.message ?: e.toString())) }
                    finally { clearingSpatial = false }
                }
            }, Modifier.padding(12.dp), enabled = !clearingSpatial && (spatialBytes ?: 0L) > 0L)
        }
        SimoText(text.text("只清理图片空间效果生成的景深缓存。再次开启空间效果时会重新生成；不会删除原图、取景设置或已下载的模型。"), color = SimoTheme.colors.secondary, style = SimoTheme.typography.footnote)
    }
    if (confirm) SimoAlertDialog(text.text("清理字幕历史缓存？"), { confirm = false }) {
        ChoiceRow(text.text("取消")) { confirm = false }
        ChoiceRow(text.text("清理"), destructive = true) {
            confirm = false; val requested = preview
            if (requested != null) { busy = true; scope.launch { try { repository.cleanupSubtitleHistory(requested); preview = repository.subtitleCleanupPreview() }
                catch (e: Exception) { onError(text.text(e.message ?: e.toString())) } finally { busy = false } } }
        }
    }
}

@Composable
private fun AboutScreen(onBack: () -> Unit) {
    val text = LocalStrings.current
    val context = LocalContext.current
    var license by remember { mutableStateOf("") }
    var assets by remember { mutableStateOf("") }
    var thirdParty by remember { mutableStateOf(emptyList<String>()) }
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) {
        license = context.assets.open("licenses/LICENSE.txt").bufferedReader().use { it.readText() }
        assets = context.assets.open("licenses/ASSETS.md").bufferedReader().use { it.readText() }
        thirdParty = listOf("THIRD_PARTY.txt", "NATIVE_AUDIO.txt").flatMap { name ->
            context.assets.open("licenses/$name").bufferedReader().use { it.readText() }.split("\n\n")
        }
    } }
    FeaturePage(text.text("开源许可"), onBack) {
        SimoGroupedCard { SimoActionRow("Simo · 厮磨", onClick = { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/Reyanna0o0/Simo-soundplayer"))) }) }
        SelectionContainer { SimoText(license, style = SimoTheme.typography.footnote) }
        SelectionContainer { SimoText(assets, style = SimoTheme.typography.footnote) }
        thirdParty.forEach { paragraph -> SelectionContainer { SimoText(paragraph, style = SimoTheme.typography.footnote) } }
    }
}

/** The current original has a discrete speed menu, without the removed EQ/pitch controls. */
@Composable
fun AudioSettingsPanel(playback: PlaybackSnapshot, onDismiss: () -> Unit = {}) {
    Column(Modifier.fillMaxWidth()) {
        listOf(.5f, .75f, 1f, 1.25f, 1.5f, 2f, 3f).forEach { speed ->
            ChoiceRow("${speed.toString().removeSuffix(".0")}×", selected = abs(playback.speed - speed) < .001f) {
                PlaybackRuntime.speed(speed); onDismiss()
            }
        }
    }
}

@Composable
fun ValueSlider(value: Float, range: ClosedFloatingPointRange<Float>, label: String, onChange: (Float) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Slider(value.coerceIn(range), onValueChange = onChange, modifier = Modifier.weight(1f), valueRange = range,
            colors = SliderDefaults.colors(thumbColor = SimoTheme.colors.iconTint, activeTrackColor = SimoTheme.colors.iconTint, inactiveTrackColor = SimoTheme.colors.separator))
        SimoControlText(label, Modifier.widthIn(min = 64.dp).padding(start = 8.dp), style = SimoTheme.typography.caption, color = SimoTheme.colors.secondary)
    }
}

@Composable
fun CollectionFeatureSheet(name: String, repo: SimoRepository, library: LibrarySnapshot, playback: PlaybackSnapshot,
    onDismiss: () -> Unit, onError: (String) -> Unit) {
    val text = LocalStrings.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val parts = name.split(':')
    val id = parts.getOrNull(1)?.toLongOrNull()
    val action = parts.getOrNull(2)
    val entry = library.playlistEntries.firstOrNull { it.id == id }
    val group = library.playlistGroups.firstOrNull { it.id == id }
    var value by remember(name) { mutableStateOf(if (parts.first() == "playlistGroup") group?.name.orEmpty() else entry?.title.orEmpty()) }
    var busy by remember { mutableStateOf(false) }
    fun execute(block: suspend () -> Unit) {
        if (busy) return
        busy = true; scope.launch { try { block(); onDismiss() } catch (e: Exception) { onError(e.message ?: e.toString()) } finally { busy = false } }
    }
    SimoSheetDismissGuard(!busy)
    Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        when {
            parts.first() == "playlist" && entry != null -> {
                SimoText(entry.title, style = SimoTheme.typography.headline)
                when (action) {
                    "Rename" -> { SimoField(value, { value = it }, text.text("名称")); SimoPillButton(text.text("保存"), { execute { repo.renamePlaylistEntry(entry.id, value) } }, enabled = !busy && value.isNotBlank()) }
                    "Move" -> library.playlistGroups.filter { it.isClips == entry.isClip && it.id != entry.groupId }.forEach { target ->
                        SimoActionRow(target.name, onClick = { execute { repo.movePlaylistEntry(entry.id, target.id) } })
                    }
                    "Remove" -> {
                        SimoText(text.text("移除「%@」？", entry.title))
                        SimoPillButton(text.text("移除"), { execute { repo.removePlaylistEntry(entry.id) } }, enabled = !busy)
                    }
                    "Export" -> SimoPillButton(text.text("分享"), { execute {
                        val filename = entry.clipFilename ?: error(text.text("没有可导出的音频"))
                        val original = File(repo.clipsDirectory, filename)
                        require(original.canonicalPath.startsWith(repo.clipsDirectory.canonicalPath + File.separator) && original.isFile)
                        val output = withContext(Dispatchers.IO) {
                            val root = File(context.cacheDir, "exports").apply { mkdirs() }
                            File(root, "${UUID.randomUUID()}-${original.name}").also { original.copyTo(it) }
                        }
                        val uri = FileProvider.getUriForFile(context, context.packageName + ".files", output)
                        context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("audio/*").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), text.text("分享")))
                    } }, enabled = !busy)
                }
            }
            parts.first() == "playlistGroup" && group != null -> {
                SimoText(group.name, style = SimoTheme.typography.headline)
                if (action == "Rename") { SimoField(value, { value = it }, text.text("名称")); SimoPillButton(text.text("保存"), { execute { repo.savePlaylistGroup(value, group.isClips, group.id) } }, enabled = !busy && value.isNotBlank()) }
                else {
                    SimoText(text.text("分类内的内容会移到默认分类。"), color = SimoTheme.colors.secondary)
                    SimoPillButton(text.text("删除"), { execute { repo.removePlaylistGroup(group.id) } }, enabled = !busy && group.id !in listOf(1L, 2L))
                }
            }
            name == "privacy" -> SimoText(text.text("浏览作品时模糊封面，播放页显示原图。锁屏和控制中心使用模糊封面，音轨显示为「%@」。", "厮磨"))
            name == "subtitleStyle" -> {
                SubtitleStylePanel(library.settings, call = false) { key, value -> scope.launch {
                    try { repo.setPreference(key, value) } catch (cancelled: CancellationException) { throw cancelled }
                    catch (failure: Exception) { onError(failure.localizedMessage.orEmpty()) }
                } }
            }
            else -> SimoText(text.text("条目已不存在。"))
        }
        SimoPillButton(text.text("取消"), onDismiss, enabled = !busy)
    }
}

private fun parseMediaRef(value: String): MediaRef? {
    val id = value.substringAfter(':').toLongOrNull() ?: return null
    return when (value.substringBefore(':')) { "track" -> MediaRef.Track(id); "clip" -> MediaRef.Clip(id); "attachment" -> MediaRef.Attachment(id); else -> null }
}
