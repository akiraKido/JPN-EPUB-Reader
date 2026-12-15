package com.jpnepub.reader.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import androidx.annotation.ColorInt
import androidx.coordinatorlayout.widget.CoordinatorLayout

/** Continue the app bar color behind the status bar without moving toolbar controls. */
class BookshelfLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : CoordinatorLayout(context, attrs, defStyleAttr) {
    private val header = Paint()

    init {
        setWillNotDraw(false)
    }

    fun setHeaderColor(@ColorInt color: Int) {
        header.color = color
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        // SafeArea applies the status-bar/cutout padding. Paint that strip across
        // the entire window, but keep the toolbar and touch targets below it.
        canvas.drawRect(0f, 0f, width.toFloat(), paddingTop.toFloat(), header)
    }
}
