package com.jpnepub.reader.vrender

import org.junit.Assert.assertEquals
import org.junit.Test

class ParagraphIndentsTest {
    private val blank = ContentNode.TextRun("\u3000")

    @Test fun addsOneIndentToBodyParagraphsButNotSoftWrapsOrHeadings() {
        val a = ContentNode.Anchor("a")
        val body = ContentNode.TextRun("本文")
        val inline = ContentNode.Ruby("空", "そら")
        val continued = ContentNode.TextRun("続き")
        val heading = ContentNode.Heading(listOf(ContentNode.HeadingPart.Text("一")), 1)
        assertEquals(
            listOf(a, blank, body, inline, ContentNode.LineBreak, continued,
                ContentNode.ParaBreak, heading, blank, inline),
            withNovelParagraphIndents(listOf(a, body, inline, ContentNode.LineBreak, continued,
                ContentNode.ParaBreak, heading, inline)),
        )
    }

    @Test fun preservesExistingIndentAndDoesNotChangeAnImageOnlyParagraph() {
        val image = ContentNode.Image("cover.svg")
        val body = ContentNode.TextRun("\u3000本文")
        val input = listOf(image, ContentNode.ParaBreak, blank, body,
            ContentNode.ParaBreak, ContentNode.Anchor("end"))
        assertEquals(input, withNovelParagraphIndents(input))
        assertEquals(listOf(body), withNovelParagraphIndents(listOf(body)))
    }

    @Test fun quotedParagraphStartsAtTheMarginEvenWithAnAuthoredIndent() {
        val a = ContentNode.Anchor("speech")
        val speech = ContentNode.TextRun("「聞いて」", "spoken")
        val nested = ContentNode.Ruby(" 『空』", "そら")
        val proseWithQuote = ContentNode.TextRun("彼は「聞いて」と言った。")
        assertEquals(
            listOf(a, speech, ContentNode.ParaBreak, nested.copy(base = "『空』"),
                ContentNode.ParaBreak, blank, proseWithQuote),
            withNovelParagraphIndents(listOf(blank, a, speech.copy(text = "　" + speech.text),
                ContentNode.ParaBreak, nested, ContentNode.ParaBreak, proseWithQuote)),
        )
    }

    @Test fun lineAndPageContinuationDoNotIntroduceParagraphIndent() {
        val text = ContentNode.TextRun("「帰ろう」")
        val continuation = ContentNode.TextRun("帰った。")
        val nodes = listOf(text, ContentNode.LineBreak, continuation,
            ContentNode.ReadingPageBreak, continuation)
        assertEquals(nodes, withNovelParagraphIndents(nodes))
    }
}
