package io.github.reyanna.simo.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import io.github.reyanna.simo.ui.theme.AppPalette
import io.github.reyanna.simo.ui.theme.SimoGradientColors
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.reyanna.simo.ui.LocalStrings
import io.github.reyanna.simo.ui.theme.SimoTheme

enum class SimoSheetDetent { Content, Half, Large, Fullscreen }
private class SheetCloseState { var enabled by mutableStateOf(true) }
private val LocalSheetDismissAllowed = staticCompositionLocalOf { true }
private val LocalSheetCloseState = staticCompositionLocalOf<SheetCloseState?> { null }

/** Saving editors can block window/back/drag dismissal without hiding their draft. */
@Composable fun SimoSheetDismissGuard(enabled: Boolean) {
    val state = LocalSheetCloseState.current
    DisposableEffect(state, enabled) {
        state?.enabled = enabled
        onDispose { state?.enabled = true }
    }
}

/** App-owned sheet surface. Android still owns the window, IME and system navigation. */
@Composable
fun SimoSheet(onDismiss: () -> Unit, modifier: Modifier = Modifier,
    detent: SimoSheetDetent = SimoSheetDetent.Large, dismissEnabled: Boolean = true,
    showHandle: Boolean = detent != SimoSheetDetent.Fullscreen, content: @Composable ColumnScope.() -> Unit) {
    val dismiss by rememberUpdatedState(onDismiss)
    val closeState = remember { SheetCloseState() }
    val canDismiss = dismissEnabled && closeState.enabled
    val allowed by rememberUpdatedState(canDismiss)
    var expanded by remember(detent) { mutableStateOf(detent != SimoSheetDetent.Half) }
    val text = LocalStrings.current
    val palette = SimoTheme.palette
    val background = SimoTheme.colors.background
    val density = LocalDensity.current
    val threshold = with(density) { 44.dp.toPx() }
    Dialog(onDismissRequest = { if (allowed) dismiss() }, properties = DialogProperties(
        dismissOnBackPress = canDismiss, dismissOnClickOutside = false,
        usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val keyboardVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect { window?.setDimAmount(0f) }
        Box(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize().background(if (detent == SimoSheetDetent.Fullscreen) background else Color.Black.copy(alpha = .32f))
                .testTag("SimoSheetScrim").clickable(enabled = canDismiss,
                    interactionSource = remember { MutableInteractionSource() }, indication = null,
                    role = Role.Button, onClickLabel = text.text("关闭")) { dismiss() })
            BoxWithConstraints(Modifier.fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                .imePadding(), contentAlignment = Alignment.BottomCenter) {
                val full = detent == SimoSheetDetent.Fullscreen
                val maximum = if (full) maxHeight else (maxHeight - 8.dp).coerceAtLeast(0.dp)
                val height = when {
                    detent == SimoSheetDetent.Content -> Modifier.heightIn(max = maximum)
                    detent == SimoSheetDetent.Half && !expanded && !keyboardVisible -> Modifier.height(maxHeight * .5f)
                    else -> Modifier.height(maximum)
                }
                val width = if (full) Modifier.fillMaxWidth() else Modifier.widthIn(max = 660.dp).fillMaxWidth()
                Column(modifier.then(width).then(height).testTag("SimoSheetSurface")
                    .clip(RoundedCornerShape(topStart = if (full) 0.dp else 28.dp, topEnd = if (full) 0.dp else 28.dp))
                    .drawBehind {
                        if (palette == AppPalette.purple) drawRect(Brush.linearGradient(
                            *SimoGradientColors.stops.zip(SimoGradientColors.purplePage).toTypedArray(),
                            start = Offset(size.width, 0f), end = Offset(0f, size.height)))
                        else drawRect(background)
                    }
                    .pointerInput(Unit) { /* Keep empty surface taps from reaching the scrim. */ }
                    .windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom))) {
                    if (showHandle) {
                        var drag by remember { mutableFloatStateOf(0f) }
                        Box(Modifier.fillMaxWidth().height(28.dp).testTag("SimoSheetHandle")
                            .semantics { contentDescription = text.text(if (expanded) "收起" else "展开") }
                            .clickable { if (detent == SimoSheetDetent.Half) expanded = !expanded }
                            .pointerInput(detent, dismissEnabled, expanded) {
                                detectVerticalDragGestures(onDragStart = { drag = 0f }, onDragCancel = { drag = 0f },
                                    onDragEnd = {
                                        if (drag < -threshold && detent == SimoSheetDetent.Half) expanded = true
                                        else if (drag > threshold) {
                                            if (detent == SimoSheetDetent.Half && expanded) expanded = false
                                            else if (allowed) dismiss()
                                        }
                                    }) { change, delta -> change.consume(); drag += delta }
                            }, contentAlignment = Alignment.Center) {
                            Box(Modifier.size(36.dp, 5.dp).clip(RoundedCornerShape(3.dp)).background(SimoTheme.colors.secondary.copy(alpha = .35f)))
                        }
                    }
                    CompositionLocalProvider(LocalSheetCloseState provides closeState, LocalSheetDismissAllowed provides canDismiss) { content() }
                }
            }
        }
    }
}

@Composable
fun SimoSheetHeader(title: String, onClose: () -> Unit, closeLabel: String = LocalStrings.current.text("完成")) {
    val enabled = LocalSheetDismissAllowed.current
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        SimoControlText(title, Modifier.weight(1f).padding(end = 12.dp), style = SimoTheme.typography.headline,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
        Box(Modifier.heightIn(min = 44.dp).widthIn(min = 44.dp).clickable(enabled = enabled, role = Role.Button, onClick = onClose), contentAlignment = Alignment.Center) {
            SimoControlText(closeLabel, color = SimoTheme.colors.iconTint, style = SimoTheme.typography.headline, textAlign = TextAlign.Center)
        }
    }
    SimoSeparator()
}
