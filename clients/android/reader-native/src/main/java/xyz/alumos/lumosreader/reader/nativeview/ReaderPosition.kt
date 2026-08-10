package xyz.alumos.lumosreader.reader.nativeview

data class ChapterPosition(val chapter: Int, val fraction: Double)

fun restoreChapterPosition(locator: String, progress: Double, chapterCount: Int): ChapterPosition {
    require(chapterCount > 0)
    val parts = locator.trim().split(':', limit = 2)
    val chapter = parts.getOrNull(0)?.toIntOrNull()
    val fraction = parts.getOrNull(1)?.toDoubleOrNull()
    if (chapter != null && fraction != null && chapter in 0 until chapterCount && fraction.isFinite()) {
        return ChapterPosition(chapter, fraction.coerceIn(0.0, 1.0))
    }
    val bounded = progress.coerceIn(0.0, 1.0)
    if (bounded >= 1.0) return ChapterPosition(chapterCount - 1, 1.0)
    val exact = bounded * chapterCount
    val index = exact.toInt().coerceIn(0, chapterCount - 1)
    return ChapterPosition(index, (exact - index).coerceIn(0.0, 1.0))
}

fun restorePagePosition(locator: String, progress: Double, pageCount: Int): Int? {
    if (pageCount <= 0) return null
    val explicit = locator.trim().toIntOrNull()
    return explicit?.takeIf { it in 0 until pageCount }
        ?: ((pageCount - 1) * progress.coerceIn(0.0, 1.0)).toInt().coerceIn(0, pageCount - 1)
}

fun seekChapterPosition(progress: Double, chapterCount: Int) =
    restoreChapterPosition("", progress, chapterCount)

fun seekPagePosition(progress: Double, pageCount: Int) =
    restorePagePosition("", progress, pageCount)

fun pageProgress(target: Int, pageCount: Int): Double =
    if (pageCount <= 1) 1.0 else target.coerceIn(0, pageCount - 1).toDouble() / (pageCount - 1)
