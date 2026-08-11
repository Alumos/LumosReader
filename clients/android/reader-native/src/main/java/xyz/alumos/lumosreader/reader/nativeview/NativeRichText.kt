package xyz.alumos.lumosreader.reader.nativeview

import kotlin.math.roundToInt

internal const val TITLE_FONT_SCALE = 1.22f

internal fun effectiveLineHeight(user: Float, author: Float?): Float =
    maxOf(user, author ?: user).coerceIn(.7f, 4f)

internal fun absoluteLineHeightPx(baseHeightPx: Int, fontScale: Float, multiplier: Float): Int =
    (baseHeightPx.coerceAtLeast(1) * fontScale.coerceIn(.4f, 4f) * multiplier.coerceIn(.7f, 4f))
        .roundToInt().coerceAtLeast(1)

internal fun absoluteLineMetrics(ascent: Int, descent: Int, targetHeightPx: Int): Pair<Int, Int> {
    val currentHeight = descent - ascent
    if (currentHeight <= 0) return ascent to descent
    val target = targetHeightPx.coerceAtLeast(1)
    val adjustedDescent = (descent * target.toFloat() / currentHeight).roundToInt()
    return adjustedDescent - target to adjustedDescent
}

internal fun effectiveParagraphSpacing(userPx: Int, previousBottomPx: Int, nextTopPx: Int): Int =
    maxOf(userPx, previousBottomPx, nextTopPx).coerceAtLeast(0)

internal fun effectiveIndent(userCharacters: Int, authorEm: Float?, alignment: String, imageOnly: Boolean): Float =
    authorEm ?: if (!imageOnly && (alignment == "left" || alignment == "justify")) userCharacters.coerceIn(0, 8).toFloat() else 0f

internal fun paragraphSpacingForLine(extraPx: Int, separator: Int, start: Int, end: Int): Int =
    if (separator in start until end) extraPx else 0

internal data class NativeBlockRange(val start: Int, val end: Int, val separator: Int?)

internal fun nativeBlockRanges(prefixLength: Int, blockLengths: List<Int>): List<NativeBlockRange> {
    var cursor = prefixLength.coerceAtLeast(0)
    return blockLengths.mapIndexed { index, length ->
        val start = cursor
        cursor += length.coerceAtLeast(0)
        val separator = cursor.takeIf { index < blockLengths.lastIndex }
        if (separator != null) cursor++
        NativeBlockRange(start, cursor, separator)
    }
}

internal fun effectivePlainIndent(userCharacters: Int, alignment: String): Int =
    effectiveIndent(userCharacters, null, alignment, false).toInt()

data class NativeTextStyle(
    val fontScale: Float = 1f,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val color: Int? = null,
    val alignment: String? = null,
    val indentEm: Float? = null,
    val lineHeight: Float? = null,
)

sealed interface NativeInline {
    data class Text(val value: String, val style: NativeTextStyle = NativeTextStyle()) : NativeInline
    data class Image(val entry: String, val widthFraction: Float = 1f) : NativeInline
}

data class NativeBlock(
    val inlines: List<NativeInline>,
    val style: NativeTextStyle = NativeTextStyle(),
    val marginTopEm: Float = 0f,
    val marginBottomEm: Float = 0f,
)

internal fun maxTextFontScale(block: NativeBlock): Float =
    block.inlines.filterIsInstance<NativeInline.Text>().maxOfOrNull { it.style.fontScale } ?: block.style.fontScale

data class NativeRichText(val blocks: List<NativeBlock>) {
    val imageEntries: List<String>
        get() = blocks.flatMap { block -> block.inlines }
            .filterIsInstance<NativeInline.Image>()
            .map(NativeInline.Image::entry)
            .distinct()

    val plainText: String
        get() = blocks.joinToString("\n\n") { block ->
            block.inlines.filterIsInstance<NativeInline.Text>().joinToString("") { it.value }
        }.trim()
}
