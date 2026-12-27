@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package io.github.reyanna.simo

import android.app.PictureInPictureParams
import android.app.PendingIntent
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.drawable.Icon
import android.os.Bundle
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.*
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import io.github.reyanna.simo.playback.PlaybackRuntime
import io.github.reyanna.simo.playback.SimoPlaybackService
import io.github.reyanna.simo.ui.SimoRoot
import io.github.reyanna.simo.ui.screens.SubtitlePipRuntime
import io.github.reyanna.simo.backup.AndroidBackupManager
import io.github.reyanna.simo.ui.Localizer
import io.github.reyanna.simo.ui.LocalStrings
import io.github.reyanna.simo.ui.components.*
import io.github.reyanna.simo.ui.screens.FeaturePage
import io.github.reyanna.simo.ui.theme.SimoTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private var controller by mutableStateOf<MediaController?>(null)
    private var pip by mutableStateOf(false)
    private var failure by mutableStateOf<String?>(null)
    private var subtitlePip = false
    private var pipRatio = Rational(16, 9)
    private var pipReceiverRegistered = false
    private val subtitleToggleAction get() = "$packageName.subtitle-pip-toggle"
    private val subtitleReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == subtitleToggleAction && subtitlePip && pip) {
                SubtitlePipRuntime.setPaused(!SubtitlePipRuntime.paused.value)
                setPictureInPictureParams(pictureInPictureParams())
            }
        }
    }
    private lateinit var controllerFuture: ListenableFuture<MediaController>
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as SimoApplication
        if (app.restoreBlocked) {
            setContent {
                val strings = remember { Localizer(this, "system") }
                val scope = rememberCoroutineScope()
                var message by remember { mutableStateOf(if (app.repositoryOpened) "恢复已准备好。关闭厮磨后重新打开，才会替换当前媒体库。" else app.startupMessage ?: "资料恢复尚未完成，请重试恢复或回滚。") }
                var busy by remember { mutableStateOf(false) }
                var canCancel by remember { mutableStateOf(false) }
                LaunchedEffect(message, busy) { if (!busy) canCancel = withContext(Dispatchers.IO) { AndroidBackupManager.canCancelPendingRestoreBeforeStart(this@MainActivity) } }
                fun recover(cancel: Boolean) {
                    if (busy) return
                    busy = true
                    scope.launch {
                        try {
                            message = if (cancel) { AndroidBackupManager.cancelPendingRestoreBeforeStart(this@MainActivity); "待恢复操作已取消。" }
                                else withContext(Dispatchers.IO) {
                                    check(!app.repositoryOpened) { "请关闭厮磨后重新打开，完成恢复。" }
                                    AndroidBackupManager.applyPendingBeforeDatabaseOpen(this@MainActivity)
                                } ?: "恢复状态已更新。"
                            // No repository or media service is opened until the journal gate is gone.
                            if (!app.restoreBlocked) recreate()
                        } catch (cancelled: CancellationException) { throw cancelled }
                        catch (failure: Exception) { message = failure.localizedMessage ?: "恢复未完成，请重试。" }
                        finally { busy = false }
                    }
                }
                CompositionLocalProvider(LocalStrings provides strings) { SimoTheme {
                    FeaturePage(strings.text("资料恢复尚未完成"), { if (!busy) finish() }) {
                        SimoText(strings.text(message))
                        SimoText(strings.text("媒体库暂时停止打开。请勿卸载 App，以免丢失当前资料和恢复副本。"), style = SimoTheme.typography.footnote, color = SimoTheme.colors.secondary)
                        if (app.repositoryOpened) SimoPillButton(strings.text("关闭厮磨"), {
                            finishAffinity(); android.os.Process.killProcess(android.os.Process.myPid())
                        }, enabled = !busy)
                        else SimoPillButton(strings.text(if (busy) "正在处理…" else "重试恢复或回滚"), { recover(false) }, enabled = !busy)
                        if (canCancel) SimoPillButton(strings.text("取消尚未开始的恢复"), { recover(true) }, enabled = !busy)
                    }
                } }
            }
            return
        }
        ContextCompat.registerReceiver(this, subtitleReceiver, IntentFilter(subtitleToggleAction), ContextCompat.RECEIVER_NOT_EXPORTED)
        pipReceiverRegistered = true
        controllerFuture = MediaController.Builder(this, SessionToken(this, ComponentName(this, SimoPlaybackService::class.java))).buildAsync()
        controllerFuture.addListener({
            runCatching { controllerFuture.get() }.onSuccess { controller = it }.onFailure { failure = it.localizedMessage }
        }, ContextCompat.getMainExecutor(this))
        setContent {
            SimoRoot((application as SimoApplication).repository, controller, pip, failure,
                onPip = { startPip(16, 9, subtitles = false) },
                onSubtitlePip = { width, height -> startPip(width, height, subtitles = true) })
        }
    }
    private fun startPip(width: Int, height: Int, subtitles: Boolean) {
        if (!packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) {
            failure = localize("此设备暂不支持系统画中画。"); return
        }
        subtitlePip = subtitles; SubtitlePipRuntime.setPaused(false)
        val ratio = width.toDouble() / height.coerceAtLeast(1)
        pipRatio = when { ratio > 2.39 -> Rational(239, 100); ratio < 1 / 2.39 -> Rational(100, 239); else -> Rational(width.coerceAtLeast(1), height.coerceAtLeast(1)) }
        runCatching { enterPictureInPictureMode(pictureInPictureParams()) }.onSuccess { entered ->
            if (!entered) { subtitlePip = false; failure = localize("无法开启系统画中画，请检查此 App 的画中画权限。") }
        }.onFailure { subtitlePip = false; failure = it.localizedMessage ?: localize("无法开启系统画中画。") }
    }
    private fun localize(key: String): String = Localizer(this, (application as SimoApplication).repository.state.value.settings["appInterfaceLanguage"] ?: "system").text(key)
    private fun pictureInPictureParams(): PictureInPictureParams {
        val builder = PictureInPictureParams.Builder().setAspectRatio(pipRatio)
        if (subtitlePip) {
            val paused = SubtitlePipRuntime.paused.value
            val strings = Localizer(this, (application as SimoApplication).repository.state.value.settings["appInterfaceLanguage"] ?: "system")
            val title = strings.text(if (paused) "继续字幕" else "暂停字幕")
            val action = PendingIntent.getBroadcast(this, 301, Intent(subtitleToggleAction).setPackage(packageName), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            builder.setActions(listOf(RemoteAction(Icon.createWithResource(this, if (paused) android.R.drawable.ic_media_play else android.R.drawable.ic_media_pause), title, title, action)))
        } else builder.setActions(emptyList())
        return builder.build()
    }
    override fun onResume() { super.onResume(); PlaybackRuntime.appActive = true }
    override fun onPause() { PlaybackRuntime.appActive = false; PlaybackRuntime.service?.checkpoint(); PlaybackRuntime.stopLaunchVoice(); super.onPause() }
    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig); pip = isInPictureInPictureMode
        if (!isInPictureInPictureMode) { subtitlePip = false; SubtitlePipRuntime.setPaused(false) }
    }
    override fun onDestroy() {
        if (::controllerFuture.isInitialized) MediaController.releaseFuture(controllerFuture)
        if (pipReceiverRegistered) unregisterReceiver(subtitleReceiver)
        super.onDestroy()
    }
}
