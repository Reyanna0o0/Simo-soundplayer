package io.github.reyanna.simo.ui

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class LocalizerTest {
    @Test fun onlyReviewedRuntimeErrorsTranslateAndPreserveLiteralFileNames() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val english = Localizer(app, "en")
        val filename = "用户 %@ {#0} 中文.wav"
        assertEquals(english.text("音频无法解码：{#0}", filename), english.text("音频无法解码：$filename"))
        assertNotEquals("音频无法解码：$filename", english.text("音频无法解码：$filename"))
        assertEquals(1, Regex(Regex.escape(filename)).findAll(english.text("音频无法解码：$filename")).count())
        assertEquals("用户作品：$filename", english.text("用户作品：$filename"))
        assertEquals("arbitrary platform exception", english.text("arbitrary platform exception"))
    }
    @Test fun bilingualPreviewKeepsItsJapaneseOriginalInEveryLanguage() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        Localizer.languages.forEach { assertEquals("あ、そこはだめ", Localizer(app, it).text("あ、そこはだめ")) }
    }
}
