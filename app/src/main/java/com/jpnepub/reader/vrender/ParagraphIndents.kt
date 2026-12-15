package com.jpnepub.reader.vrender

private const val IDEOGRAPHIC_SPACE = '\u3000'

private fun isLeadingSpace(ch: Char): Boolean = ch.isWhitespace() || ch == '\uFEFF'

private fun startsDialogue(nodes: List<ContentNode>, start: Int): Boolean {
    for (i in start until nodes.size) {
        val text = when (val node = nodes[i]) {
            is ContentNode.TextRun -> node.text
            is ContentNode.Ruby -> node.base
            is ContentNode.Anchor, ContentNode.ReadingPageBreak -> continue
            else -> return false
        }
        val first = text.firstOrNull { !isLeadingSpace(it) } ?: continue
        return first == '「' || first == '『' || first == '“' || first == '"'
    }
    return false
}

/** Add one full cell at paragraph starts without doubling an indent supplied by the book. */
internal fun withNovelParagraphIndents(nodes: List<ContentNode>): List<ContentNode> {
    if (nodes.isEmpty()) return nodes
    val result = ArrayList<ContentNode>(nodes.size)
    var paragraphStart = true
    var dialogue: Boolean? = null
    for ((index, node) in nodes.withIndex()) {
        when (node) {
            ContentNode.ParaBreak, ContentNode.PageBreak, is ContentNode.Heading -> {
                paragraphStart = true
                dialogue = null
            }
            ContentNode.LineBreak, is ContentNode.Image -> paragraphStart = false
            is ContentNode.Anchor, ContentNode.ReadingPageBreak -> Unit
            is ContentNode.TextRun, is ContentNode.Ruby -> {
                val text = if (node is ContentNode.TextRun) node.text else (node as ContentNode.Ruby).base
                if (paragraphStart) {
                    val isDialogue = dialogue ?: startsDialogue(nodes, index).also { dialogue = it }
                    if (isDialogue) {
                        val base = text.trimStart(::isLeadingSpace)
                        if (base.isEmpty()) continue
                        result.add(if (node is ContentNode.TextRun) node.copy(text = base)
                            else (node as ContentNode.Ruby).copy(base = base))
                        paragraphStart = false
                        continue
                    }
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
