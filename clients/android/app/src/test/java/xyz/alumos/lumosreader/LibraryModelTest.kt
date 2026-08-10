package xyz.alumos.lumosreader

import org.junit.Assert.assertEquals
import org.junit.Test
import uniffi.lumos_core.Book

private fun book(
    id: String,
    shelfKind: String = "book",
    category: String = "爱情",
    series: String = "",
    progressTime: String = "",
    favorite: Boolean = false,
    tags: List<String> = emptyList(),
) = Book(
    id = id,
    title = id,
    fileName = "$id.epub",
    author = "",
    format = "epub",
    shelf = "主书架",
    shelfKind = shelfKind,
    category = category,
    series = series,
    isComic = shelfKind == "comic",
    fixedLayout = false,
    pageDirection = "",
    size = 1uL,
    modified = "",
    progress = 0.0,
    locator = "",
    progressTime = progressTime,
    favorite = favorite,
    tags = tags,
    readingSeconds = 0u,
    coverUrl = "",
)

class LibraryModelTest {
    @Test
    fun richImageSampleSizeKeepsSmallImagesSharpAndBoundsLargeImages() {
        assertEquals(1, imageSampleSize(1_000, 1_200))
        assertEquals(2, imageSampleSize(3_000, 1_200))
        assertEquals(4, imageSampleSize(5_000, 1_200))
    }

    @Test
    fun favoriteMarkerDistinguishesAllStates() {
        assertEquals("★", favoriteMarker(true, false))
        assertEquals("◐", favoriteMarker(false, true))
        assertEquals("☆", favoriteMarker(false, false))
    }

    @Test
    fun separatesBookAndComicPagesWithTheSameCategory() {
        val pages = buildLibraryPages(
            listOf(book("b", category = "爱情"), book("c", "comic", "爱情")),
            emptyList(),
            includeRecent = false,
        )

        assertEquals(listOf("图书/爱情", "漫画/爱情"), pages.map { it.title })
    }

    @Test
    fun keepsBlankCategoryVisibleAsUncategorized() {
        val pages = buildLibraryPages(listOf(book("b", category = "")), emptyList(), false)

        assertEquals("图书/未分类", pages.single().title)
    }

    @Test
    fun doesNotTruncateItemsToViewportCapacity() {
        val source = (1..8).map { book("b$it") }

        assertEquals(8, buildLibraryPages(source, source, false).single().items.size)
    }

    @Test
    fun recentSeriesUsesAllVolumesButKeepsRecentVolumeFirst() {
        val old = book("v1", "comic", "爱情", "系列", "")
        val recent = book("v2", "comic", "爱情", "系列", "2026-08-10T00:00:00Z")
        val recentPage = buildLibraryPages(listOf(recent), listOf(old, recent), true).first()

        val series = recentPage.items.single() as LibraryItem.SeriesEntry
        assertEquals(listOf("v2", "v1"), series.books.map(Book::id))
    }

    @Test
    fun selectedDetailsBookRebindsToRefreshedServerBook() {
        val selected = book("book")
        val refreshed = book("book", favorite = true, tags = listOf("待读"))

        assertEquals(refreshed, canonicalBook(listOf(refreshed), selected))
    }

    @Test
    fun sortsVolumeNamesNaturally() {
        assertEquals(listOf("1.cbz", "2.cbz", "10.cbz"), listOf("10.cbz", "1.cbz", "2.cbz").sortedWith(::naturalCompare))
    }
}
