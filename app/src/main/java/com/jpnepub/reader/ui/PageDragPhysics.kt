package com.jpnepub.reader.ui

import kotlin.math.abs
import kotlin.math.max

internal object PageDragPhysics {
    private const val DIRECTION_RATIO = 1.3f
    private const val COMMIT_FRACTION = 0.25f
    private const val FLING_DP_PER_SEC = 650f
    private const val REVERSE_DP_PER_SEC = 220f

    fun isHorizontal(dx: Float, dy: Float) = abs(dx) > abs(dy) * DIRECTION_RATIO

    fun progress(dx: Float, right: Boolean, width: Float, slop: Float): Float {
        val distance = if (right) dx else -dx
        if (width <= slop) return 0f
        return ((distance - slop) / (width - slop)).coerceIn(0f, 1f)
    }

    fun shouldCommit(
        dx: Float, dy: Float, vx: Float, vy: Float,
        right: Boolean, width: Float, minDistance: Float, density: Float,
    ): Boolean {
        val distance = if (right) dx else -dx
        val velocity = if (right) vx else -vx
        if (width <= 0f || distance <= 0f || !isHorizontal(dx, dy)) return false
        if (velocity < -REVERSE_DP_PER_SEC * density) return false
        return distance >= max(minDistance, width * COMMIT_FRACTION) ||
            (distance >= minDistance && velocity >= density * FLING_DP_PER_SEC && isHorizontal(vx, vy))
    }
}
