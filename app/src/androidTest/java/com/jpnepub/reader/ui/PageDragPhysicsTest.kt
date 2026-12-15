package com.jpnepub.reader.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PageDragPhysicsTest {
    @Test fun dragTracksFingerAndClampsOnReversal() {
        assertEquals(0f, PageDragPhysics.progress(8f, true, 408f, 8f), 0.001f)
        assertEquals(0.25f, PageDragPhysics.progress(108f, true, 408f, 8f), 0.001f)
        assertEquals(0.5f, PageDragPhysics.progress(-208f, false, 408f, 8f), 0.001f)
        assertEquals(0f, PageDragPhysics.progress(-200f, true, 408f, 8f), 0.001f)
    }

    @Test fun longDragCommitsInBothDirections() {
        assertTrue(commit(dx = 110f))
        assertTrue(commit(dx = -110f, right = false))
        assertFalse(commit(dx = -110f, right = true))
    }

    @Test fun shortSlowGestureReturnsButQuickFlickCommits() {
        assertFalse(commit(dx = 70f))
        assertTrue(commit(dx = 70f, vx = 800f))
        assertFalse(commit(dx = 20f, vx = 800f))
    }

    @Test fun backwardsFlingOrVerticalGestureCancels() {
        assertFalse(commit(dx = 140f, vx = -530f))
        assertFalse(commit(dx = 70f, vx = 800f, vy = 900f))
        assertFalse(commit(dx = 180f, dy = 200f))
    }

    private fun commit(
        dx: Float, dy: Float = 0f, vx: Float = 0f, vy: Float = 0f, right: Boolean = true,
    ) = PageDragPhysics.shouldCommit(dx, dy, vx, vy, right, 400f, 32f, 1f)
}
