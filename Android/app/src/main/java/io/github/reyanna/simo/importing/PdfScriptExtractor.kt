package io.github.reyanna.simo.importing

import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import io.github.reyanna.simo.core.*
import java.io.Writer
import kotlin.math.abs

/** Glyph geometry is evidence only for unrotated, horizontal single-column pages. */
internal class PdfScriptExtractor(private val checkpoint: () -> Unit = {}) : PDFTextStripper() {
    private val pages = mutableListOf<List<ScriptTextLine>>()
    private val rotations = mutableListOf<Int>()
    private val rows = mutableListOf<ScriptTextLine>()
    private val text = StringBuilder()
    private val glyphs = mutableListOf<TextPosition>()
    private var pageIndex = -1
    private var pageWidth = 0.0
    private var pageHeight = 0.0
    private var rotation = 0
    private var originalRotation = 0
    private var offset = 0
    private var characters = 0
    init { sortByPosition = false; setShouldSeparateByBeads(false) }

    fun extract(document: PDDocument): ScriptDocument {
        require(document.numberOfPages <= 5000) { "PDF 页数过多，请拆分后导入。" }
        writeText(document, object : Writer() { override fun write(buffer: CharArray, offset: Int, length: Int) {} ; override fun flush() {}; override fun close() {} })
        val excluded = mutableListOf<ScriptTextLine>()
        val withoutNumbers = pages.map { page ->
            val sizes = page.mapNotNull { it.layout?.fontSize }.sorted(); val median = sizes.getOrNull(sizes.size / 2) ?: 0.0
            // Only the two lowest baselines can determine the gap above a footer.
            val bottom = page.sortedByDescending { it.layout?.let { box -> box.top + box.height } }.take(2)
            page.filter { line ->
                val box = line.layout
                val otherBottom = bottom.firstOrNull { it !== line }?.layout?.let { it.top + it.height }
                val remove = box != null && box.isUsable && Regex("^[0-9０-９]{1,4}$").matches(line.text.trim()) && box.top >= box.pageHeight * .8 &&
                    abs(box.left + box.width / 2 - box.pageWidth / 2) <= box.pageWidth * .12 && box.fontSize != null && box.fontSize < median * .92 &&
                    otherBottom != null && box.top - otherBottom > maxOf(box.height * 2, 12.0)
                if (remove) excluded += line; !remove
            }
        }
        val headers = withoutNumbers.flatMap { page ->
            val sizes = page.mapNotNull { it.layout?.fontSize }.sorted(); val median = sizes.getOrNull(sizes.size / 2) ?: 0.0
            val top = page.sortedBy { it.layout?.top ?: Double.MAX_VALUE }.take(2)
            page.filter { line -> val box = line.layout
                val next = top.firstOrNull { it !== line }?.layout?.top
                box != null && box.isUsable && box.top + box.height < box.pageHeight * .08 && box.height < median * 1.4 &&
                    box.fontSize != null && box.fontSize < median * .92 && line.sourceRanges.size == 1 && next != null && next - box.top - box.height > box.height * 2
            }
        }
        val byTitle = headers.groupBy { it.text }
        fun repeatedHeader(line: ScriptTextLine): Boolean {
            val sameTitle = byTitle[line.text] ?: return false
            if (line !in sameTitle) return false
            val box = line.layout ?: return false
            return sameTitle.any { other -> val candidate = other.layout!!
                candidate.pageIndex != box.pageIndex && other.text == line.text && abs(candidate.left - box.left) < 2 && abs(candidate.top - box.top) < 2 &&
                    abs(candidate.pageWidth - box.pageWidth) < 2 && abs(candidate.pageHeight - box.pageHeight) < 2 && candidate.fontName == box.fontName && abs((candidate.fontSize ?: 0.0) - (box.fontSize ?: 0.0)) < .01 }
        }
        val advertisement = Regex("(?i)^(?:有[偿償](?:包|订阅|訂閱)|防[失断斷][联聯]|更新目[录錄]|(?:联系|聯繫)(?:方式|我们|我們)|(?:公式|official)\\s*(?:site|サイト))[^\\n]*(?:https?://|(?:qq\\s*[群號号]?|[群组組][号號])\\s*[:：]?\\s*[0-9]{5,})")
        val repeatedLabels = withoutNumbers.flatMap { page -> page.map { it.text.trim() }.filter { advertisement.containsMatchIn(it) }.toSet() }.groupingBy { it }.eachCount()
        val lines = withoutNumbers.flatMapIndexed { index, page -> PdfScriptLayout.order(page.filter { line ->
            val remove = repeatedHeader(line) || (repeatedLabels[line.text.trim()] ?: 0) >= 2
            if (remove) excluded += line; !remove
        }, rotations[index]) }
        return ScriptDocument(lines, excluded)
    }
    override fun processPage(page: PDPage) {
        // PDFBox's unsorted line grouping can split the first glyph off every
        // word on rotated pages. Neutralize the page transform while grouping
        // source glyphs, then restore it even on cancellation. The original
        // rotation still disqualifies all geometry from bilingual inference.
        val saved = page.rotation
        originalRotation = saved
        try { if (saved % 360 != 0) page.rotation = 0; super.processPage(page) }
        finally { if (saved % 360 != 0) page.rotation = saved }
    }
    override fun startPage(page: PDPage) {
        checkpoint(); super.startPage(page); pageIndex++; rows.clear(); text.clear(); glyphs.clear(); offset = 0
        pageWidth = page.cropBox.width.toDouble(); pageHeight = page.cropBox.height.toDouble(); rotation = originalRotation
    }
    override fun writeString(value: String, positions: MutableList<TextPosition>) {
        checkpoint(); characters += value.length; require(characters <= 16 * 1024 * 1024) { "PDF 正文过大，请拆分后导入。" }
        text.append(value); glyphs += positions
    }
    override fun writeWordSeparator() { text.append(' ') }
    override fun writeLineSeparator() = flushRow()
    override fun writeParagraphSeparator() = flushRow()
    override fun writeParagraphStart() {}
    override fun writeParagraphEnd() = flushRow()
    override fun endPage(page: PDPage) { flushRow(); pages += rows.toList(); rotations += rotation; super.endPage(page) }
    private fun flushRow() {
        if (text.isEmpty()) return
        val value = text.toString(); val positions = glyphs.filter { it.unicode.isNotBlank() }
        val left = positions.minOfOrNull { it.xDirAdj.toDouble() } ?: 0.0
        val top = positions.minOfOrNull { (it.yDirAdj - it.heightDir).toDouble() } ?: 0.0
        val right = positions.maxOfOrNull { (it.xDirAdj + it.widthDirAdj).toDouble() } ?: 0.0
        val bottom = positions.maxOfOrNull { it.yDirAdj.toDouble() } ?: 0.0
        val names = positions.map { it.font.name }.distinct(); val sizes = positions.map { it.fontSizeInPt.toDouble() }
        val medianHeight = positions.map { it.heightDir.toDouble() }.sorted().let { it.getOrNull(it.size / 2) ?: 0.0 }
        val horizontal = positions.isNotEmpty() && positions.all { abs(it.dir) < .01 && it.widthDirAdj > 0 && it.heightDir > 0 } &&
            positions.zipWithNext().all { (a, b) -> b.xDirAdj >= a.xDirAdj - medianHeight * .2 && b.xDirAdj - a.xDirAdj - a.widthDirAdj < medianHeight * 2 && abs(a.yDirAdj - b.yDirAdj) < medianHeight * .35 }
        val layout = ScriptLineLayout(pageIndex, left, top, right - left, bottom - top, pageWidth, pageHeight,
            names.singleOrNull(), sizes.firstOrNull()?.takeIf { sizes.all { size -> abs(size - it) < .01 } }, rotation % 360 == 0 && horizontal)
        rows += ScriptTextLine(value, layout, rows.size, listOf(ScriptSourceRange(offset, value.length)))
        offset += value.length + 1; text.clear(); glyphs.clear()
    }
}

internal object PdfScriptLayout {
    fun order(source: List<ScriptTextLine>, rotation: Int): List<ScriptTextLine> {
        fun fallback() = source.map { it.copy(layout = it.layout?.copy(isReliable = false)) }
        val visible = source.filter { it.text.isNotBlank() }
        if (rotation % 360 != 0 || visible.size < 2 || visible.any { it.layout?.isUsable != true }) return fallback()
        val heights = visible.map { it.layout!!.height }.sorted(); val height = heights[heights.size / 2]
        if (heights.any { it >= height * 1.8 || it <= height * .5 }) return fallback()
        val sorted = visible.sortedWith(compareBy<ScriptTextLine> { it.layout!!.top + it.layout.height / 2 }.thenBy { it.layout!!.left }.thenBy { it.sourceLineIndex })
        val starts = sorted.map { it.layout!!.left }.sorted(); val left = starts[starts.size / 2]
        if (starts.count { abs(it - left) < height * 4 } * 10 < starts.size * 9) return fallback()
        // Any overlapping substantive rows can be parallel columns. Keep source order.
        if (sorted.zipWithNext().any { (a, b) -> abs((a.layout!!.top + a.layout.height / 2) - (b.layout!!.top + b.layout.height / 2)) < height * .35 }) return fallback()
        val gaps = sorted.zipWithNext().map { (a, b) -> b.layout!!.top + b.layout.height / 2 - a.layout!!.top - a.layout.height / 2 }.sorted()
        val paragraphGap = maxOf(height * 2, (gaps.getOrNull((gaps.size - 1).coerceAtLeast(0) / 4) ?: height) * 1.65)
        return buildList {
            sorted.forEachIndexed { index, line ->
                if (index > 0) {
                    val previous = sorted[index - 1]; val first = previous.sourceLineIndex; val last = line.sourceLineIndex
                    val originalBlank = first != null && last != null && last > first + 1 && source.subList(first + 1, last).all { it.text.isBlank() }
                    if (originalBlank || line.layout!!.top + line.layout.height / 2 - previous.layout!!.top - previous.layout.height / 2 > paragraphGap) add(ScriptTextLine(""))
                }
                add(line)
            }
        }
    }
}
