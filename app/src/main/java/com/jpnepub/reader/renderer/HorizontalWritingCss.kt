package com.jpnepub.reader.renderer

/** Keep publisher typography and EPUB markup except vertical-specific declarations. */
internal object HorizontalWritingCss {
    val DEFAULTS = """
:root, body, body *, body *::before, body *::after {
    -webkit-writing-mode: horizontal-tb !important;
    writing-mode: horizontal-tb !important;
    text-orientation: mixed !important;
    -webkit-text-combine: none !important;
    text-combine-upright: none !important;
}
""".trim()

    // Match full opening tags including any '>' inside their quoted attributes.
    // Style blocks are CSS, while HTML comments and script contents are opaque.
    private val STYLE_OR_TAG = Regex(
        """<!--[\s\S]*?-->|<script\b(?:[^"'<>]|"[^"]*"|'[^']*')*>[\s\S]*?</script\s*>|(<style\b(?:[^"'<>]|"[^"]*"|'[^']*')*>)([\s\S]*?)(</style\s*>)|(<[a-z][\w:-]*(?:[^"'<>]|"[^"]*"|'[^']*')*>)""",
        RegexOption.IGNORE_CASE,
    )
    private val QUOTED_ATTRIBUTE = Regex("""(\s)([\w:-]+)(\s*=\s*)(["'])([\s\S]*?)\4""")

    // Mask strings and comments instead of matching declarations inside them
    // (e.g. CSS content:"; writing-mode: vertical-rl" or quoted URLs).
    private val CSS_OPAQUE = Regex("""/\*[\s\S]*?\*/|"(?:\\[\s\S]|[^"\\])*"|'(?:\\[\s\S]|[^'\\])*'""")
    private val DECLARATION = Regex(
        """(?:^|[;{])\s*((?:-(?:epub|webkit)-)?(?:writing-mode|text-orientation|text-combine(?:-upright)?))\s*:\s*([^;{}]*?)(?:\s*!\s*important)?(?=[;}]|$)""",
        RegexOption.IGNORE_CASE,
    )

    fun rewriteDocument(html: String): String = STYLE_OR_TAG.replace(html) { chunk ->
        if (chunk.groups[1] != null) {
            chunk.groupValues[1] + reflowDeclarations(chunk.groupValues[2]) + chunk.groupValues[3]
        } else if (chunk.groups[4] != null) {
            QUOTED_ATTRIBUTE.replace(chunk.value) { attr ->
                if (attr.groupValues[2].equals("style", ignoreCase = true)) {
                    val value = requireNotNull(attr.groups[5])
                    val offset = value.range.first - attr.range.first
                    attr.value.replaceRange(offset, offset + value.value.length, reflowDeclarations(value.value))
                } else attr.value
            }
        } else chunk.value
    }

    private fun reflowDeclarations(css: String): String {
        val mask = CSS_OPAQUE.replace(css) { " ".repeat(it.value.length) }
        val result = StringBuilder(css.length)
        var cursor = 0
        for (declaration in DECLARATION.findAll(mask)) {
            val name = declaration.groupValues[1].lowercase()
            val value = requireNotNull(declaration.groups[2]).range
            result.append(css, cursor, value.first)
            result.append(when {
                name.endsWith("writing-mode") -> "horizontal-tb"
                name.endsWith("text-orientation") -> "mixed"
                else -> "none"
            })
            cursor = value.last + 1
        }
        if (cursor == 0) return css
        return result.append(css, cursor, css.length).toString()
    }
}
