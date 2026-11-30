@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package io.github.reyanna.simo.ui.screens

import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.Icon
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaController
import coil3.compose.AsyncImage
import io.github.reyanna.simo.data.*
import io.github.reyanna.simo.playback.*
import io.github.reyanna.simo.ui.LocalStrings
import io.github.reyanna.simo.ui.components.*
import io.github.reyanna.simo.ui.theme.SimoTheme
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** Existing media in a call-shaped presentation; this screen never accesses microphone or camera. */
@Composable
fun SimulatedCallScreen(repository: SimoRepository, library: LibrarySnapshot, playback: PlaybackSnapshot,
    controller: MediaController?, onBack: () -> Unit, onPip: () -> Unit, onError: (String) -> Unit,
    imageModel: (String?) -> Any?, pip: Boolean = false) {
    val text = LocalStrings.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current
    val current = playback.current
    val initialOccurrence = remember { current?.occurrenceId }
    val latestPlayback by rememberUpdatedState(playback)
    var connecting by remember { mutableStateOf(!pip) }
    var connectionGeneration by remember { mutableLongStateOf(0) }
    var ending by remember { mutableStateOf(false) }
    var video by remember { mutableStateOf(false) }
    var localVisible by remember { mutableStateOf(false) }
    var collapsed by remember { mutableStateOf(false) }
    var queue by remember { mutableStateOf(false) }
    var style by remember { mutableStateOf(false) }
    var favorites by remember { mutableStateOf(false) }
    var playlist by remember { mutableStateOf(false) }
    var profile by remember { mutableStateOf<CallProfile?>(null) }
    var localProfile by remember { mutableStateOf(CallProfile()) }
    var cues by remember { mutableStateOf<List<SubtitleCue>>(emptyList()) }
    var profileError by remember { mutableStateOf<String?>(null) }
    var videoScale by remember { mutableFloatStateOf(1f) }
    val work = library.works.firstOrNull { it.id == current?.workId }
    val middle = library.settings["hibiki.call.subtitleInMiddle"] == "true"
    val realistic = library.settings["hibiki.call.realisticControlLabels"] == "true"
    val fontSize = library.settings["subtitle.call.fontSize"]?.toFloatOrNull()?.coerceIn(12f, 30f) ?: 17f
    val cue = cues.lastOrNull { it.contains(playback.positionMs) }
    fun set(key: String, value: String) { scope.launch { try { repository.setPreference(key, value) } catch (e: Exception) { onError(e.message ?: e.toString()) } } }
    fun end() {
        if (ending) return
        ending = true
        connectionGeneration++
        PlaybackRuntime.pause()
        onBack()
    }
    val latestEnd by rememberUpdatedState(::end)
    BackHandler { end() }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE && connecting) latestEnd()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            connectionGeneration++
            if (connecting && !ending) PlaybackRuntime.pause()
        }
    }
    LaunchedEffect(Unit) {
        if (pip) return@LaunchedEffect
        if (current == null || current.isSavedClip || work == null) { onError(text.text("请先选择媒体库中的作品")); latestEnd(); return@LaunchedEffect }
        if (!lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) { latestEnd(); return@LaunchedEffect }
        val session = ++connectionGeneration
        PlaybackRuntime.pause()
        val pauseIntent = PlaybackRuntime.pauseIntentGeneration.value
        coroutineScope {
            val cancelledByPause = launch {
                PlaybackRuntime.pauseIntentGeneration.first { it != pauseIntent }
                if (connecting && connectionGeneration == session) latestEnd()
            }
            try {
                delay(2_000)
                if (ending || connectionGeneration != session) return@coroutineScope
                if (latestPlayback.current?.occurrenceId != initialOccurrence ||
                    PlaybackRuntime.pauseIntentGeneration.value != pauseIntent ||
                    !lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                    latestEnd(); return@coroutineScope
                }
                connecting = false
                PlaybackRuntime.playExplicitly()
            } finally { cancelledByPause.cancel() }
        }
    }
    LaunchedEffect(current?.workId, library.revision) {
        try {
            profile = current?.workId?.let { repository.effectiveCallProfile(it) }
            localProfile = repository.callProfile(ProfileOwner("localUser", 0))
            profileError = null
        } catch (e: Exception) { profileError = e.message; onError(e.message ?: e.toString()) }
    }
    LaunchedEffect(current?.mediaRef, library.revision) {
        try { cues = current?.takeIf { it.trackId > 0 }?.let { repository.activeSubtitleCues(it.trackId) }.orEmpty() }
        catch (e: Exception) { onError(e.message ?: e.toString()) }
    }
    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black)) {
        val width = maxWidth
        val height = maxHeight
        val wide = width > height && width >= 560.dp
        val avatarSide = if (pip) minOf(width * .36f, height * .42f) else if (wide) minOf(width * .24f, height * .36f) else minOf(width * .5f, height * if (height < 650.dp) .22f else .26f)
        val avatarX = width * if (wide) .24f else .5f
        val avatarY = height * if (pip) .43f else if (wide) .45f else .34f
        val appearance = profile
        if (video && appearance != null) {
            if (current?.isVideo == true && appearance.prefersWorkVideo) {
                VideoSurface(controller, Modifier.fillMaxSize().clip(RoundedCornerShape(0.dp)).graphicsLayer { scaleX = videoScale; scaleY = videoScale }
                    .pointerInput(Unit) { detectTransformGestures { _, _, zoom, _ -> videoScale = (videoScale * zoom).coerceIn(1f, 4f) } })
            } else if (appearance.backgroundKind == "video" && appearance.backgroundAssetPath != null) {
                CallBackgroundVideo(imageModel(appearance.backgroundAssetPath), appearance.backgroundFraming, !connecting, Modifier.fillMaxSize(), pip)
            } else CallFramedImage(imageModel(appearance.backgroundAssetPath), appearance.backgroundFraming, Modifier.fillMaxSize(), ContentScale.Crop)
        } else {
            val frame = Modifier.offset(avatarX - avatarSide / 2, avatarY - avatarSide / 2).size(avatarSide).clip(RoundedCornerShape(avatarSide * .09f))
            if (appearance?.avatarAssetPath != null) CallFramedImage(imageModel(appearance.avatarAssetPath), appearance.avatarFraming, frame)
            else Box(frame, contentAlignment = Alignment.Center) { Icon(Icons.Outlined.AccountCircle, null, Modifier.fillMaxSize(), tint = Color.White.copy(.65f)) }
            if (connecting) {
                val pulse = rememberInfiniteTransition(label = "call-dial")
                val phase by pulse.animateFloat(0f, 1f, infiniteRepeatable(tween(1600, easing = LinearEasing)), label = "halo")
                val side = avatarSide + 8.dp + 26.dp * phase
                Box(Modifier.offset(avatarX - side / 2, avatarY - side / 2).size(side)
                    .border(2.dp, Color.White.copy(.32f * (1f - phase)), RoundedCornerShape(avatarSide * .1f)))
            }
        }
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color.Black.copy(.8f), minOf(1f, 190f / height.value) to Color.Transparent, 1f to Color.Transparent)))
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color.Transparent, .4f to Color.Transparent, .65f to Color.Black.copy(.55f), 1f to Color.Black.copy(.85f))))
        if (pip) {
            Column(Modifier.fillMaxSize().padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                SimoControlText(appearance?.roleName?.takeIf { it.isNotBlank() } ?: current?.workTitle.orEmpty(), color = Color.White,
                    style = SimoTheme.typography.caption, maxLines = 1, textAlign = TextAlign.Center)
                Spacer(Modifier.weight(1f))
                cue?.let { activeCue ->
                    val subtitle = listOfNotNull(activeCue.text.takeIf { library.settings["subtitle.call.showOriginal"] != "false" }, activeCue.translatedText?.takeIf { library.settings["subtitle.call.showTranslation"] != "false" }).joinToString("\n")
                    SimoText(subtitle, color = Color.White, style = SimoTheme.typography.caption, maxLines = 4, textAlign = TextAlign.Center)
                }
            }
        } else CallOverlay(middle, wide, Modifier.fillMaxSize(),
            header = {
                Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(top = 22.dp, bottom = 18.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SimoControlText(appearance?.roleName?.takeIf { it.isNotBlank() } ?: current?.workTitle.orEmpty(), Modifier.padding(horizontal = if (wide) 0.dp else 24.dp), style = SimoTheme.typography.title2, color = Color.White, maxLines = 3, textAlign = TextAlign.Center)
                    SimoControlText(text.text(if (connecting) "正在呼叫…" else "通话中"), color = Color.White, style = SimoTheme.typography.subheadline)
                    (profileError ?: playback.error)?.let { SimoText(it, color = Color.White, style = SimoTheme.typography.footnote, textAlign = TextAlign.Center) }
                }
            }, subtitle = {
                val content = cue?.let {
                    listOfNotNull(it.text.takeIf { library.settings["subtitle.call.showOriginal"] != "false" }, it.translatedText?.takeIf { library.settings["subtitle.call.showTranslation"] != "false" }).joinToString("\n")
                }.orEmpty()
                Box(Modifier.heightIn(max = if (wide) 160.dp else 210.dp).verticalScroll(rememberScrollState()).padding(10.dp), contentAlignment = Alignment.Center) {
                    SimoText(content, style = SimoTheme.typography.body.copy(fontSize = fontSize.sp, lineHeight = (fontSize * 1.4f).sp), color = Color.White, textAlign = TextAlign.Center)
                }
            }, controls = {
                Row(Modifier.fillMaxWidth().widthIn(max = 480.dp), horizontalArrangement = Arrangement.spacedBy(if (wide) 8.dp else 12.dp), verticalAlignment = Alignment.Top) {
                    CallButton(if (video) Icons.Outlined.Call else Icons.Outlined.Videocam, text.text(if (video) "切换语音" else "切换视频"), wide, !connecting, Modifier.weight(1f)) { video = !video }
                    CallButton(if (playback.playing) Icons.Outlined.Mic else Icons.Outlined.MicOff, text.text(if (realistic) "麦克风" else if (playback.playing) "暂停播放" else "继续播放"), wide, !connecting, Modifier.weight(1f)) { PlaybackRuntime.toggle() }
                    CallButton(Icons.Outlined.VolumeUp, text.text("输出设备"), wide, true, Modifier.weight(1f)) {
                        try { context.startActivity(Intent(Settings.Panel.ACTION_VOLUME)) } catch (_: Exception) { context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }
                    }
                    CallButton(if (localVisible) Icons.Outlined.Person else Icons.Outlined.PersonOutline, text.text(if (realistic) if (localVisible) "关闭摄像头" else "打开摄像头" else "我的头像"), wide, !connecting, Modifier.weight(1f)) { localVisible = !localVisible }
                }
            }, hangup = {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    CallButton(Icons.Outlined.CallEnd, text.text(if (connecting) "取消" else "挂断"), wide, true, Modifier.width(100.dp), destructive = true, action = ::end)
                }
            }, utilities = {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CallUtility(if (collapsed) Icons.Outlined.ChevronRight else Icons.Outlined.ChevronLeft, text.text(if (collapsed) "展开底部工具栏" else "收起底部工具栏"),
                        Modifier.background(if (collapsed) Color.Transparent else Color.White.copy(.12f), CircleShape)) { collapsed = !collapsed }
                    if (!collapsed) {
                        val canUseSpatial = video && appearance?.backgroundKind == "image" && appearance.backgroundAssetPath != null && work != null && !(current?.isVideo == true && appearance.prefersWorkVideo)
                        val saved = current != null && library.playlistEntries.any { !it.isClip && it.mediaRef == current.mediaRef }
                        PlayerOptionsLayout(6, Modifier.weight(1f)) { index, itemModifier -> when (index) {
                            0 -> CallOption(Icons.Outlined.AutoAwesome, text.text("空间效果"), itemModifier, canUseSpatial,
                                tint = if (appearance?.backgroundFraming?.spatialEffectEnabled == true) Color.Cyan else Color.White) { scope.launch {
                                try {
                                    val selectedWork = work ?: return@launch
                                    val selectedAppearance = appearance ?: return@launch
                                    val own = repository.callProfile(ProfileOwner("work", selectedWork.id))
                                    val owner = if (selectedWork.libraryKind == LibraryKind.PERSONAL && own.backgroundMode == "inherit" && selectedWork.creatorId != null) ProfileOwner("creator", selectedWork.creatorId) else ProfileOwner("work", selectedWork.id)
                                    val draft = repository.callProfile(owner)
                                    repository.saveCallProfile(owner, draft.copy(backgroundFraming = draft.backgroundFraming.copy(spatialEffectEnabled = selectedAppearance.backgroundFraming.spatialEffectEnabled != true)))
                                } catch (failure: Exception) { onError(failure.message ?: failure.toString()) }
                            } }
                            1 -> CallOption(if (saved) Icons.Outlined.PlaylistAddCheck else Icons.Outlined.PlaylistAdd, text.text(if (saved) "已加入列表" else "加入列表"), itemModifier, current != null && !current.isSavedClip) { playlist = true }
                            2 -> CallOption(Icons.Outlined.TextFields, text.text("字幕样式"), itemModifier) { style = true }
                            3 -> CallOption(if (middle) Icons.Outlined.ArrowDownward else Icons.Outlined.ArrowUpward, text.text("字幕位置"), itemModifier) { set("hibiki.call.subtitleInMiddle", (!middle).toString()) }
                            4 -> CallOption(if (work?.favorite == true) Icons.Outlined.Favorite else Icons.Outlined.FavoriteBorder, text.text(if (work?.favorite == true) "已收藏" else "收藏"), itemModifier, work != null) { favorites = true }
                            5 -> CallOption(Icons.Outlined.QueueMusic, text.text("队列"), itemModifier, playback.queue.isNotEmpty()) { queue = true }
                        } }
                    }
                }
            })
        if (!pip) CallUtility(Icons.Outlined.PictureInPictureAlt, text.text("画中画"), Modifier.align(Alignment.TopEnd).padding(end = 8.dp, top = 8.dp), onPip)
        if (playback.speakerMuted && !connecting && !pip) SimoPillButton(text.text("允许本次外放"), { PlaybackRuntime.allowSpeaker() }, Modifier.align(Alignment.TopCenter).padding(top = 110.dp))
        if (localVisible) {
            val density = LocalDensity.current
            val localWidth = if (pip) minOf(48.dp, width * .24f) else minOf(118.dp, maxOf(72.dp, width * .28f), maxOf(1.dp, width - 16.dp))
            val localHeight = minOf(localWidth * 4f / 3f, maxOf(1.dp, height - 16.dp))
            var center by remember { mutableStateOf<Offset?>(null) }
            val w = with(density) { width.toPx() }; val h = with(density) { height.toPx() }
            val halfW = with(density) { localWidth.toPx() / 2f }; val halfH = with(density) { localHeight.toPx() / 2f }; val inset = with(density) { 8.dp.toPx() }
            fun clamp(p: Offset) = Offset(p.x.coerceIn(minOf(w / 2, halfW + inset), maxOf(w / 2, w - halfW - inset)), p.y.coerceIn(minOf(h / 2, halfH + inset), maxOf(h / 2, h - halfH - inset)))
            val point = clamp(center ?: Offset(w - halfW - inset, minOf(h / 2, halfH + with(density) { 110.dp.toPx() })))
            Box(Modifier.offset { IntOffset((point.x - halfW).roundToInt(), (point.y - halfH).roundToInt()) }.size(localWidth, localHeight)
                .clip(RoundedCornerShape(12.dp)).background(Color.Black).border(1.dp, Color.White.copy(.5f), RoundedCornerShape(12.dp))
                .pointerInput(w, h) { detectDragGestures { change, drag -> change.consume(); center = clamp((center ?: point) + drag) } }) {
                if (localProfile.avatarMode == "custom") CallFramedImage(imageModel(localProfile.avatarAssetPath), localProfile.avatarFraming.copy(fillMode = "black"), Modifier.fillMaxSize())
                else Icon(Icons.Outlined.PersonOutline, text.text("我的头像"), Modifier.align(Alignment.Center).size(34.dp), tint = Color.White)
            }
        }
    }
    if (queue) PlaybackQueueSheet(playback) { queue = false }
    if (playlist) SimoChoiceDialog(text.text("加入播放列表"), { playlist = false }, detent = SimoSheetDetent.Large) {
        library.playlistGroups.filter { !it.isClips }.sortedBy { it.sortOrder }.forEach { group ->
            ChoiceRow(group.name) { current?.let { item -> scope.launch {
                try { repository.addWholeMedia(group.id, item.mediaRef); playlist = false }
                catch (e: Exception) { onError(e.message ?: e.toString()) }
            } } }
        }
    }
    if (favorites && work != null) SimoChoiceDialog(text.text("收藏"), { favorites = false }, detent = SimoSheetDetent.Large) {
        ChoiceRow(text.text("收藏"), selected = work.favorite) { scope.launch { try { repository.setFavorite(work.id, !work.favorite) } catch (e: Exception) { onError(e.message ?: e.toString()) } } }
        library.favoriteGroups.forEach { group ->
            val selected = library.favoriteMembership[work.id]?.contains(group.id) == true
            ChoiceRow(group.name, selected) { scope.launch { try {
                val ids = library.favoriteMembership[work.id].orEmpty().toMutableSet()
                if (selected) ids.remove(group.id) else ids.add(group.id)
                repository.setFavoriteMembership(work.id, ids)
            } catch (e: Exception) { onError(e.message ?: e.toString()) } } }
        }
    }
    if (style) SimoChoiceDialog(text.text("通话字幕样式"), { style = false }, detent = SimoSheetDetent.Large) {
        SubtitleStylePanel(library.settings, call = true, ::set)
        SimoPillButton(text.text("完成"), { style = false })
    }
}

@Composable
fun CallFramedImage(model: Any?, framing: CallFraming, modifier: Modifier, defaultScale: ContentScale = ContentScale.Fit,
    onFramingChange: ((CallFraming) -> Unit)? = null) {
    val latest by rememberUpdatedState(framing)
    val change by rememberUpdatedState(onFramingChange)
    BoxWithConstraints(modifier.clip(RoundedCornerShape(0.dp)).background(Color.Black), contentAlignment = Alignment.Center) {
        if (framing.fillMode == "blur" && model != null) ObscuredArtwork(model, Modifier.fillMaxSize(), ContentScale.Crop)
        val density = LocalDensity.current
        val width = with(density) { maxWidth.toPx() }; val height = with(density) { maxHeight.toPx() }
        val scale = when (framing.contentMode) { "fill" -> ContentScale.Crop; "fit" -> ContentScale.Fit; else -> defaultScale }
        val gestures = if (onFramingChange == null) Modifier else Modifier.pointerInput(model, width, height) {
            detectTransformGestures { _, pan, zoom, _ -> change?.invoke(latest.copy(
                zoom = (latest.zoom * zoom).coerceIn(.25, 5.0), offsetX = (latest.offsetX + pan.x / width * 2).coerceIn(-1.0, 1.0), offsetY = (latest.offsetY + pan.y / height * 2).coerceIn(-1.0, 1.0))) }
        }
        if (model != null) {
            if (defaultScale == ContentScale.Crop && framing.spatialEffectEnabled == true)
                SpatialArtwork(model, framing, Modifier.fillMaxSize().then(gestures), fill = scale == ContentScale.Crop)
            else AsyncImage(model, null, Modifier.fillMaxSize().then(gestures).graphicsLayer {
                scaleX = framing.zoom.toFloat(); scaleY = framing.zoom.toFloat()
                translationX = (framing.offsetX * width / 2).toFloat(); translationY = (framing.offsetY * height / 2).toFloat()
            }, contentScale = scale)
        }
    }
}

@Composable
private fun CallButton(icon: ImageVector, label: String, compact: Boolean, enabled: Boolean, modifier: Modifier = Modifier,
    destructive: Boolean = false, action: () -> Unit) {
    Column(modifier.graphicsLayer { alpha = if (enabled) 1f else .5f }.clickable(enabled = enabled, onClick = action),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(if (compact) 5.dp else 9.dp)) {
        Box(Modifier.size(if (compact) 48.dp else 60.dp).background(if (destructive) Color(0xFFFF3B30) else Color(0x663A3A3C), CircleShape)
            .border(.5.dp, Color.White.copy(.14f), CircleShape), contentAlignment = Alignment.Center) {
            Icon(icon, label, Modifier.size(if (compact) 22.dp else 26.dp), tint = Color.White)
        }
        SimoControlText(label, color = Color.White, style = SimoTheme.typography.caption, textAlign = TextAlign.Center, maxLines = 2)
    }
}

@Composable
private fun CallUtility(icon: ImageVector, label: String, modifier: Modifier = Modifier, action: () -> Unit) {
    Box(modifier.sizeIn(minWidth = 44.dp, minHeight = 44.dp).clickable(role = Role.Button, onClick = action), contentAlignment = Alignment.Center) {
        Icon(icon, label, Modifier.size(22.dp), tint = Color.White)
    }
}

@Composable
private fun CallOption(icon: ImageVector, label: String, modifier: Modifier = Modifier, enabled: Boolean = true,
    tint: Color = Color.White, action: () -> Unit) {
    val expands = SimoDynamicType.isAccessibility
    Column(modifier.heightIn(min = 44.dp).graphicsLayer { alpha = if (enabled) 1f else .4f }
        .clickable(enabled = enabled, role = Role.Button, onClick = action), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically)) {
        Icon(icon, null, Modifier.size(18.dp), tint = tint)
        SimoControlText(label, color = tint, style = if (expands) SimoTheme.typography.caption else SimoTheme.typography.caption2,
            maxLines = if (expands) 2 else 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
    }
}

/** Port of CallOverlayLayout: fixed controls are measured before the bounded subtitle reader. */
@Composable
private fun CallOverlay(middle: Boolean, wide: Boolean, modifier: Modifier,
    header: @Composable () -> Unit, subtitle: @Composable () -> Unit, controls: @Composable () -> Unit,
    hangup: @Composable () -> Unit, utilities: @Composable () -> Unit) {
    Layout(content = { Box { header() }; Box { subtitle() }; Box { controls() }; Box { hangup() }; Box { utilities() } }, modifier = modifier) { children, constraints ->
        val w = constraints.maxWidth; val h = constraints.maxHeight
        fun px(v: Int) = v.dp.roundToPx()
        fun measure(i: Int, width: Int, maxHeight: Int = h) = children[i].measure(Constraints(maxWidth = width.coerceAtLeast(0), minWidth = width.coerceAtLeast(0), maxHeight = maxHeight.coerceAtLeast(0)))
        val full = (w - px(if (wide) 36 else 44)).coerceAtLeast(0)
        val col = if (wide) ((full - px(16)) / 2).coerceAtLeast(0) else full
        val c = measure(2, col); val e = measure(3, col); val u = measure(4, full)
        val positions = Array(5) { IntOffset.Zero }
        val head: androidx.compose.ui.layout.Placeable
        val sub: androidx.compose.ui.layout.Placeable
        if (!wide) {
            val fixed = c.height + e.height + u.height
            val bottom = minOf(px(24), (h - fixed).coerceAtLeast(0))
            val gap = minOf(px(16), ((h - fixed - bottom) / 3).coerceAtLeast(0))
            val budget = (h - fixed - bottom - 3 * gap - px(8)).coerceAtLeast(0)
            head = measure(0, w, budget); sub = measure(1, full, budget - head.height)
            var y = h - bottom - fixed - sub.height - 3 * gap
            val heights = listOf(head.height, sub.height, c.height, e.height, u.height)
            for (i in if (middle) listOf(1, 2, 3, 4) else listOf(2, 3, 1, 4)) { positions[i] = IntOffset(px(22), y); y += heights[i] + gap }
        } else {
            val top = (h - px(20) - u.height - px(6)).coerceAtLeast(0)
            positions[4] = IntOffset(px(18), h - px(20) - u.height)
            val right = px(18) + col + px(16)
            if (middle) {
                sub = measure(1, col, top - c.height - e.height - px(16)); head = measure(0, col, top)
                val y = ((top - sub.height - c.height - e.height - px(16)) / 2).coerceAtLeast(0)
                positions[0] = IntOffset(px(18), 0); positions[1] = IntOffset(right, y)
                positions[2] = IntOffset(right, y + sub.height + px(8)); positions[3] = IntOffset(right, y + sub.height + c.height + px(16))
            } else {
                head = measure(0, col, top)
                sub = measure(1, minOf(px(660), full), top - maxOf(head.height, c.height + e.height + px(8)) - px(6))
                val upper = (top - sub.height - px(6)).coerceAtLeast(0)
                val y = ((upper - c.height - e.height - px(8)) / 2).coerceAtLeast(0)
                positions[0] = IntOffset(px(18), 0); positions[1] = IntOffset((w - sub.width) / 2, upper + px(6))
                positions[2] = IntOffset(right, y); positions[3] = IntOffset(right, y + c.height + px(8))
            }
        }
        layout(w, h) { listOf(head, sub, c, e, u).forEachIndexed { i, placeable -> placeable.place(positions[i]) } }
    }
}
