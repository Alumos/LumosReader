package xyz.alumos.lumosreader.reader.nativeview

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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

    @Test fun appliesAbsoluteLineHeightWithoutCumulativeGrowth() {
        val target = absoluteLineHeightPx(76, 1f, 1.7f)
        assertEquals(129, target)
        val first = absoluteLineMetrics(-60, 16, target)
        assertEquals(-102 to 27, first)
        assertEquals(first, absoluteLineMetrics(first.first, first.second, target))
    }

    @Test fun plainRichAndTitleTargetsShareTheBaseMetricsAndKeepSpecialSizes() {
        val block = NativeBlock(
            listOf(
                NativeInline.Text("normal"),
                NativeInline.Image("cover.jpg"),
                NativeInline.Text("large", NativeTextStyle(fontScale = 1.5f)),
            ),
        )
        assertEquals(1.5f, maxTextFontScale(block), .001f)
        assertEquals(129, absoluteLineHeightPx(76, 1f, 1.7f))
        assertEquals(194, absoluteLineHeightPx(76, maxTextFontScale(block), 1.7f))
        assertEquals(158, absoluteLineHeightPx(76, TITLE_FONT_SCALE, 1.7f))

        val smallText = NativeBlock(
            listOf(
                NativeInline.Text("small", NativeTextStyle(fontScale = .75f)),
                NativeInline.Text("smaller", NativeTextStyle(fontScale = .8f)),
            ),
            style = NativeTextStyle(fontScale = 2f),
        )
        assertEquals(.8f, maxTextFontScale(smallText), .001f)
        assertEquals(2f, maxTextFontScale(NativeBlock(listOf(NativeInline.Image("page.jpg")), smallText.style)), .001f)
    }

    @Test fun keepsParagraphRangesIsolatedAfterTheWholeChapterIsBuilt() {
        val ranges = nativeBlockRanges(prefixLength = 2, blockLengths = listOf(3, 4, 2))

        assertEquals(
            listOf(
                NativeBlockRange(start = 2, end = 6, separator = 5),
                NativeBlockRange(start = 6, end = 11, separator = 10),
                NativeBlockRange(start = 11, end = 13, separator = null),
            ),
            ranges,
        )
        assertTrue(ranges.zipWithNext().all { (current, next) -> current.end <= next.start })
    }

    @Test fun isolatesJustificationFromExplicitAuthorAlignment() {
        val ranges = nativeBlockRanges(prefixLength = 2, blockLengths = listOf(3, 4, 2, 5))

        assertEquals(
            listOf(
                NativeLayoutSlice(start = 0, end = 2, justified = false),
                NativeLayoutSlice(start = 2, end = 6, justified = true),
                NativeLayoutSlice(start = 6, end = 14, justified = false),
                NativeLayoutSlice(start = 14, end = 19, justified = true),
            ),
            nativeLayoutSlices(
                textLength = 19,
                blockRanges = ranges,
                justifiedBlocks = listOf(true, false, false, true),
                defaultJustified = false,
            ),
        )
    }

    @Test fun dropsOnlyTheSyntheticLineAddedAfterASlicedNewline() {
        assertEquals(2, nativeVisibleLineCount(lineCount = 3, endsWithNewline = true))
        assertEquals(3, nativeVisibleLineCount(lineCount = 3, endsWithNewline = false))
    }

    @Test fun paginatesStackedLayoutsAtLineBoundaries() {
        assertEquals(
            listOf(0, 60, 120),
            nativePageStarts(
                lineTops = listOf(0, 30, 60, 90, 120),
                lineBottoms = listOf(30, 60, 90, 120, 150),
                pageHeight = 80,
            ),
        )
    }
}
