package com.jpnepub.reader.vrender

private const val IDEOGRAPHIC_SPACE = '\u3000'

/** Add one full cell at paragraph starts without doubling an indent supplied by the book. */
internal fun withNovelParagraphIndents(nodes: List<ContentNode>): List<ContentNode> {
    if (nodes.isEmpty()) return nodes
    val result = ArrayList<ContentNode>(nodes.size)
    var paragraphStart = true
    for (node in nodes) {
        when (node) {
            ContentNode.ParaBreak, ContentNode.PageBreak, is ContentNode.Heading -> paragraphStart = true
            ContentNode.LineBreak, is ContentNode.Image -> paragraphStart = false
            is ContentNode.Anchor, ContentNode.ReadingPageBreak -> Unit
            is ContentNode.TextRun, is ContentNode.Ruby -> {
                val text = if (node is ContentNode.TextRun) node.text else (node as ContentNode.Ruby).base
                if (paragraphStart) {
                    val first = text.firstOrNull { !it.isWhitespace() || it == IDEOGRAPHIC_SPACE }
                    if (first != null) {
                        if (first != IDEOGRAPHIC_SPACE) {
                            result.add(ContentNode.TextRun(IDEOGRAPHIC_SPACE.toString()))
                        }
                        paragraphStart = false
                    }
                }
            }
        }
        result.add(node)
    }
    return result
}
