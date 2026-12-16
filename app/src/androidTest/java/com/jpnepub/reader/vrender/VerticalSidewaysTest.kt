package com.jpnepub.reader.vrender

import android.graphics.Paint
import android.graphics.Typeface
import com.jpnepub.reader.epub.TextOrientation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.ceil

class VerticalSidewaysTest {
    private val body = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 40f
        typeface = Typeface.SERIF
    }
    private val ruby = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 20f }

    private fun layout(nodes: List<ContentNode>, height: Int = 400,
                       width: Int = 280, orientation: Map<String, TextOrientation> = emptyMap()) =
        VerticalLayoutEngine(width, height, body, ruby, 8, 8, 8, 8, textOrientationClasses = orientation)
            .layout(nodes).pages.flatMap { it.glyphs }

    @Test fun epigraphUsesProportionalWidthsAndOneRunPerColumn() {
        val phrase = "“The quick brown fox jumps over the lazy dog.”"
        val height = ceil(body.measureText("“The quick brown") + 16f).toInt()
        val runs = layout(listOf(ContentNode.TextRun(phrase)), height).filter { it.sidewaysAdvance != null }
        assertTrue(runs.size > 1)
        assertEquals(phrase, runs.joinToString(" ") { it.text })
        assertTrue(runs.zipWithNext().all { (a, b) -> a.x > b.x })
        for (g in runs) {
            val flow = requireNotNull(g.sidewaysAdvance)
            assertTrue(g.rotated)
            assertEquals(body.measureText(g.text), flow, 0.5f)
            assertTrue(g.y + flow <= height - 8f)
        }
    }

    @Test fun mixedJapaneseLeavesRubyUprightAndLettersKeepPunctuation() {
        val glyphs = layout(listOf(ContentNode.TextRun("和“Café isn’t ２、R&D 2.0!”文"),
            ContentNode.Ruby("空", "そら")))
        assertEquals(listOf("“Café isn’t", "R&D 2.0!”"), glyphs.filter { it.sidewaysAdvance != null }.map { it.text })
        assertEquals("和２、文空", glyphs.filter { it.sidewaysAdvance == null && !it.isRuby }.joinToString("") { it.text })
        assertEquals("そら", glyphs.filter { it.isRuby }.joinToString("") { it.text })
    }

    @Test fun loneLatinLettersStayUprightWithoutChangingWords() {
        val glyphs = layout(listOf(
            ContentNode.TextRun("ジョン・H・ワトソン、A、é、H2、NASA、I am"),
        ), height = 640, width = 640)
        for (letter in listOf("Ｈ", "Ａ", "é")) {
            val glyph = glyphs.single { it.text == letter }
            assertTrue(!glyph.rotated && glyph.sidewaysAdvance == null)
        }
        assertEquals(listOf("H2", "NASA", "I am"),
            glyphs.filter { it.sidewaysAdvance != null }.map { it.text })
    }

    @Test fun aBookCanExplicitlyRequestSidewaysForAnInitial() {
        val glyphs = layout(listOf(ContentNode.TextRun("H", "sideways")),
            orientation = mapOf("sideways" to TextOrientation.SIDEWAYS))
        assertEquals("H", glyphs.single().text)
        assertTrue(glyphs.single().rotated && glyphs.single().sidewaysAdvance != null)
    }

    @Test fun explicitUprightAndIsolatedNumeralsRetainExistingBehavior() {
        val glyphs = layout(listOf(ContentNode.TextRun("ABC", "upright"), ContentNode.TextRun("2026年ＡＢＣ")),
            orientation = mapOf("upright" to TextOrientation.UPRIGHT))
        assertTrue(glyphs.none { it.sidewaysAdvance != null || it.rotated })
        assertEquals("ＡＢＣ２０２６年ＡＢＣ", glyphs.joinToString("") { it.text })
    }

    @Test fun wordsLongerThanAColumnBreakWithoutLosingCharacters() {
        val token = "WAVE".repeat(12)
        val height = ceil(body.measureText("WAVE") + 16f).toInt()
        val runs = layout(listOf(ContentNode.TextRun(token)), height)
        assertTrue(runs.size > 1)
        assertEquals(token, runs.joinToString("") { it.text })
        assertTrue(runs.all { g -> g.y + requireNotNull(g.sidewaysAdvance) <= height - 8f })
    }
}
