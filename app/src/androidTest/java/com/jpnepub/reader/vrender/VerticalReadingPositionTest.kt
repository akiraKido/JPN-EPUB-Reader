package com.jpnepub.reader.vrender

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VerticalReadingPositionTest {
    private val content = List(100) {
        listOf(
            ContentNode.TextRun("始め "),
            ContentNode.Ruby("山川", "やまかわ"),
            ContentNode.TextRun("“A quick fox jumps over the lazy dog.”終わり。"),
            ContentNode.ParaBreak,
        )
    }.flatten()

    private fun view(font: Float, laidOut: Boolean = true): VerticalEpubView =
        VerticalEpubView(InstrumentationRegistry.getInstrumentation().targetContext).apply {
            setStyle(font, darkMode = false, paddingH = 8, paddingV = 8)
            if (laidOut) layout(0, 0, 320, 420)
        }

    @Test fun sameLayoutRestoresExactPageAfterMeasuringNewView() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val first = view(40f)
            assertNull(first.captureReadingPosition())
            first.setChapter(content, { null })
            first.jumpToPage(5)
            val saved = requireNotNull(first.captureReadingPosition())
            val reopened = view(40f, laidOut = false)
            reopened.setChapter(content, { null }, readingPosition = saved)
            reopened.layout(0, 0, 320, 420)
            assertEquals(5, reopened.currentPageIndex())
            assertEquals(saved, reopened.captureReadingPosition())
        }
    }

    @Test fun changingFontAndSizePreservesLogicalLocationWithoutDrift() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val reader = view(40f)
            reader.setChapter(content, { null })
            reader.jumpToPage(5)
            val original = requireNotNull(reader.captureReadingPosition())
            reader.setStyle(60f, darkMode = false, paddingH = 8, paddingV = 8)
            val reflowed = requireNotNull(reader.captureReadingPosition())
            assertEquals(original.glyphOffset, reflowed.glyphOffset)
            assertNotEquals(original.pageIndex, reflowed.pageIndex)
            reader.layout(0, 0, 330, 490)
            assertEquals(original.glyphOffset, reader.captureReadingPosition()?.glyphOffset)
            reader.layout(0, 0, 320, 420)
            reader.setStyle(40f, darkMode = false, paddingH = 8, paddingV = 8)
            assertEquals(original, reader.captureReadingPosition())
            val atEnd = reader.pageCount() - 1
            assertTrue(atEnd > 6)
            reader.nextPage()
            val later = reader.captureReadingPosition()
            assertNotNull(later)
            assertTrue(requireNotNull(later).glyphOffset > original.glyphOffset)
            reader.setChapter(listOf(ContentNode.TextRun("次章")), { null })
            assertEquals(VerticalReadingPosition(0, 0), reader.captureReadingPosition())
        }
    }
}
