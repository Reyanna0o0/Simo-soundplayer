@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package io.github.reyanna.simo.ui.screens

import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.foundation.combinedClickable
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.background
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import io.github.reyanna.simo.data.*
import io.github.reyanna.simo.ui.LocalStrings
import io.github.reyanna.simo.ui.MediaSelectionSession
import io.github.reyanna.simo.ui.components.*
import io.github.reyanna.simo.ui.theme.SimoTheme
import kotlinx.coroutines.*
import java.io.File
import java.util.UUID

private enum class ProfileImageTarget { AVATAR, BACKGROUND }

/** A metadata editor owns this state until its metadata and profile commit together. */
@Stable
class CallProfileEditorState internal constructor() {
    internal val profileState = mutableStateOf<CallProfile?>(null)
    var profile: CallProfile? by profileState
        internal set
    private var savingValue by mutableStateOf(false)
    internal var cleanupAfterSave: (() -> Unit)? = null
    var saving: Boolean
        get() = savingValue
        set(value) { savingValue = value; if (!value) { cleanupAfterSave?.invoke(); cleanupAfterSave = null } }
    internal val copyingState = mutableStateOf(false)
    internal var copying by copyingState
    internal var selecting by mutableStateOf(false)
    internal var loadError by mutableStateOf<String?>(null)
    internal val staged = mutableSetOf<String>()
    internal val retained = mutableSetOf<String>()
    val canSave: Boolean get() = profile?.let {
        !saving && !copying && !selecting && loadError == null &&
            (it.avatarMode != "custom" || it.avatarAssetPath != null) &&
            (it.backgroundMode != "custom" || it.backgroundAssetPath != null)
    } == true
    fun markCommitted() {
        listOfNotNull(profile?.avatarAssetPath, profile?.backgroundAssetPath).forEach { path ->
            retained += path; retained += path.substringBeforeLast('.') + ".source.jpg"
        }
    }
}

@Composable
fun rememberCallProfileEditorState(key: Any): CallProfileEditorState = remember(key) { CallProfileEditorState() }

@Composable
fun CallProfileScreen(repository: SimoRepository, owner: ProfileOwner, onBack: () -> Unit, onError: (String) -> Unit,
    imageModel: (String?) -> Any?, chooseImage: ((String) -> Unit) -> Unit) {
    val state = rememberCallProfileEditorState(owner)
    CallProfileEditor(repository, owner, state, onBack, onError, imageModel, embedded = false)
}

@Composable
fun CallProfileFields(repository: SimoRepository, owner: ProfileOwner, state: CallProfileEditorState,
    onError: (String) -> Unit, imageModel: (String?) -> Any?, workDraft: WorkRecord? = null,
    creatorDraft: CreatorRecord? = null, sourceWorkIds: List<Long>? = null, compactImageActions: Boolean = false) {
    CallProfileEditor(repository, owner, state, {}, onError, imageModel, embedded = true,
        workDraft = workDraft, creatorDraft = creatorDraft, sourceWorkIds = sourceWorkIds, compactImageActions = compactImageActions)
}

@Composable
private fun CallProfileEditor(repository: SimoRepository, owner: ProfileOwner, state: CallProfileEditorState,
    onBack: () -> Unit, onError: (String) -> Unit, imageModel: (String?) -> Any?, embedded: Boolean,
    workDraft: WorkRecord? = null, creatorDraft: CreatorRecord? = null, sourceWorkIds: List<Long>? = null, compactImageActions: Boolean = false) {
    val text = LocalStrings.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var profile by state.profileState
    var creatorProfile by remember(owner) { mutableStateOf<CallProfile?>(null) }
    val saving = state.saving
    var copying by state.copyingState
    SimoSheetDismissGuard(enabled = !saving && !copying)
    var target by remember { mutableStateOf(ProfileImageTarget.AVATAR) }
    val selectionSession = remember(owner) { MediaSelectionSession<ProfileImageTarget>() }
    var activeRequest by remember(owner) { mutableStateOf<MediaSelectionSession.Request<ProfileImageTarget>?>(null) }
    var selectingWork by remember(owner) { mutableStateOf(false) }
    var copyJob by remember(owner) { mutableStateOf<Job?>(null) }
    var imageActions by remember(owner) { mutableStateOf<ProfileImageTarget?>(null) }
    var modePicker by remember(owner) { mutableStateOf<String?>(null) }
    var framingTarget by remember(owner) { mutableStateOf<ProfileImageTarget?>(null) }
    val library by repository.state.collectAsState()
    val work = workDraft ?: library.works.firstOrNull { owner.kind == "work" && it.id == owner.id }
    val creator = creatorDraft ?: library.creators.firstOrNull { it.id == if (owner.kind == "creator") owner.id else work?.creatorId }
    val staged = state.staged
    val retained = state.retained
    val disposed = remember(owner) { java.util.concurrent.atomic.AtomicBoolean(false) }
    fun cleanupStaged() { for (path in staged - retained) runCatching { repository.ownedAsset(path).delete() } }
    fun applySelection(path: String, requested: ProfileImageTarget, video: Boolean) {
        staged += path
        // Call framing owns the crop: keep the full image, independently of library avatars.
        profile = if (requested == ProfileImageTarget.AVATAR) profile?.copy(avatarMode = "custom", avatarAssetPath = path, avatarFraming = CallFraming())
            else profile?.copy(backgroundMode = "custom", backgroundKind = if (video) "video" else "image", backgroundAssetPath = path, backgroundFraming = CallFraming())
    }
    LaunchedEffect(owner, state) {
        if (profile == null) try {
            profile = if (owner.id == 0L && owner.kind == "creator") CallProfile(backgroundMode = "none") else repository.callProfile(owner)
            state.loadError = null
        } catch (e: Exception) { state.loadError = e.message ?: e.toString(); onError(state.loadError.orEmpty()) }
    }
    LaunchedEffect(owner, creator?.id) {
        creatorProfile = if (owner.kind == "work" && work?.libraryKind == LibraryKind.PERSONAL && creator != null)
            try { repository.callProfile(ProfileOwner("creator", creator.id)) } catch (e: Exception) { onError(e.message ?: e.toString()); null }
        else null
    }
    DisposableEffect(owner) {
        onDispose { disposed.set(true); selectionSession.cancel(); copyJob?.cancel(); if (!state.saving) cleanupStaged() else state.cleanupAfterSave = ::cleanupStaged }
    }
    fun receive(uri: Uri?) {
        val request = activeRequest
        if (uri == null || request == null || !selectionSession.isCurrent(request)) {
            selectionSession.cancel(request); if (activeRequest?.id == request?.id) activeRequest = null
            return
        }
        copying = true
        copyJob = scope.launch {
            var relative: String? = null
            try {
                val video = request.target != ProfileImageTarget.AVATAR && isProfileVideo(context, uri)
                relative = copyProfileMedia(context, repository, uri, video)
                ensureActive()
                if (selectionSession.complete(request) == null) { repository.ownedAsset(relative).delete(); return@launch }
                activeRequest = null
                applySelection(relative, request.target, video)
            } catch (e: CancellationException) { relative?.let { repository.ownedAsset(it).delete() }; throw e }
            catch (e: Exception) { onError(text.text(e.message ?: e.toString())) }
            finally { selectionSession.cancel(request); if (activeRequest?.id == request.id) activeRequest = null; copying = false; copyJob = null }
        }
    }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument(), ::receive)
    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia(), ::receive)
    fun select(next: ProfileImageTarget, photos: Boolean) { if (!saving && !copying && !selectingWork) {
        val request = selectionSession.begin(next) ?: return; activeRequest = request; target = next
        if (photos) photoPicker.launch(androidx.activity.result.PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        else filePicker.launch(if (next == ProfileImageTarget.AVATAR) arrayOf("image/*") else arrayOf("image/*", "video/*"))
    } }
    fun selectWork(next: ProfileImageTarget) { if (!saving && !copying && activeRequest == null) { target = next; selectingWork = true } }
    fun cancelCopy() { selectionSession.cancel(); activeRequest = null; copyJob?.cancel(); copying = false }
    fun save() {
        val draft = profile ?: return
        if (saving || copying) return
        state.saving = true
        scope.launch { try {
            withContext(NonCancellable) {
                repository.saveCallProfile(owner, if (owner.kind == "localUser") draft.copy(avatarFraming = draft.avatarFraming.copy(fillMode = "black")) else draft)
                state.markCommitted()
            }
            onBack()
        } catch (e: Exception) { onError(e.message ?: e.toString()) } finally { state.saving = false; if (disposed.get()) cleanupStaged() } }
    }
    BackHandler(saving || copying) { if (!saving) cancelCopy() }
    val draft = profile
    val inheritsWorkCover = work?.libraryKind == LibraryKind.COLLECTION
    val workCover = repository.callOriginalImagePath(work?.coverAssetPath) ?: work?.coverPath
    val parentAvatar = when (creatorProfile?.avatarMode) { "none" -> null; "custom" -> creatorProfile?.avatarAssetPath; else -> creator?.avatarAssetPath }
    val inheritedAvatar = if (inheritsWorkCover) workCover else if (owner.kind == "creator") creator?.avatarAssetPath else parentAvatar
    val avatar = when (draft?.avatarMode) { "custom" -> draft.avatarAssetPath; "inherit" -> inheritedAvatar; else -> null }
    val avatarFrame = if (owner.kind == "work" && !inheritsWorkCover && draft?.avatarMode == "inherit") creatorProfile?.avatarFraming ?: CallFraming() else draft?.avatarFraming ?: CallFraming()
    val inheritedBackground = if (inheritsWorkCover) workCover else when (creatorProfile?.backgroundMode) { "custom" -> creatorProfile?.backgroundAssetPath; "avatar" -> parentAvatar; else -> null }
    val background = when (draft?.backgroundMode) { "custom" -> draft.backgroundAssetPath; "inherit" -> inheritedBackground; "avatar" -> avatar; else -> null }
    val backgroundKind = when (draft?.backgroundMode) { "custom" -> draft.backgroundKind; "inherit" -> if (inheritsWorkCover || creatorProfile?.backgroundMode == "avatar") "image" else creatorProfile?.backgroundKind ?: "image"; else -> "image" }
    val backgroundFrame = if (draft?.backgroundMode == "inherit" && !inheritsWorkCover) creatorProfile?.backgroundFraming ?: CallFraming() else draft?.backgroundFraming ?: CallFraming()
    val canAdjustAvatar = avatar != null && !(owner.kind == "work" && !inheritsWorkCover && draft?.avatarMode == "inherit")
    val canAdjustBackground = background != null && (draft?.backgroundMode != "inherit" || inheritsWorkCover)
    val avatarChoices = buildList {
        if (owner.kind != "localUser") add("inherit" to text.text(if (inheritsWorkCover) "沿用作品封面" else if (owner.kind == "work") "沿用作者头像" else "沿用已有头像"))
        add("custom" to text.text("自选图片")); add("none" to text.text("无头像"))
    }
    val backgroundChoices = buildList {
        if (owner.kind == "work") add("inherit" to text.text(if (inheritsWorkCover) "沿用作品封面" else "沿用作者背景"))
        add("none" to text.text("无背景（黑底）")); if (owner.kind == "creator") add("avatar" to text.text("使用头像")); add("custom" to text.text("自选图片或视频"))
    }
    SideEffect { state.selecting = activeRequest != null || selectingWork || framingTarget != null }
    val canSave = state.canSave
    val fields: @Composable () -> Unit = {
                if (state.loadError != null) SimoText(state.loadError.orEmpty(), color = Color(0xFFC63535))
                else if (draft == null) SimoText(text.text("正在读取图片…")) else {
                    if (owner.kind == "work") {
                        SimoSectionLabel(text.text("通话角色"))
                        SimoGroupedCard { SimoField(draft.roleName, { if (!saving) profile = draft.copy(roleName = it) }, text.text("角色名（选填）"), Modifier.padding(12.dp)) }
                    }
                    SimoSectionLabel(text.text(if (owner.kind == "localUser") "我的头像" else "通话头像"))
                    SimoGroupedCard {
                        if (owner.kind != "localUser") SimoActionRow(text.text("显示头像"), subtitle = avatarChoices.firstOrNull { it.first == draft.avatarMode }?.second, onClick = { if (!saving && !copying) modePicker = "avatar" })
                        if (draft.avatarMode != "none" || owner.kind == "localUser") {
                            if (avatar != null || draft.avatarMode == "custom" || owner.kind == "localUser" || compactImageActions) Box(Modifier.fillMaxWidth().padding(vertical = 8.dp).testTag("callAvatarPreview").combinedClickable(enabled = compactImageActions && !saving && !copying, onClick = { imageActions = ProfileImageTarget.AVATAR }, onLongClick = { imageActions = ProfileImageTarget.AVATAR }), contentAlignment = androidx.compose.ui.Alignment.Center) {
                                CallAppearancePreview(imageModel(avatar), "image", avatarFrame,
                                    if (owner.kind == "localUser") CallPreviewKind.Local else CallPreviewKind.Avatar,
                                    Modifier.width(if (owner.kind == "localUser") 150.dp else 160.dp), active = framingTarget == null, allowsBlur = owner.kind != "localUser")
                            }
                            if (!compactImageActions && (draft.avatarMode == "custom" || owner.kind == "localUser")) {
                                SimoActionRow(text.text("从照片选择图片"), onClick = { select(ProfileImageTarget.AVATAR, true) })
                                SimoActionRow(text.text("从文件选择图片"), onClick = { select(ProfileImageTarget.AVATAR, false) })
                                SimoActionRow(text.text("从作品内选择"), onClick = { selectWork(ProfileImageTarget.AVATAR) })
                            }
                            if (!compactImageActions && canAdjustAvatar) SimoActionRow(text.text("放大预览与调整"), onClick = { if (!saving && !copying) framingTarget = ProfileImageTarget.AVATAR })
                        }
                        if (owner.kind == "localUser" && draft.avatarMode != "none") SimoActionRow(text.text("移除显示图片"), onClick = { if (!saving && !copying) profile = draft.copy(avatarMode = "none") })
                    }
                    SimoText(text.text(if (compactImageActions) "长按头像选择图片或调整裁剪；取景只影响通话显示。" else if (owner.kind == "localUser") "按通话中的头像小窗比例预览；可缩小图片并保留黑边。" else "取景只影响通话显示，不改写作者头像或作品封面。"), Modifier.padding(horizontal = 16.dp), style = SimoTheme.typography.footnote, color = SimoTheme.colors.secondary)
                    if (owner.kind != "localUser") {
                        SimoSectionLabel(text.text("通话背景"))
                        SimoGroupedCard {
                            SimoActionRow(text.text("背景"), subtitle = backgroundChoices.firstOrNull { it.first == draft.backgroundMode }?.second, onClick = { if (!saving && !copying) modePicker = "background" })
                            if (draft.backgroundMode != "none") {
                                if (background != null || draft.backgroundMode == "custom" || compactImageActions) Box(Modifier.fillMaxWidth().padding(vertical = 8.dp).testTag("callBackgroundPreview").combinedClickable(enabled = compactImageActions && !saving && !copying, onClick = { imageActions = ProfileImageTarget.BACKGROUND }, onLongClick = { imageActions = ProfileImageTarget.BACKGROUND }), contentAlignment = androidx.compose.ui.Alignment.Center) {
                                    CallAppearancePreview(imageModel(background), backgroundKind, backgroundFrame, CallPreviewKind.Background, Modifier.width(170.dp), active = framingTarget == null)
                                }
                                if (!compactImageActions && draft.backgroundMode == "custom") {
                                    SimoActionRow(text.text("从照片选择背景图片"), onClick = { select(ProfileImageTarget.BACKGROUND, true) })
                                    SimoActionRow(text.text("从文件选择图片或视频"), onClick = { select(ProfileImageTarget.BACKGROUND, false) })
                                    SimoActionRow(text.text("从作品内选择"), onClick = { selectWork(ProfileImageTarget.BACKGROUND) })
                                }
                                if (!compactImageActions && canAdjustBackground) {
                                    if (backgroundKind == "image") {
                                        SimoActionRow(text.text("空间效果 · 增强"), trailing = { SimoSwitch(draft.backgroundFraming.spatialEffectEnabled == true, { if (!saving && !copying) profile = draft.copy(backgroundFraming = draft.backgroundFraming.copy(spatialEffectEnabled = it)) }) })
                                        SimoText(text.text("轻晃手机查看图片层次。首次在本机生成，略微放大后保留边缘过渡；关闭恢复原取景。"), Modifier.padding(16.dp), style = SimoTheme.typography.footnote, color = SimoTheme.colors.secondary)
                                    }
                                    SimoActionRow(text.text("放大预览与调整背景"), onClick = { if (!saving && !copying) framingTarget = ProfileImageTarget.BACKGROUND })
                                }
                            }
                            if (owner.kind == "work") SimoActionRow(text.text("优先使用作品视频画面"), trailing = { SimoSwitch(draft.prefersWorkVideo, { if (!saving && !copying) profile = draft.copy(prefersWorkVideo = it) }) })
                        }
                        SimoText(text.text(if (compactImageActions) "长按背景选择图片或视频、调整裁剪与空间效果。视频仅静音循环显示。" else "视频背景仅静音循环显示。头像与背景分别保存取景；无背景显示黑底，不沿用其他图片。"), Modifier.padding(horizontal = 16.dp), style = SimoTheme.typography.footnote, color = SimoTheme.colors.secondary)
                    }
                    if (copying) { SimoText(text.text("正在复制显示文件…"), style = SimoTheme.typography.footnote, color = SimoTheme.colors.secondary); SimoPillButton(text.text("取消"), ::cancelCopy) }
                }
    }
    if (embedded) Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) { fields() }
    else SimoPage {
        Column(Modifier.fillMaxSize()) {
            CallEditorNavigation(text.text(if (owner.kind == "localUser") "我的头像" else "通话显示"), text.text(if (saving) "正在保存…" else "保存"),
                enabled = canSave, onCancel = onBack, onConfirm = ::save, cancelEnabled = !saving && !copying)
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { fields() }
        }
    }
    imageActions?.let { target -> SimoChoiceDialog(text.text("图片操作"), { imageActions = null }) {
        ChoiceRow(text.text("从照片选择")) { imageActions = null; select(target,true) }
        ChoiceRow(text.text(if (target == ProfileImageTarget.AVATAR) "从文件选择图片" else "从文件选择图片或视频")) { imageActions = null; select(target,false) }
        ChoiceRow(text.text("从作品内选择")) { imageActions = null; selectWork(target) }
        if (if (target == ProfileImageTarget.AVATAR) canAdjustAvatar else canAdjustBackground) ChoiceRow(text.text("调整裁剪")) { imageActions = null; framingTarget = target }
    } }
    if (modePicker != null && draft != null) SimoChoiceDialog(text.text(if (modePicker == "avatar") "显示头像" else "背景"), { modePicker = null }) {
        val isAvatar = modePicker == "avatar"
        (if (isAvatar) avatarChoices else backgroundChoices).forEach { (key, title) ->
            ChoiceRow(title, selected = key == if (isAvatar) draft.avatarMode else draft.backgroundMode) {
                profile = if (isAvatar) draft.copy(avatarMode = key) else draft.copy(backgroundMode = key)
                modePicker = null
            }
        }
    }
    if (selectingWork) SimoSheet(onDismiss = { selectingWork = false }, detent = SimoSheetDetent.Large, showHandle = false) {
        WorkMediaPickerScreen(repository, library,
            workIds = sourceWorkIds ?: when(owner.kind) { "work" -> listOf(owner.id); "creator" -> library.works.filter { it.creatorId == owner.id }.map { it.id }; else -> null },
            allowsVideo = target != ProfileImageTarget.AVATAR,
            onSelect = { path, video -> applySelection(path, target, video); selectingWork = false },
            onDismiss = { selectingWork = false }, onError = onError)
    }
    val framingSelection = framingTarget
    if (framingSelection != null && draft != null) SimoSheet(onDismiss = { framingTarget = null }, detent = SimoSheetDetent.Fullscreen, showHandle = false) {
        val isAvatar = framingSelection == ProfileImageTarget.AVATAR
        CallFramingEditor(text.text(if (isAvatar) "头像取景" else "背景取景"), imageModel(if (isAvatar) avatar else background),
            if (isAvatar) "image" else backgroundKind, if (isAvatar) draft.avatarFraming else draft.backgroundFraming,
            if (!isAvatar) CallPreviewKind.Background else if (owner.kind == "localUser") CallPreviewKind.Local else CallPreviewKind.Avatar,
            owner.kind != "localUser", onCancel = { framingTarget = null }, onUse = {
                profile = if (isAvatar) draft.copy(avatarFraming = it) else draft.copy(backgroundFraming = it)
                framingTarget = null
            })
    }
}

private fun isProfileVideo(context: android.content.Context, uri: Uri): Boolean {
    val type = context.contentResolver.getType(uri)
    if (type?.startsWith("video/") == true) return true
    if (type?.startsWith("image/") == true) return false
    val name = context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }.orEmpty()
    return name.substringAfterLast('.', "").lowercase() in io.github.reyanna.simo.core.MediaClassification.videoTypes
}

@Composable
fun CallBackgroundVideo(model: Any?, framing: CallFraming, playing: Boolean, modifier: Modifier, pip: Boolean = false) {
    val context = LocalContext.current
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val uri = when (model) { is File -> Uri.fromFile(model).toString(); else -> model?.toString() }
    val player = remember(uri) { ExoPlayer.Builder(context).build().apply { volume = 0f; repeatMode = Player.REPEAT_MODE_ONE; uri?.let { setMediaItem(MediaItem.fromUri(it)); prepare() } } }
    LaunchedEffect(playing, lifecycle, pip) { player.playWhenReady = playing && lifecycle.isAtLeast(if (pip) Lifecycle.State.STARTED else Lifecycle.State.RESUMED) }
    DisposableEffect(player) { onDispose { player.release() } }
    BoxWithConstraints(modifier.clipToBounds().background(Color.Black)) {
        val density = LocalDensity.current
        val width = with(density) { maxWidth.toPx() }; val height = with(density) { maxHeight.toPx() }
        AndroidView(factory = { PlayerView(it).apply { useController = false; this.player = player } }, update = {
            it.player = player; it.resizeMode = if (framing.contentMode == "fit") AspectRatioFrameLayout.RESIZE_MODE_FIT else AspectRatioFrameLayout.RESIZE_MODE_ZOOM
        }, modifier = Modifier.fillMaxSize().graphicsLayer { scaleX = framing.zoom.toFloat(); scaleY = framing.zoom.toFloat(); translationX = (framing.offsetX * width / 2).toFloat(); translationY = (framing.offsetY * height / 2).toFloat() }, onRelease = { it.player = null })
    }
}

internal suspend fun copyProfileMedia(context: android.content.Context, repository: SimoRepository, uri: Uri, video: Boolean): String {
    val limit = if (video) 512L * 1024 * 1024 else 50L * 1024 * 1024
    val relative = "CallMedia/${UUID.randomUUID()}${if (video) ".video" else ".image"}"
    val destination = repository.ownedAsset(relative)
    try {
        return withContext(Dispatchers.IO) {
        val parent = destination.parentFile!!; check(parent.mkdirs() || parent.isDirectory)
        require(parent.usableSpace > 64L * 1024 * 1024) { "存储空间不足。" }
        val input = context.contentResolver.openInputStream(uri) ?: error("无法读取所选媒体。")
        input.use { source -> destination.outputStream().use { output ->
            val bytes = ByteArray(128 * 1024); var total = 0L
            while (true) {
                currentCoroutineContext().ensureActive()
                val count = source.read(bytes); if (count < 0) break
                total += count; require(total <= limit) { if (video) "背景视频不能超过 512 MB。" else "图片不能超过 50 MB。" }
                require(parent.usableSpace > count + 32L * 1024 * 1024) { "存储空间不足。" }
                output.write(bytes, 0, count)
            }
        } }
        if (video) {
            val reader = MediaMetadataRetriever()
            try { reader.setDataSource(destination.path); require(reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) == "yes") { "所选文件没有视频画面。" } }
            finally { reader.release() }
        } else {
            val info = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeFile(destination.path, info)
            require(info.outWidth > 0 && info.outHeight > 0) { "无法读取所选图片。" }
        }
        relative
        }
    } catch (e: Throwable) { withContext(NonCancellable + Dispatchers.IO) { destination.delete() }; throw e }
}
