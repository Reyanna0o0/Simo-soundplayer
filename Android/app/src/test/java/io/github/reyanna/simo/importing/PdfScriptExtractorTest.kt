package io.github.reyanna.simo.importing

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import io.github.reyanna.simo.core.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class PdfScriptExtractorTest {
    @Test fun actualPdfGlyphsRetainGeometryPrintedTimeAndUntimedBody() {
        PDFBoxResourceLoader.init(ApplicationProvider.getApplicationContext<Application>())
        PDDocument().use { pdf ->
            val page = PDPage(); pdf.addPage(page)
            PDPageContentStream(pdf, page).use { content ->
                content.beginText(); content.setFont(PDType1Font.HELVETICA, 12f); content.newLineAtOffset(60f, 720f)
                for (line in listOf("Track 1", "00:01.000 --> 00:03.000", "First line", "wrapped line")) { content.showText(line); content.newLineAtOffset(0f, -18f) }
                content.newLineAtOffset(0f, -36f); content.showText("Untimed text"); content.endText()
            }
            val document = PdfScriptExtractor().extract(pdf)
            assertTrue(document.lines.filter { it.text.isNotBlank() }.all { it.layout?.isUsable == true && it.sourceRanges.size == 1 })
            val sections = ScriptSectioner.split(document); assertEquals(1, sections.single().trackNumber)
            val cues = ScriptImportPlan.cues(sections.single())
            assertEquals(2, cues.size); assertEquals("First line\nwrapped line", cues[0].text)
            assertEquals(1000L, cues[0].startMs); assertEquals(3000L, cues[0].endMs); assertFalse(cues[1].hasTiming)
        }
    }
    @Test fun rotatedActualPdfIsRetainedWithoutTrustedLayout() {
        PDFBoxResourceLoader.init(ApplicationProvider.getApplicationContext<Application>())
        PDDocument().use { pdf ->
            val page = PDPage(); page.rotation = 90; pdf.addPage(page)
            PDPageContentStream(pdf, page).use { content ->
                content.beginText(); content.setFont(PDType1Font.HELVETICA, 12f); content.newLineAtOffset(60f, 720f)
                content.showText("First"); content.newLineAtOffset(0f, -18f); content.showText("Second"); content.endText()
            }
            val document = PdfScriptExtractor().extract(pdf)
            assertTrue(document.text, document.text.contains("First")); assertTrue(document.text, document.text.contains("Second"))
            assertTrue(document.lines.all { it.layout?.isUsable == false }); assertEquals(90, page.rotation)
        }
    }
    @Test fun overlappingColumnsAndUniformLooseSpacingDoNotInventParagraphs() {
        fun row(text: String, left: Double, top: Double, index: Int) = ScriptTextLine(text,
            ScriptLineLayout(0, left, top, 100.0, 10.0, 600.0, 800.0, isReliable = true), index)
        val columns = listOf(row("Left", 40.0, 40.0, 0), row("Right", 350.0, 40.0, 1), row("Next", 40.0, 70.0, 2))
        val result = PdfScriptLayout.order(columns, 0)
        assertEquals(columns.map { it.text }, result.map { it.text }); assertTrue(result.all { it.layout?.isUsable == false })
        val spaced = (0..4).map { row("Row $it", 40.0, 40.0 + it * 40.0, it) }
        assertEquals(5, PdfScriptLayout.order(spaced, 0).size)
    }
}
