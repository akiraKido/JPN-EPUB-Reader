package com.jpnepub.reader.vrender

import android.graphics.Paint
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.roundToInt

class BookSpineTest {
    @Test fun wideLandscapeViewportReservesGutterAtRequestedCenterOnly() {
        assertNull(BookSpine.forViewport(1080, 2340, 540f, 3f))
        assertNull(BookSpine.forViewport(2340, 1080, 1170f, 3f))
        assertNull(BookSpine.forViewport(1600, 2400, 800f, 2f))
        assertNull(BookSpine.forViewport(1968, 2184, 972f, 3f))
        assertEquals(BookSpine(1056f, 1128f), BookSpine.forViewport(2184, 1968, 1092f, 3f))
    }

    @Test fun rightTracksThenLeftTracksNeverDrawInGutter() {
        val spine = BookSpine(966f, 1038f)
        val size = 52f
        val ruby = 28.6f
        val step = 101.4f
        val grid = VerticalColumnGrid.fit(2000f, 42f, 1958f, size, ruby, step, spine)
        assertEquals(spine, grid.spine)
        val positions = (0 until grid.count).map { grid.centerAt(it, step) }
        assertTrue(positions.zipWithNext().all { (a, b) -> a > b })
        assertTrue(positions.any { it < spine.left })
        assertTrue(positions.any { it > spine.right })
        assertTrue(positions.all { it + size * .8f + ruby <= spine.left || it - size * .8f >= spine.right })
    }

    @Test fun narrowHalfAtLargeFontFallsBackWithoutDrawingSpine() {
        val grid = VerticalColumnGrid.fit(800f, 0f, 800f, 250f, 137.5f, 487.5f, BookSpine(374f, 426f))
        assertNull(grid.spine)
        assertTrue(grid.count > 0)
    }

    @Test fun viewportReflowKeepsPositionAndMatchesExactPageCounter() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val view = VerticalEpubView(InstrumentationRegistry.getInstrumentation().targetContext)
            val dp = view.resources.displayMetrics.density
            fun px(dpValue: Int) = (dpValue * dp).roundToInt()
            view.setStyle(20f * dp, darkMode = true, paddingH = px(12), paddingV = px(20))
            val body = List(1500) { ContentNode.Ruby("山川", "やまかわ") }
            view.layout(0, 0, px(350), px(700))
            view.setChapter(body, { null })
            view.jumpToPage(3)
            val old = requireNotNull(view.captureReadingPosition())
            assertTrue(!view.usesBookSpread())
            view.layout(0, 0, px(740), px(660))
            assertTrue(view.usesBookSpread())
            assertEquals(old.glyphOffset, view.captureReadingPosition()?.glyphOffset)
            assertEquals(view.pageCount(), view.snapshotPageCounter({ null }, emptyMap())(body))
        }
    }

    @Test fun spineFlagIsSharedByEarlyAndLaterTextPages() {
        val font = Paint().apply { textSize = 48f }
        val ruby = Paint().apply { textSize = 24f }
        val spine = BookSpine(908f, 980f)
        val layout = VerticalLayoutEngine(1888, 380, font, ruby, 40, 0, 40, 0, bookSpine = spine)
            .layout(List(1000) { ContentNode.Ruby("山川", "やまかわ") })
        assertEquals(spine, layout.spine)
        assertTrue(layout.pages.size > 1)
        assertTrue(layout.pages.all { p -> p.glyphs.all { g -> g.x !in spine.left..spine.right } })
    }
}
