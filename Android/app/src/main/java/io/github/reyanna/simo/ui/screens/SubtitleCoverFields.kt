package io.github.reyanna.simo.ui.screens

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import io.github.reyanna.simo.data.*
import io.github.reyanna.simo.ui.LocalStrings
import io.github.reyanna.simo.ui.components.*
import io.github.reyanna.simo.ui.theme.SimoTheme
import kotlinx.coroutines.*
import java.io.File
import kotlin.math.roundToInt

@Stable
class SubtitleCoverEditorState {
    var profile by mutableStateOf<SubtitleCoverProfile?>(null)
    var busy by mutableStateOf(false)
    var selecting by mutableStateOf(false)
    private var savingValue by mutableStateOf(false)
    internal var cleanupAfterSave: (() -> Unit)? = null
    var saving: Boolean
        get() = savingValue
        set(value) { savingValue = value; if (!value) { cleanupAfterSave?.invoke(); cleanupAfterSave = null } }
    var loadError by mutableStateOf<String?>(null)
    internal val staged = mutableSetOf<String>()
    internal val retained = mutableSetOf<String>()
    val canSave get() = profile?.let { !busy && !selecting && !saving && loadError == null && (it.mode != "custom" || it.assetPath != null) } == true
    fun markCommitted() { profile?.assetPath?.let { retained += it; retained += it.substringBeforeLast('.') + ".source.jpg" } }
}
private data class SubtitleCropRequest(val path: String, val follows: Boolean, val crop: SubtitleCoverCrop?)

@Composable
fun SubtitleCoverFields(repository: SimoRepository, work: WorkRecord, state: SubtitleCoverEditorState,
    imageModel: (String?) -> Any?, onError: (String) -> Unit) {
    val t = LocalStrings.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val library by repository.state.collectAsState()
    val creator = library.creators.firstOrNull { it.id == work.creatorId }
    val mainPath = if (work.libraryKind == LibraryKind.PERSONAL) creator?.effectiveCoverAssetPath ?: creator?.avatarAssetPath else work.coverAssetPath ?: work.coverPath
    var menu by remember(work.id) { mutableStateOf(false) }
    var modePicker by remember(work.id) { mutableStateOf(false) }
    var workPicker by remember(work.id) { mutableStateOf(false) }
    var crop by remember(work.id) { mutableStateOf<SubtitleCropRequest?>(null) }
    var copyJob by remember(work.id) { mutableStateOf<Job?>(null) }
    val disposed = remember(work.id) { java.util.concurrent.atomic.AtomicBoolean(false) }
    fun remove(path: String) { runCatching { repository.ownedAsset(path).delete() }; runCatching { repository.ownedAsset(path.substringBeforeLast('.') + ".source.jpg").delete() } }
    fun clean() { (state.staged - state.retained).forEach(::remove) }
    LaunchedEffect(work.id) { if (state.profile == null) try { state.profile = repository.subtitleCover(work.id) } catch (e: Exception) { state.loadError = e.message; onError(e.message.orEmpty()) } }
    DisposableEffect(work.id) { onDispose { disposed.set(true); copyJob?.cancel(); if (!state.saving) clean() else state.cleanupAfterSave = ::clean } }
    fun stage(path: String, follows: Boolean = false, framing: SubtitleCoverCrop? = null) {
        state.staged += path
        if (disposed.get()) remove(path) else crop = SubtitleCropRequest(path,follows,framing)
    }
    fun receive(uri: Uri?) {
        state.selecting = false
        if (uri == null) return
        state.busy = true
        copyJob = scope.launch { var path: String? = null
            try { path = copyProfileMedia(context,repository,uri,false); ensureActive(); stage(path) }
            catch (e: CancellationException) { path?.let(::remove); throw e }
            catch (e: Exception) { onError(t.text(e.message.orEmpty())) }
            finally { state.busy = false }
        }
    }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument(),::receive)
    val photos = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia(),::receive)
    val profile = state.profile
    val inherited = if (profile?.inheritedCrop == null) mainPath else repository.callOriginalImagePath(mainPath)
    val model = rememberSubtitleCoverModel(repository,profile,imageModel(inherited))
    val enabled = !state.busy && !state.saving && !state.selecting
    SimoSectionLabel(t.text("全屏字幕封面"))
    if (profile != null) {
        SimoGroupedCard {
            SimoActionRow(t.text("显示封面"),subtitle = t.text(if (profile.mode == "inherit") "跟随作品主封面" else "自选图片"),onClick = { if (enabled) modePicker = true })
            Box(Modifier.fillMaxWidth().padding(vertical = 8.dp),contentAlignment = Alignment.Center) {
                MediaCover(model,Modifier.size(220.dp,165.dp).testTag("subtitleCoverPreview")
                    .combinedClickable(enabled = enabled,onClick = { menu = true },onLongClick = { menu = true }),contentScale = ContentScale.Fit)
            }
        }
        SimoText(t.text("长按封面选择图片或调整裁剪。跟随主封面时也可独立裁剪，不影响作品主封面。"),style = SimoTheme.typography.footnote,color = SimoTheme.colors.secondary)
    }
    if (state.busy) SimoText(t.text("正在读取封面…"))
    if (menu && profile != null) SimoChoiceDialog(t.text("封面操作"),{ menu = false }) {
        ChoiceRow(t.text("从照片选择")) { menu = false; state.selecting = true; photos.launch(androidx.activity.result.PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
        ChoiceRow(t.text("从文件选择")) { menu = false; state.selecting = true; files.launch(arrayOf("image/*")) }
        ChoiceRow(t.text("从作品内选择")) { menu = false; state.selecting = true; workPicker = true }
        val source = if (profile.mode == "inherit") mainPath else profile.assetPath
        if (source != null) ChoiceRow(t.text("调整裁剪")) {
            menu = false; state.busy = true
            copyJob = scope.launch { var path: String? = null
                try { path = copyWorkMedia(context,repository,WorkMediaCandidate("subtitle-recrop",work.id,"",null,false,coverPath = repository.callOriginalImagePath(source)))
                    ensureActive(); stage(path,profile.mode == "inherit",if (profile.mode == "inherit") profile.inheritedCrop else profile.customCrop)
                } catch (e: CancellationException) { path?.let(::remove); throw e }
                catch (e: Exception) { onError(t.text(e.message.orEmpty())) }
                finally { state.busy = false }
            }
        }
        if (profile.mode == "inherit" && profile.inheritedCrop != null) ChoiceRow(t.text("恢复默认裁剪")) { menu = false; state.profile = profile.copy(inheritedCrop = null) }
    }
    if (modePicker && profile != null) SimoChoiceDialog(t.text("显示封面"),{ modePicker = false }) {
        listOf("inherit" to "跟随作品主封面","custom" to "自选图片").forEach { (mode,label) -> ChoiceRow(t.text(label),profile.mode == mode) { state.profile = profile.copy(mode = mode); modePicker = false } }
    }
    if (workPicker) SimoSheet(onDismiss = { workPicker = false; state.selecting = false },detent = SimoSheetDetent.Large,showHandle = false) {
        WorkMediaPickerScreen(repository,library,listOf(work.id),false,onSelect = { path,_ -> stage(path); workPicker = false; state.selecting = false },onDismiss = { workPicker = false; state.selecting = false },onError = onError)
    }
    crop?.let { request -> SimoSheet(onDismiss = { remove(request.path); crop = null },detent = SimoSheetDetent.Fullscreen,showHandle = false) {
        ImageCropScreen(request.path,t.text("全屏字幕封面"),4f/3f,onConfirm = {},onCancel = { remove(request.path); crop = null },onError = onError,
            initialCrop = request.crop,onUseCrop = { path,framing ->
                val current = requireNotNull(state.profile)
                state.profile = if (request.follows) { remove(path); current.copy(inheritedCrop = framing) }
                    else { state.staged += path; current.copy(mode = "custom",assetPath = path,customCrop = framing) }
                remove(request.path); crop = null
            })
    } }
    SimoSheetDismissGuard(enabled = !state.busy && !state.selecting && crop == null && !state.saving)
}

/** The inherited crop is reapplied to the current main image, without writing another cover. */
@Composable
fun rememberSubtitleCoverModel(repository: SimoRepository, profile: SubtitleCoverProfile?, inherited: Any?): Any? {
    val context = LocalContext.current
    val model = if (profile?.mode == "custom") profile.assetPath?.let(repository::ownedAsset) else inherited
    val crop = profile?.inheritedCrop?.takeIf { profile.mode == "inherit" }
    var rendered by remember(model,crop) { mutableStateOf<Any?>(if (crop == null) model else null) }
    LaunchedEffect(model,crop) { if (model != null && crop != null) rendered = withContext(Dispatchers.IO) {
        runCatching {
            val uri = when(model) { is File -> Uri.fromFile(model); is Uri -> model; else -> model.toString().let { if (it.startsWith('/')) Uri.fromFile(File(it)) else Uri.parse(it) } }
            val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver,uri)) { decoder,info,_ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val scale = minOf(1f,2048f/maxOf(info.size.width,info.size.height))
                decoder.setTargetSize(maxOf(1,(info.size.width*scale).roundToInt()),maxOf(1,(info.size.height*scale).roundToInt()))
            }
            try { Bitmap.createBitmap(1024,768,Bitmap.Config.ARGB_8888).also { result ->
                Canvas(result).drawBitmap(bitmap,CropTransform(crop.zoom,crop.panX,crop.panY,crop.turns,4f/3f).matrix(bitmap.width,bitmap.height,1024f,768f),Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
            } } finally { bitmap.recycle() }
        }.getOrNull()
    } }
    return rendered
}
