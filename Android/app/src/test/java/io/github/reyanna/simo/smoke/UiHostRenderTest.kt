package io.github.reyanna.simo.smoke

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.core.view.WindowCompat
import io.github.reyanna.simo.SimoApplication
import io.github.reyanna.simo.data.MediaRef
import io.github.reyanna.simo.data.QueueItem
import io.github.reyanna.simo.data.SubtitleCue
import io.github.reyanna.simo.data.WorkRecord
import io.github.reyanna.simo.playback.PlaybackSnapshot
import io.github.reyanna.simo.ui.LocalStrings
import io.github.reyanna.simo.ui.Localizer
import io.github.reyanna.simo.ui.screens.PlayerActions
import io.github.reyanna.simo.ui.screens.PlayerScreen
import io.github.reyanna.simo.ui.screens.SubtitleScreen
import io.github.reyanna.simo.ui.theme.AppPalette
import io.github.reyanna.simo.ui.theme.SimoTheme
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import java.io.File

/** Host rendering of actual composables with fixture content, not an emulator/device validation. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = SimoApplication::class, qualifiers = "zh-rCN-w411dp-h891dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class UiHostRenderTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val work = WorkRecord(id = 9501, title = "深夜的书房 · 一段安静的陪伴", sourceId = 1)
    private val item = QueueItem(MediaRef.Track(9502), work.id, work.title, "03 · 晚安，明天也一起慢慢来", fileType = "m4a", durationMs = 1_620_000)
    private val playback = PlaybackSnapshot(queue = listOf(item), playing = true, positionMs = 31_000, durationMs = 1_620_000)
    private val cues = listOf(
        SubtitleCue(0, 0, 10_000, "外面又下起雨了。", "また雨が降り始めたね。"),
        SubtitleCue(1, 10_000, 20_000, "今天也辛苦了，先放下手边的事情吧。", "今日もお疲れさま。いったん手を休めよう。"),
        SubtitleCue(2, 20_000, 30_000, "书就放在这里。", "本はここに置いて。"),
        SubtitleCue(3, 30_000, 40_000, "不用着急，我们还有很多时间。", "急がなくていい。時間はまだたくさんあるから。"),
        SubtitleCue(4, 40_000, 50_000, "闭上眼睛，听一会儿雨声。", "目を閉じて、雨の音を少し聞こう。"),
        SubtitleCue(5, 50_000, 60_000, "明天的事情，就留到明天。", "明日のことは、明日にしよう。"),
    )
    private val actions = PlayerActions({}, {}, {}, {}, {}, {}, {}, {}, {}, {})

    @Test fun nativePlayer() = render("player-native-api29", AppPalette.native) { cover ->
        PlayerScreen(playback, work, cues, cover, null, actions)
    }

    @Test fun purplePlayer() = render("player-purple-api29", AppPalette.purple) { cover ->
        PlayerScreen(playback, work, cues, cover, null, actions)
    }

    @Test fun subtitleReader() = render("subtitle-reader-api29", AppPalette.porcelain) { cover ->
        SubtitleScreen(playback, cues, cover, {}, {}, {}, {},
            (compose.activity.application as SimoApplication).repository, emptyMap(), {}, { _, _ -> })
    }

    private fun render(name: String, palette: AppPalette, content: @Composable (Bitmap) -> Unit) {
        val app = compose.activity.application as SimoApplication
        runBlocking { withTimeout(15_000) { app.repository.awaitReady() } }
        val artwork = app.assets.open("original/splash-original.png").use(BitmapFactory::decodeStream)
        requireNotNull(artwork)
        val strings = Localizer(app, "zh-Hans")
        compose.runOnUiThread { WindowCompat.setDecorFitsSystemWindows(compose.activity.window, false) }
        compose.setContent { CompositionLocalProvider(LocalStrings provides strings) { SimoTheme(palette) { content(artwork) } } }
        compose.waitForIdle()
        lateinit var image: Bitmap
        compose.runOnUiThread {
            val view = compose.activity.window.decorView
            image = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(android.graphics.Canvas(image))
        }
        assertTrue("Expected an actual rendered viewport", image.width > 300 && image.height > 600)
        val pixels = IntArray(image.width * image.height)
        image.getPixels(pixels, 0, image.width, 0, 0, image.width, image.height)
        assertTrue("Host drawing must contain actual UI pixels", pixels.toSet().size > 20)
        val destination = File(System.getProperty("simo.screenshot.dir"), "$name.png")
        destination.parentFile!!.mkdirs()
        destination.outputStream().use { assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        File(destination.parentFile, "$name.txt").writeText("Robolectric native graphics via Android View.draw(Canvas(Bitmap)); actual Compose screen with synthetic library/playback/subtitle content.\nNot an emulator, physical device, playback test, or full visual parity approval. PixelCopy captureToImage is unavailable in this host.\nPalette=$palette; locale=zh-Hans; SDK=29; qualifier=411x891dp mdpi; captured=${image.width}x${image.height}px.\nArtwork=unchanged bundled original/splash-original.png.\n")
    }
}
