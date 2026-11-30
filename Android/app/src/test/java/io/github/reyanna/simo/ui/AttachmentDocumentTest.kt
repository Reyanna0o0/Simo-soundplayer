package io.github.reyanna.simo.ui

import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class AttachmentDocumentTest {
    private fun zip(vararg entries: Pair<String, ByteArray>): ByteArray = ByteArrayOutputStream().also { out -> ZipOutputStream(out).use { zip ->
        entries.forEach { (name, value) -> zip.putNextEntry(ZipEntry(name)); zip.write(value); zip.closeEntry() }
    } }.toByteArray()
    private val container = """<?xml version="1.0"?><container><rootfiles><rootfile full-path="Book/content.opf"/></rootfiles></container>""".toByteArray()
    private val packageFile = """<package><manifest><item id="b" href="chapter2.xhtml" media-type="application/xhtml+xml"/><item id="a" href="chapter1.xhtml" media-type="application/xhtml+xml"/><item id="pic" href="images/p.png" media-type="image/png"/></manifest><spine><itemref idref="a"/><itemref idref="b"/></spine></package>""".toByteArray()
    @Test fun explicitEncodingDoesNotSilentlyReplaceInvalidBytes() {
        assertNull(AttachmentTextEncoding.Utf8.decode(byteArrayOf(0xff.toByte(), 0xff.toByte())))
        assertEquals("中文台本", AttachmentTextEncoding.Gb18030.decode("中文台本".toByteArray(charset("GB18030"))))
        assertEquals("繁體台本", AttachmentTextEncoding.Big5.decode("繁體台本".toByteArray(charset("Big5"))))
        assertEquals("日本語", AttachmentTextEncoding.ShiftJis.decode("日本語".toByteArray(charset("Shift_JIS"))))
        assertEquals("文字", AttachmentTextEncoding.Utf16.decode("文字".toByteArray(Charsets.UTF_16)))
        assertEquals("", AttachmentTextEncoding.Automatic.decode(ByteArray(0)))
    }
    @Test fun epubUsesSpineOrderAndRetainsOnlyLocalResourceMap() = runBlocking {
        val data = zip("META-INF/container.xml" to container, "Book/content.opf" to packageFile,
            "Book/chapter2.xhtml" to "<html><title>第二章</title><body>尾声</body></html>".toByteArray(),
            "Book/chapter1.xhtml" to "<html><title>第一章</title><body>开场</body></html>".toByteArray(), "Book/images/p.png" to byteArrayOf(1, 2))
        val document = AttachmentDocuments.epub(ByteArrayInputStream(data))
        assertEquals(listOf("Book/chapter1.xhtml", "Book/chapter2.xhtml"), document.chapters.map { it.path })
        assertEquals(listOf("第一章", "第二章"), document.chapters.map { it.title })
        assertEquals("image/png", document.mimeTypes["Book/images/p.png"])
    }
    @Test fun epubRejectsTraversalRemoteChapterAndXmlEntities() = runBlocking {
        listOf("../escape.html", "/absolute", "Book/../escape", "Book\\escape").forEach { path ->
            val result = runCatching { AttachmentDocuments.epub(ByteArrayInputStream(zip(path to "bad".toByteArray()))) }
            assertTrue("accepted $path", result.isFailure)
        }
        val remote = packageFile.toString(Charsets.UTF_8).replace("chapter1.xhtml", "https://example.com/chapter1.xhtml").toByteArray()
        assertTrue(runCatching { AttachmentDocuments.epub(ByteArrayInputStream(zip("META-INF/container.xml" to container, "Book/content.opf" to remote))) }.isFailure)
        val entity = "<!DOCTYPE container [<!ENTITY x SYSTEM 'file:///etc/passwd'>]><container/>".toByteArray(Charsets.UTF_16)
        assertTrue(runCatching { AttachmentDocuments.epub(ByteArrayInputStream(zip("META-INF/container.xml" to entity))) }.isFailure)
    }
    @Test fun decompressionLimitIsAppliedToActualExpandedBytes() = runBlocking {
        val large = ByteArray(AttachmentDocuments.maxEntryBytes + 1) { 'A'.code.toByte() }
        val result = runCatching { AttachmentDocuments.epub(ByteArrayInputStream(zip("large.txt" to large))) }
        assertTrue(result.isFailure)
    }
    @Test fun markdownEscapesRawHtmlAndStripsUnsafeUrlSchemes() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val file = File.createTempFile("attachment", ".md", context.cacheDir)
        try {
            file.writeText("# 标题\n\n**粗体**\n\n<script>alert(1)</script>\n\n[恶意](javascript:alert%281%29)")
            val doc = AttachmentDocuments.load(context, Uri.fromFile(file), "md")
            val html = doc.resources.getValue("index.html").toString(Charsets.UTF_8)
            assertTrue(html.contains("<h1>标题</h1>")); assertTrue(html.contains("<strong>粗体</strong>"))
            assertFalse(html.contains("<script>")); assertFalse(html.contains("href=\"javascript:"))
            val secured = AttachmentDocuments.secureHtml(html, 34, "#000000", "#ffffff").toString(Charsets.UTF_8)
            assertTrue(secured.contains("script-src 'none'")); assertTrue(secured.contains("connect-src 'none'")); assertTrue(secured.contains("font-size:34px"))
        } finally { file.delete() }
    }
    @Test fun rtfPreservesUnicodeAndStylesButSkipsEmbeddedObjects() {
        val rtf = "{\\rtf1\\ansi Text \\b bold\\b0 \\i italic\\i0 \\u20013?\\u25991?\\par{\\pict fake-image}{\\object secret-object}End}"
        val html = RtfDocument.html(rtf.toByteArray(Charsets.ISO_8859_1))
        assertTrue(html.contains("font-weight:bold")); assertTrue(html.contains("font-style:italic")); assertTrue(html.contains("中文"))
        assertFalse(html.contains("fake-image")); assertFalse(html.contains("secret-object")); assertTrue(html.contains("<br>End"))
        assertTrue(runCatching { RtfDocument.html("{\\rtf1 broken".toByteArray()) }.isFailure)
    }
}
