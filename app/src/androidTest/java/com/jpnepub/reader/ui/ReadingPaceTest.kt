package com.jpnepub.reader.ui

import com.jpnepub.reader.vrender.ContentNode
import com.jpnepub.reader.vrender.readingCharCount
import org.junit.Assert.*
import org.junit.Test

class ReadingPaceTest {
    @Test fun fastForwardAndBackAndRereadingDoNotChangeEstimate() {
        val pace = ReadingPace()
        pace.show(1000, 0)
        repeat(12) { i ->
            val x = 1000 + 300 * i
            pace.show(x, i * 400L)
            pace.advance(x, x + 300, (i + 1) * 400L)
        }
        assertEquals(1000, pace.frontier)
        assertEquals(150, pace.minutesLeft(91_000))
        pace.show(700, 6000)
        pace.advance(700, 1000, 35_000)
        pace.show(1000, 35_000)
        pace.advance(1000, 1300, 65_000)
        assertEquals(1300, pace.frontier)
        assertEquals(600f, pace.rate, 0f)
    }

    @Test fun takesSeveralSamplesAndChangesSlowly() {
        val pace = ReadingPace()
        repeat(6) { i ->
            val old = pace.rate
            pace.show(i * 300, i * 15_000L)
            pace.advance(i * 300, (i + 1) * 300, (i + 1) * 15_000L)
            if (i < 2) assertEquals(old, pace.rate, 0f)
            assertTrue(pace.rate in old..old * 1.0151f)
        }
        assertTrue(pace.rate > 600f)
        assertEquals(1800, pace.frontier)
    }

    @Test fun idleAndInactiveIntervalsDoNotTeachPaceAndTocCanReposition() {
        val pace = ReadingPace()
        repeat(5) { i ->
            val x = i * 300
            pace.show(x, 0)
            pace.advance(x, x + 300, 240_000)
        }
        assertEquals(600f, pace.rate, 0f)
        pace.show(1500, 900)
        pace.interrupt()
        pace.advance(1500, 1800, 30_900)
        assertEquals(1500, pace.frontier)
        pace.show(10_000, 31_000, reposition = true)
        assertEquals(10_000, pace.frontier)
        assertEquals(10, pace.minutesLeft(16_000))
    }

    @Test fun countsRubyBasesAndUnicodeWithoutLayout() {
        val nodes = listOf(ContentNode.TextRun("あ 𠮷"),
            ContentNode.Ruby("漢字", "かんじ"), ContentNode.Image("a"))
        assertEquals(4, nodes.sumOf { it.readingCharCount() })
        val index = BookTextIndex(intArrayOf(0, 4, 4, 20))
        assertEquals(4, index.at(1, -1))
        assertEquals(14, index.at(2, 10))
        assertEquals(70, readingPercent(14.0 / index.total, false))
        assertEquals(99, readingPercent(1.0, false))
        assertEquals(100, readingPercent(.97, true))
    }
}
