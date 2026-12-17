package com.jpnepub.reader.vrender;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class SvgCoverMetadataTest {
    @Test
    public void coverDescriptionIsNotExtraTextOrAnInlineImage() {
        var nodes = new ContentExtractor().extract(
            "<html><head><title>Document metadata</title></head><body>" +
            "<svg xmlns='http://www.w3.org/2000/svg' xmlns:xlink='http://www.w3.org/1999/xlink'>" +
            "<title>Cover label</title><desc>Cover description</desc>" +
            "<image xlink:href='../images/cover.png'/></svg></body></html>",
            "text", "text/cover.xhtml"
        );
        assertEquals("The cover should contain only its image", 1, nodes.size());
        assertTrue(nodes.get(0) instanceof ContentNode.Image);
        ContentNode.Image cover = (ContentNode.Image) nodes.get(0);
        assertEquals("images/cover.png", cover.getSrc());
        assertFalse(cover.getInlineInText());
    }
}
