package xyz.alumos.lumosreader.reader.nativeview

import org.junit.Assert.assertEquals
import org.junit.Test

class NativeRichTextTest {
    @Test fun combinesReaderAndAuthorTypographyWithoutDoubleSpacing() {
        assertEquals(1.7f, effectiveLineHeight(1.7f, 1.3f), .001f)
        assertEquals(2f, effectiveLineHeight(1.7f, 2f), .001f)
        assertEquals(12, effectiveParagraphSpacing(12, 0, 0))
        assertEquals(60, effectiveParagraphSpacing(12, 60, 20))
        assertEquals(2f, effectiveIndent(2, null, "justify", false), .001f)
        assertEquals(0f, effectiveIndent(2, 0f, "justify", false), .001f)
        assertEquals(0f, effectiveIndent(2, null, "center", false), .001f)
        assertEquals(0f, effectiveIndent(2, null, "justify", true), .001f)
    }

    @Test fun appliesParagraphSpacingOnlyToTheLineContainingTheSeparator() {
        assertEquals(0, paragraphSpacingForLine(12, 20, 0, 10))
        assertEquals(12, paragraphSpacingForLine(12, 20, 10, 21))
    }

    @Test fun indentsPlainTextOnlyForLeftAndJustifiedAlignment() {
        assertEquals(2, effectivePlainIndent(2, "left"))
        assertEquals(2, effectivePlainIndent(2, "justify"))
        assertEquals(0, effectivePlainIndent(2, "center"))
        assertEquals(0, effectivePlainIndent(2, "right"))
    }
}
