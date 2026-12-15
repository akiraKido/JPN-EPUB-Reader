package com.jpnepub.reader.ui

import android.graphics.Paint
import com.jpnepub.reader.vrender.ContentNode
import com.jpnepub.reader.vrender.TEXT_PAGE_ANCHOR
import com.jpnepub.reader.vrender.VerticalLayoutEngine
import com.jpnepub.reader.vrender.VerticalPositionIndex
import com.jpnepub.reader.vrender.withTextPageAnchor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReadingModeSwitchTest {
    @Test fun textTapFollowsTheWritingMode() {
        assertEquals(PageEdgeTap(true, true), pageEdgeTap(.1f, true))
        assertEquals(PageEdgeTap(false, false), pageEdgeTap(.9f, true))
        assertEquals(PageEdgeTap(false, true), pageEdgeTap(.1f, false))
        assertEquals(PageEdgeTap(true, false), pageEdgeTap(.9f, false))
        assertNull(pageEdgeTap(.5f, true))
    }

    @Test fun forcedNativePageStartsWithTheExactCharacterWithoutLosingPreviousText() {
        val body = "春𠮷夏秋冬"
        val nodes = listOf(ContentNode.Ruby("山川", "やまかわ"), ContentNode.TextRun("　" + body))
        val layout = VerticalLayoutEngine(
            pageW = 300, pageH = 400, paddingLeft = 10, paddingTop = 10, paddingRight = 10, paddingBottom = 10,
            paint = Paint().apply { textSize = 20f }, rubyPaint = Paint().apply { textSize = 10f },
        ).layout(withTextPageAnchor(nodes, 4))
        val page = requireNotNull(layout.anchors[TEXT_PAGE_ANCHOR])
        assertEquals(4, VerticalPositionIndex(layout.pages).textStartAt(page))
        assertEquals("夏", layout.pages[page].glyphs.first { !it.isRuby }.text)
        assertEquals("山川春𠮷夏秋冬", layout.pages.flatMap { it.glyphs }
            .filterNot { it.isRuby }.joinToString("") { it.text }.replace("　", ""))
    }
}
