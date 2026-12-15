package com.jpnepub.reader.ui

/** The spread's right-hand page is the reading position, even across spine items. */
internal sealed interface SpreadDestination {
    data class Page(val chapter: Int, val index: Int) : SpreadDestination
    data class NeedsCount(val chapter: Int) : SpreadDestination
    data object End : SpreadDestination
}

internal fun spreadDestination(
    chapter: Int, page: Int, next: Boolean, lastChapter: Int, count: (Int) -> Int?,
): SpreadDestination {
    var destination = chapter
    var index = page + if (next) 2 else -2
    while (destination in 0..lastChapter) {
        if (index == 0 && destination != chapter) return SpreadDestination.Page(destination, index)
        val length = count(destination)?.coerceAtLeast(1) ?: return SpreadDestination.NeedsCount(destination)
        when {
            index < 0 -> {
                if (destination == 0) {
                    // A reader on logical page 2 can still step back to page 1.
                    return if (chapter == 0 && page == 0) SpreadDestination.End
                        else SpreadDestination.Page(0, 0)
                }
                destination--
                index += count(destination)?.coerceAtLeast(1) ?: return SpreadDestination.NeedsCount(destination)
            }
            index >= length -> {
                index -= length
                destination++
            }
            else -> return SpreadDestination.Page(destination, index)
        }
    }
    // Don't turn into an empty spread when the book's final page is already on the left.
    return SpreadDestination.End
}
