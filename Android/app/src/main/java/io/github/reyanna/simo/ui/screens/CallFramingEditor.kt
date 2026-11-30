package io.github.reyanna.simo.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.reyanna.simo.data.CallFraming
import io.github.reyanna.simo.ui.LocalStrings
import io.github.reyanna.simo.ui.components.*
import io.github.reyanna.simo.ui.theme.SimoTheme

enum class CallPreviewKind(val aspectRatio: Float) { Avatar(1f), Background(9f / 19.5f), Local(3f / 4f) }

/** Matches CallFramingPreview: decorations do not intercept the image gestures. */
@Composable
fun CallAppearancePreview(model: Any?, kind: String, framing: CallFraming, previewKind: CallPreviewKind,
    modifier: Modifier = Modifier, active: Boolean = true, allowsBlur: Boolean = true,
    onFramingChange: ((CallFraming) -> Unit)? = null) {
    val t = LocalStrings.current
    val latest by rememberUpdatedState(framing)
    val changed by rememberUpdatedState(onFramingChange)
    val corner = if (previewKind == CallPreviewKind.Background) 24.dp else 16.dp
    val effective = if (allowsBlur) framing else framing.copy(fillMode = "black")
    BoxWithConstraints(modifier.aspectRatio(previewKind.aspectRatio).clip(RoundedCornerShape(corner))
        .background(Color.Black).border(1.dp, Color.White.copy(.16f), RoundedCornerShape(corner))
        .semantics { contentDescription = t.text("显示取景预览") }) {
        val density = LocalDensity.current
        val width = with(density) { maxWidth.toPx() }; val height = with(density) { maxHeight.toPx() }
        val gestures = if (onFramingChange == null || kind != "video") Modifier else Modifier.pointerInput(model, width, height) {
            detectTransformGestures { _, pan, zoom, _ -> changed?.invoke(latest.copy(
                zoom = (latest.zoom * zoom).coerceIn(.25, 5.0),
                offsetX = (latest.offsetX + pan.x / width * 2).coerceIn(-1.0, 1.0),
                offsetY = (latest.offsetY + pan.y / height * 2).coerceIn(-1.0, 1.0))) }
        }
        if (model == null) Icon(Icons.Outlined.Image, t.text("尚未选择显示图片"), Modifier.align(Alignment.Center).size(28.dp), tint = Color.White.copy(.55f))
        else if (kind == "video") CallBackgroundVideo(model, effective, active, Modifier.fillMaxSize().then(gestures))
        else CallFramedImage(model, effective.copy(spatialEffectEnabled = effective.spatialEffectEnabled.takeIf { active }), Modifier.fillMaxSize(),
            defaultScale = if (previewKind == CallPreviewKind.Background) ContentScale.Crop else ContentScale.Fit,
            onFramingChange = onFramingChange)
        if (previewKind == CallPreviewKind.Background) {
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Black.copy(.25f), Color.Transparent, Color.Black.copy(.72f)))))
            val scale = maxWidth.value / 390f
            // Decorative preview text scales with the miniature, not the system text size.
            CompositionLocalProvider(LocalDensity provides androidx.compose.ui.unit.Density(density.density, 1f)) {
                Column(Modifier.fillMaxSize().padding(horizontal = (22 * scale).dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Column(Modifier.padding(top = (48 * scale).dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy((5 * scale).dp)) {
                        SimoText(t.text("通话预览"), style = SimoTheme.typography.body.copy(fontSize = (22 * scale).sp, fontWeight = FontWeight.SemiBold), color = Color.White, maxLines = 1)
                        SimoText(t.text("通话中"), style = SimoTheme.typography.body.copy(fontSize = (13 * scale).sp), color = Color.White)
                    }
                    Spacer(Modifier.weight(1f))
                    Row(horizontalArrangement = Arrangement.spacedBy((25 * scale).dp)) {
                        listOf(Icons.Outlined.Videocam, Icons.Outlined.Mic, Icons.Outlined.VolumeUp, Icons.Outlined.PersonOutline).forEach { icon ->
                            PreviewIcon(icon, scale, Modifier.size((56 * scale).dp).background(Color.White.copy(.16f), CircleShape))
                        }
                    }
                    PreviewIcon(Icons.Outlined.CallEnd, scale, Modifier.padding(top = (25 * scale).dp).size((60 * scale).dp).background(Color.Red, CircleShape))
                    SimoText(t.text("字幕叠在画面上，背景仍铺满"), Modifier.padding(top = (27 * scale).dp), style = SimoTheme.typography.body.copy(fontSize = (14 * scale).sp), color = Color.White, maxLines = 1)
                    Row(Modifier.fillMaxWidth().padding(top = (23 * scale).dp, bottom = (48 * scale).dp), horizontalArrangement = Arrangement.SpaceBetween) {
                        listOf(Icons.Outlined.Speed, Icons.Outlined.SwapVert, Icons.Outlined.Bedtime, Icons.Outlined.PlaylistAdd, Icons.Outlined.FavoriteBorder, Icons.Outlined.List).forEach { icon ->
                            Icon(icon, null, Modifier.size((17 * scale).dp), tint = Color.White)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PreviewIcon(icon: ImageVector, scale: Float, modifier: Modifier) {
    Box(modifier, contentAlignment = Alignment.Center) { Icon(icon, null, Modifier.size((22 * scale).dp), tint = Color.White) }
}

/** Navigation controls stay outside the scroll view and remain reachable above the keyboard. */
@Composable
fun CallEditorNavigation(title: String, confirm: String, enabled: Boolean = true, onCancel: () -> Unit,
    onConfirm: () -> Unit, cancelEnabled: Boolean = true) {
    val t = LocalStrings.current
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SimoControlText(t.text("取消"), Modifier.sizeIn(minWidth = 44.dp, minHeight = 44.dp).clickable(enabled = cancelEnabled, onClick = onCancel).padding(vertical = 12.dp, horizontal = 4.dp),
            color = if (cancelEnabled) SimoTheme.colors.iconTint else SimoTheme.colors.secondary, style = SimoTheme.typography.body)
        SimoControlText(title, Modifier.weight(1f), style = SimoTheme.typography.headline, textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis)
        SimoControlText(confirm, Modifier.sizeIn(minWidth = 44.dp, minHeight = 44.dp).clickable(enabled = enabled, onClick = onConfirm).padding(vertical = 12.dp, horizontal = 4.dp),
            color = if (enabled) SimoTheme.colors.iconTint else SimoTheme.colors.secondary, style = SimoTheme.typography.headline)
    }
}

/** Independent framing draft: cancel/back never writes to the enclosing profile draft. */
@Composable
fun CallFramingEditor(title: String, model: Any?, kind: String, framing: CallFraming,
    previewKind: CallPreviewKind, allowsBlur: Boolean, onCancel: () -> Unit, onUse: (CallFraming) -> Unit) {
    val t = LocalStrings.current
    var draft by remember(framing) { mutableStateOf(if (allowsBlur) framing else framing.copy(fillMode = "black")) }
    fun reset(mode: String) { draft = draft.copy(contentMode = mode, zoom = 1.0, offsetX = 0.0, offsetY = 0.0) }
    SimoPage {
        Column(Modifier.fillMaxSize()) {
            CallEditorNavigation(title, t.text("使用"), onCancel = onCancel, onConfirm = { onUse(if (allowsBlur) draft else draft.copy(fillMode = "black")) })
            BoxWithConstraints(Modifier.weight(1f)) {
                val previewWidth = if (previewKind == CallPreviewKind.Background) minOf(330.dp, maxOf(210.dp, maxHeight * .6f * previewKind.aspectRatio)) else 320.dp
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
                    Column(Modifier.widthIn(max = 600.dp).fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            CallAppearancePreview(model, kind, draft, previewKind, Modifier.widthIn(max = previewWidth).fillMaxWidth(), allowsBlur = allowsBlur, onFramingChange = { draft = it })
                        }
                        SegmentedChoices(listOf("fill" to t.text("铺满画面"), "fit" to t.text("完整显示")), draft.contentMode ?: if (previewKind == CallPreviewKind.Background) "fill" else "fit") { draft = draft.copy(contentMode = it) }
                        ValueSlider(draft.zoom.toFloat(), .25f..5f, t.text("显示缩放")) { draft = draft.copy(zoom = it.toDouble()) }
                        if (allowsBlur) SegmentedChoices(listOf("black" to t.text("黑色填边"), "blur" to t.text("模糊填边")), draft.fillMode) { draft = draft.copy(fillMode = it) }
                        SimoText(t.text(if (previewKind == CallPreviewKind.Local) "这里按你的头像小窗比例显示。拖动或双指缩放；缩小后可保留黑边。" else "直接拖动或双指缩放取景。铺满会裁去边缘，完整显示可保留整张图片；原文件不变。"), style = SimoTheme.typography.footnote, color = SimoTheme.colors.secondary)
                        if (SimoDynamicType.isAccessibility) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            SimoPillButton(t.text("铺满并居中"), { reset("fill") }, Modifier.fillMaxWidth())
                            SimoPillButton(t.text("完整显示并居中"), { reset("fit") }, Modifier.fillMaxWidth())
                        } else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            SimoControlText(t.text("铺满并居中"), Modifier.clickable { reset("fill") }.heightIn(min = 44.dp).padding(vertical = 12.dp), color = SimoTheme.colors.iconTint, style = SimoTheme.typography.subheadline)
                            SimoControlText(t.text("完整显示并居中"), Modifier.clickable { reset("fit") }.heightIn(min = 44.dp).padding(vertical = 12.dp), color = SimoTheme.colors.iconTint, style = SimoTheme.typography.subheadline)
                        }
                        if (previewKind == CallPreviewKind.Background && kind == "image") {
                            SimoActionRow(t.text("空间效果 · 增强"), trailing = { SimoSwitch(draft.spatialEffectEnabled == true, { draft = draft.copy(spatialEffectEnabled = it) }) })
                            SimoText(t.text("轻晃手机查看图片的前后层次。开启时略微放大，关闭恢复原取景；原图片不变。"), style = SimoTheme.typography.footnote, color = SimoTheme.colors.secondary)
                        }
                    }
                }
            }
        }
    }
}
