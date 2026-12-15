package com.jpnepub.reader.vrender

import android.graphics.Paint
import kotlin.math.ceil
import org.junit.Assert.assertEquals
import org.junit.Test

class VerticalColumnGridTest {
    @Test fun equalMarginsIncludeFullSizeRubyAtDifferentFontSizes() {
        val width = 500f
        for ((size, expectedCount) in listOf(40f to 5, 90f to 2)) {
            val rubyOverhang = size * .55f
            val step = size * 1.95f
            val grid = VerticalColumnGrid.fit(width, 48f, width - 48f, size, rubyOverhang, step)
            assertEquals(expectedCount, grid.count)
            val left = grid.firstCenter - (grid.count - 1) * step - size / 2f
            val right = width - (grid.firstCenter + size / 2f + rubyOverhang)
            assertEquals(left, right, .001f)
        }
    }

    @Test fun asymmetricPaddingDoesNotPushRubyOrBaseOutsideViewport() {
        val grid = VerticalColumnGrid.fit(150f, 0f, 125f, 50f, 25f, 68f)
        assertEquals(2, grid.count)
        assertEquals(0f, grid.firstCenter - 68f - 25f, .001f)
        assertEquals(143f, grid.firstCenter + 25f + 25f, .001f)
    }

    @Test fun partialLastPageKeepsTheSameColumnTracks() {
        val body = Paint().apply { textSize = 40f }
        val ruby = Paint().apply { textSize = 20f }
        val height = ceil(body.descent() - body.ascent()).toInt() + 1
        val pages = VerticalLayoutEngine(241, height, body, ruby, 0, 0, 0, 0)
            .layout(listOf(ContentNode.TextRun("あいうえ"))).pages
        assertEquals(listOf(3, 1), pages.map { it.glyphs.size })
        assertEquals(pages[0].glyphs.first().x, pages[1].glyphs.single().x, .001f)
    }
}
