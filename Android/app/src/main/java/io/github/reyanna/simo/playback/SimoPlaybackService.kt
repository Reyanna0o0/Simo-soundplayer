@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package io.github.reyanna.simo.playback

import android.app.PendingIntent
import android.content.*
import android.database.ContentObserver
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import androidx.media3.common.*
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionResult
import io.github.reyanna.simo.SimoApplication
import io.github.reyanna.simo.data.*
import io.github.reyanna.simo.network.createSimoDataSourceFactory
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import io.github.reyanna.simo.mediaexport.LocalMediaCompatibility

data class PlaybackSnapshot(
    val queue: List<QueueItem> = emptyList(), val index: Int = 0,
    val playing: Boolean = false, val buffering: Boolean = false,
    val positionMs: Long = 0, val durationMs: Long = 0,
    val speakerMuted: Boolean = false, val protectionEnabled: Boolean = true,
    val speed: Float = 1f, val pitchCents: Float = 0f,
    val repeatMode: Int = Player.REPEAT_MODE_OFF, val shuffled: Boolean = false,
    val sleepTimer: SleepTimer = SleepTimer.Off, val sleepRemainingSeconds: Long? = null,
    val error: String? = null,
    val launchVoicePlaying: Boolean = false,
    val preparingMessage: String? = null,
) { val current get() = queue.getOrNull(index) }

/** The service owns playback; Activities only observe this state and submit commands. */
object PlaybackRuntime {
    internal var service: SimoPlaybackService? = null
    internal val mutableState = MutableStateFlow(PlaybackSnapshot())
    val state: StateFlow<PlaybackSnapshot> = mutableState.asStateFlow()
    private val mutablePauseIntentGeneration = MutableStateFlow(0L)
    val pauseIntentGeneration: StateFlow<Long> = mutablePauseIntentGeneration.asStateFlow()
    internal fun recordPauseIntent() { mutablePauseIntentGeneration.value += 1 }
    var appActive: Boolean = false
    private val backupBarrier = PlaybackBackupBarrier()
    internal val libraryBackupLocked get() = backupBarrier.isLocked
    suspend fun <T> withLibraryBackupPlaybackLock(operation: suspend () -> T): T = withContext(Dispatchers.Main.immediate) {
        backupBarrier.run(quiesce = { service?.pauseAndFlushForLibraryBackup() }, operation = operation)
    }
    fun beginVideoPreview(onReplaced: () -> Unit, onExternalPause: () -> Unit, onMuteChanged: (Boolean) -> Unit): String? =
        service?.beginVideoPreview(onReplaced, onExternalPause, onMuteChanged)
    fun setVideoPreviewPlaying(token: String, playing: Boolean): Boolean = service?.setVideoPreviewPlaying(token, playing) == true
    fun endVideoPreview(token: String) = service?.endVideoPreview(token)
    fun updateVideoPreviewRoute(token: String, devices: List<AudioDeviceInfo>) = service?.updateVideoPreviewRoute(token, devices)
    fun play(items: List<QueueItem>, index: Int = 0, positionMs: Long = 0) = service?.setQueue(items, index, positionMs, fromLibrary = true)
    fun toggle() = service?.let { if ((it.engine.playWhenReady && !it.pausePending) || it.isPreparing) it.pauseExplicitly() else it.playExplicitly() }
    fun pause() = service?.pauseExplicitly()
    fun playExplicitly() = service?.playExplicitly()
    fun reconnect() = service?.reconnectNetworkAudio()
    fun seek(positionMs: Long) = service?.seek(positionMs)
    fun next() = service?.skip(1)
    fun previous() = service?.skip(-1)
    fun select(index: Int) = service?.select(index)
    fun speed(value: Float) = service?.setSpeed(value)
    fun pitch(cents: Float) = service?.setPitch(cents)
    fun repeat(mode: Int) = service?.let { it.engine.repeatMode = mode; it.publish() }
    fun shuffle(value: Boolean) = service?.let { it.engine.shuffleModeEnabled = value; it.reconcileTimer(); it.publish() }
    fun allowSpeaker() = service?.allowSpeaker()
    fun protection(enabled: Boolean) = service?.setProtection(enabled)
    fun sleep(timer: SleepTimer) = service?.setSleep(timer)
    fun removeOccurrence(id: String) = service?.removeOccurrence(id)
    fun moveOccurrence(from: Int, to: Int) = service?.moveOccurrence(from, to)
    suspend fun replaceAudioSource(replacement: QueueItem) = service?.replaceAudioSource(replacement)
    suspend fun replaceLinkedFileSource(replacement: QueueItem) = service?.replaceAudioSource(replacement, includeVideo = true)
    fun launchVoice(ref: MediaRef, automatic: Boolean = false) = service?.startLaunchVoice(ref, automatic)
    fun stopLaunchVoice() = service?.stopLaunchVoice()
    var coldLaunchConsumed = false
}

class SimoPlaybackService : MediaSessionService() {
    lateinit var engine: ExoPlayer; private set
    private lateinit var session: MediaSession
    private lateinit var audio: AudioManager
    private lateinit var focusRequest: AudioFocusRequest
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val persistenceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val repository get() = (application as SimoApplication).repository
    private val protection = SpeakerProtectionPolicy()
    val equalizer = TenBandEqualizerAudioProcessor()
    private val interruption = PlaybackInterruptionState()
    private val networkRecovery = NetworkRecoveryState()
    private val progress = TrackProgress()
    private val clockGuard = PlaybackClockGuard()
    private var positionWrite: Job? = null
    private var lastCheckpointMs = 0L
    private var queue = emptyList<QueueItem>()
    private var timer: SleepTimer = SleepTimer.Off
    private var pitchCents = 0f
    private var error: String? = null
    private var lastTick = 0L
    private var fractionalListeningMs = 0L
    private var sessionId = UUID.randomUUID().toString()
    private var sessionStartedAt = System.currentTimeMillis()
    private var sessionZone = ZoneId.systemDefault()
    private var previousItem: QueueItem? = null
    private var priorWasPlaying = false
    private var volume = 0f
    private var hasFocus = false
    private var reprepareAfterInterruption = false
    private var launchPlayer: ExoPlayer? = null
    private var launchTask: Job? = null
    private var fadeTask: Job? = null
    private var fadeGain = 1f
    var pausePending = false; private set
    private var preparationTask: Job? = null
    private var preparationGeneration = 0L
    private var pendingQueueIndex: Int? = null
    private var pendingPosition = 0L
    private var pendingAutoplay = false
    private var preparingMessage: String? = null
    private var metadataTask: Job? = null
    private var metadataGeneration = 0L
    private var metadataOccurrence: String? = null
    private data class PreviewLease(val token: String, val onReplaced: () -> Unit, val onExternalPause: () -> Unit, val onMuteChanged: (Boolean) -> Unit)
    private var previewLease: PreviewLease? = null
    private val backupLocked get() = PlaybackRuntime.libraryBackupLocked || (application as SimoApplication).restoreBlocked
    private val playbackLocked get() = backupLocked || previewLease != null
    val isPreparing get() = preparationTask?.isActive == true
    private val current get() = queue.getOrNull(pendingQueueIndex ?: engine.currentMediaItemIndex)

    override fun onCreate() {
        super.onCreate()
        check(!(application as SimoApplication).restoreBlocked) { "资料恢复尚未完成。" }
        audio = getSystemService(AudioManager::class.java)
        engine = ExoPlayer.Builder(this, createSimoRenderers(this, equalizer, ::updateActualRoute))
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .setMediaSourceFactory(DefaultMediaSourceFactory(createSimoDataSourceFactory(this, repository))).build()
        engine.setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), false)
        engine.setHandleAudioBecomingNoisy(false)
        focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC).build())
            .setAcceptsDelayedFocusGain(false).setWillPauseWhenDucked(true)
            .setOnAudioFocusChangeListener(::onFocusChanged, main).build()
        val controlled = object : ForwardingPlayer(engine) {
            override fun play() = playExplicitly()
            override fun pause() = pauseExplicitly()
            override fun setPlayWhenReady(playWhenReady: Boolean) { if (playWhenReady) playExplicitly() else pauseExplicitly() }
            override fun stop() { pauseExplicitly(false); engine.stop() }
            override fun seekToPrevious() = skip(-1)
            override fun seekToPreviousMediaItem() = skip(-1)
            override fun seekToNext() = skip(1)
            override fun seekToNextMediaItem() = skip(1)
            override fun seekTo(positionMs: Long) = seek(positionMs)
            override fun seekTo(mediaItemIndex: Int, positionMs: Long) {
                if (mediaItemIndex != engine.currentMediaItemIndex) select(mediaItemIndex)
                if (positionMs != C.TIME_UNSET && mediaItemIndex == engine.currentMediaItemIndex) seek(positionMs)
            }
        }
        val activity = Intent().setClassName(this, "io.github.reyanna.simo.MainActivity")
        session = MediaSession.Builder(this, controlled)
            .setCallback(object : MediaSession.Callback {
                override fun onPlayerCommandRequest(session: MediaSession, controller: MediaSession.ControllerInfo, playerCommand: Int): Int =
                    if (playbackLocked && playerCommand != Player.COMMAND_PLAY_PAUSE) SessionResult.RESULT_ERROR_INVALID_STATE else SessionResult.RESULT_SUCCESS
            })
            .setSessionActivity(PendingIntent.getActivity(this, 0, activity, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .build()
        PlaybackRuntime.service = this
        engine.addListener(object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                if (events.contains(Player.EVENT_IS_PLAYING_CHANGED)) {
                    accountListening()
                    priorWasPlaying = player.isPlaying
                }
                publish()
            }
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                accountListening()
                val finished = previousItem
                if (finished != null && (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO ||
                        reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT)) {
                    persist(finished, 0, finished.durationMs, completed = true)
                }
                if (reason in setOf(Player.MEDIA_ITEM_TRANSITION_REASON_AUTO, Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) && timer.shouldStop(SystemClock.elapsedRealtime(), finished?.occurrenceId)) {
                    pauseExplicitly(false); timer = SleepTimer.Off
                }
                previousItem = current
                newListeningSession()
                if (engine.playWhenReady) interruption.requestPlayback(current?.occurrenceId)
                if (metadataOccurrence != current?.occurrenceId) refreshNowPlayingMetadata()
                publish()
            }
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY) networkRecovery.clear()
                if (playbackState == Player.STATE_ENDED) {
                    accountListening()
                    current?.let { persist(it, 0, it.durationMs, completed = true) }
                    if (timer.shouldStop(SystemClock.elapsedRealtime(), current?.occurrenceId)) timer = SleepTimer.Off
                    protection.endPlayback("media"); interruption.cancelPlaybackIntent()
                    applyProtection()
                }
            }
            override fun onPlayerError(failure: PlaybackException) {
                val failedItem = current
                val position = engine.currentPosition
                val wanted = engine.playWhenReady && !pausePending
                error = failure.localizedMessage ?: failure.errorCodeName
                pauseExplicitly(false)
                if (failedItem?.isNetworkAudio == true) networkRecovery.failed(failedItem.occurrenceId, position, wanted)
                publish()
            }
        })
        audio.registerAudioDeviceCallback(deviceCallback, main)
        registerReceiver(noisyReceiver, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
        contentResolver.registerContentObserver(Settings.System.CONTENT_URI, true, volumeObserver)
        volume = streamVolume()
        // A connected device is not proof that media is routed to it. Start protected.
        protection.updateRoute(SpeakerProtectionPolicy.Route.UNKNOWN, "pending", SystemClock.elapsedRealtime())
        scope.launch {
            repository.state.map(::nowPlayingAppearance).distinctUntilChanged().collect { refreshNowPlayingMetadata(it) }
        }
        scope.launch {
            repository.awaitReady()
            protection.setEnabled(repository.state.value.settings["hibiki.playback.speakerProtection"] != "false")
            // The current original exposes playback speed only. Old Android development
            // presets must never keep applying inaudible-to-the-UI EQ or independent pitch.
            equalizer.updateSettings(EqualizerSettings())
            pitchCents = 0f
            engine.playbackParameters = PlaybackParameters(engine.playbackParameters.speed, 1f)
            if ("audio.equalizer" in repository.state.value.settings) runCatching { repository.setPreference("audio.equalizer", null) }
            applyProtection()
            while (isActive) {
                delay(250)
                accountListening()
                if (timer.shouldStop(SystemClock.elapsedRealtime())) { timer = SleepTimer.Off; pauseExplicitly(false) }
                checkPlaybackClock()
                if (engine.isPlaying && SystemClock.elapsedRealtime() - lastCheckpointMs >= 5_000) savePosition()
                publish()
            }
        }
    }

    private fun checkPlaybackClock() {
        val item = current ?: return clockGuard.reset()
        val position = engine.currentPosition.coerceAtLeast(0)
        val requested = !playbackLocked && !pausePending && !isPreparing && engine.playWhenReady &&
            engine.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE
        when (clockGuard.check(item.occurrenceId, position, SystemClock.elapsedRealtime(), requested,
                engine.playbackState == Player.STATE_READY)) {
            PlaybackClockGuard.Action.WAIT -> Unit
            PlaybackClockGuard.Action.RETRY -> {
                val index = engine.currentMediaItemIndex
                engine.stop()
                engine.seekTo(index, position)
                engine.prepare()
            }
            PlaybackClockGuard.Action.STOP -> {
                pauseExplicitly(false)
                if (item.isNetworkAudio) networkRecovery.failed(item.occurrenceId, position, true)
                error = "播放进度停住，请重试"
            }
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? =
        if (controllerInfo.packageName == packageName || controllerInfo.isTrusted) session else null

    fun setQueue(items: List<QueueItem>, index: Int, positionMs: Long, autoplay: Boolean = true, fromLibrary: Boolean = false) {
        if (playbackLocked) return
        stopLaunchVoice()
        fadeTask?.cancel(); fadeGain = 1f; pausePending = false
        if (items.isEmpty()) return
        require(index in items.indices)
        if (items.any { it.uri.isNullOrBlank() }) {
            error = "媒体来源尚不可用，请重新关联文件或连接网络来源。"; publish(); return
        }
        savePosition()
        accountListening(); interruption.cancelPlaybackIntent()
        clockGuard.reset()
        progress.retain(items)
        protection.endPlayback("media")
        preparationTask?.cancel(); val generation = ++preparationGeneration
        engine.pause(); engine.stop(); engine.clearMediaItems()
        queue = items.toList(); previousItem = null; error = null; networkRecovery.clear()
        pendingQueueIndex = index
        pendingPosition = if (fromLibrary) progress.resume(items[index], positionMs) else positionMs.coerceAtLeast(0)
        pendingAutoplay = autoplay
        preparationTask = scope.launch {
            try {
                val compatibility = LocalMediaCompatibility(this@SimoPlaybackService)
                val media = items.map { item ->
                    val uri = compatibility.resolvePlayable(Uri.parse(item.uri)) { progress ->
                        main.post { if (generation == preparationGeneration) { preparingMessage = "正在准备兼容媒体：${item.trackTitle}"; publish() } }
                    }
                    MediaItem.Builder().setMediaId(item.occurrenceId).setUri(uri)
                        .setMediaMetadata(nowPlayingMetadata(item, repository.snapshot().settings["obscureWorkCovers"] == "true")).build()
                }
                ensureActive(); if (generation != preparationGeneration) return@launch
                pendingQueueIndex = null; preparingMessage = null; preparationTask = null
                engine.setMediaItems(media, index, pendingPosition); engine.prepare()
                refreshNowPlayingMetadata()
                if (pendingAutoplay) playExplicitly() else { engine.pause(); publish() }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { if (generation == preparationGeneration) { error = failure.localizedMessage; preparingMessage = null; preparationTask = null; publish() } }
        }
        publish()
    }

    /** Relinking an existing track keeps its identity and position. */
    suspend fun replaceAudioSource(replacement: QueueItem, includeVideo: Boolean = false) {
        fun QueueItem.matchesReplacement(): Boolean = if (includeVideo) matchesLinkedFileReplacement(replacement) else matchesAudioReplacement(replacement)
        fun replacements() = if (includeVideo) queue.replacingLinkedFileSource(replacement) else queue.replacingAudioSource(replacement)
        if (queue.none { it.matchesReplacement() }) return
        require(!replacement.uri.isNullOrBlank()) { "新音频来源无法读取。" }
        fun reloadCurrent() {
            val index = pendingQueueIndex ?: engine.currentMediaItemIndex
            val position = if (pendingQueueIndex != null) pendingPosition else engine.currentPosition
            pauseExplicitly(false)
            setQueue(replacements(), index, position, autoplay = false)
        }
        if (current?.matchesReplacement() == true) {
            reloadCurrent()
            return
        }
        // Resolve compatibility before editing inactive playlist entries. The playing decoder stays intact.
        val playable = LocalMediaCompatibility(this).resolvePlayable(Uri.parse(replacement.uri))
        if (queue.none { it.matchesReplacement() }) return
        if (current?.matchesReplacement() == true) {
            reloadCurrent()
            return
        }
        val updated = replacements()
        if (pendingQueueIndex != null) {
            setQueue(updated, pendingQueueIndex!!, pendingPosition, pendingAutoplay)
            return
        }
        val private = repository.state.value.settings["obscureWorkCovers"] == "true"
        queue = updated
        queue.forEachIndexed { index, item ->
            if (item.matchesReplacement() && index < engine.mediaItemCount &&
                engine.getMediaItemAt(index).mediaId == item.occurrenceId) {
                val media = MediaItem.Builder().setMediaId(item.occurrenceId).setUri(playable)
                    .setMediaMetadata(nowPlayingMetadata(item, private)).build()
                engine.replaceMediaItem(index, media)
            }
        }
        refreshNowPlayingMetadata()
        publish()
    }

    private fun refreshNowPlayingMetadata(appearance: NowPlayingAppearance = nowPlayingAppearance(repository.state.value)) {
        metadataTask?.cancel(); val generation = ++metadataGeneration
        metadataOccurrence = current?.occurrenceId
        val entries = queue.associateBy { it.occurrenceId }
        // Clear stale private titles and artwork synchronously, before any image decode suspends.
        for (index in 0 until engine.mediaItemCount) {
            val media = engine.getMediaItemAt(index)
            entries[media.mediaId]?.let { item -> engine.replaceMediaItem(index,
                media.buildUpon().setMediaMetadata(nowPlayingMetadata(item, appearance.private)).build()) }
        }
        val item = current ?: return
        metadataTask = scope.launch {
            val artwork = nowPlayingArtwork(this@SimoPlaybackService, repository.assetsDirectory,
                appearance.covers[item.workId], appearance.private)
            ensureActive(); if (generation != metadataGeneration) return@launch
            val index = queue.indexOfFirst { it.occurrenceId == item.occurrenceId }
            if (index in 0 until engine.mediaItemCount && current?.occurrenceId == item.occurrenceId) {
                val media = engine.getMediaItemAt(index)
                if (media.mediaId == item.occurrenceId) engine.replaceMediaItem(index,
                    media.buildUpon().setMediaMetadata(nowPlayingMetadata(item, appearance.private, artwork)).build())
            }
        }
    }

    internal suspend fun pauseAndFlushForLibraryBackup() {
        pauseExplicitly(false)
        // pauseExplicitly enqueues the final position and listening checkpoint before returning.
        persistenceScope.coroutineContext[Job]!!.children.toList().joinAll()
    }

    internal fun beginVideoPreview(onReplaced: () -> Unit, onExternalPause: () -> Unit, onMuteChanged: (Boolean) -> Unit): String? {
        if (backupLocked) return null
        val old = previewLease
        previewLease = null
        if (old != null) { protection.endPlayback("preview-${old.token}"); old.onReplaced() }
        pauseExplicitly(false)
        val token = UUID.randomUUID().toString()
        previewLease = PreviewLease(token, onReplaced, onExternalPause, onMuteChanged)
        applyProtection(); publish()
        return token
    }
    internal fun setVideoPreviewPlaying(token: String, playing: Boolean): Boolean {
        val preview = previewLease?.takeIf { it.token == token } ?: return false
        if (playing) {
            if (backupLocked) return false
            hasFocus = audio.requestAudioFocus(focusRequest) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            if (!hasFocus) return false
            protection.beginPlayback("preview-$token", SystemClock.elapsedRealtime())
        } else {
            protection.endPlayback("preview-$token")
            if (hasFocus) audio.abandonAudioFocusRequest(focusRequest)
            hasFocus = false
        }
        preview.onMuteChanged(protection.isMuted); publish()
        return true
    }
    internal fun endVideoPreview(token: String) {
        val preview = previewLease?.takeIf { it.token == token } ?: return
        previewLease = null
        preview.onExternalPause()
        protection.endPlayback("preview-$token")
        if (hasFocus) audio.abandonAudioFocusRequest(focusRequest)
        hasFocus = false
        applyProtection(); publish()
    }
    internal fun updateVideoPreviewRoute(token: String, devices: List<AudioDeviceInfo>) {
        if (previewLease?.token == token) updateActualRoute(devices)
    }
    private fun pauseVideoPreview() {
        previewLease?.let { preview -> protection.endPlayback("preview-${preview.token}"); preview.onExternalPause() }
    }

    fun playExplicitly() {
        if (playbackLocked) return
        stopLaunchVoice()
        fadeTask?.cancel(); pausePending = false
        if (current == null) return
        if (engine.mediaItemCount == 0) { if (isPreparing) pendingAutoplay = true else setQueue(queue, pendingQueueIndex ?: 0, pendingPosition); return }
        interruption.requestPlayback(current?.occurrenceId)
        protection.beginPlayback("media", SystemClock.elapsedRealtime())
        applyProtection()
        hasFocus = audio.requestAudioFocus(focusRequest) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        if (!hasFocus) { error = "无法取得音频播放权限，请稍后重试。"; protection.endPlayback("media"); publish(); return }
        error = null
        clockGuard.reset()
        prepareEngineForResume()
        fadeGain = 0f; applyProtection(); engine.play()
        fadeTask = scope.launch {
            repeat(5) { step -> delay(36); fadeGain = (step + 1) / 5f; applyProtection() }
            fadeTask = null
        }
        publish()
    }

    private fun prepareEngineForResume() {
        if (engine.mediaItemCount == 0) return
        if (reprepareAfterInterruption) {
            val index = engine.currentMediaItemIndex
            val position = engine.currentPosition
            engine.stop()
            engine.seekTo(index, position)
        }
        if (engine.playbackState == Player.STATE_ENDED) engine.seekTo(0L)
        if (engine.playbackState == Player.STATE_IDLE) engine.prepare()
        reprepareAfterInterruption = false
    }

    fun pauseExplicitly(fade: Boolean = true) {
        pauseVideoPreview()
        PlaybackRuntime.recordPauseIntent()
        stopLaunchVoice()
        pendingAutoplay = false; networkRecovery.cancelPlaybackIntent()
        preparationGeneration++; preparationTask?.cancel(); preparationTask = null; preparingMessage = null
        fadeTask?.cancel(); interruption.cancelPlaybackIntent(); pausePending = true
        fun finish() {
            accountListening(); engine.pause(); pausePending = false; fadeGain = 1f
            protection.endPlayback("media"); applyProtection(); savePosition()
            if (hasFocus) { audio.abandonAudioFocusRequest(focusRequest); hasFocus = false }
            publish()
        }
        if (fade && engine.isPlaying) {
            val startGain = fadeGain
            fadeTask = scope.launch { repeat(5) { step -> delay(36); fadeGain = startGain * (1f - (step + 1) / 5f); applyProtection() }; finish(); fadeTask = null }
        } else finish()
    }

    private fun onFocusChanged(change: Int) {
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                pauseVideoPreview()
                stopLaunchVoice()
                val wantedBeforeInterruption = engine.playWhenReady && !pausePending
                pendingAutoplay = false; networkRecovery.cancelPlaybackIntent()
                fadeTask?.cancel(); pausePending = false; fadeGain = 1f
                accountListening(); interruption.begin(current?.occurrenceId, wantedBeforeInterruption)
                reprepareAfterInterruption = engine.mediaItemCount > 0
                engine.pause(); protection.interrupt(); hasFocus = false
                if (change == AudioManager.AUDIOFOCUS_LOSS) interruption.cancelPlaybackIntent()
                applyProtection(); savePosition()
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                hasFocus = true
                if (!playbackLocked && interruption.end(current?.occurrenceId, true, PlaybackRuntime.appActive)) {
                    protection.beginPlayback("media", SystemClock.elapsedRealtime()); applyProtection(); prepareEngineForResume(); engine.play()
                }
            }
        }
        publish()
    }

    fun reconnectNetworkAudio() {
        if (playbackLocked) return
        val item = current?.takeIf { it.isNetworkAudio } ?: return
        if (isPreparing) return
        val plan = networkRecovery.plan(item.occurrenceId, if (pendingQueueIndex != null) pendingPosition else engine.currentPosition,
            engine.playWhenReady && !pausePending)
        setQueue(queue, pendingQueueIndex ?: engine.currentMediaItemIndex, plan.positionMs, plan.autoplay)
    }
    fun seek(positionMs: Long) {
        if (playbackLocked) return
        val item = current ?: return
        accountListening()
        val duration = if (pendingQueueIndex == null) engine.duration.takeIf { it > 0 } ?: item.durationMs else item.durationMs
        val target = positionMs.coerceIn(0L, duration?.takeIf { it > 0 } ?: Long.MAX_VALUE)
        clockGuard.reset()
        networkRecovery.seek(item.occurrenceId, target)
        if (pendingQueueIndex != null) pendingPosition = target else engine.seekTo(target)
        // A paused player does not tick. Persist the requested position without waiting for a network read.
        persist(item, target, duration)
        publish()
    }
    fun skip(offset: Int) {
        if (playbackLocked || queue.size < 2) return
        val pending = pendingQueueIndex
        val next = if (pending != null) {
            adjacentIndex(pending, queue.size, offset, engine.repeatMode == Player.REPEAT_MODE_ALL) ?: return
        } else if (offset > 0) engine.nextMediaItemIndex else engine.previousMediaItemIndex
        if (next in queue.indices && next != (pending ?: engine.currentMediaItemIndex)) select(next)
    }
    fun select(index: Int) {
        if (playbackLocked || index !in queue.indices) return
        val previous = current?.occurrenceId
        if (pendingQueueIndex != null) {
            setQueue(queue, index, progress.resume(queue[index]), pendingAutoplay)
            timer = timer.afterManualSelection(previous, queue.drop(index).map { it.occurrenceId }, 0)
            return
        }
        savePosition()
        accountListening()
        val restart = engine.playbackState == Player.STATE_ENDED && engine.playWhenReady && !pausePending
        networkRecovery.clear()
        error = null
        clockGuard.reset()
        engine.seekTo(index, progress.resume(queue[index]))
        if (engine.playbackState == Player.STATE_IDLE) engine.prepare()
        if (restart) playExplicitly()
        timer = timer.afterManualSelection(previous, effectiveOrder(), 0)
        publish()
    }
    private fun effectiveOrder(): List<String> {
        val timeline = engine.currentTimeline
        if (timeline.isEmpty) return queue.drop(pendingQueueIndex ?: 0).map { it.occurrenceId }
        val indices = mutableListOf<Int>(); var index = engine.currentMediaItemIndex
        while (index in queue.indices && index !in indices) { indices += index; index = timeline.getNextWindowIndex(index, Player.REPEAT_MODE_OFF, engine.shuffleModeEnabled) }
        return indices.map { queue[it].occurrenceId }
    }
    fun reconcileTimer() { timer = timer.retainingValidTarget(effectiveOrder(), 0) }
    fun setSpeed(value: Float) { pitchCents = 0f; engine.playbackParameters = PlaybackParameters(AudioMath.clampRate(value), 1f); publish() }
    fun setPitch(value: Float) { pitchCents = 0f; engine.playbackParameters = PlaybackParameters(engine.playbackParameters.speed, 1f); publish() }
    fun setSleep(value: SleepTimer) { timer = value; publish() }
    fun allowSpeaker() { protection.allowCurrentSpeakerPlayback(); applyProtection(); publish() }
    fun setProtection(enabled: Boolean) {
        protection.setEnabled(enabled); applyProtection()
        scope.launch { repository.setPreference("hibiki.playback.speakerProtection", enabled.toString()) }
        publish()
    }
    fun removeOccurrence(id: String) {
        if (playbackLocked) return
        val index = queue.indexOfFirst { it.occurrenceId == id }
        if (index < 0) return
        if (pendingQueueIndex != null) {
            val resume = isPreparing; val autoplay = pendingAutoplay; val pendingId = current?.occurrenceId
            preparationGeneration++; preparationTask?.cancel(); preparationTask = null; preparingMessage = null
            queue = queue.filter { it.occurrenceId != id }
            val retained = queue.indexOfFirst { it.occurrenceId == pendingId }.takeIf { it >= 0 }
            pendingQueueIndex = retained ?: index.coerceAtMost(queue.lastIndex).coerceAtLeast(0)
            if (retained == null) pendingPosition = 0
            reconcileTimer()
            if (resume && queue.isNotEmpty()) setQueue(queue, pendingQueueIndex!!, pendingPosition, autoplay) else publish()
            return
        }
        if (current?.occurrenceId == id) pauseExplicitly(false)
        queue = queue.toMutableList().also { it.removeAt(index) }; engine.removeMediaItem(index)
        reconcileTimer()
        publish()
    }
    fun moveOccurrence(from: Int, to: Int) {
        if (playbackLocked) return
        if (from !in queue.indices || to !in queue.indices) return
        if (pendingQueueIndex != null) {
            val resume = isPreparing; val autoplay = pendingAutoplay; val id = current?.occurrenceId
            preparationGeneration++; preparationTask?.cancel(); preparationTask = null; preparingMessage = null
            queue = queue.toMutableList().apply { add(to, removeAt(from)) }; pendingQueueIndex = queue.indexOfFirst { it.occurrenceId == id }.coerceAtLeast(0)
            reconcileTimer(); if (resume) setQueue(queue, pendingQueueIndex!!, pendingPosition, autoplay) else publish(); return
        }
        queue = queue.toMutableList().also { it.add(to, it.removeAt(from)) }
        engine.moveMediaItem(from, to)
        reconcileTimer()
        publish()
    }
    private fun applyProtection() { engine.volume = if (protection.isMuted) 0f else fadeGain; launchPlayer?.volume = if (protection.isMuted) 0f else 1f; previewLease?.onMuteChanged?.invoke(protection.isMuted) }
    fun startLaunchVoice(ref: MediaRef, automatic: Boolean) {
        if (playbackLocked) return
        stopLaunchVoice()
        if (engine.playWhenReady || (automatic && audio.isMusicActive)) return
        launchTask = scope.launch {
            try {
                val item = repository.queueItems(listOf(ref)).first()
                require(!item.isVideo && !item.isNetworkAudio) { "请选择完整的本地音频或摘选。" }
                if (!PlaybackRuntime.appActive || engine.playWhenReady) return@launch
                val player = ExoPlayer.Builder(this@SimoPlaybackService, createSimoRenderers(this@SimoPlaybackService, TenBandEqualizerAudioProcessor(), ::updateActualRoute))
                    .setMediaSourceFactory(DefaultMediaSourceFactory(createSimoDataSourceFactory(this@SimoPlaybackService, repository))).build()
                launchPlayer = player
                player.setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(), false)
                protection.beginPlayback("launch", SystemClock.elapsedRealtime()); applyProtection()
                hasFocus = audio.requestAudioFocus(focusRequest) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
                if (!hasFocus) { stopLaunchVoice(); return@launch }
                player.addListener(object : Player.Listener {
                    override fun onPlayerError(error: PlaybackException) { this@SimoPlaybackService.error = error.localizedMessage; stopLaunchVoice() }
                    override fun onPlaybackStateChanged(playbackState: Int) { if (playbackState == Player.STATE_ENDED) stopLaunchVoice() }
                    override fun onIsPlayingChanged(isPlaying: Boolean) { publish() }
                })
                val uri = LocalMediaCompatibility(this@SimoPlaybackService).resolvePlayable(Uri.parse(item.uri!!))
                ensureActive(); player.setMediaItem(MediaItem.fromUri(uri)); player.prepare(); player.play(); publish()
                delay(10_000); stopLaunchVoice()
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) { error = failure.localizedMessage; stopLaunchVoice() }
        }
    }
    fun stopLaunchVoice() {
        launchTask?.cancel(); launchTask = null
        val player = launchPlayer; launchPlayer = null
        player?.release(); protection.endPlayback("launch")
        if (player != null && !engine.playWhenReady && hasFocus) { audio.abandonAudioFocusRequest(focusRequest); hasFocus = false }
        if (::engine.isInitialized) { applyProtection(); publish() }
    }
    private fun streamVolume() = audio.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat()
    private fun updateActualRoute(outputs: List<AudioDeviceInfo>) {
        val route = when {
            outputs.isEmpty() -> SpeakerProtectionPolicy.Route.UNKNOWN
            outputs.any { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER || it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE } -> SpeakerProtectionPolicy.Route.SPEAKER
            outputs.any { it.type == AudioDeviceInfo.TYPE_UNKNOWN } -> SpeakerProtectionPolicy.Route.UNKNOWN
            else -> SpeakerProtectionPolicy.Route.OTHER
        }
        protection.updateRoute(route, outputs.map { it.id }.sorted().joinToString(","), SystemClock.elapsedRealtime())
        applyProtection(); publish()
    }
    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) { protection.ignoreAutomaticVolumeChanges(SystemClock.elapsedRealtime()) }
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
            if (removedDevices.any { it.isSink && it.id.toString() in protection.routeId.split(',') }) pauseExplicitly(false)
        }
    }
    private val noisyReceiver = object : BroadcastReceiver() { override fun onReceive(context: Context?, intent: Intent?) { pauseExplicitly(false) } }
    private val volumeObserver = object : ContentObserver(main) {
        override fun onChange(selfChange: Boolean) {
            val next = streamVolume()
            protection.volumeChanged(volume, next, protection.routeId, SystemClock.elapsedRealtime()); volume = next
            applyProtection(); publish()
        }
    }
    private fun newListeningSession() {
        fractionalListeningMs = 0; lastTick = SystemClock.elapsedRealtime()
        sessionId = UUID.randomUUID().toString(); sessionStartedAt = System.currentTimeMillis(); sessionZone = ZoneId.systemDefault()
    }
    private fun accountListening() {
        val now = SystemClock.elapsedRealtime()
        val elapsed = if (lastTick == 0L) 0L else (now - lastTick).coerceIn(0, 1000)
        lastTick = now
        val item = previousItem ?: current ?: return
        if (priorWasPlaying) fractionalListeningMs += elapsed
        priorWasPlaying = engine.isPlaying
        if (fractionalListeningMs < 1000) return
        val seconds = fractionalListeningMs / 1000; fractionalListeningMs %= 1000
        val work = repository.state.value.works.firstOrNull { it.id == item.workId }
        val creator = repository.state.value.creators.firstOrNull { it.id == work?.creatorId }
        val delta = ListeningSessionDelta(sessionId, sessionStartedAt, Instant.ofEpochMilli(sessionStartedAt).atZone(sessionZone).toLocalDate().toString(),
            sessionZone.id, item.workId, item.trackId, item.workTitle, item.trackTitle, item.isSavedClip, seconds,
            work?.libraryKind, work?.creatorId, creator?.name)
        val checkpointWallMs = System.currentTimeMillis()
        persistenceScope.launch { repository.recordListening(delta, checkpointWallMs) }
    }
    internal fun checkpoint() { if (::engine.isInitialized && !playbackLocked) savePosition() }

    private fun savePosition() {
        if (pendingQueueIndex != null || engine.mediaItemCount == 0 || engine.playbackState == Player.STATE_ENDED) return
        val item = current ?: return
        if (engine.currentMediaItem?.mediaId != item.occurrenceId) return
        persist(item, engine.currentPosition, engine.duration.takeIf { it > 0 } ?: item.durationMs)
    }

    private fun persist(item: QueueItem, position: Long, duration: Long?, completed: Boolean = false) {
        lastCheckpointMs = SystemClock.elapsedRealtime()
        val value = progress.record(item, position, duration)
        val prior = positionWrite
        // IO launches may start out of order. Keep the last seek authoritative even during rapid switching.
        positionWrite = persistenceScope.launch {
            prior?.join()
            try {
                repository.savePlaybackPosition(item.mediaRef, value)
                if (item.workId > 0 && (completed || ResumePolicy.shouldMarkListened(position, duration)) &&
                    repository.snapshot().works.none { it.id == item.workId && it.listened }) {
                    repository.setListened(item.workId, true)
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                scope.launch { if (current?.occurrenceId == item.occurrenceId) { error = failure.localizedMessage; publish() } }
            }
        }
    }
    fun publish() {
        if (!::engine.isInitialized) return
        PlaybackRuntime.mutableState.value = PlaybackSnapshot(queue, pendingQueueIndex ?: engine.currentMediaItemIndex.coerceAtLeast(0), engine.isPlaying,
            isPreparing || engine.playbackState == Player.STATE_BUFFERING, if (pendingQueueIndex != null) pendingPosition else engine.currentPosition.coerceAtLeast(0), engine.duration.takeIf { it > 0 } ?: current?.durationMs ?: 0,
            protection.isMuted && protection.isActive, protection.enabled, engine.playbackParameters.speed, pitchCents,
            engine.repeatMode, engine.shuffleModeEnabled, timer, timer.remainingSeconds(SystemClock.elapsedRealtime()), error, launchPlayer?.isPlaying == true, preparingMessage)
    }
    override fun onDestroy() {
        previewLease?.token?.let(::endVideoPreview)
        stopLaunchVoice(); accountListening(); savePosition()
        PlaybackRuntime.service = null
        audio.unregisterAudioDeviceCallback(deviceCallback)
        unregisterReceiver(noisyReceiver); contentResolver.unregisterContentObserver(volumeObserver)
        audio.abandonAudioFocusRequest(focusRequest)
        session.release(); engine.release(); scope.cancel()
        val pending = persistenceScope.coroutineContext[Job]!!.children.toList()
        CoroutineScope(Dispatchers.IO).launch { pending.joinAll(); persistenceScope.cancel() }
        super.onDestroy()
    }
}
