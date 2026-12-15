package com.jpnepub.reader.vrender

/** Logical position within a chapter, plus a hint for exact restoration in the same layout. */
data class VerticalReadingPosition(val glyphOffset: Int, val pageIndex: Int)

internal class VerticalPositionIndex(pages: List<Page>) {
    private val starts = IntArray(pages.size)
    private val textStarts = IntArray(pages.size)
    private var total = 0
    private var textTotal = 0

    init {
        for ((i, page) in pages.withIndex()) {
            starts[i] = total
            textStarts[i] = textTotal
            val chars = page.glyphs.sumOf { if (it.isRuby) 0 else it.text.readingCharCount() }
            textTotal += chars
            total += page.images.size + chars
        }
    }

    fun textStartAt(page: Int): Int? = textStarts.getOrNull(page)

    fun positionAt(pageIndex: Int): VerticalReadingPosition? =
        starts.getOrNull(pageIndex)?.let { VerticalReadingPosition(it, pageIndex) }

    fun pageContaining(position: VerticalReadingPosition): Int {
        if (starts.isEmpty()) return 0
        val offset = position.glyphOffset.coerceIn(0, total)
        // An empty or anchor-only page can share its offset with an adjacent page.
        // Trust the cached page index when its offset proves it is still the same.
        if (starts.getOrNull(position.pageIndex) == offset) return position.pageIndex
        var low = 0
        var high = starts.size
        while (low < high) {
            val mid = low + (high - low) / 2
            if (starts[mid] <= offset) low = mid + 1 else high = mid
        }
        return (low - 1).coerceAtLeast(0)
    }
}
