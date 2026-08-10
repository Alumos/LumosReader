package xyz.alumos.lumosreader.reader.nativeview

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderPositionTest {
    @Test
    fun restoresChapterAndFractionFromNativeLocator() {
        val position = restoreChapterPosition("4:0.75", progress = 0.1, chapterCount = 10)

        assertEquals(4, position.chapter)
        assertEquals(0.75, position.fraction, 0.0001)
    }

    @Test
    fun restoresPageIndexFromNativeLocator() {
        assertEquals(8, restorePagePosition("8", progress = 0.1, pageCount = 12))
    }

    @Test
    fun fallsBackToProgressAndKeepsTheLastPageAtTheEnd() {
        val position = restoreChapterPosition("not-native", progress = 1.0, chapterCount = 4)

        assertEquals(3, position.chapter)
        assertEquals(1.0, position.fraction, 0.0001)
        assertNull(restorePagePosition("not-native", progress = 0.0, pageCount = 0))
    }

    @Test
    fun sliderSeekUsesRequestedProgressInsteadOfSavedLocator() {
        val chapter = seekChapterPosition(progress = 0.8, chapterCount = 10)

        assertEquals(8, chapter.chapter)
        assertEquals(8, seekPagePosition(progress = 0.8, pageCount = 12))
    }

    @Test
    fun pageProgressUsesTheCommittedPageIndex() {
        assertEquals(0.0, pageProgress(target = 0, pageCount = 4), 0.0001)
        assertEquals(1.0, pageProgress(target = 3, pageCount = 4), 0.0001)
    }
}
