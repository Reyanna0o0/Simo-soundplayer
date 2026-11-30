package io.github.reyanna.simo.smoke

import android.app.Activity
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.unit.Density
import io.github.reyanna.simo.BuildConfig
import io.github.reyanna.simo.ui.LocalStrings
import io.github.reyanna.simo.ui.Localizer
import io.github.reyanna.simo.ui.theme.AppPalette
import io.github.reyanna.simo.ui.theme.SimoTheme
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.robolectric.shadows.ShadowDialog
import org.robolectric.RuntimeEnvironment
import org.junit.Assert.assertEquals
import java.io.File

internal fun configureHostViewport(activity: Activity, scale: Float) {
    RuntimeEnvironment.setFontScale(scale)
    androidx.core.view.WindowCompat.setDecorFitsSystemWindows(activity.window, false)
}

@Composable internal fun assertHostFontScale(expected: Float) {
    assertEquals("Dialog must use the requested real font scale", expected, LocalDensity.current.fontScale, .001f)
}

/** Font scale is injected into actual Compose layout; API 29 uses linear system font scaling. */
@Composable
internal fun UiHostSurface(activity: Activity, scale: Float, language: String = "zh-Hans", palette: AppPalette = AppPalette.porcelain, content: @Composable () -> Unit) {
    val density = LocalDensity.current
    val configuration = Configuration(LocalConfiguration.current).apply { fontScale = scale }
    CompositionLocalProvider(LocalDensity provides Density(density.density, scale), LocalConfiguration provides configuration,
        LocalStrings provides Localizer(activity.applicationContext, language)) { SimoTheme(palette) { content() } }
}

/** Call on the UI thread after Compose becomes idle. Includes visible Dialog windows. */
internal fun captureHostLayout(activity: Activity, name: String, fontScale: Float, note: String = "") {
    val base = activity.window.decorView
    assertTrue("A laid-out activity viewport is required", base.width > 250 && base.height > 250)
    val bitmap = Bitmap.createBitmap(base.width, base.height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap); base.draw(canvas)
    val baseLocation = IntArray(2).also(base::getLocationOnScreen)
    val dialogs = ShadowDialog.getShownDialogs().filter { it.isShowing }
    dialogs.forEach { dialog ->
        val window = requireNotNull(dialog.window); val view = window.decorView
        val attributes = window.attributes
        if (attributes.flags and WindowManager.LayoutParams.FLAG_DIM_BEHIND != 0 && attributes.dimAmount > 0) {
            canvas.drawColor(android.graphics.Color.argb((attributes.dimAmount * 255).toInt(), 0, 0, 0))
        }
        val location = IntArray(2).also(view::getLocationOnScreen)
        canvas.save(); canvas.translate((location[0] - baseLocation[0]).toFloat(), (location[1] - baseLocation[1]).toFloat()); view.draw(canvas); canvas.restore()
    }
    val pixels = IntArray(bitmap.width * bitmap.height)
    bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
    val distinct = pixels.toSet().size
    assertTrue("Rendered UI must contain visible content, not a blank window", distinct > 20)
    val directory = File(requireNotNull(System.getProperty("simo.screenshot.dir"))).apply { mkdirs() }
    File(directory, "$name.png").outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    File(directory, "$name.json").writeText(JSONObject().put("versionCode", BuildConfig.VERSION_CODE).put("sdk", Build.VERSION.SDK_INT)
        .put("fontScale", fontScale).put("systemFontScale", activity.resources.configuration.fontScale).put("widthPx", bitmap.width).put("heightPx", bitmap.height).put("dialogs", dialogs.size)
        .put("distinctColors", distinct).put("method", "Native Robolectric Android View.draw; composited visible Dialog DecorViews and their configured dim amount")
        .put("limits", "Host rendering with fixtures and synthetic configuration; no emulator, hardware, IME keyboard app or pixel parity certification")
        .put("note", note).toString(2))
}

internal fun assertHostTouchTarget(node: SemanticsNodeInteraction, viewportWidthPx: Int, viewportHeightPx: Int, minimumDp: Float = 44f, density: Float = 1f) {
    val semantics = node.fetchSemanticsNode(); val position = semantics.positionInRoot; val size = semantics.size
    assertTrue("Control must be at least $minimumDp dp wide: $size", size.width + .5f >= minimumDp * density)
    assertTrue("Control must be at least $minimumDp dp high: $size", size.height + .5f >= minimumDp * density)
    assertTrue("Control must not start outside viewport: $position", position.x >= -1 && position.y >= -1)
    assertTrue("Control must not extend beyond viewport: $position / $size", position.x + size.width <= viewportWidthPx + 1 && position.y + size.height <= viewportHeightPx + 1)
}
