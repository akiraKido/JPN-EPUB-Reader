package com.jpnepub.reader.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class SpreadNavigationTest {
    @Test fun movesExactlyTwoPagesInsideChapter() {
        assertEquals(SpreadDestination.Page(0, 3), target(0, 1, true, 5))
        assertEquals(SpreadDestination.Page(0, 1), target(0, 3, false, 5))
    }

    @Test fun chapterStartsAtSecondPageWhenFirstWasVisibleOnLeft() {
        assertEquals(SpreadDestination.Page(1, 1), target(0, 4, true, 5, 5))
        assertEquals(SpreadDestination.Page(0, 4), target(1, 1, false, 5, 5))
        assertEquals(SpreadDestination.Page(1, 0), target(0, 3, true, 5, 5))
    }

    @Test fun jumpsOverOnePageChapterAlreadyVisibleOnLeft() {
        assertEquals(SpreadDestination.Page(2, 0), target(0, 4, true, 5, 1, 5))
        assertEquals(SpreadDestination.Page(0, 4), target(2, 0, false, 5, 1, 5))
    }

    @Test fun bookEdgeDoesNotCreateAnEmptySpread() {
        assertEquals(SpreadDestination.End, target(0, 3, true, 5))
        assertEquals(SpreadDestination.End, target(0, 4, true, 5, 1))
        assertEquals(SpreadDestination.End, target(0, 0, false, 5))
        assertEquals(SpreadDestination.Page(0, 0), target(0, 1, false, 5))
    }

    @Test fun missingChapterCountsAreRequestedOnlyWhenNeeded() {
        assertEquals(SpreadDestination.NeedsCount(1), spreadDestination(0, 4, true, 1) {
            if (it == 0) 5 else null
        })
        assertEquals(SpreadDestination.Page(1, 0), spreadDestination(0, 3, true, 1) {
            if (it == 0) 5 else null
        })
        assertEquals(SpreadDestination.NeedsCount(0), spreadDestination(1, 0, false, 1) {
            if (it == 1) 5 else null
        })
    }

    private fun target(chapter: Int, page: Int, next: Boolean, vararg pages: Int) =
        spreadDestination(chapter, page, next, pages.lastIndex) { pages[it] }
}
