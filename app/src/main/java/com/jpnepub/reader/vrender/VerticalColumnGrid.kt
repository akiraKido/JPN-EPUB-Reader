package com.jpnepub.reader.vrender

/** Blank interval reserved for the book crease on a large viewport, in local pixels. */
data class BookSpine(val left: Float, val right: Float) {
    companion object {
        internal fun forViewport(
            w: Int, h: Int, centerX: Float, density: Float, landscape: Boolean = w > h,
        ): BookSpine? {
            if (!landscape || density <= 0f || w < 600 * density || h < 460 * density || w < h * .82f) return null
            if (centerX < w * .35f || centerX > w * .65f) return null
            val halfGutter = 12f * density
            return BookSpine(centerX - halfGutter, centerX + halfGutter)
        }
    }
}

/** Stable, centered column tracks shared by every page at the current font size. */
internal data class VerticalColumnGrid(
    val firstCenter: Float,
    val count: Int,
    private val rightCount: Int = count,
    private val leftFirstCenter: Float = 0f,
    val spine: BookSpine? = null,
) {
    fun centerAt(index: Int, step: Float): Float = if (index < rightCount) {
        firstCenter - index * step
    } else {
        leftFirstCenter - (index - rightCount) * step
    }

    companion object {
        fun fit(
            viewportWidth: Float,
            leftEdge: Float,
            rightEdge: Float,
            bodyWidth: Float,
            rubyOverhang: Float,
            columnStep: Float,
            spine: BookSpine? = null,
        ): VerticalColumnGrid {
            if (spine != null && spine.left >= leftEdge && spine.right <= rightEdge) {
                // Reserve ink bounds for the largest heading (1.6em), not just body
                // characters. The ruby projects further to the right in both halves.
                val halfBody = bodyWidth * .8f
                val footprint = halfBody * 2f + rubyOverhang
                fun half(start: Float, end: Float): Pair<Float, Int>? {
                    val available = end - start
                    if (available < footprint) return null
                    val columns = 1 + ((available - footprint) / columnStep).toInt()
                    val stepSpan = (columns - 1) * columnStep
                    val firstCenter = start + (available - footprint - stepSpan) / 2f + halfBody + stepSpan
                    return firstCenter to columns
                }
                val left = half(leftEdge, spine.left)
                val right = half(spine.right, rightEdge)
                if (left != null && right != null) {
                    return VerticalColumnGrid(
                        right.first, right.second + left.second, right.second, left.first, spine,
                    )
                }
            }

            val halfBody = bodyWidth / 2f
            // Keep the previous number of columns. Leading ruby was already allowed
            // to use the right padding; center the equivalent footprint as a whole.
            val rightmostCenter = minOf(rightEdge, viewportWidth - rubyOverhang) - halfBody
            val count = 1 + ((rightmostCenter - halfBody - leftEdge) / columnStep)
                .toInt().coerceAtLeast(0)
            val gridWidth = bodyWidth + rubyOverhang + (count - 1) * columnStep
            val idealLeft = (leftEdge + rightEdge - gridWidth) / 2f
            val gridLeft = if (gridWidth <= viewportWidth) {
                idealLeft.coerceIn(0f, viewportWidth - gridWidth)
            } else {
                idealLeft
            }
            return VerticalColumnGrid(gridLeft + (count - 1) * columnStep + halfBody, count)
        }
    }
}
