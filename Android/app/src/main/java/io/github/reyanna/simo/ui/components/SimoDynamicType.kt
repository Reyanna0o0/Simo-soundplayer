package io.github.reyanna.simo.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import io.github.reyanna.simo.ui.theme.SimoTheme

/** Preserve the user's scale for layout decisions even inside a capped toolbar. */
val LocalSimoSystemFontScale = staticCompositionLocalOf<Float?> { null }

object SimoDynamicType {
    val fontScale: Float @Composable get() = LocalSimoSystemFontScale.current ?: LocalDensity.current.fontScale
    val isAccessibility: Boolean @Composable get() = fontScale >= 1.5f
    const val controlMaximumScale = 23f / 17f
}

/** iOS xxxLarge-equivalent bound for short controls only; never wrap reading content. */
@Composable
fun ProvideSimoControlScale(maxScale: Float = SimoDynamicType.controlMaximumScale, content: @Composable () -> Unit) {
    val density = LocalDensity.current
    val original = SimoDynamicType.fontScale
    CompositionLocalProvider(LocalSimoSystemFontScale provides original,
        LocalDensity provides Density(density.density, minOf(density.fontScale, maxScale)), content = content)
}

@Composable
fun SimoControlText(text: String, modifier: Modifier = Modifier, color: Color = SimoTheme.colors.ink,
    style: TextStyle = SimoTheme.typography.body, maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip, textAlign: TextAlign? = null) {
    ProvideSimoControlScale { SimoText(text, modifier, color, style, maxLines, overflow, textAlign) }
}
