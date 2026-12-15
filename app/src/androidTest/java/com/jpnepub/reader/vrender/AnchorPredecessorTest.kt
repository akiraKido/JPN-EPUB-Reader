package com.jpnepub.reader.vrender

import android.graphics.Paint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AnchorPredecessorTest {
    @Test fun sparsePageBeforePinUsesNaturalTextWithoutChangingPinnedStart() {
        val engine = VerticalLayoutEngine(
            420, 680, Paint().apply { textSize = 40f }, Paint().apply { textSize = 20f },
            20, 20, 20, 20,
        )
        val nodes = listOf(ContentNode.TextRun("春夏秋冬海山朝昼夜空風林川窓月".repeat(60)))
        fun text(page: Page) = page.glyphs.filterNot { it.isRuby }.joinToString("") { it.text }
        val natural = engine.layout(nodes)
        val index = VerticalPositionIndex(natural.pages)
        val pin = requireNotNull(index.textStartAt(1)) + 9
        val forced = engine.layout(withTextPageAnchor(nodes, pin))
        val target = requireNotNull(forced.anchors[TEXT_PAGE_ANCHOR])
        assertEquals(9, text(forced.pages[target - 1]).length)
        val display = fillSparseAnchorPredecessor(forced.pages, target - 1) { natural.pages }
        assertEquals(natural.pages[1], display[target - 1])
        assertEquals(forced.pages[target], display[target])
        assertTrue(text(display[target - 1]).length > 9)
        assertEquals(pin, VerticalPositionIndex(forced.pages).textStartAt(target))
    }

    @Test fun aRealHeadingOrChapterBoundaryDoesNotCauseARelayout() {
        val engine = VerticalLayoutEngine(
            420, 680, Paint().apply { textSize = 40f }, Paint().apply { textSize = 20f },
            20, 20, 20, 20,
        )
        val chapter = engine.layout(listOf(ContentNode.TextRun("章末の本文。"))).pages
        assertEquals(chapter, fillSparseAnchorPredecessor(chapter, -1) { error("No reflow pin") })
    }
}
