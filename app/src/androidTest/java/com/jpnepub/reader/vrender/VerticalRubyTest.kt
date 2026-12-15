package com.jpnepub.reader.vrender

import android.graphics.Paint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VerticalRubyTest {
    private fun extract(body: String) =
        ContentExtractor().extract("<html><body>$body</body></html>", "", "sample.xhtml")

    @Test fun readingStaysSeparateFromBaseAndSurroundingText() {
        val nodes = extract("<p>前<ruby class='added'>風鈴<rt>ふうりん</rt></ruby>後</p>")
        assertEquals(
            listOf(ContentNode.TextRun("前"), ContentNode.Ruby("風鈴", "ふうりん"), ContentNode.TextRun("後")),
            nodes,
        )
    }

    @Test fun explicitBaseFallbackParenthesesAndAdjacentPairs() {
        val nodes = extract("<ruby><rb>朝</rb><rp>（</rp><rt>あさ</rt><rp>）</rp>" +
            " 雲<rt><span>くも</span></rt></ruby>\n <ruby>夜<rt>よる</rt></ruby>")
        assertEquals(listOf(ContentNode.Ruby("朝", "あさ"), ContentNode.Ruby("雲", "くも"),
            ContentNode.Ruby("夜", "よる")), nodes)
    }

    @Test fun emptyReadingAndInlineImageNeverLoseTheBase() {
        val nodes = extract("<ruby>空<rt/></ruby><ruby><rb><img src='glyph.png'/></rb><rt>もじ</rt></ruby>後")
        assertEquals("空", (nodes[0] as ContentNode.TextRun).text)
        assertTrue((nodes[1] as ContentNode.Image).inlineInText)
        assertEquals("後", (nodes[2] as ContentNode.TextRun).text)
    }

    @Test fun headingKeepsReadingInPlace() {
        val heading = extract("<h2>春の<ruby>空<rt>そら</rt></ruby></h2>")
            .filterIsInstance<ContentNode.Heading>().single()
        assertEquals(listOf(ContentNode.HeadingPart.Text("春の"),
            ContentNode.HeadingPart.Text("空", "そら")), heading.parts)
    }

    private fun layout(vararg nodes: ContentNode): List<Page> {
        val body = Paint().apply { textSize = 40f }
        val ruby = Paint().apply { textSize = 20f }
        // 1 column, 3 body glyphs. Small right inset to test clipping.
        val height = kotlin.math.ceil(body.descent() - body.ascent()).toInt() + 2 * 40 + 1
        return VerticalLayoutEngine(85, height, body, ruby, 0, 0, 0, 0)
            .layout(nodes.toList()).pages
    }

    @Test fun finalCellDoesNotMoveItsReadingToTheNextPage() {
        val pages = layout(ContentNode.TextRun("一二"), ContentNode.Ruby("空", "そら"), ContentNode.TextRun("四"))
        assertEquals(2, pages.size)
        val first = pages[0].glyphs
        val x = first.single { it.text == "空" }.x
        val reading = first.filter { it.isRuby }
        assertEquals("そら", reading.joinToString("") { it.text })
        assertTrue(reading.all { it.x > x && it.x + 10f * it.sizeScale <= 85f })
        assertEquals("四", pages[1].glyphs.single().text)
    }

    @Test fun groupMovesTogetherAndLongReadingsStaySeparate() {
        val pages = layout(ContentNode.TextRun("一二"), ContentNode.Ruby("花火", "はなび"),
            ContentNode.Ruby("志", "こころざし"))
        assertEquals("一二", pages[0].glyphs.joinToString("") { it.text })
        val second = pages[1].glyphs
        assertEquals("花火", second.filterNot { it.isRuby }.joinToString("") { it.text })
        assertEquals("はなび", second.filter { it.isRuby }.joinToString("") { it.text })
        val reading = pages[2].glyphs.filter { it.isRuby }
        assertEquals("こころざし", reading.joinToString("") { it.text })
        assertTrue(reading.zipWithNext().all { (a, b) -> b.y - a.y >= 20f * a.sizeScale - 0.01f })
    }

    @Test fun overlongGroupSplitsAcrossPagesWithoutDroppingGlyphs() {
        val pages = layout(ContentNode.Ruby("春夏秋冬", "しゅんかしゅうとう"))
        assertTrue(pages.size > 1)
        assertTrue(pages.all { p -> p.glyphs.any { it.isRuby } && p.glyphs.any { !it.isRuby } })
        val glyphs = pages.flatMap { it.glyphs }
        assertEquals("春夏秋冬", glyphs.filterNot { it.isRuby }.joinToString("") { it.text })
        assertEquals("しゅんかしゅうとう", glyphs.filter { it.isRuby }.joinToString("") { it.text })
    }
}
