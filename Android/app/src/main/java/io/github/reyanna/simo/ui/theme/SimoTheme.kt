package io.github.reyanna.simo.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import io.github.reyanna.simo.ui.components.LocalSimoSystemFontScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Stable persisted values deliberately match the iOS AppPalette raw values. */
enum class AppPalette {
    native, porcelain, graphite, purple;

    companion object {
        fun fromStored(value: String?): AppPalette = entries.firstOrNull { it.name == value } ?: porcelain
    }
}

private fun rgb(value: Long) = Color(0xFF000000 or value)

/** Source: iOS AppTheme.swift. Native semantic colors are explicit close approximations. */
@Immutable
data class SimoColors(
    val background: Color,
    val card: Color,
    val groupedCard: Color,
    val surface: Color,
    val ink: Color,
    val secondary: Color,
    val tertiary: Color,
    val emphasisInk: Color,
    val iconTint: Color,
    val separator: Color,
    val statisticsStart: Color,
    val statisticsEnd: Color,
    val emptyListeningHour: Color,
    val peakListeningHour: Color,
    val shadow: Color,
    val isDark: Boolean,
) {
    val accent: Color get() = emphasisInk
    val titleInk: Color get() = emphasisInk
    val primaryText: Color get() = ink
    val secondaryText: Color get() = secondary
    val tertiaryText: Color get() = tertiary
    val onAccent: Color get() = if (isDark) background else Color.White
    val statisticsSummaryGradient: Brush get() = Brush.linearGradient(listOf(statisticsStart, statisticsEnd))
}

/** Pure palette resolution is also usable by offscreen report and screenshot renderers. */
fun simoColors(palette: AppPalette, systemDark: Boolean = false): SimoColors = when (palette) {
    AppPalette.porcelain -> SimoColors(
        background = rgb(0xFAF8F2), card = rgb(0xFFFDF8), groupedCard = rgb(0xFFFEFC),
        surface = rgb(0xECE9DE), ink = rgb(0x292924), secondary = rgb(0x666456), tertiary = rgb(0x666456),
        emphasisInk = rgb(0xA52332), iconTint = rgb(0x9A322A), separator = rgb(0xD9D5C8),
        statisticsStart = rgb(0xF4DFD9), statisticsEnd = rgb(0xFFF7F2),
        emptyListeningHour = rgb(0xF8E9E4), peakListeningHour = rgb(0xA52332), shadow = rgb(0x695443),
        isDark = false,
    )
    AppPalette.graphite -> SimoColors(
        background = rgb(0x27282B), card = rgb(0x353639), groupedCard = rgb(0x353639),
        surface = rgb(0x2F3033), ink = rgb(0xF1EDEA), secondary = rgb(0xC5BEBB), tertiary = rgb(0xAAA4A2),
        emphasisInk = rgb(0xEDEBE6), iconTint = rgb(0xDAD7D0), separator = rgb(0x4B4A4C),
        statisticsStart = rgb(0x4A494B), statisticsEnd = rgb(0x333538),
        emptyListeningHour = rgb(0x414246), peakListeningHour = rgb(0xDFD9CD), shadow = rgb(0x0E0E10),
        isDark = true,
    )
    AppPalette.purple -> SimoColors(
        background = rgb(0x1D224A), card = rgb(0x2D2A45), groupedCard = rgb(0x2D2A45),
        surface = rgb(0x373249), ink = rgb(0xF6F3FA), secondary = rgb(0xD4CFE0), tertiary = rgb(0xBEB8CB),
        emphasisInk = rgb(0xFFFFFF), iconTint = rgb(0xD8BDF3), separator = rgb(0x50485F),
        statisticsStart = rgb(0x574262), statisticsEnd = rgb(0x373552),
        emptyListeningHour = rgb(0x423D55), peakListeningHour = rgb(0x9D83BA), shadow = rgb(0x090916),
        isDark = true,
    )
    AppPalette.native -> if (systemDark) SimoColors(
        background = Color.Black, card = rgb(0x1C1C1E), groupedCard = rgb(0x1C1C1E),
        surface = rgb(0x1C1C1E), ink = Color.White, secondary = rgb(0xAEAEB2), tertiary = rgb(0x636366),
        emphasisInk = rgb(0x0A84FF), iconTint = rgb(0x0A84FF), separator = rgb(0x38383A),
        statisticsStart = rgb(0x0A84FF).copy(alpha = 0.13f), statisticsEnd = rgb(0x1C1C1E),
        emptyListeningHour = rgb(0xAEAEB2).copy(alpha = 0.12f), peakListeningHour = rgb(0x0A84FF),
        shadow = Color.Black, isDark = true,
    ) else SimoColors(
        background = rgb(0xF2F2F7), card = Color.White, groupedCard = Color.White,
        surface = rgb(0xF2F2F7), ink = Color.Black, secondary = rgb(0x6C6C70), tertiary = rgb(0xAEAEB2),
        emphasisInk = rgb(0x007AFF), iconTint = rgb(0x007AFF), separator = rgb(0xC6C6C8),
        statisticsStart = rgb(0x007AFF).copy(alpha = 0.13f), statisticsEnd = Color.White,
        emptyListeningHour = rgb(0x6C6C70).copy(alpha = 0.12f), peakListeningHour = rgb(0x007AFF),
        shadow = Color.Black, isDark = false,
    )
}

object SimoGradientColors {
    val purplePage = listOf(rgb(0x7D4F87), rgb(0x1D224A), rgb(0x080B18))
    val purplePlayer = listOf(rgb(0x855A8F), rgb(0x2C3057), rgb(0x181A28))
    val purpleMini = listOf(rgb(0x3D3866), rgb(0x5C4B80))
    val purplePlayerButton = rgb(0x302044)
    val purplePlaybackIndicator = rgb(0xE7E2F2)
    val purpleTabSurface = rgb(0x201E32)
    val purpleTrendSelected = rgb(0xF3E5FF)
    val purpleTrend = listOf(rgb(0xC9B5E0), rgb(0x9684A9))
    val graphiteTrend = listOf(rgb(0xBDB8AE), rgb(0x97948C))
    val stops = listOf(0.12f, 0.58f, 1f)
}

object SimoDimensions {
    val pageInset = 16.dp
    val controlSize = 44.dp
    val groupedCornerRadius = 10.dp
    val miniCoverWidth = 48.dp
    val miniCoverHeight = 36.dp
    val miniCoverRadius = 5.dp
    val miniMinimumHeight = 52.dp
    val miniMaximumWidth = 640.dp
    val miniProgressHeight = 2.dp
    val listMaximumWidth = 860.dp
    val playerMaximumWidth = 660.dp
}

@Immutable
data class SimoTypography(
    val largeTitle: TextStyle = TextStyle(fontSize = 34.sp, fontWeight = FontWeight.Bold),
    val title: TextStyle = TextStyle(fontSize = 28.sp, fontWeight = FontWeight.Bold),
    val title2: TextStyle = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.Bold),
    val headline: TextStyle = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.SemiBold),
    val body: TextStyle = TextStyle(fontSize = 17.sp),
    val subheadline: TextStyle = TextStyle(fontSize = 15.sp),
    val footnote: TextStyle = TextStyle(fontSize = 13.sp),
    val caption: TextStyle = TextStyle(fontSize = 12.sp),
    val caption2: TextStyle = TextStyle(fontSize = 11.sp),
    val miniTitle: TextStyle = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
    // This is the agreed system-font approximation, not bundled Apple typography.
    val reportNumber: TextStyle = TextStyle(fontFamily = FontFamily.Serif, fontSize = 100.sp),
)

private val LocalPalette = staticCompositionLocalOf { AppPalette.porcelain }
private val LocalColors = staticCompositionLocalOf { simoColors(AppPalette.porcelain) }
private val LocalTypography = staticCompositionLocalOf { SimoTypography() }

object SimoTheme {
    val colors: SimoColors @Composable get() = LocalColors.current
    val palette: AppPalette @Composable get() = LocalPalette.current
    val typography: SimoTypography @Composable get() = LocalTypography.current
}

@Composable
fun SimoTheme(palette: AppPalette = AppPalette.porcelain, content: @Composable () -> Unit) {
    val colors = simoColors(palette, isSystemInDarkTheme())
    CompositionLocalProvider(LocalPalette provides palette, LocalColors provides colors, LocalSimoSystemFontScale provides LocalDensity.current.fontScale,
        LocalTypography provides SimoTypography(), content = content)
}
