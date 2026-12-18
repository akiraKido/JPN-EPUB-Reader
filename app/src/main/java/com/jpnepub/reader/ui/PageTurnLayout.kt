package com.jpnepub.reader.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Shader
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import androidx.core.graphics.withSave
import com.jpnepub.reader.renderer.TurnAnimation
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Wrap only the page surfaces. Toolbars, system insets and dialogs stay still.
 * Every renderer commits its own navigation; we keep the old sheet until the
 * destination is ready, including when the turn loads another chapter.
 */
class PageTurnLayout(context: Context, attrs: AttributeSet? = null) : FrameLayout(context, attrs) {
    internal data class PaperPreview(
        val background: Int,
        val darkPage: Boolean,
        val drawAdjacent: ((Canvas) -> Unit)? = null,
    )

    var onSwipe: ((toRight: Boolean) -> Unit)? = null
    var onContentLongPress: ((x: Float, y: Float) -> Boolean)? = null
    var onContentTap: ((x: Float, y: Float) -> Boolean)? = null
    var onPageTap: ((fractionX: Float) -> Unit)? = null
    internal var paperDragEnabled: (() -> Boolean)? = null
    internal var paperPreviewFor: ((toRight: Boolean) -> PaperPreview?)? = null
    internal var onPaperCommit: ((toRight: Boolean) -> Boolean)? = null

    private val slop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val density = resources.displayMetrics.density
    private val threshold = max(2f * slop, 32f * density)
    private var downX = 0f
    private var downY = 0f
    private var singleTouch = false
    private var moved = false
    private var longPressed = false
    private val longPress = Runnable {
        if (singleTouch && !moved && !waiting && sheet == null) {
            longPressed = onContentLongPress?.invoke(downX, downY) == true
            if (longPressed) releaseVelocityTracker()
        }
    }
    private var paperDragging = false
    private var paperPreview: PaperPreview? = null
    private var velocity: VelocityTracker? = null

    override fun onInterceptTouchEvent(ev: MotionEvent) = true

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                cancelPaperDrag()
                downX = event.x
                downY = event.y
                singleTouch = true
                moved = false
                longPressed = false
                removeCallbacks(longPress)
                if (onContentLongPress != null) {
                    postDelayed(longPress, ViewConfiguration.getLongPressTimeout().toLong())
                }
                releaseVelocityTracker()
                if (paperDragEnabled?.invoke() == true && ValueAnimator.areAnimatorsEnabled()) {
                    velocity = VelocityTracker.obtain().also { it.addMovement(event) }
                }
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> {
                singleTouch = false
                removeCallbacks(longPress)
                cancelPaperDrag()
                releaseVelocityTracker()
            }
            MotionEvent.ACTION_MOVE -> if (singleTouch && !longPressed) {
                velocity?.addMovement(event)
                val dx = event.x - downX
                val dy = event.y - downY
                if (abs(dx) > slop || abs(dy) > slop) {
                    moved = true
                    removeCallbacks(longPress)
                }
                updatePaperDrag(dx, dy)
            }
            MotionEvent.ACTION_UP -> {
                removeCallbacks(longPress)
                val handleTurn = singleTouch && !longPressed && width > 0
                singleTouch = false
                if (handleTurn) {
                    val dx = event.x - downX
                    val dy = event.y - downY
                    velocity?.addMovement(event)
                    // A very fast flick can first pass touch slop at ACTION_UP.
                    updatePaperDrag(dx, dy)
                    if (paperDragging) {
                        finishPaperDrag(dx, dy)
                    } else if (abs(dx) >= threshold && PageDragPhysics.isHorizontal(dx, dy)) {
                        onSwipe?.invoke(dx > 0)
                    } else if (!moved && abs(dx) <= slop && abs(dy) <= slop &&
                        event.eventTime - event.downTime < 300L) {
                        performClick()
                        if (onContentTap?.invoke(downX, downY) != true) onPageTap?.invoke(downX / width)
                    }
                }
                releaseVelocityTracker()
            }
        }
        return true
    }

    private fun updatePaperDrag(dx: Float, dy: Float) {
        if (!paperDragging) {
            if (velocity == null || waiting || abs(dx) <= slop || !PageDragPhysics.isHorizontal(dx, dy)) return
            val right = dx > 0
            val preview = paperPreviewFor?.invoke(right) ?: return
            if (!captureSheet(TurnAnimation.PAPER, right, preview.darkPage)) {
                releaseVelocityTracker()
                return
            }
            paperPreview = preview
            paperDragging = true
        }
        progress = PageDragPhysics.progress(dx, toRight, width.toFloat(), slop)
        invalidate()
    }

    private fun finishPaperDrag(dx: Float, dy: Float) {
        paperDragging = false
        val tracker = velocity
        tracker?.computeCurrentVelocity(1000)
        if (PageDragPhysics.shouldCommit(
                dx, dy, tracker?.xVelocity ?: 0f, tracker?.yVelocity ?: 0f,
                toRight, width.toFloat(), threshold, density,
            )
        ) {
            // Mark this before dispatch: native same-chapter turns can call
            // pageReady synchronously, whereas opening a chapter is asynchronous.
            waitForPage()
            if (onPaperCommit?.invoke(toRight) == true) return
            waiting = false
            removeCallbacks(timeout)
        }
        animateTo(0f)
    }

    private fun cancelPaperDrag() {
        if (!paperDragging) return
        paperDragging = false
        animateTo(0f)
    }

    private fun releaseVelocityTracker() {
        velocity?.recycle()
        velocity = null
    }

    override fun performClick(): Boolean = super.performClick()

    private var sheet: Bitmap? = null
    private var waiting = false
    private var animator: ValueAnimator? = null
    private var progress = 0f
    private var toRight = false
    private var dark = false
    private var style = TurnAnimation.SLIDE
    private val image = Paint(Paint.FILTER_BITMAP_FLAG)
    private val reverse = Paint(Paint.FILTER_BITMAP_FLAG).apply { alpha = 32 }
    private val page = Rect()
    private val shadow = gradient(0x00000000, 0x18000000, 0x55000000)
    private val curl = gradient(0x68000000, 0x10000000, 0x27ffffff, 0x12000000, 0x55000000)
    private val timeout = Runnable { cancelTurn() }

    private fun gradient(vararg colors: Int) = Paint().apply {
        shader = LinearGradient(0f, 0f, 1f, 0f, colors, null, Shader.TileMode.CLAMP)
    }

    fun prepareTurn(animation: TurnAnimation, right: Boolean, darkPage: Boolean) {
        if (captureSheet(animation, right, darkPage)) waitForPage()
    }

    /** Snapshot just once, not on each move, even on large unfolded screens. */
    private fun captureSheet(animation: TurnAnimation, right: Boolean, darkPage: Boolean): Boolean {
        cancelTurn()
        if (animation == TurnAnimation.NONE || !ValueAnimator.areAnimatorsEnabled() ||
            width <= 0 || height <= 0 || !isLaidOut) return false

        style = animation
        dark = darkPage
        toRight = right
        progress = 0f
        page.set(0, 0, width, height)
        val scale = min(1.0, sqrt(3_000_000.0 / width / height))
        val w = (width * scale).roundToInt().coerceAtLeast(1)
        val h = (height * scale).roundToInt().coerceAtLeast(1)
        try {
            val old = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(old)
            canvas.scale(w.toFloat() / width, h.toFloat() / height)
            super.dispatchDraw(canvas)
            sheet = old
        } catch (_: OutOfMemoryError) {
            return false
        } catch (_: RuntimeException) {
            // Some WebView implementations cannot draw to a software canvas.
            return false
        }
        return true
    }

    private fun waitForPage() {
        waiting = true
        postDelayed(timeout, 1500L)
    }

    internal fun rejectPendingTurn() {
        if (!waiting) return
        waiting = false
        removeCallbacks(timeout)
        animateTo(0f)
    }

    fun pageReady() {
        if (!waiting) return
        waiting = false
        paperPreview = null
        removeCallbacks(timeout)
        animateTo(1f)
    }

    private fun animateTo(target: Float) {
        if (sheet == null || progress == target || !ValueAnimator.areAnimatorsEnabled()) {
            cancelTurn()
            return
        }
        animator?.cancel()
        animator = ValueAnimator.ofFloat(progress, target).apply {
            val full = if (style == TurnAnimation.SLIDE) 230f else 360f
            duration = (full * abs(target - progress)).roundToInt().toLong()
                .coerceAtLeast(if (target == 0f) 130L else 90L)
            interpolator = DecelerateInterpolator(1.2f)
            addUpdateListener {
                progress = it.animatedValue as Float
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (animator === animation) {
                        animator = null
                        cancelTurn()
                    }
                }
            })
        }
        animator?.start()
    }

    fun cancelTurn() {
        removeCallbacks(timeout)
        val running = animator
        animator = null // Android reports onAnimationEnd even when cancelled.
        running?.cancel()
        sheet = null
        paperPreview = null
        paperDragging = false
        waiting = false
        progress = 0f
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        removeCallbacks(longPress)
        cancelTurn()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(longPress)
        singleTouch = false
        releaseVelocityTracker()
        cancelTurn()
        super.onDetachedFromWindow()
    }

    override fun dispatchDraw(canvas: Canvas) {
        val old = sheet ?: return super.dispatchDraw(canvas)
        if (progress == 0f) {
            canvas.drawBitmap(old, null, page, image)
            return
        }
        val w = width.toFloat()
        if (style == TurnAnimation.SLIDE) {
            val direction = if (toRight) 1f else -1f
            val offset = (w * progress).roundToInt() * direction
            canvas.withSave {
                translate(offset - w * direction, 0f)
                super.dispatchDraw(this)
            }
            canvas.withSave {
                translate(offset, 0f)
                drawBitmap(old, null, page, image)
            }
        } else {
            val preview = paperPreview
            if (preview == null) {
                super.dispatchDraw(canvas)
            } else {
                // Draw without navigating or changing the saved reading location.
                canvas.drawColor(preview.background)
                preview.drawAdjacent?.invoke(canvas)
            }
            drawCurl(canvas, old, w, height.toFloat())
        }
    }

    /** A tilted moving crease, a translucent reversed page back, and a cast shadow. */
    private fun drawCurl(canvas: Canvas, old: Bitmap, w: Float, h: Float) = canvas.withSave {
        val wave = sin(Math.PI * progress).toFloat()
        val fold = w * progress
        val angle = Math.toDegrees(atan2((0.15f * w * wave).toDouble(), h.toDouble())).toFloat()
        val band = w * 0.24f * wave
        val shade = w * 0.09f * wave
        if (band <= 0f) return@withSave
        if (!toRight) scale(-1f, 1f, w / 2f, 0f)
        rotate(-angle, fold, h / 2)
        val span = w + h
        // Clip in fold coordinates; undo the transforms when painting the
        // stationary side, so text stays registered in both directions.
        withSave {
            clipRect(fold, -span, span * 2, span * 2)
            rotate(angle, fold, h / 2)
            if (!toRight) scale(-1f, 1f, w / 2f, 0f)
            drawBitmap(old, null, page, image)
        }
        withSave {
            translate(fold - shade, 0f)
            scale(shade, 1f)
            drawRect(0f, -span, 1f, span * 2, shadow)
        }
        withSave {
            clipRect(fold, -span, fold + band, span * 2)
            drawColor(if (dark) 0xff353535.toInt() else 0xfff6f0e6.toInt())
            scale(-1f, 1f, fold, 0f)
            rotate(angle, fold, h / 2)
            if (!toRight) scale(-1f, 1f, w / 2f, 0f)
            drawBitmap(old, null, page, reverse)
        }
        withSave {
            translate(fold, 0f)
            scale(band, 1f)
            drawRect(0f, -span, 1f, span * 2, curl)
        }
    }
}
