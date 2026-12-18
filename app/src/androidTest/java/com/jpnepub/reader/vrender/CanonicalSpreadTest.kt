package com.jpnepub.reader.vrender

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.roundToInt

class CanonicalSpreadTest {
    @Test fun fitPlacesCanonicalPagesRightThenLeftWithEqualUniformScale() {
        val spine = BookSpine(950f, 1022f)
        val g = requireNotNull(SpreadPageGeometry.fit(1968, 2184, spine, 1080, 2340))
        assertEquals(g.right.y, g.left.y, .001f)
        assertEquals(g.right.scale, g.left.scale, 0f)
        assertTrue(g.right.x >= spine.right)
        assertTrue(g.left.x + 1080 * g.left.scale <= spine.left)
        assertTrue(g.right.x + 1080 * g.right.scale <= 1968f)
        assertTrue(g.right.y + 2340 * g.right.scale <= 2184f)
    }

    @Test fun coverTopIsPreservedWhenTheInnerSafeAreaIsSmaller() {
        val coverTop = 132
        val innerTop = 60
        val g = requireNotNull(SpreadPageGeometry.fit(
            2048, 1320, BookSpine(1008f, 1040f), 1248, 1600, coverTop, innerTop,
        ))
        assertTrue(g.right.y > 0)
        assertEquals(coverTop * g.right.scale, innerTop + g.right.y, .001f)
        assertEquals(g.right.y, g.left.y, 0f)
        assertTrue(g.right.y + 1600 * g.right.scale <= 1320.001f)
    }

    @Test fun matchingTheCoverNeverDrawsOutsideTheInnerSafeArea() {
        val spine = BookSpine(980f, 1020f)
        val short = requireNotNull(SpreadPageGeometry.fit(2000, 700, spine, 878, 1200, 116, 18))
        assertEquals(116 * short.right.scale, 18 + short.right.y, .001f)
        assertEquals(700f, short.right.y + 1200 * short.right.scale, .001f)
        val inset = requireNotNull(SpreadPageGeometry.fit(2000, 700, spine, 878, 1200, 40, 95))
        assertEquals(0f, inset.right.y, 0f)
    }

    @Test fun openedAndClosedUseExactlyTheSamePagesAndPosition() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val reader = VerticalEpubView(InstrumentationRegistry.getInstrumentation().targetContext)
            val density = reader.resources.displayMetrics.density
            fun px(n: Int) = (n * density).roundToInt()
            val body = List(350) { i ->
                listOf(
                    ContentNode.Anchor("paragraph-$i"),
                    ContentNode.TextRun("「びっくりした！」"),
                    ContentNode.Ruby("山川", "やまかわ"),
                    ContentNode.TextRun("“The morning is quiet.”とうなずいた。"),
                    ContentNode.ParaBreak,
                )
            }.flatten()
            reader.setStyle(20f * density, darkMode = false)
            reader.layout(0, 0, px(355), px(750))
            reader.setChapter(body, { null }, initialPage = 4)
            val coverKey = reader.paginationKey()
            val coverPages = reader.snapshotSpreadCompanion({ null }, emptyMap())(body)
            val coverPosition = requireNotNull(reader.captureReadingPosition())
            assertEquals(4, coverPosition.pageIndex)
            assertFalse(reader.usesBookSpread())
            assertEquals(1, reader.pageTurnStep())

            reader.layout(0, 0, px(730), px(665))
            assertTrue(reader.usesBookSpread())
            assertEquals(2, reader.pageTurnStep())
            assertEquals(coverKey, reader.paginationKey())
            val unfoldedPages = reader.snapshotSpreadCompanion({ null }, emptyMap())(body)
            assertEquals(coverPages, unfoldedPages)
            assertEquals(coverPosition, reader.captureReadingPosition())
            assertEquals(coverPages.size, reader.snapshotPageCounter({ null }, emptyMap())(body))

            // A fresh reader launched already unfolded has the same viewport
            // once the persisted physical cover measurements are supplied.
            val reopened = VerticalEpubView(
                InstrumentationRegistry.getInstrumentation().targetContext,
            )
            reopened.setStyle(20f * density, darkMode = false)
            reopened.setOuterPageViewport(OuterPageViewport(355f, 750f, density))
            reopened.layout(0, 0, px(730), px(665))
            reopened.setChapter(body, { null }, readingPosition = coverPosition)
            assertNotNull(reopened.captureReadingPosition())
            assertEquals(coverKey, reopened.paginationKey())
            assertEquals(coverPosition, reopened.captureReadingPosition())
        }
    }

    @Test fun unfoldedPortraitRemainsOnePage() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val reader = VerticalEpubView(InstrumentationRegistry.getInstrumentation().targetContext)
            val density = reader.resources.displayMetrics.density
            fun px(n: Int) = (n * density).roundToInt()
            reader.setOuterPageViewport(OuterPageViewport(355f, 750f, density))
            reader.layout(0, 0, px(690), px(740))
            assertFalse(reader.usesBookSpread())
            assertEquals(1, reader.pageTurnStep())
            assertEquals(px(690), reader.paginationKey().width)

            reader.layout(0, 0, px(740), px(690))
            assertTrue(reader.usesBookSpread())
            assertEquals(2, reader.pageTurnStep())

            reader.layout(0, 0, px(690), px(740))
            assertFalse(reader.usesBookSpread())
            assertEquals(1, reader.pageTurnStep())
        }
    }

    @Test fun resizingTheOpenBookKeepsTheActualFirstGlyphAcrossRotations() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val reader = VerticalEpubView(InstrumentationRegistry.getInstrumentation().targetContext)
            val density = reader.resources.displayMetrics.density
            fun px(n: Int) = (n * density).roundToInt()
            reader.setStyle(20f * density, darkMode = false)
            reader.setOuterPageViewport(OuterPageViewport(355f, 750f, density))
            reader.layout(0, 0, px(710), px(935))
            val content = List(120) { i ->
                listOf(ContentNode.TextRun("第${i}段落。縦書きの本文を何ページもめくって読む。".repeat(6)), ContentNode.ParaBreak)
            }.flatten()
            reader.setChapter(content, { null }, initialPage = 5)
            repeat(2) {
                val anchor = requireNotNull(reader.firstTextOffset())
                assertTrue(anchor > 0)
                repeat(2) {
                    reader.layout(0, 0, px(935), px(710))
                    assertTrue(reader.usesBookSpread())
                    assertEquals("Landscape first glyph", anchor, reader.firstTextOffset())
                    reader.layout(0, 0, px(710), px(935))
                    assertFalse(reader.usesBookSpread())
                    assertEquals("Portrait first glyph", anchor, reader.firstTextOffset())
                }
                reader.nextPage()
                assertTrue(requireNotNull(reader.firstTextOffset()) > anchor)
            }
        }
    }

    @Test fun persistedCoverDensityAndDimensionsAreAppliedBeforeScaling() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val reader = VerticalEpubView(InstrumentationRegistry.getInstrumentation().targetContext)
            val density = reader.resources.displayMetrics.density
            fun px(n: Int) = (n * density).roundToInt()
            reader.setStyle(20f * density, darkMode = false)
            reader.setOuterPageViewport(OuterPageViewport(360f, 770f, 2.5f))
            reader.layout(0, 0, px(740), px(660))
            assertTrue(reader.usesBookSpread())
            assertEquals(900, reader.paginationKey().width)
            assertEquals(1925, reader.paginationKey().height)
            assertEquals(50f, reader.paginationKey().fontSizePx, 0f)
        }
    }
}
