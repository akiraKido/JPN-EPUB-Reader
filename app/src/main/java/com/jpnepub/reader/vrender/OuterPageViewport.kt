package com.jpnepub.reader.vrender

import kotlin.math.roundToInt

/** The measured text viewport of the cover screen, in dp with its original density. */
data class OuterPageViewport(
    val widthDp: Float,
    val heightDp: Float,
    val density: Float,
    // Physical window top to text viewport top, including any safe area and HUD.
    val topDp: Float? = null,
) {
    internal fun isValid() =
        density.isFinite() && density > 0f && density < 12f &&
            widthDp in 240f..560f && heightDp in 400f..1400f && widthDp < heightDp * .8f &&
            (topDp == null || topDp in 0f..240f)

    internal val pixelWidth get() = (widthDp * density).roundToInt()
    internal val pixelHeight get() = (heightDp * density).roundToInt()

    internal val pixelTop get() = topDp?.let { (it * density).roundToInt() }

    companion object {
        internal fun fromViewport(width: Int, height: Int, density: Float, top: Int): OuterPageViewport? {
            if (density <= 0f) return null
            return OuterPageViewport(width / density, height / density, density, top / density)
                .takeIf { it.isValid() }
        }

        // Only used if the app has never seen the physical cover viewport. Replace
        // as soon as its actual reading area (after HUD/insets) is measured.
        internal fun fallback(density: Float) = OuterPageViewport(360f, 770f, density)
    }
}

internal data class SpreadPageTransform(val x: Float, val y: Float, val scale: Float)

internal data class SpreadPageGeometry(
    val right: SpreadPageTransform,
    val left: SpreadPageTransform,
) {
    companion object {
        fun fit(
            width: Int, height: Int, spine: BookSpine, pageW: Int, pageH: Int,
            coverTop: Int? = null, windowTop: Int = 0,
        ): SpreadPageGeometry? {
            if (pageW <= 0 || pageH <= 0 || height <= 0) return null
            val paneWidth = minOf(spine.left, width - spine.right)
            if (paneWidth <= 0f) return null
            val fitScale = minOf(paneWidth / pageW, height.toFloat() / pageH)
            val scale = if (coverTop == null) fitScale else {
                // Fit the whole cover-space interval [coverTop, coverTop + pageH]
                // without drawing past the open viewport's bottom safe edge.
                minOf(fitScale, (height + windowTop).toFloat() / (pageH + coverTop))
            }
            val leafWidth = pageW * scale
            val top = if (coverTop == null) (height - pageH * scale) / 2f
                else (coverTop * scale - windowTop).coerceAtLeast(0f)
            return SpreadPageGeometry(
                right = SpreadPageTransform(spine.right + (width - spine.right - leafWidth) / 2f, top, scale),
                left = SpreadPageTransform((spine.left - leafWidth) / 2f, top, scale),
            )
        }
    }
}
