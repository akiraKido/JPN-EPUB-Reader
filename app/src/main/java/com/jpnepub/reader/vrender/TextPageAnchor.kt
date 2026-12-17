package com.jpnepub.reader.vrender

internal const val TEXT_PAGE_ANCHOR = "__jpnepub_resume_text"

internal fun String.readingCharCount() = count { !it.isLowSurrogate() && !it.isWhitespace() }

internal fun ContentNode.readingCharCount(): Int = when (this) {
    is ContentNode.TextRun -> text.readingCharCount()
    is ContentNode.Ruby -> base.readingCharCount()
    is ContentNode.Heading -> parts.sumOf {
        if (it is ContentNode.HeadingPart.Text) it.text.readingCharCount() else 0
    }
    else -> 0
}

/** Keep both sides of a forced page boundary; Back can still reach all preceding text. */
internal fun withTextPageAnchor(nodes: List<ContentNode>, offset: Int): List<ContentNode> {
    if (offset < 0) return nodes
    val result = ArrayList<ContentNode>(nodes.size + 3)
    var remaining = offset
    var inserted = false
    fun boundary() {
        result.add(ContentNode.ReadingPageBreak)
        result.add(ContentNode.Anchor(TEXT_PAGE_ANCHOR))
        inserted = true
    }
    fun split(raw: String): Int {
        if (remaining == 0) return 0
        var left = remaining
        return raw.indices.firstOrNull { i ->
            val ch = raw[i]
            !ch.isWhitespace() && !ch.isLowSurrogate() && left-- == 0
        } ?: raw.length
    }
    fun readingSplit(raw: String, part: Int, all: Int): Int =
        raw.offsetByCodePoints(0, raw.codePointCount(0, raw.length) * part / all.coerceAtLeast(1))

    for (node in nodes) {
        if (inserted) {
            result.add(node)
            continue
        }
        val len = node.readingCharCount()
        if (remaining >= len) {
            result.add(node)
            remaining -= len
            continue
        }
        when (node) {
            is ContentNode.TextRun -> {
                val i = split(node.text)
                if (i > 0) result.add(node.copy(text = node.text.substring(0, i)))
                boundary()
                result.add(node.copy(text = node.text.substring(i)))
            }
            is ContentNode.Ruby -> {
                val i = split(node.base)
                val j = readingSplit(node.ruby, remaining, len)
                if (i > 0 && remaining > 0) result.add(node.copy(base = node.base.substring(0, i), ruby = node.ruby.substring(0, j)))
                boundary()
                result.add(node.copy(base = node.base.substring(i), ruby = node.ruby.substring(j)))
            }
            is ContentNode.Heading -> {
                val before = mutableListOf<ContentNode.HeadingPart>()
                val after = mutableListOf<ContentNode.HeadingPart>()
                for (part in node.parts) {
                    if (inserted) {
                        after.add(part)
                        continue
                    }
                    val size = (part as? ContentNode.HeadingPart.Text)?.text?.readingCharCount() ?: 0
                    if (part !is ContentNode.HeadingPart.Text || remaining >= size) {
                        before.add(part)
                        remaining -= size
                    } else {
                        val i = split(part.text)
                        val j = readingSplit(part.reading, remaining, size)
                        if (i > 0) before.add(part.copy(text = part.text.substring(0, i), reading = part.reading.substring(0, j)))
                        if (before.isNotEmpty()) result.add(node.copy(parts = before))
                        boundary()
                        after.add(part.copy(text = part.text.substring(i), reading = part.reading.substring(j)))
                    }
                }
                result.add(node.copy(parts = after))
            }
            else -> result.add(node)
        }
    }
    return if (inserted) result else nodes
}
