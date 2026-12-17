package com.jpnepub.reader.ui

import android.net.Uri

internal data class BookLinkTarget(val chapter: Int, val fragment: String?)

/** Resolve an XHTML-relative link (or an already package-relative TOC href) in this EPUB only. */
internal fun resolveBookLink(source: String?, rawHref: String, spine: List<String>): BookLinkTarget? {
    val href = rawHref.trim()
    if (href.isBlank() || href.startsWith("//")) return null
    val link = Uri.parse(href)
    if (link.scheme != null || link.authority != null) return null
    val path = link.path.orEmpty()
    val combined = when {
        path.startsWith('/') -> path.drop(1)
        path.isEmpty() -> source ?: return null
        source == null -> path
        else -> source.substringBeforeLast('/', "").let { if (it.isEmpty()) path else "$it/$path" }
    }
    val segments = mutableListOf<String>()
    for (part in combined.split('/')) {
        when (part) {
            "", "." -> Unit
            ".." -> if (segments.isEmpty()) return null else segments.removeAt(segments.lastIndex)
            else -> segments.add(part)
        }
    }
    val normalized = segments.joinToString("/")
    val exact = spine.indexOfFirst { it == normalized }
    val index = if (exact >= 0) exact else spine.indices.singleOrNull {
        spine[it].equals(normalized, ignoreCase = true)
    } ?: return null
    return BookLinkTarget(index, link.fragment?.takeIf { it.isNotEmpty() })
}
