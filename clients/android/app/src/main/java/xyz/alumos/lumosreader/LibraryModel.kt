package xyz.alumos.lumosreader

import uniffi.lumos_core.Book

internal data class LibraryPage(
    val key: String,
    val title: String,
    val subtitle: String,
    val items: List<LibraryItem>,
)

internal sealed interface LibraryItem {
    data class BookEntry(val book: Book) : LibraryItem
    data class SeriesEntry(val name: String, val books: List<Book>) : LibraryItem
}

internal fun buildLibraryPages(
    source: List<Book>,
    allBooks: List<Book>,
    includeRecent: Boolean,
): List<LibraryPage> {
    val pages = mutableListOf<LibraryPage>()
    if (includeRecent) {
        val recent = source.filter { it.progressTime.isNotBlank() }
            .sortedByDescending(Book::progressTime)
        if (recent.isNotEmpty()) {
            pages += LibraryPage("recent", "最近阅读", "继续上次阅读", presentWorks(recent, allBooks))
        }
    }

    source.groupBy { displayKind(it) to it.category.ifBlank { "未分类" } }
        .toList()
        .sortedWith(compareBy({ if (it.first.first == "图书") 0 else 1 }, { it.first.second }))
        .forEach { (key, values) ->
            val (kind, category) = key
            val works = presentWorks(values, allBooks)
            pages += LibraryPage(
                "$kind/$category",
                "$kind/$category",
                "${works.size} 部作品",
                works,
            )
        }
    return pages
}

internal fun canonicalBook(books: List<Book>, selected: Book?): Book? =
    selected?.let { target -> books.firstOrNull { it.id == target.id } }

internal fun favoriteMarker(favorite: Boolean, partial: Boolean): String = when {
    favorite -> "★"
    partial -> "◐"
    else -> "☆"
}

internal fun libraryKey(item: LibraryItem) = when (item) {
    is LibraryItem.BookEntry -> "b:${item.book.id}"
    is LibraryItem.SeriesEntry -> "s:${item.name}:${item.books.firstOrNull()?.id}"
}

internal fun presentWorks(source: List<Book>, allBooks: List<Book>): List<LibraryItem> {
    val seenSeries = linkedSetOf<String>()
    return source.mapNotNull { book ->
        val key = seriesKey(book)
        if (key == null) LibraryItem.BookEntry(book)
        else if (seenSeries.add(key)) LibraryItem.SeriesEntry(book.series, listOf(book) + allBooks.filter { it.id != book.id && seriesKey(it) == key })
        else null
    }
}

private fun displayKind(book: Book) = if (book.shelfKind == "comic") "漫画" else "图书"
private fun seriesKey(book: Book) = if (book.shelfKind == "comic" && book.series.isNotBlank()) "${book.shelf}/${book.category}/${book.series}" else null
