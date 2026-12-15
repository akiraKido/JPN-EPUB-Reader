package com.jpnepub.reader.renderer

import com.jpnepub.reader.epub.EpubBook
import com.jpnepub.reader.epub.SpineItem
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EpubRendererWritingModeTest {
    private fun render(html: String, vertical: Boolean, css: String = "", dark: Boolean = false): String {
        val path = "Text/chapter.xhtml"
        val book = EpubBook(
            "sample", "", "ja", listOf(SpineItem("id", path, "application/xhtml+xml")),
            emptyList(),
            mapOf(path to html.toByteArray(Charsets.UTF_8), "styles.css" to css.toByteArray(Charsets.UTF_8)),
            isVertical = true,
        )
        return EpubRenderer(book, ReaderConfig(verticalWriting = vertical, darkMode = dark).withDarkMode())
            .renderChapter(0)
    }

    @Test fun horizontalOverridesLinkedAndInlineVerticalRulesIncludingImportant() {
        val html = """
            <html class="reader"><head><link rel="stylesheet" href="../styles.css"></head>
            <body style="writing-mode: vertical-lr !important"><p id="block" style="text-orientation:upright">縦書き風の章</p></body></html>
        """.trimIndent()
        val output = render(html, vertical = false,
            css = ".reader { -epub-writing-mode: vertical-rl !important; color: maroon; } #block { writing-mode: sideways-rl !important; }")
        assertTrue(output.contains("writing-mode: horizontal-tb !important"))
        assertTrue(output.contains("""style="text-orientation:mixed""""))
        assertTrue(output.contains("color: maroon"))
        assertTrue(output.contains("縦書き風の章"))
        assertFalse(Regex("""writing-mode\s*:\s*(vertical|sideways)-""").containsMatchIn(output))
    }

    @Test fun verticalSettingKeepsDefaultAndPreservesPublisherStyles() {
        val output = render("""<html><head><style>section{writing-mode:vertical-lr}</style></head><body><section>章</section></body></html>""",
            vertical = true)
        assertTrue(output.contains("section{writing-mode:vertical-lr}"))
        assertTrue(output.contains("writing-mode: vertical-rl !important"))
    }

    @Test fun authorImageAndFixedLayoutPagesAreNotForcedHorizontalOrDark() {
        val cover = """<html><head></head><body style="writing-mode:vertical-rl"><img src="cover.png"></body></html>"""
        val fixed = """
            <html><head><meta content="width=895,height=1300" name="viewport"></head>
            <body style="writing-mode:vertical-rl"><p>固定ページのキャプション</p></body></html>
        """.trimIndent()
        for (input in listOf(cover, fixed)) {
            val output = render(input, vertical = false, dark = true)
            assertTrue(output.contains("""data-fixed-page="true""""))
            assertTrue(output.contains("""style="writing-mode:vertical-rl""""))
            assertFalse(output.contains("color-scheme: dark"))
            assertFalse(output.contains("writing-mode: horizontal-tb !important"))
        }
    }

    @Test fun stylesDoNotRewriteStringLiteralsOrQuotedAttributes() {
        val html = """
            <html><head>
            <style>.example::before { content: "; writing-mode: vertical-lr"; } /* writing-mode: sideways-rl */</style>
            </head><body data-example=" style='writing-mode:vertical-lr'" style="writing-mode:vertical-rl; font-style: italic;">
            本文
            </body></html>
        """.trimIndent()
        val output = render(html, vertical = false)
        assertTrue(output.contains("""content: "; writing-mode: vertical-lr";"""))
        assertTrue(output.contains("/* writing-mode: sideways-rl */"))
        assertTrue(output.contains("""data-example=" style='writing-mode:vertical-lr'""""))
        assertTrue(output.contains("""style="writing-mode:horizontal-tb; font-style: italic;""""))
    }

    @Test fun reflowableTextInDarkModeUsesAppColorsWithoutFilteringImages() {
        val output = render("<html><head></head><body><p>本文</p></body></html>", vertical = false, dark = true)
        assertTrue(output.contains("color: #E0E0E0 !important"))
        assertTrue(output.contains("background-color: #1E1E1E !important"))
        assertTrue(output.contains("color-scheme: dark"))
        assertTrue(output.contains(":not(svg, svg *, img,"))
        assertFalse(output.contains("filter: invert"))
    }
}
