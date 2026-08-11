package xyz.alumos.lumosreader.reader.nativeview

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
