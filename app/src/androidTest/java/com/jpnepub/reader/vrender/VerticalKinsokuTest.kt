package com.jpnepub.reader.vrender

import android.graphics.Paint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.ceil

class VerticalKinsokuTest {
    private fun layout(rows: Int, vararg nodes: ContentNode, cols: Int = 1): LayoutResult {
        val body = Paint().apply { textSize = 40f }
        val ruby = Paint().apply { textSize = 20f }
        val h = ceil(body.descent() - body.ascent()).toInt() + (rows - 1) * 40 + 1
        return VerticalLayoutEngine(85 + (cols - 1) * 78, h, body, ruby, 0, 0, 0, 0)
            .layout(nodes.toList())
    }

    private fun Page.body() = glyphs.filterNot { it.isRuby }.joinToString("") { it.text }

    @Test fun closingPunctuationStaysWithPrecedingGlyphAtPageBoundary() {
        val result = layout(4, ContentNode.TextRun("あいうえ、。」お"))
        assertEquals(listOf("あいう", "え、。」", "お"), result.pages.map { it.body() })
    }

    @Test fun closingPunctuationStaysOffNextColumnWithinSamePage() {
        val result = layout(4, ContentNode.TextRun("あいうえ、。」お"), cols = 3)
        val glyphs = result.pages.single().glyphs
        val columns = glyphs.groupBy { it.x }.values.map { col -> col.joinToString("") { it.text } }
        assertEquals(listOf("あいう", "え、。」", "お"), columns)
    }

    @Test fun openingBracketMovesWithFollowingTextAcrossRunsAndAnchors() {
        val result = layout(4, ContentNode.TextRun("あいう"), ContentNode.Anchor("opening"),
            ContentNode.TextRun("「", "style"), ContentNode.Anchor("word"), ContentNode.TextRun("か」"))
        assertEquals(listOf("あいう", "「か」"), result.pages.map { it.body() })
        assertEquals(mapOf("opening" to 1, "word" to 1), result.anchors)
    }

    @Test fun closingPunctuationStaysWithWholeRubyAndAnchorFollows() {
        val result = layout(5, ContentNode.TextRun("あいう"), ContentNode.Anchor("annotation"),
            ContentNode.Ruby("山川", "やまかわ"), ContentNode.Anchor("punctuation"), ContentNode.TextRun("、お"))
        assertEquals(listOf("あいう", "山川、お"), result.pages.map { it.body() })
        val page = result.pages[1]
        assertEquals("やまかわ", page.glyphs.filter { it.isRuby }.joinToString("") { it.text })
        assertEquals(1, page.glyphs.filterNot { it.isRuby }.map { it.x }.distinct().size)
        assertEquals(mapOf("annotation" to 1, "punctuation" to 1), result.anchors)
    }

    @Test fun inlineIndentAndAuthoredLineBreakAreRetained() {
        val result = layout(4, ContentNode.TextRun("　"), ContentNode.TextRun("あいう、"),
            ContentNode.LineBreak, ContentNode.TextRun("。え"))
        assertEquals(listOf("　あい", "う、", "。え"), result.pages.map { it.body() })
    }

    @Test fun veryShortColumnDoesNotOverflowOrDropText() {
        val result = layout(1, ContentNode.TextRun("あ、。"))
        assertEquals(listOf("あ", "、", "。"), result.pages.map { it.body() })
        assertTrue(result.pages.all { it.glyphs.size == 1 })
    }
}
