package io.github.reyanna.simo.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.selection.toggleable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.reyanna.simo.ui.theme.AppPalette
import io.github.reyanna.simo.ui.theme.SimoDimensions
import io.github.reyanna.simo.ui.theme.SimoGradientColors
import io.github.reyanna.simo.ui.theme.SimoTheme

@Composable
fun SimoText(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = SimoTheme.colors.ink,
    style: TextStyle = SimoTheme.typography.body,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
    textAlign: TextAlign? = null,
) {
    BasicText(text = text, modifier = modifier,
        style = style.merge(TextStyle(color = color, textAlign = textAlign ?: TextAlign.Unspecified)),
        maxLines = maxLines, overflow = overflow)
}

enum class SimoBackdrop { Page, Player }

/** Put this on the full window/page; nested transparent content shares the same gradient. */
@Composable
fun SimoPage(
    modifier: Modifier = Modifier,
    backdrop: SimoBackdrop = SimoBackdrop.Page,
    content: @Composable BoxScope.() -> Unit,
) {
    val palette = SimoTheme.palette
    val background = SimoTheme.colors.background
    Box(modifier.fillMaxSize().drawBehind {
        if (palette == AppPalette.purple) {
            val colors = if (backdrop == SimoBackdrop.Player) SimoGradientColors.purplePlayer else SimoGradientColors.purplePage
            val from = if (backdrop == SimoBackdrop.Player) Offset(0f, size.height) else Offset(size.width, 0f)
            val to = if (backdrop == SimoBackdrop.Player) Offset(size.width, 0f) else Offset(0f, size.height)
            drawRect(Brush.linearGradient(*SimoGradientColors.stops.zip(colors).toTypedArray(), start = from, end = to))
        } else drawRect(background)
    }, content = content)
}

@Composable
fun SimoGroupedCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier.widthIn(max = SimoDimensions.listMaximumWidth).fillMaxWidth()
        .clip(RoundedCornerShape(SimoDimensions.groupedCornerRadius))
        .background(SimoTheme.colors.groupedCard), content = content)
}

@Composable
fun SimoNavigationTitle(
    title: String,
    modifier: Modifier = Modifier,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    Row(modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        SimoControlText(title, Modifier.weight(1f), color = SimoTheme.colors.titleInk,
            style = SimoTheme.typography.largeTitle, maxLines = 2, overflow = TextOverflow.Ellipsis)
        trailing()
    }
}

@Composable
fun SimoSectionLabel(text: String, modifier: Modifier = Modifier) {
    SimoText(text, modifier.padding(start = 16.dp, top = 22.dp, bottom = 7.dp),
        color = SimoTheme.colors.secondary, style = SimoTheme.typography.footnote)
}

@Composable
fun SimoSeparator(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(0.5.dp).background(SimoTheme.colors.separator.copy(alpha = 0.65f)))
}

@Composable
fun SimoActionRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    onClick: (() -> Unit)? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val interaction = if (onClick == null) Modifier else Modifier.clickable(role = Role.Button, onClick = onClick)
    Row(modifier.then(interaction).fillMaxWidth().heightIn(min = 44.dp)
        .padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        if (leading != null) {
            leading()
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            SimoText(title)
            if (subtitle != null) SimoText(subtitle, color = SimoTheme.colors.secondary,
                style = SimoTheme.typography.footnote)
        }
        if (trailing != null) {
            Spacer(Modifier.width(12.dp))
            trailing()
        }
    }
}

@Composable
fun SimoPillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val colors = SimoTheme.colors
    Box(modifier.heightIn(min = SimoDimensions.controlSize).clip(CircleShape)
        .background(colors.surface.copy(alpha = if (enabled) 1f else 0.5f))
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
        .padding(horizontal = 18.dp, vertical = 10.dp), contentAlignment = Alignment.Center) {
        SimoControlText(text, color = if (enabled) colors.iconTint else colors.secondary,
            style = SimoTheme.typography.headline, textAlign = TextAlign.Center)
    }
}

/** Self-drawn switch with Android semantics; no Material palette or dimensions are applied. */
@Composable
fun SimoSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    label: String? = null,
    enabled: Boolean = true,
) {
    val position by animateFloatAsState(if (checked) 1f else 0f, label = "switchPosition")
    val colors = SimoTheme.colors
    val palette = SimoTheme.palette
    val active = if (palette == AppPalette.native) Color(0xFF34C759) else colors.iconTint
    Box(modifier.size(width = 55.dp, height = 44.dp)
        .semantics { if (label != null) contentDescription = label }
        .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange),
        contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(width = 51.dp, height = 31.dp)) {
            val alpha = if (enabled) 1f else 0.45f
            val track = if (checked) active else colors.separator
            drawRoundRect(track.copy(alpha = alpha), cornerRadius = CornerRadius(size.height / 2))
            val radius = size.height / 2 - 2.dp.toPx()
            val x = size.height / 2 + (size.width - size.height) * position
            drawCircle(Color.Black.copy(alpha = 0.08f * alpha), radius + 0.8.dp.toPx(), Offset(x, size.height / 2 + 0.7.dp.toPx()))
            drawCircle(Color.White.copy(alpha = alpha), radius, Offset(x, size.height / 2))
        }
    }
}
