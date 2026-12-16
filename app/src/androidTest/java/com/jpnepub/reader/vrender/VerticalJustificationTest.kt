package com.jpnepub.reader.vrender

import android.graphics.Paint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.ceil

class VerticalJustificationTest {
    private val body = Paint().apply { textSize = 40f }
    private val ruby = Paint().apply { textSize = 20f }
    private fun height(rows: Int) = ceil(body.descent() - body.ascent()).toInt() + (rows - 1) * 40 + 8

    private fun layout(vararg nodes: ContentNode, rows: Int = 5, justifyColumns: Boolean = true) =
        VerticalLayoutEngine(400, height(rows), body, ruby, 0, 0, 0, 0)
            .layout(nodes.toList(), justifyColumns).pages

    private fun columns(pages: List<Page>) =
        pages.flatMap { page -> page.glyphs.filterNot { it.isRuby }.groupBy { it.x }.values }

    @Test fun onlySoftWrapsReachTheSameBottom() {
        val lines = columns(layout(ContentNode.TextRun("一二三四五六七八九十次"),
            ContentNode.ParaBreak, ContentNode.TextRun("「対話」")))
        assertEquals(listOf(5, 5, 1, 4), lines.map { it.size })
        val lastBaseline = height(5) - body.descent()
        assertEquals(lastBaseline, lines[0].last().y, .01f)
        assertEquals(lastBaseline, lines[1].last().y, .01f)
        assertEquals(-body.ascent(), lines[2].last().y, .01f)
        assertEquals(-body.ascent() + 120f, lines[3].last().y, .01f)
    }

    @Test fun exactCellCountBeforeAnExplicitBreakOrTheEndIsNotStretched() {
        val lines = columns(layout(ContentNode.TextRun("一二三四五"),
            ContentNode.LineBreak, ContentNode.TextRun("一二三四五")))
        assertEquals(listOf(5, 5), lines.map { it.size })
        assertTrue(lines.all { it.last().y == it.first().y + 160f })
    }

    @Test fun noAddedGapInKinsokuPunctuationPair() {
        val lines = columns(layout(ContentNode.TextRun("あいうえ、お")))
        val line = lines.first()
        assertEquals("あいうえ、", line.joinToString("") { it.text })
        assertEquals(40f, line.last().y - line[line.lastIndex - 1].y, .01f)
        assertEquals(height(5) - body.descent(), line.last().y, .01f)
    }

    @Test fun rubyAndBaseTravelByTheSameDistanceWithoutRepaginating() {
        val nodes = arrayOf(ContentNode.TextRun("あ"), ContentNode.Ruby("春夏", "はるなつ"),
            ContentNode.TextRun("うえお"))
        val before = layout(*nodes, justifyColumns = false).flatMap { it.glyphs }
        val after = layout(*nodes).flatMap { it.glyphs }
        assertEquals(before.map { it.text to it.x }, after.map { it.text to it.x })
        val delta = after[1].y - before[1].y
        assertTrue(delta > 0f)
        before.zip(after).filter { (glyph, _) -> glyph.text in "春夏はるなつ" }
            .forEach { (old, new) -> assertEquals(delta, new.y - old.y, .01f) }
    }

    @Test fun aLongWrappedColumnReachesBottomEvenWhenSeveralCellsAreFree() {
        val beforeRuby = "読書中の行末に空きがあれば字間を調整するのだ"
        assertEquals(22, beforeRuby.length)
        val nodes = arrayOf(ContentNode.TextRun(beforeRuby),
            ContentNode.Ruby("東京都写真美術館", "とうきょうとしゃしんびじゅつかん"))
        val plain = columns(layout(*nodes, rows = 27, justifyColumns = false))
        val justified = columns(layout(*nodes, rows = 27))
        val lastBaseline = height(27) - body.descent()
        assertEquals(22, plain.first().size)
        assertTrue(lastBaseline - plain.first().last().y > 4 * body.textSize)
        assertEquals(lastBaseline, justified.first().last().y, .02f)
        assertEquals(plain.first().first().y, justified.first().first().y, .01f)
        assertEquals(plain.map { col -> col.map { it.text } }, justified.map { col -> col.map { it.text } })
        assertEquals(plain[1].map { it.y }, justified[1].map { it.y }) // paragraph end
    }

    @Test fun aShortLineBeforeALongAtomicUnitRemainsRagged() {
        val lines = columns(layout(ContentNode.TextRun("一二三"),
            ContentNode.Ruby("春夏秋冬朝晩", "はるなつあきふゆあさばん"), rows = 8))
        assertEquals(3, lines.first().size)
        assertEquals(80f, lines.first().last().y - lines.first().first().y, .01f)
    }
}
