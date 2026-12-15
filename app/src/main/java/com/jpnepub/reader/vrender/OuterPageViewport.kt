package com.jpnepub.reader.vrender

import kotlin.math.roundToInt

/** The measured text viewport of the cover screen, in dp with its original density. */
data class OuterPageViewport(val widthDp: Float, val heightDp: Float, val density: Float) {
    internal fun isValid() =
        density.isFinite() && density > 0f && density < 12f &&
            widthDp in 240f..560f && heightDp in 400f..1400f && widthDp < heightDp * .8f

    internal val pixelWidth get() = (widthDp * density).roundToInt()
    internal val pixelHeight get() = (heightDp * density).roundToInt()

    companion object {
        internal fun fromViewport(width: Int, height: Int, density: Float): OuterPageViewport? {
            if (density <= 0f) return null
            return OuterPageViewport(width / density, height / density, density).takeIf { it.isValid() }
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
        fun fit(width: Int, height: Int, spine: BookSpine, pageW: Int, pageH: Int): SpreadPageGeometry? {
            if (pageW <= 0 || pageH <= 0 || height <= 0) return null
            val paneWidth = minOf(spine.left, width - spine.right)
            if (paneWidth <= 0f) return null
            val scale = minOf(paneWidth / pageW, height.toFloat() / pageH)
            val leafWidth = pageW * scale
            val top = (height - pageH * scale) / 2f
            return SpreadPageGeometry(
                right = SpreadPageTransform(spine.right + (width - spine.right - leafWidth) / 2f, top, scale),
                left = SpreadPageTransform((spine.left - leafWidth) / 2f, top, scale),
            )
        }
    }
}
