package com.jpnepub.reader.vrender

/** Use the normal page to display a short fragment immediately before a reflow pin.
 * The page numbers, link anchors and the pin itself are owned by the pinned layout. */
internal fun fillSparseAnchorPredecessor(
    pinned: List<Page>,
    beforePin: Int,
    naturalLayout: () -> List<Page>,
): List<Page> {
    val short = pinned.getOrNull(beforePin) ?: return pinned
    val body = short.glyphs.filterNot { it.isRuby }
    if (short.images.isNotEmpty() || body.isEmpty() || body.map { it.x }.distinct().size > 2) return pinned

    val expected = VerticalPositionIndex(pinned).positionAt(beforePin) ?: return pinned
    val naturalPages = naturalLayout()
    val naturalIndex = VerticalPositionIndex(naturalPages)
    val match = naturalIndex.pageContaining(expected)
    // Only replace it if its first character is still the same.
    if (naturalIndex.positionAt(match)?.glyphOffset != expected.glyphOffset) return pinned
    val longer = naturalPages.getOrNull(match) ?: return pinned
    if (longer.images.isNotEmpty() || longer.glyphs.count { !it.isRuby } < 2 * body.size) return pinned
    return pinned.toMutableList().apply { set(beforePin, longer) }
}
