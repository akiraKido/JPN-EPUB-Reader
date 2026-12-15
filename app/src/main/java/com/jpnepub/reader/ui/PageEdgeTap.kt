package com.jpnepub.reader.ui

internal data class PageEdgeTap(val next: Boolean, val left: Boolean)

internal fun pageEdgeTap(x: Float, forwardOnLeft: Boolean): PageEdgeTap? {
    val left = when {
        x < 1f / 3f -> true
        x > 2f / 3f -> false
        else -> return null
    }
    return PageEdgeTap(next = left == forwardOnLeft, left = left)
}
