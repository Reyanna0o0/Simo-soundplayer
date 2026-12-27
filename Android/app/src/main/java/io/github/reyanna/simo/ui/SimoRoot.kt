@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package io.github.reyanna.simo.ui

import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.media3.session.MediaController
import io.github.reyanna.simo.data.*
import io.github.reyanna.simo.catalog.*
import io.github.reyanna.simo.importing.*
import io.github.reyanna.simo.playback.*
import io.github.reyanna.simo.ui.components.*
import io.github.reyanna.simo.ui.screens.*
import io.github.reyanna.simo.ui.theme.*
import kotlinx.coroutines.*
import java.io.File
import java.util.UUID
import java.time.LocalDate

@Composable
fun SimoRoot(repository: SimoRepository, controller: MediaController?, pip: Boolean,
             connectionError: String?, onPip: () -> Unit, onSubtitlePip: (Int, Int) -> Unit = { _, _ -> onPip() }) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val rawLibrary by repository.state.collectAsState()
    val catalog=remember(repository) { CatalogController(context,repository,scope) }
    var catalogKey by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(rawLibrary.loading, rawLibrary.networkSources) { if (!rawLibrary.loading) catalog.load() }
    val metadata=catalog.data
    val link=rawLibrary.settings["catalog.link"]!="false"
    val (library,catalogItems)=remember(rawLibrary,metadata,link) {
        metadata.presentation(rawLibrary,link)
    }
    LaunchedEffect(rawLibrary.revision, metadata.indices) { catalog.computePlans(rawLibrary,metadata.indices) }
    val catalogRow=catalogItems.firstOrNull { it.key==catalogKey }
    val playback by PlaybackRuntime.state.collectAsState()
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val navigation = rememberSaveable(saver = SimoPageNavigation.Saver) { SimoPageNavigation() }
    var route by navigation
    val detailHistory = rememberSaveable(saver = SimoDetailHistory.Saver) { SimoDetailHistory() }
    val pageStates = rememberSaveableStateHolder()
    var selectedWork by rememberSaveable { mutableLongStateOf(0) }
    var selectedCreator by rememberSaveable { mutableLongStateOf(0) }
    var importKind by remember { mutableStateOf(LibraryKind.COLLECTION) }
    var appendWorkId by remember { mutableStateOf<Long?>(null) }
    var creatorReceiver by remember { mutableStateOf<((Long) -> Unit)?>(null) }
    var favoriteGroupRenaming by remember { mutableStateOf<FavoriteGroup?>(null) }
    var scriptTrackId by remember { mutableStateOf<Long?>(null) }
    var clipFromSubtitles by remember { mutableStateOf(false) }
    var sheet by remember { mutableStateOf<String?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    var pendingConfirmation by remember { mutableStateOf<Pair<String, () -> Unit>?>(null) }
    var busy by remember { mutableStateOf(false) }
    var imageReceiver by remember { mutableStateOf<((String) -> Unit)?>(null) }
    val imageSession = remember { MediaSelectionSession<(String) -> Unit>() }
    var imageRequest by remember { mutableStateOf<MediaSelectionSession.Request<(String) -> Unit>?>(null) }
    var imageCopy by remember { mutableStateOf<Job?>(null) }
    var workMediaVisible by remember { mutableStateOf(false) }
    var workMediaIds by remember { mutableStateOf<List<Long>?>(null) }
    var cropSource by remember { mutableStateOf<String?>(null) }
    var cropAspect by remember { mutableStateOf<Float?>(4f / 3f) }
    var imageReturnRoute by remember { mutableStateOf("root") }
    var showLaunch by remember { mutableStateOf(!PlaybackRuntime.coldLaunchConsumed) }
    var loadedCues by remember { mutableStateOf<List<SubtitleCue>>(emptyList()) }
    var cuesOccurrence by remember { mutableStateOf<String?>(null) }
    var cueLoading by remember { mutableStateOf(false) }
    var cueError by remember { mutableStateOf<String?>(null) }
    val cues = if (cuesOccurrence == playback.current?.occurrenceId) loadedCues else emptyList()
    var stats by remember { mutableStateOf<StatisticsSnapshot?>(null) }
    var trendStats by remember { mutableStateOf<StatisticsSnapshot?>(null) }
    var statisticsQuery by remember { mutableStateOf(StatisticsQuery()) }
    var mergeClipIds by remember { mutableStateOf<List<Long>>(emptyList()) }
    var exportEntryId by remember { mutableLongStateOf(0) }
    var reportPeriod by remember { mutableStateOf(ReportPeriod.Monthly) }
    var selectedAttachment by rememberSaveable { mutableLongStateOf(0) }
    var selectedCue by remember { mutableStateOf<SubtitleCue?>(null) }
    var clipStart by remember(playback.current?.occurrenceId) { mutableStateOf<Long?>(null) }
    var clipEnd by remember { mutableLongStateOf(0) }
    val work = library.works.firstOrNull { it.id == selectedWork }
    val flags = remember(catalog.plans) { catalog.plans.filter { it.flagged }.associate { it.workId to it.applicable } }
    LaunchedEffect(route, selectedWork, playback.current?.workId) {
        val candidate = if (route == "work") selectedWork else playback.current?.workId
        if (candidate != null && library.settings["catalog.root.$candidate"] != null) catalog.matchFiles(candidate)
    }
    val playingWork = library.works.firstOrNull { it.id == playback.current?.workId }
    val playingCover = if (playingWork?.libraryKind == LibraryKind.PERSONAL) library.creators.firstOrNull { it.id == playingWork.creatorId }?.avatarAssetPath else playingWork?.coverAssetPath ?: playingWork?.coverPath
    val language = library.settings["appInterfaceLanguage"] ?: "system"
    val strings = remember(language) { Localizer(context, language) }
    val palette = AppPalette.fromStored(library.settings["appAppearancePalette"])
    fun perform(block: suspend () -> Unit) { scope.launch { try { block() } catch (cancelled: CancellationException) { throw cancelled } catch (failure: Throwable) { problem = failure.localizedMessage ?: "操作未完成。" } } }
    fun setting(key: String, value: String) = perform {
        repository.setPreference(key, value)
        if (key == "hibiki.playback.speakerProtection") PlaybackRuntime.protection(value == "true")
    }
    fun imageModel(path: String?): Any? = path?.takeIf { it.isNotBlank() }?.let {
        if (it.startsWith("catalog://")) catalog.artwork(metadata.receipts?.verified?.get(it.removePrefix("catalog://")),library.settings)
        else if (it.startsWith('/') || it.contains("://")) it else repository.ownedAsset(it)
    }
    fun openDetail(target: String, workId: Long = selectedWork, creatorId: Long = selectedCreator, attachmentId: Long = selectedAttachment) {
        val current = DetailLocation(navigation.baseRoute, selectedWork, selectedCreator, selectedAttachment)
        val destination = DetailLocation(target, workId, creatorId, attachmentId)
        if (current == destination && navigation.overlays.isEmpty()) return
        detailHistory.push(current)
        selectedWork = workId; selectedCreator = creatorId; selectedAttachment = attachmentId
        route = target
    }
    fun backToParent() {
        if (navigation.overlays.isNotEmpty()) { navigation.dismiss(); return }
        if (route in setOf("call", "subtitles")) { route = "player"; return }
        val parent = detailHistory.pop()
        if (parent == null) route = "root" else {
            selectedWork = parent.workId; selectedCreator = parent.creatorId; selectedAttachment = parent.attachmentId
            route = parent.route
        }
    }
    var singleRelinkRef by remember { mutableStateOf<MediaRef?>(null) }
    fun openRelink() { route = if (library.works.firstOrNull { it.id == selectedWork }?.libraryKind == LibraryKind.PERSONAL) "personalRelink" else "relink" }
    var workLinks by remember(selectedWork) { mutableStateOf<List<WorkDirectLink>>(emptyList()) }
    LaunchedEffect(selectedWork, library.revision) {
        try { workLinks = if (selectedWork > 0) repository.workDirectLinks(selectedWork) else emptyList() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { problem = failure.localizedMessage }
    }
    fun openPlayer(refs: List<MediaRef>, index: Int = 0) = perform {
        check(controller != null && PlaybackRuntime.service != null) { "播放器正在准备，请稍后重试。" }
        val items = repository.queueItems(refs)
        if (items.isNotEmpty()) {
            val position = if (items[index].mediaRef is MediaRef.Track) items[index].savedPositionMs else repository.playbackPosition(items[index].mediaRef)
            PlaybackRuntime.play(items, index, ResumePolicy.resumePosition(position, items[index].durationMs)); openDetail("player")
        }
    }
    fun playWork(id: Long) { val tracks = library.tracks.filter { it.workId == id }; openPlayer(tracks.map { it.mediaRef }) }
    fun removeWork(record: WorkRecord, confirmed: Boolean = false) {
        val remove: () -> Unit = {
            perform {
                playback.queue.filter { it.workId == record.id }.forEach { PlaybackRuntime.removeOccurrence(it.occurrenceId) }
                repository.removeWork(record.id); detailHistory.clear(); route = "root"
            }
        }
        if (confirmed) remove() else pendingConfirmation = strings.text("移除作品") to remove
    }
    fun receivePickedImage(uri: Uri?) {
        val request = imageRequest
        if (uri == null) { imageSession.cancel(request); imageRequest = null; imageReceiver = null }
        else if (request != null && imageSession.isCurrent(request)) imageCopy = scope.launch {
            val name = "Images/${UUID.randomUUID()}.image"
            val target = repository.ownedAsset(name)
            var delivered = false
            try {
                withContext(Dispatchers.IO) {
                    target.parentFile?.mkdirs()
                    context.contentResolver.openInputStream(uri)?.use { input -> target.outputStream().use { output ->
                        val buffer = ByteArray(65536); var count = 0L
                        while (true) { ensureActive(); val n = input.read(buffer); if (n < 0) break
                            count += n; require(count <= 50L * 1024 * 1024 && target.parentFile!!.usableSpace > 128L * 1024 * 1024) { "图片过大或可用空间不足。" }; output.write(buffer, 0, n) }
                    } } ?: error("无法读取图片。")
                }
                ensureActive()
                if (imageSession.isCurrent(request)) { cropSource = name; delivered = true }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { if (imageSession.isCurrent(request)) { problem = failure.message; imageSession.cancel(request); imageRequest = null; imageReceiver = null } }
            finally { if (!delivered) withContext(NonCancellable + Dispatchers.IO) { target.delete() }; imageCopy = null }
        }
    }
    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument(), ::receivePickedImage)
    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia(), ::receivePickedImage)
    fun chooseImage(receiver: (String) -> Unit) {
        val request = imageSession.begin(receiver) ?: return
        imageRequest = request; imageReturnRoute = route; cropAspect = 4f / 3f; imageReceiver = receiver; imagePicker.launch(arrayOf("image/*"))
    }
    fun choosePhoto(receiver: (String) -> Unit) {
        val request = imageSession.begin(receiver) ?: return
        imageRequest = request; imageReturnRoute = route; cropAspect = 4f / 3f; imageReceiver = receiver
        photoPicker.launch(androidx.activity.result.PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
    }
    fun recropImage(path: String, receiver: (String) -> Unit) {
        val request = imageSession.begin(receiver) ?: return
        imageRequest = request; imageReturnRoute = route; cropAspect = 4f / 3f; imageReceiver = receiver
        imageCopy = scope.launch {
            var copy: String? = null
            try {
                copy = copyWorkMedia(context, repository, WorkMediaCandidate("recrop", selectedWork, "", null, false, coverPath = path))
                ensureActive()
                if (imageSession.isCurrent(request)) { cropSource = copy; copy = null }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { problem = failure.message; imageSession.cancel(request); imageRequest = null; imageReceiver = null }
            finally { copy?.let { withContext(NonCancellable + Dispatchers.IO) { repository.ownedAsset(it).delete() } }; imageCopy = null }
        }
    }
    fun createCreator(receiver: (Long) -> Unit) { creatorReceiver = receiver; selectedCreator = 0; route = "editCreator" }
    fun chooseWorkImage(ids: List<Long>?, aspect: Float?, receiver: (String) -> Unit) {
        val request = imageSession.begin(receiver) ?: return
        imageRequest = request; imageReturnRoute = route; cropAspect = aspect; imageReceiver = receiver; workMediaIds = ids; workMediaVisible = true
    }
    fun discardCropInput() { cropSource?.takeIf { (it.startsWith("Images/") || it.startsWith("Selections/")) && it.endsWith(".image") }?.let { name -> perform { withContext(Dispatchers.IO) { repository.ownedAsset(name).delete() } } }; cropSource = null }
    fun cancelImageSelection() { imageSession.cancel(); imageRequest = null; imageReceiver = null; imageCopy?.cancel(); workMediaVisible = false; discardCropInput() }
    LaunchedEffect(route) { if (imageSession.active != null && route != imageReturnRoute) cancelImageSelection() }
    DisposableEffect(Unit) { onDispose { imageSession.cancel(); imageCopy?.cancel() } }
    fun beginImport(kind: LibraryKind) { appendWorkId = null; importKind = kind; route = "import" }
    fun workAction(record: WorkRecord, action: WorkAction) {
        selectedWork = record.id
        when (action) {
            WorkAction.Edit -> route = "editWork"
            WorkAction.Remove -> removeWork(record)
            WorkAction.Favorites -> sheet = "favorites"
            WorkAction.ImportScript -> { scriptTrackId = null; route = "scriptImport" }
            WorkAction.Relink -> openRelink()
        }
    }
    val libraryActions = LibraryActions(::beginImport, { openDetail("work", workId = it) }, ::playWork, ::workAction,
        { openDetail("creator", creatorId = it) }, { creatorReceiver = null; selectedCreator = 0; route = "editCreator" },
        { name -> perform { repository.saveFavoriteGroup(name) } }, ::setting, ::imageModel,
        onFavoriteGroupAction = { group, action -> if (action == CollectionAction.Rename) favoriteGroupRenaming = group else pendingConfirmation = strings.text("删除收藏分组") to { perform { repository.removeFavoriteGroup(group.id) } } },
        onReorderFavoriteGroups = { ids -> perform { repository.reorderFavoriteGroups(library.favoriteGroups.map { it.id }, ids) } })
    LaunchedEffect(playback.current?.occurrenceId, library.revision) {
        val item = playback.current
        if (cuesOccurrence != item?.occurrenceId) loadedCues = emptyList()
        cueLoading = item != null && (cuesOccurrence != item.occurrenceId || loadedCues.isEmpty())
        cueError = null
        try {
            val found = item?.let { when (val ref = it.mediaRef) {
                is MediaRef.Track -> repository.activeSubtitleCues(ref.id)
                is MediaRef.Clip -> repository.clipSubtitles(ref.id)?.cues.orEmpty()
                else -> emptyList()
            } }.orEmpty()
            ensureActive()
            if (PlaybackRuntime.state.value.current?.occurrenceId == item?.occurrenceId) {
                loadedCues = found; cuesOccurrence = item?.occurrenceId; cueLoading = false
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) {
            if (PlaybackRuntime.state.value.current?.occurrenceId == item?.occurrenceId) {
                loadedCues = emptyList(); cuesOccurrence = item?.occurrenceId; cueLoading = false
                cueError = strings.text(failure.localizedMessage ?: "无法读取字幕。")
                problem = cueError
            }
        }
    }
    LaunchedEffect(connectionError) { if (connectionError != null) problem = connectionError }
    LaunchedEffect(statisticsQuery, library.revision, tab) { if (tab == 2 && !library.loading) {
        stats = repository.statistics(statisticsQuery)
        val today = LocalDate.now()
        trendStats = repository.statistics(StatisticsQuery(today.minusDays(6).toString(), today.toString(), statisticsQuery.libraryKind))
    } }
    LaunchedEffect(library.loading, controller) {
        if (!library.loading && controller != null && !PlaybackRuntime.coldLaunchConsumed) {
            PlaybackRuntime.coldLaunchConsumed = true
            library.settings["launch.voice.media"]?.let { key ->
                val id = key.substringAfter(':', "").toLongOrNull()
                val ref = id?.let { when(key.substringBefore(':')) { "track" -> MediaRef.Track(it); "clip" -> MediaRef.Clip(it); else -> null } }
                ref?.let { PlaybackRuntime.launchVoice(it, automatic = true) }
            }
        }
    }
    BackHandler((route != "root" || cropSource != null) && !busy && navigation.overlays.isEmpty()) {
        if (cropSource != null || imageCopy != null || workMediaVisible) { cancelImageSelection(); return@BackHandler }
        backToParent()
    }
    LaunchedEffect(catalog.matchNotice) {
        val message = catalog.matchNotice ?: return@LaunchedEffect
        android.widget.Toast.makeText(context, strings.text(message), android.widget.Toast.LENGTH_SHORT).show()
        catalog.acknowledgeMatch()
    }
    CompositionLocalProvider(LocalStrings provides strings, LocalCoverPrivacy provides (library.settings["obscureWorkCovers"] == "true")) {
        SimoTheme(palette) {
            val colors = SimoTheme.colors
            val materialColors = if (colors.isDark) darkColorScheme(primary = colors.iconTint, background = colors.background, surface = colors.card, onSurface = colors.ink)
                else lightColorScheme(primary = colors.iconTint, background = colors.background, surface = colors.card, onSurface = colors.ink)
            MaterialTheme(colorScheme = materialColors) {
                catalog.review?.let { ContentUpdatesSheet(catalog,it) }
                Box(Modifier.fillMaxSize().background(colors.background)) {
                    @Composable fun Destination(pageRoute: String) {
                when {
                    pageRoute == "call" -> SimulatedCallScreen(repository, library, playback, controller, onBack = { route = "player" }, onPip = onPip,
                        onError = { problem = it }, imageModel = ::imageModel, pip = pip)
                    pip -> PlayerScreen(playback, playingWork, cues, imageModel(playingCover), controller,
                        PlayerActions({}, {}, {}, {}, {}, {}, {}, {}, {}, {}), pip = true, settings = library.settings, cueLoading = cueLoading || cuesOccurrence != playback.current?.occurrenceId, cueError = cueError)
                    pageRoute == "network" -> NetworkSourcesScreen(repository,library,::backToParent,{backToParent()},{problem=it},
                        onCatalog={openDetail("catalogSettings")})
                    pageRoute == "catalogSettings" -> CatalogSettings(catalog,library,::backToParent,{openDetail("network")},::setting)
                    pageRoute in setOf("catalogDetail","catalogFiles") && catalogRow!=null -> CatalogDetail(catalog,library,catalogRow,::backToParent,
                        {openDetail("work",workId=it)}, {openPlayer(listOf(MediaRef.Track(it)))},{openDetail("catalogSettings")},::imageModel,
                        startFiles=if(pageRoute=="catalogFiles") library.settings["catalog.root."+selectedWork] else null)
                    pageRoute in setOf("catalogDetail","catalogFiles") -> NavigationBar(strings.text("返回作品目录"),::backToParent)
                    pageRoute == "root" -> when (tab) {
                        4 -> CatalogScreen(catalog,library,catalogItems,{catalogKey=it;openDetail("catalogDetail")},{openDetail("catalogSettings")},::imageModel)
                        0 -> LibraryScreen(library.copy(catalogUpdates = flags), libraryActions)
                        1 -> PlaylistScreen(library, onPlayEntry = { entry -> entry.mediaRef?.let { openPlayer(listOf(it)) } },
                            onEntryAction = { entry, action -> if (action == PlaylistAction.Export) { exportEntryId = entry.id; route = "audioExport" } else sheet = "playlist:${entry.id}:${action.name}" },
                            onCreateGroup = { clips, name -> perform { repository.savePlaylistGroup(name, clips) } },
                            onGroupAction = { group, action -> sheet = "playlistGroup:${group.id}:${action.name}" },
                            onReorder = { groupId, ids -> perform { repository.reorderPlaylistEntries(groupId, library.playlistEntries.filter { it.groupId == groupId }.map { it.id }, ids) } },
                            onMerge = { ids -> mergeClipIds = ids; route = "mergeClips" }, imageModel = ::imageModel,
                            onReorderGroups = { clips, ids -> perform { repository.reorderPlaylistGroups(clips, library.playlistGroups.filter { it.isClips == clips }.map { it.id }, ids) } })
                        2 -> StatisticsScreen(library, onHistory = { route = "history" }, onReport = { reportPeriod = it; route = "report" },
                            onConfigure = { route = "statsSettings" }, onQueryChanged = { query -> statisticsQuery = query }, statistics = stats ?: library.statistics, trendStatistics = trendStats ?: library.statistics, onSettingChanged = ::setting)
                        else -> SettingsScreen(library, onCatalog={ openDetail("catalogSettings") }, onSettingChanged = ::setting, onNetwork = { route = "network" }, onBackup = { route = "backup" },
                            onLaunch = { route = "launchSettings" }, onPrivacy = { sheet = "privacy" }, onCallProfile = { route = "callProfile" }, cacheContent = { CacheSettingsSection(repository) { problem = it } }, onAbout = { route = "about" }, onStatistics = { route = "statsSettings" })
                    }
                    pageRoute == "work" && work != null -> WorkDetailScreen(work, library, WorkDetailActions(
                        onBack = ::backToParent, onPlayTrack = { id -> val tracks = library.tracks.filter { it.workId == work.id }; openPlayer(tracks.map { it.mediaRef }, tracks.indexOfFirst { it.id == id }.coerceAtLeast(0)) },
                        onPlayWork = ::playWork, onEditWork = { route = "editWork" }, onToggleFavorite = { sheet = "favorites" },
                        onOpenAttachment = { id -> openDetail("attachment", attachmentId = id) }, onAddMedia = { beginImport(work.libraryKind); appendWorkId = work.id },
                        onImportScript = { scriptTrackId = null; route = "scriptImport" }, onRelink = ::openRelink,
                        onRelinkFile = { singleRelinkRef = it; route = "singleRelink" },
                        probeFiles = { val refs = repository.localMediaReferences(work.id); withContext(Dispatchers.IO) { refs.mapValues { io.github.reyanna.simo.importing.LocalFileProbe.inspect(context,it.value) } } }, onOrganize = { route = "organize" },
                        onRemove = { removeWork(work, confirmed = true) }, onOpenCreator = { openDetail("creator", creatorId = it) }, imageModel = ::imageModel,
                        onCallProfile = { route = "workCallProfile" },
                        onImportSubtitle = { id -> scriptTrackId = id; route = "scriptImport" },
                        onMoveMedia = { ref, category -> perform { if (category == null) repository.restoreMediaCategory(work.id, ref) else repository.moveMedia(work.id, listOf(ref), category) } },
                        onCreateCategory = { name -> perform { repository.createWorkCategory(work.id, name) } },
                        onRenameCategory = { key, title -> perform { repository.renameWorkCategory(work.id, key, title) } },
                        onReorderCategories = { order -> perform { repository.reorderWorkCategories(work.id, work.categoryOrder, order) } },
                        onReorderMedia = { previousGroups, previousItems, groups, items -> perform { repository.reorderWorkMedia(work.id, previousGroups, previousItems, groups, items) } },
                        onManageNetwork = { openDetail("network") },
                        onRemoveMedia = { ref -> perform {
                            playback.queue.filter { it.mediaRef == ref }.forEach { PlaybackRuntime.removeOccurrence(it.occurrenceId) }
                            repository.removeMedia(work.id, ref)
                        } }), directLinks = workLinks,
                        updateFlag = flags[work.id],
                        onUpdate = catalog.plans.singleOrNull { it.workId == work.id }?.let { plan ->
                            { catalog.checkUpdates(listOf(plan)) }
                        },
                        onRetryMatch = if (library.settings["catalog.root." + work.id] == null) null else ({
                            catalog.matchFiles(work.id, true)
                        }),
                        onCatalogFiles=catalogItems.firstOrNull { row ->
                            row.works.any { it.id==work.id } && (row.nas.isNotEmpty() || row.purchase!=null)
                        }?.let { row-> { catalogKey=row.key; openDetail("catalogFiles") } })
                    pageRoute == "editWork" && work != null -> {
                        val owner = ProfileOwner("work", work.id)
                        val profile = rememberCallProfileEditorState(owner)
                        val subtitleCover = remember(work.id) { SubtitleCoverEditorState() }
                        val official=catalogItems.firstOrNull { row->row.works.any { it.id==work.id } }?.purchase
                        WorkEditorScreen(work, library.creators, official=official, onSave = { draft ->
                            profile.saving = true
                            try { subtitleCover.saving = true; repository.saveWorkWithCallProfile(draft, requireNotNull(profile.profile),requireNotNull(subtitleCover.profile),official); profile.markCommitted(); subtitleCover.markCommitted(); navigation.dismiss(pageRoute) }
                            finally { profile.saving = false; subtitleCover.saving = false }
                        }, onCancel = { navigation.dismiss(pageRoute) }, onChooseImage = ::chooseImage, imageModel = ::imageModel,
                            onChooseWorkImage = { receive -> chooseWorkImage(listOf(work.id), 4f / 3f, receive) }, onChoosePhoto = ::choosePhoto,
                            onRecropImage = ::recropImage, onCreateCreator = ::createCreator, canSaveProfile = profile.canSave && subtitleCover.canSave,
                            callProfileContent = { draft -> SubtitleCoverFields(repository,draft,subtitleCover,::imageModel,{ problem = it }); CallProfileFields(repository, owner, profile, { problem = it }, ::imageModel, workDraft = draft, sourceWorkIds = listOf(work.id), compactImageActions = true) })
                    }
                    pageRoute == "editCreator" -> {
                        val owner = ProfileOwner("creator", selectedCreator)
                        val profile = rememberCallProfileEditorState(owner)
                        CreatorEditorScreen(library.creators.firstOrNull { it.id == selectedCreator },
                            onSave = { draft ->
                                profile.saving = true
                                try {
                                    val saved = repository.saveCreatorWithCallProfile(draft, requireNotNull(profile.profile)); profile.markCommitted()
                                    creatorReceiver?.invoke(saved); creatorReceiver = null; navigation.dismiss(pageRoute); selectedCreator = saved
                                } finally { profile.saving = false }
                            }, onCancel = { creatorReceiver = null; navigation.dismiss(pageRoute) },
                            onChooseImage = { target, receive -> chooseImage(receive); cropAspect = if (target == CreatorImageTarget.Avatar) 1f else null }, imageModel = ::imageModel,
                            onChoosePhoto = { target, receive -> choosePhoto(receive); cropAspect = if (target == CreatorImageTarget.Avatar) 1f else null },
                            onChooseWorkImage = { target, receive -> chooseWorkImage(library.works.filter { selectedCreator > 0 && it.creatorId == selectedCreator }.map { it.id }, if (target == CreatorImageTarget.Avatar) 1f else null, receive) },
                            canSaveProfile = profile.canSave, callProfileContent = { draft -> CallProfileFields(repository, owner, profile, { problem = it }, ::imageModel,
                                creatorDraft = draft, sourceWorkIds = library.works.filter { selectedCreator > 0 && it.creatorId == selectedCreator }.map { it.id }) })
                    }
                    pageRoute == "creator" -> library.creators.firstOrNull { it.id == selectedCreator }?.let {
                        CreatorProfileScreen(it, library, libraryActions, onBack = ::backToParent, onEdit = { route = "editCreator" }, onCallProfile = { route = "creatorCallProfile" })
                    }
                    pageRoute == "player" -> PlayerScreen(playback, playingWork, cues, imageModel(playingCover), controller,
                        PlayerActions(onClose = ::backToParent, onCall = { route = "call" }, onSubtitles = { route = "subtitles" }, onQueue = { sheet = "queue" },
                            onAudioSettings = { sheet = "audioSettings" }, onFavorite = { selectedWork = playingWork?.id ?: 0; sheet = "favorites" }, onAddPlaylist = { sheet = "addPlaylist" },
                            onSleep = { sheet = "sleep" }, onClip = { clipFromSubtitles = false; if (clipStart == null) clipStart = playback.positionMs else { clipEnd = playback.positionMs; route = "clip" } }, onPip = onPip), clipMarkerStart = clipStart, settings = library.settings)
                    pageRoute == "subtitles" -> {
                        var coverProfile by remember(playingWork?.id) { mutableStateOf<SubtitleCoverProfile?>(null) }
                        LaunchedEffect(playingWork?.id,library.revision) {
                            try { coverProfile = playingWork?.let { repository.subtitleCover(it.id) } }
                            catch (cancelled: CancellationException) { throw cancelled }
                            catch (failure: Exception) { problem = failure.message; coverProfile = null }
                        }
                        val mainCover = if (playingWork?.libraryKind == LibraryKind.PERSONAL) library.creators.firstOrNull { it.id == playingWork.creatorId }?.let { it.effectiveCoverAssetPath ?: it.avatarAssetPath } else playingCover
                        val inherited = if (coverProfile?.inheritedCrop == null) mainCover else repository.callOriginalImagePath(mainCover)
                        val subtitleModel = rememberSubtitleCoverModel(repository,coverProfile,imageModel(inherited))
                        SubtitleScreen(playback, cues, subtitleModel,
                        onClose = { route = "player" }, onEdit = { selectedCue = it; route = "editSubtitle" }, onStyle = { sheet = "subtitleStyle" }, onPip = { sheet = "subtitlePip" },
                        repository = repository, settings = library.settings, onManage = { route = "subtitleManager" },
                        onClipRange = { start, end -> clipFromSubtitles = true; clipStart = start; clipEnd = end; route = "clip" })
                    }
                    pageRoute == "subtitleManager" -> SubtitleManager(repository, library, playback, onBack = { navigation.dismiss(pageRoute) }, onImport = {
                        selectedWork = playingWork?.id ?: selectedWork; scriptTrackId = (playback.current?.mediaRef as? MediaRef.Track)?.id; route = "scriptImport"
                    }, onError = { problem = it })
                    pageRoute == "mergeClips" -> ClipMergeScreen(repository, library, mergeClipIds, onBack = { navigation.dismiss(pageRoute) }, onError = { problem = it })
                    pageRoute == "audioExport" -> WholeAudioExportScreen(repository, library, exportEntryId, onBack = { navigation.dismiss(pageRoute) }, onError = { problem = it })
                    pageRoute == "workCallProfile" -> CallProfileScreen(repository, ProfileOwner("work", selectedWork), { navigation.dismiss(pageRoute) }, { problem = it }, ::imageModel, ::chooseImage)
                    pageRoute == "creatorCallProfile" -> CallProfileScreen(repository, ProfileOwner("creator", selectedCreator), { navigation.dismiss(pageRoute) }, { problem = it }, ::imageModel, ::chooseImage)
                    pageRoute == "report" -> ListeningReportScreen(repository, library, reportPeriod, { navigation.dismiss(pageRoute) }, { problem = it }, initialKind = statisticsQuery.libraryKind)
                    pageRoute == "import" -> LocalImportScreen(repository, library, importKind, appendWorkId,
                        onBack = { navigation.dismiss(pageRoute) }, onImported = { navigation.dismiss(pageRoute); appendWorkId = null }, onError = { problem = it },
                        onCreateCreator = ::createCreator, onSoundgasm = { route = "soundgasm" }, onNetwork = { route = "network" })
                    pageRoute == "singleRelink" && singleRelinkRef != null -> IndividualFileRelinkScreen(repository,selectedWork,singleRelinkRef!!,{ navigation.dismiss(pageRoute) },{ problem = it })
                    pageRoute == "personalRelink" -> PersonalAudioRelinkScreen(repository, library, selectedWork, { navigation.dismiss(pageRoute) }, { problem = it }, { route = "relink" })
                    else -> FeatureDestination(pageRoute, repository, library, playback, controller, selectedWork, selectedAttachment,
                        selectedCue, cues, clipStart ?: 0, clipEnd, reportPeriod, onBack = ::backToParent, onPlayer = { openDetail("player") }, onPip = onPip,
                        onError = { problem = it }, imageModel = ::imageModel, chooseImage = ::chooseImage, clipFromSubtitles = clipFromSubtitles, scriptTrackId = scriptTrackId)
                }
                    }
                    Column(Modifier.fillMaxSize().then(if (pip) Modifier else Modifier.safeDrawingPadding())) {
                        Box(Modifier.weight(1f)) {
                            val location=DetailLocation(navigation.baseRoute, selectedWork, selectedCreator, selectedAttachment)
                            val stateKey=if (navigation.baseRoute in setOf("catalogDetail","catalogFiles"))
                                location.stateKey+"|"+catalogKey else location.stateKey
                            pageStates.SaveableStateProvider(stateKey) { Destination(navigation.baseRoute) }
                        }
                        if (navigation.baseRoute == "root" && !pip) {
                            MiniPlayer(playback, imageModel(playingCover), { openDetail("player") }, onQueue = { sheet = "queue" })
                            Row(Modifier.fillMaxWidth().background(colors.groupedCard).heightIn(min = 54.dp), horizontalArrangement = Arrangement.SpaceAround) {
                                listOf("媒体库" to Icons.Default.GridView, "作品目录" to Icons.Default.LibraryBooks,
                                    "播放列表" to Icons.Default.QueueMusic, "统计" to Icons.Default.BarChart, "设置" to Icons.Default.Settings).forEachIndexed { position, item ->
                                    val index=listOf(0,4,1,2,3)[position]
                                    Column(Modifier.weight(1f).clickable { tab = index; if (index == 2) perform { repository.refresh() } }.padding(vertical = 7.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                        Icon(item.second, strings.text(item.first), Modifier.size(24.dp), tint = if (tab == index) colors.iconTint else colors.secondary)
                                        SimoControlText(strings.text(item.first), style = SimoTheme.typography.caption2, color = if (tab == index) colors.iconTint else colors.secondary)
                                    }
                                }
                            }
                        }
                    }
                    if (!pip) navigation.overlays.forEach { page -> key(page) {
                        SimoSheet(onDismiss = {
                            navigation.dismiss(page)
                        }, detent = if (page == "report") SimoSheetDetent.Fullscreen else SimoSheetDetent.Large,
                            dismissEnabled = !busy) {
                            Box(Modifier.fillMaxSize()) {
                                Destination(page)
                                if (busy) Box(Modifier.fillMaxSize().background(colors.background.copy(alpha = .94f)).clickable {}, contentAlignment = Alignment.Center) {
                                    SimoText(strings.text("正在处理…"), Modifier.padding(24.dp))
                                }
                            }
                        }
                    } }
                    if (showLaunch && !library.loading && !pip) {
                        if (library.settings["launchAnimationEnabled"] != "false") LaunchArtwork(onCompletion = { showLaunch = false }, onAssetError = { showLaunch = false; problem = it })
                        else LaunchedEffect(Unit) { showLaunch = false }
                    }
                    if (busy) Box(Modifier.fillMaxSize().background(colors.background.copy(alpha = .94f)).clickable {}, contentAlignment = Alignment.Center) {
                        SimoText(strings.text("正在处理…"))
                    }
                    cropSource?.let { source -> SimoSheet(::cancelImageSelection, detent = SimoSheetDetent.Fullscreen) {
                        ImageCropScreen(source, strings.text("裁剪图片"), aspectRatio = cropAspect, onConfirm = { path ->
                            val receiver = imageRequest?.let(imageSession::complete)
                            if (receiver != null) receiver(path) else perform { withContext(Dispatchers.IO) { repository.ownedAsset(path).delete() } }
                            imageRequest = null; imageReceiver = null; discardCropInput()
                        }, onCancel = ::cancelImageSelection, onError = { problem = it })
                    } }
                    if (workMediaVisible) SimoSheet(::cancelImageSelection, detent = SimoSheetDetent.Large) {
                        WorkMediaPickerScreen(repository, library, workMediaIds, false, onSelect = { path, _ ->
                            val current = imageRequest
                            if (current != null && imageSession.isCurrent(current)) { cropSource = path; workMediaVisible = false }
                            else perform { withContext(Dispatchers.IO) { repository.ownedAsset(path).delete() } }
                        }, onDismiss = ::cancelImageSelection, onError = { problem = it })
                    }
                    if (sheet != null) {
                        val name = sheet!!
                        if (name == "queue") PlaybackQueueSheet(playback) { sheet = null }
                        else if (name == "favorites") FavoriteWorkSheet(repository, library, selectedWork, { sheet = null }, { problem = it })
                        else if (name == "sleep") SleepTimerSheet(playback) { sheet = null }
                        else if (name == "subtitlePip") SimoSheet({ sheet = null }, detent = SimoSheetDetent.Large) {
                            Column(Modifier.fillMaxSize()) {
                                SimoSheetHeader(strings.text("字幕浮窗"), { sheet = null })
                                SubtitlePipSettingsPanel(playback, cues, imageModel(playingCover), library.settings, ::setting,
                                    onStart = { preferences -> sheet = null; onSubtitlePip(preferences.requestWidth, preferences.requestHeight) },
                                    cueLoading = cueLoading || cuesOccurrence != playback.current?.occurrenceId, cueError = cueError)
                            }
                        }
                        else SimoChoiceDialog(strings.text(when(name) { "importSources" -> "导入作品"; "favorites" -> "收藏"; "audioSettings" -> "播放速度"; "subtitleStyle" -> "字幕样式"; "addPlaylist" -> "加入播放列表"; else -> "设置" }), { sheet = null },
                            detent = if (name in setOf("subtitleStyle", "addPlaylist", "favorites")) SimoSheetDetent.Large else SimoSheetDetent.Content) {
                            when (name) {
                                "addPlaylist" -> library.playlistGroups.filter { !it.isClips }.forEach { group -> ChoiceRow(group.name) { playback.current?.let { item -> perform { repository.addWholeMedia(group.id, item.mediaRef); sheet = null } } } }
                                "audioSettings" -> AudioSettingsPanel(playback) { sheet = null }
                                else -> FeatureSheet(name, repository, library, playback, onDismiss = { sheet = null }, onError = { problem = it })
                            }
                        }
                    }
                    favoriteGroupRenaming?.let { group -> CollectionNameDialog(strings.text("重命名收藏分组"), { favoriteGroupRenaming = null }, initial = group.name) { name ->
                        perform { repository.saveFavoriteGroup(name, group.id); favoriteGroupRenaming = null }
                    } }
                    pendingConfirmation?.let { confirmation -> SimoAlertDialog(confirmation.first, { pendingConfirmation = null }) {
                        SimoText(strings.text("此操作会移除当前资料。"), Modifier.padding(16.dp))
                        ChoiceRow(strings.text("取消")) { pendingConfirmation = null }
                        ChoiceRow(strings.text("确认"), destructive = true) { pendingConfirmation = null; confirmation.second() }
                    } }
                    problem?.let { message -> SimoAlertDialog(strings.text("提示"), { problem = null }) {
                        SimoText(strings.text(message), Modifier.padding(16.dp)); ChoiceRow(strings.text("好")) { problem = null }
                    } }
                }
            }
        }
    }
}
