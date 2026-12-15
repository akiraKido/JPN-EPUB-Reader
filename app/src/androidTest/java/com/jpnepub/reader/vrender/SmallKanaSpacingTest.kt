package com.jpnepub.reader.vrender

import android.graphics.Paint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.ceil

class SmallKanaSpacingTest {
    private val body = Paint().apply { textSize = 40f }
    private val ruby = Paint().apply { textSize = 20f }

    private fun layout(height: Int, vararg nodes: ContentNode, justify: Boolean = true): LayoutResult =
        VerticalLayoutEngine(400, height, body, ruby, 8, 0, 8, 0)
            .layout(nodes.toList(), justifyColumns = justify)

    private fun LayoutResult.baseGlyphs() = pages.flatMap { it.glyphs }.filterNot { it.isRuby }

    @Test fun smallKanaKeepsSizeAndTightensOnlyItsTrailingGap() {
        val glyphs = layout(600, ContentNode.TextRun("ウイウェイクフィ")).baseGlyphs()
        val plain = glyphs[1].y - glyphs[0].y
        val afterSmall = glyphs[4].y - glyphs[3].y
        assertEquals(40f, plain, .001f)
        assertTrue(afterSmall in 30f..36f)
        assertEquals(40f, glyphs[5].y - glyphs[4].y, .001f)
        assertEquals(1f, glyphs[3].sizeScale, .001f)
        assertEquals(glyphs[3].x, glyphs[4].x, .001f)
    }

    @Test fun smallHiraganaTsuAlsoTightensBeforeFollowingKana() {
        val glyphs = layout(600, ContentNode.TextRun("びっくり")).baseGlyphs()
        assertEquals("びっくり", glyphs.joinToString("") { it.text })
        assertTrue(glyphs[2].y - glyphs[1].y in 30f..36f)
        assertEquals(40f, glyphs[3].y - glyphs[2].y, .001f)
        assertEquals(1f, glyphs[1].sizeScale, .001f)
    }

    @Test fun wrappedColumnDoesNotRestoreGapAfterSmallKana() {
        val height = ceil(body.descent() - body.ascent()).toInt() + 9 * 40 + 2
        val text = ContentNode.TextRun("あいうウェイクフィールドと話した。")
        val raw = layout(height, text, justify = false).baseGlyphs()
        val filled = layout(height, text).baseGlyphs()
        assertTrue(filled[7].y > raw[7].y) // Justification moved other gaps.
        assertEquals(raw[5].y - raw[4].y, filled[5].y - filled[4].y, .001f)
    }

    @Test fun smallKanaStillStaysWithPrecedingCharacterAcrossTextRuns() {
        val height = ceil(body.descent() - body.ascent()).toInt() + 40 + 1
        val glyphs = layout(height, ContentNode.TextRun("あウ"), ContentNode.TextRun("ェイ")).baseGlyphs()
        assertEquals("あウェイ", glyphs.joinToString("") { it.text })
        assertEquals(glyphs[1].x, glyphs[2].x, .001f)
        assertTrue(glyphs[0].x > glyphs[1].x)
    }

    @Test fun smallTsuGapIsTightenedInsideRubyWithoutDroppingItsReading() {
        val annotated = layout(950, ContentNode.Ruby("黄燐マッチ", "ルーシファー"), justify = false)
            .pages.single().glyphs
        val bases = annotated.filterNot { it.isRuby }
        assertEquals("黄燐マッチ", bases.joinToString("") { it.text })
        assertEquals(40f, bases[1].y - bases[0].y, .001f)
        assertTrue(bases[4].y - bases[3].y in 29f..35f)
        assertEquals("ルーシファー", annotated.filter { it.isRuby }.joinToString("") { it.text })
    }
}
