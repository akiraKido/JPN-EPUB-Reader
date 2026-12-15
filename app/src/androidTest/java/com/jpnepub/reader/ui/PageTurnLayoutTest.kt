package com.jpnepub.reader.ui

import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test

class PageTurnLayoutTest {
    @Test fun dragRevealsPreviewBeforeReleaseAndCommitsOnceAfterRelease() = withPager { view ->
        var commits = 0
        view.onPaperCommit = {
            commits++
            true // simulate an asynchronous new chapter
        }
        val down = SystemClock.uptimeMillis()
        touch(view, down, 0, MotionEvent.ACTION_DOWN, 100f)
        touch(view, down, 300, MotionEvent.ACTION_MOVE, 370f)
        assertEquals(Color.GREEN, pixelAt(view, 8, 120))
        assertEquals(0, commits)
        touch(view, down, 800, MotionEvent.ACTION_UP, 370f)
        assertEquals(1, commits)
        // Until the new chapter draws, hold the last curl frame without rewinding.
        assertEquals(Color.GREEN, pixelAt(view, 8, 120))
        view.pageReady()
    }

    @Test fun systemCancelAndUnavailablePageDoNotCommit() = withPager { view ->
        var commits = 0
        view.onPaperCommit = { commits++; true }
        var swipes = 0
        view.onSwipe = { swipes++ }

        val down = SystemClock.uptimeMillis()
        touch(view, down, 0, MotionEvent.ACTION_DOWN, 100f)
        touch(view, down, 260, MotionEvent.ACTION_MOVE, 365f)
        touch(view, down, 450, MotionEvent.ACTION_CANCEL, 365f)
        assertEquals(0, commits)
        assertEquals(0, swipes)
        view.cancelTurn()

        // No adjacent page can be opened in the selected direction.
        view.paperPreviewFor = { null }
        touch(view, down + 500, 0, MotionEvent.ACTION_DOWN, 100f)
        touch(view, down + 500, 260, MotionEvent.ACTION_MOVE, 365f)
        assertEquals(Color.RED, pixelAt(view, 8, 120))
        touch(view, down + 500, 700, MotionEvent.ACTION_UP, 365f)
        assertEquals(0, commits)
    }

    private fun withPager(check: (PageTurnLayout) -> Unit) {
        assumeTrue(ValueAnimator.areAnimatorsEnabled())
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        var failure: Throwable? = null
        instrumentation.runOnMainSync {
            val context = instrumentation.targetContext
            val pager = PageTurnLayout(context)
            pager.paperDragEnabled = { true }
            pager.paperPreviewFor = { PageTurnLayout.PaperPreview(Color.GREEN, darkPage = false) }
            pager.addView(View(context).apply { setBackgroundColor(Color.RED) },
                FrameLayout.LayoutParams(600, 420))
            pager.measure(
                View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(420, View.MeasureSpec.EXACTLY),
            )
            pager.layout(0, 0, 600, 420)
            try {
                check(pager)
            } catch (e: Throwable) {
                failure = e
            } finally {
                pager.cancelTurn()
            }
        }
        failure?.let { throw it }
    }

    private fun pixelAt(view: PageTurnLayout, x: Int, y: Int): Int {
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        try {
            view.draw(Canvas(bitmap))
            return bitmap.getPixel(x, y)
        } finally {
            bitmap.recycle()
        }
    }

    private fun touch(view: PageTurnLayout, down: Long, delay: Long, action: Int, x: Float) {
        val event = MotionEvent.obtain(down, down + delay, action, x, 180f, 0)
        try {
            view.dispatchTouchEvent(event)
        } finally {
            event.recycle()
        }
    }
}
