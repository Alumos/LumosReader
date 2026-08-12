package xyz.alumos.lumosreader.reader.nativeview

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.os.Build
import android.text.Layout
import android.text.SpannableString
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.AlignmentSpan
import android.text.style.ForegroundColorSpan
import android.text.style.ImageSpan
import android.text.style.LeadingMarginSpan
import android.text.style.LineHeightSpan
import android.text.style.MetricAffectingSpan
import android.text.style.ReplacementSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import kotlin.math.roundToInt

class NativeTextPageView(context: Context) : View(context) {
    data class Style(
        val textSizeSp: Float,
        val lineSpacing: Float,
        val leftPaddingDp: Int,
        val rightPaddingDp: Int,
        val topPaddingDp: Int,
        val bottomPaddingDp: Int,
        val alignment: String,
        val letterSpacing: Float,
        val wordSpacing: Float,
        val paragraphSpacingDp: Float,
        val indentCharacters: Int,
        val textTypeface: Typeface?,
        val titleTypeface: Typeface?,
        val backgroundColor: Int,
        val textColor: Int,
    )

    private data class RenderedChapter(val text: CharSequence, val slices: List<NativeLayoutSlice>)
    private data class PositionedLayout(val value: StaticLayout, val top: Int, val lineCount: Int)

    private val paint = TextPaint(TextPaint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
    private var content = ""
    private var chapterTitle = ""
    private var richText: NativeRichText? = null
    private var richImages: Map<String, android.graphics.Bitmap> = emptyMap()
    private var layouts: List<PositionedLayout> = emptyList()
    private var contentHeight = 0
    private var starts = intArrayOf(0)
    private var contentLeft = 0
    private var contentRight = 0
    private var pageAnimation = "slide"
    var page = 0; private set
    val pageCount get() = starts.size
    var onPageChanged: ((Int, Int) -> Unit)? = null
    var onStartReached: (() -> Unit)? = null
    var onEndReached: (() -> Unit)? = null
    var onCenter: (() -> Unit)? = null

    private var style = Style(20f, 1.75f, 28, 28, 24, 24, "left", 0f, 1f, 0f, 0, null, null, Color.WHITE, Color.BLACK)

    init { setBackgroundColor(Color.WHITE); isHapticFeedbackEnabled = false }

    fun setText(value: String, fraction: Double = 0.0) {
        releaseRichImages()
        richText = null
        chapterTitle = ""
        content = value
        rebuild(fraction)
    }

    fun setChapter(title: String, value: String, fraction: Double = 0.0, animate: Boolean = false, direction: Int = 1) {
        releaseRichImages()
        richText = null
        val hadContent = content.isNotEmpty()
        chapterTitle = title.trim()
        val trimmed = value.trimStart()
        content = if (chapterTitle.isNotEmpty() && trimmed.startsWith(chapterTitle)) {
            trimmed.removePrefix(chapterTitle).trimStart('\r', '\n', ' ')
        } else value
        rebuild(fraction)
        if (animate && hadContent) animateCurrentPage(direction)
    }

    fun setChapter(
        title: String,
        value: NativeRichText,
        images: Map<String, android.graphics.Bitmap>,
        fraction: Double = 0.0,
        animate: Boolean = false,
        direction: Int = 1,
    ) {
        val hadContent = content.isNotEmpty()
        releaseRichImages()
        richText = value
        richImages = images
        chapterTitle = title.trim()
        content = value.plainText
        rebuild(fraction)
        if (animate && hadContent) animateCurrentPage(direction)
    }

    fun setRichImages(images: Map<String, android.graphics.Bitmap>) {
        if (richText == null) {
            images.values.distinct().forEach { if (!it.isRecycled) it.recycle() }
            return
        }
        releaseRichImages()
        richImages = images
        rebuild()
    }

    fun clearRichImages() = releaseRichImages()

    fun applyStyle(value: Style) {
        if (style == value) return
        style = value
        resetPageAnimation()
        setBackgroundColor(value.backgroundColor)
        paint.color = value.textColor
        rebuild()
    }

    fun setPageAnimation(value: String) {
        pageAnimation = when (value) {
            "none", "fade", "slide" -> value
            else -> "slide"
        }
        if (pageAnimation == "none") resetPageAnimation()
    }

    fun animateCurrentPage(direction: Int = 1) {
        resetPageAnimation()
        if (pageAnimation == "none" || width <= 0) {
            invalidate()
            return
        }
        if (pageAnimation == "fade") {
            alpha = 0f
            invalidate()
            animate().alpha(1f).setDuration(180L).start()
        } else {
            translationX = width * if (direction < 0) -.12f else .12f
            invalidate()
            animate().translationX(0f).setDuration(220L).start()
        }
    }

    fun previous(): Boolean {
        if (page <= 0) { onStartReached?.invoke(); return false }
        show(page - 1)
        return true
    }
    fun next(): Boolean {
        if (page + 1 !in starts.indices) { onEndReached?.invoke(); return false }
        show(page + 1)
        return true
    }
    fun seek(fraction: Double) = show(((pageCount - 1) * fraction.coerceIn(0.0, 1.0)).toInt())

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) =
        rebuild(if (pageCount <= 1) 0.0 else page.toDouble() / (pageCount - 1))

    private fun rebuild(fraction: Double = if (pageCount <= 1) 0.0 else page.toDouble() / (pageCount - 1)) {
        if (content.isEmpty() && chapterTitle.isEmpty() && richText?.blocks?.isNotEmpty() != true) {
            layouts = emptyList()
            contentHeight = 0
            starts = intArrayOf(0)
            page = 0
            invalidate()
            onPageChanged?.invoke(page, pageCount)
            return
        }
        if (width <= 0 || height <= 0) return
        val density = resources.displayMetrics.density
        val left = (style.leftPaddingDp * density).roundToInt().coerceAtLeast(0)
        val right = (style.rightPaddingDp * density).roundToInt().coerceAtLeast(0)
        contentLeft = left
        contentRight = right
        paint.textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, style.textSizeSp, resources.displayMetrics)
        // A blank selection means the platform default. Assign it explicitly
        // so a previous custom face cannot leak into a later rebuild.
        paint.typeface = style.textTypeface ?: Typeface.DEFAULT
        paint.color = style.textColor
        paint.letterSpacing = style.letterSpacing
        val plainIndent = effectivePlainIndent(style.indentCharacters, style.alignment)
        val body = content.lineSequence().joinToString("\n") { line ->
            val spaced = wordSpaced(line)
            if (plainIndent > 0 && spaced.isNotBlank()) "　".repeat(plainIndent) + spaced else spaced
        }
        val renderedText = if (chapterTitle.isBlank()) body else "$chapterTitle\n\n$body"
        val contentWidth = (width - contentLeft - contentRight).coerceAtLeast(1)
        val baseLineHeightPx = paint.fontMetricsInt.let { (it.descent - it.ascent).coerceAtLeast(1) }
        val rich = richText
        val rendered = rich?.let { buildRichText(it, contentWidth, baseLineHeightPx) } ?: run {
            val text = buildPlainText(renderedText, baseLineHeightPx)
            RenderedChapter(text, listOf(NativeLayoutSlice(0, text.length, style.alignment == "justify")))
        }
        // StaticLayout justification is global and ignores paragraph AlignmentSpan values.
        var layoutTop = 0
        layouts = rendered.slices.mapNotNull { slice ->
            val text = rendered.text.subSequence(slice.start, slice.end)
            if (text.isEmpty()) return@mapNotNull null
            val builder = StaticLayout.Builder.obtain(text, 0, text.length, paint, contentWidth)
                .setAlignment(layoutAlignment(style.alignment))
                .setLineSpacing(0f, 1f)
                .setIncludePad(false)
            applyJustification(builder, slice.justified)
            val value = builder.build()
            val lineCount = nativeVisibleLineCount(value.lineCount, text.last() == '\n')
            PositionedLayout(value, layoutTop, lineCount).also {
                layoutTop += value.getLineTop(lineCount)
            }
        }
        contentHeight = layoutTop
        val top = (style.topPaddingDp * density).roundToInt().coerceAtLeast(0)
        val bottom = (style.bottomPaddingDp * density).roundToInt().coerceAtLeast(0)
        val pageHeight = (height - top - bottom).coerceAtLeast(1)
        val lineTops = mutableListOf<Int>()
        val lineBottoms = mutableListOf<Int>()
        layouts.forEach { positioned ->
            repeat(positioned.lineCount) { line ->
                lineTops += positioned.top + positioned.value.getLineTop(line)
                lineBottoms += positioned.top + positioned.value.getLineBottom(line)
            }
        }
        starts = nativePageStarts(lineTops, lineBottoms, pageHeight).toIntArray()
        page = ((starts.size - 1) * fraction).toInt().coerceIn(starts.indices)
        invalidate()
        onPageChanged?.invoke(page, pageCount)
    }

    private fun wordSpaced(value: String): String =
        if (style.wordSpacing > 1f) value.replace(" ", " ".repeat(style.wordSpacing.toInt().coerceIn(1, 4))) else value

    private fun layoutAlignment(value: String): Layout.Alignment = when (value) {
        "center" -> Layout.Alignment.ALIGN_CENTER
        "right" -> Layout.Alignment.ALIGN_OPPOSITE
        else -> Layout.Alignment.ALIGN_NORMAL
    }

    private fun buildRichText(value: NativeRichText, contentWidth: Int, baseLineHeightPx: Int): RenderedChapter {
        val result = SpannableStringBuilder()
        val showTitle = chapterTitle.isNotBlank() && !value.plainText.trimStart().startsWith(chapterTitle)
        if (showTitle) {
            val start = result.length
            result.append(chapterTitle).append("\n\n")
            result.setSpan(TitleSpan(style.titleTypeface), start, start + chapterTitle.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            result.setSpan(
                AbsoluteLineHeightSpan(absoluteLineHeightPx(baseLineHeightPx, TITLE_FONT_SCALE, style.lineSpacing)),
                start,
                result.length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE or (1 shl Spanned.SPAN_PRIORITY_SHIFT),
            )
        }
        val prefixLength = result.length
        val blockLengths = ArrayList<Int>(value.blocks.size)
        value.blocks.forEachIndexed { index, block ->
            val blockStart = result.length
            block.inlines.forEach { inline ->
                when (inline) {
                    is NativeInline.Text -> {
                        val start = result.length
                        result.append(wordSpaced(inline.value))
                        applyInlineStyle(result, start, result.length, inline.style)
                    }
                    is NativeInline.Image -> {
                        val start = result.length
                        result.append('\uFFFC')
                        val bitmap = richImages[inline.entry]?.takeIf { !it.isRecycled }
                        val span = bitmap?.let { bitmapSpan(it, inline.widthFraction, contentWidth) } ?: MissingImageSpan()
                        result.setSpan(span, start, result.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                }
            }
            blockLengths += result.length - blockStart
            if (index < value.blocks.lastIndex) result.append('\n')
        }

        val ranges = nativeBlockRanges(prefixLength, blockLengths)
        value.blocks.forEachIndexed { index, block ->
            val range = ranges[index]
            val next = value.blocks.getOrNull(index + 1)
            val alignment = block.style.alignment ?: style.alignment
            val imageOnly = block.inlines.none { it is NativeInline.Text && it.value.isNotBlank() }
            applyBlockStyle(
                result,
                range.start,
                range.end,
                alignment,
                effectiveIndent(style.indentCharacters, block.style.indentEm, alignment, imageOnly),
                absoluteLineHeightPx(
                    baseLineHeightPx,
                    maxTextFontScale(block),
                    effectiveLineHeight(style.lineSpacing, block.style.lineHeight),
                ),
                block.isTitle,
            )

            if (next != null) {
                val previousBottomPx = (block.marginBottomEm * block.style.fontScale * paint.textSize).roundToInt()
                val nextTopPx = (next.marginTopEm * next.style.fontScale * paint.textSize).roundToInt()
                val userPx = (style.paragraphSpacingDp * resources.displayMetrics.density).roundToInt()
                val extra = effectiveParagraphSpacing(userPx, previousBottomPx, nextTopPx)
                if (extra > 0 && range.separator != null) {
                    result.setSpan(ParagraphSpacingSpan(extra), range.separator, range.separator + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
        }
        return RenderedChapter(
            result,
            nativeLayoutSlices(
                textLength = result.length,
                blockRanges = ranges,
                justifiedBlocks = value.blocks.map { (it.style.alignment ?: style.alignment) == "justify" },
                defaultJustified = style.alignment == "justify",
            ),
        )
    }

    private fun applyInlineStyle(result: SpannableStringBuilder, start: Int, end: Int, value: NativeTextStyle) {
        if (end <= start) return
        if (value.fontScale != 1f) result.setSpan(RelativeSizeSpan(value.fontScale), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        if (value.bold || value.italic) result.setSpan(StyleSpan(if (value.bold && value.italic) Typeface.BOLD_ITALIC else if (value.bold) Typeface.BOLD else Typeface.ITALIC), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        value.color?.let { result.setSpan(ForegroundColorSpan(it), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
    }

    private fun applyBlockStyle(
        result: SpannableStringBuilder,
        start: Int,
        end: Int,
        alignment: String,
        indentEm: Float,
        lineHeightPx: Int,
        isTitle: Boolean,
    ) {
        if (end <= start) return
        result.setSpan(AlignmentSpan.Standard(layoutAlignment(alignment)), start, end, Spanned.SPAN_PARAGRAPH)
        if (indentEm != 0f) {
            result.setSpan(
                LeadingMarginSpan.Standard((indentEm * paint.textSize).roundToInt(), 0),
                start,
                end,
                Spanned.SPAN_PARAGRAPH,
            )
        }
        result.setSpan(
            AbsoluteLineHeightSpan(lineHeightPx),
            start,
            end,
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE or (1 shl Spanned.SPAN_PRIORITY_SHIFT),
        )
        if (isTitle) {
            // Apply only the family. EPUB size, weight, alignment and spacing
            // remain controlled by the existing spans.
            result.setSpan(
                TitleTypefaceSpan(style.titleTypeface),
                start,
                end,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE or (1 shl Spanned.SPAN_PRIORITY_SHIFT),
            )
        }
    }

    private fun buildPlainText(value: String, baseLineHeightPx: Int): SpannableString = SpannableString(value).apply {
        val bodyStart = if (chapterTitle.isBlank()) 0 else (chapterTitle.length + 2).coerceAtMost(value.length)
        if (chapterTitle.isNotBlank()) {
            setSpan(TitleSpan(style.titleTypeface), 0, chapterTitle.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(
                AbsoluteLineHeightSpan(absoluteLineHeightPx(baseLineHeightPx, TITLE_FONT_SCALE, style.lineSpacing)),
                0,
                bodyStart,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE or (1 shl Spanned.SPAN_PRIORITY_SHIFT),
            )
        }
        if (bodyStart < value.length) {
            setSpan(
                AbsoluteLineHeightSpan(absoluteLineHeightPx(baseLineHeightPx, 1f, style.lineSpacing)),
                bodyStart,
                value.length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE or (1 shl Spanned.SPAN_PRIORITY_SHIFT),
            )
        }
        val extra = (style.paragraphSpacingDp * resources.displayMetrics.density).roundToInt()
        if (extra <= 0) return@apply
        var lineStart = 0
        while (lineStart < value.length) {
            val separator = value.indexOf('\n', lineStart)
            if (separator < 0) break
            val nextEnd = value.indexOf('\n', separator + 1).let { if (it < 0) value.length else it }
            if (value.substring(lineStart, separator).isNotBlank() &&
                value.substring(separator + 1, nextEnd).isNotBlank()
            ) {
                setSpan(ParagraphSpacingSpan(extra), separator, separator + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            lineStart = separator + 1
        }
    }

    private fun bitmapSpan(bitmap: android.graphics.Bitmap, widthFraction: Float, contentWidth: Int): ImageSpan {
        val drawable = BitmapDrawable(resources, bitmap)
        val width = (contentWidth * widthFraction.coerceIn(.05f, 1f)).roundToInt().coerceAtLeast(1)
        val height = (width * bitmap.height.toFloat() / bitmap.width.coerceAtLeast(1)).roundToInt().coerceAtLeast(1)
        drawable.setBounds(0, 0, width, height)
        return ImageSpan(drawable, ImageSpan.ALIGN_BASELINE)
    }

    private class AbsoluteLineHeightSpan(private val targetHeightPx: Int) : LineHeightSpan {
        override fun chooseHeight(
            text: CharSequence,
            start: Int,
            end: Int,
            spanstartv: Int,
            v: Int,
            fm: android.graphics.Paint.FontMetricsInt,
        ) {
            val replacements = (text as? Spanned)?.getSpans(start, end, ReplacementSpan::class.java).orEmpty()
            if (replacements.isNotEmpty()) return
            val (ascent, descent) = absoluteLineMetrics(fm.ascent, fm.descent, targetHeightPx)
            fm.ascent = ascent
            fm.descent = descent
        }
    }

    private class ParagraphSpacingSpan(private val extraPx: Int) : LineHeightSpan {
        override fun chooseHeight(text: CharSequence, start: Int, end: Int, spanstartv: Int, v: Int, fm: android.graphics.Paint.FontMetricsInt) {
            val separator = (text as? Spanned)?.getSpanStart(this) ?: return
            val extra = paragraphSpacingForLine(extraPx, separator, start, end)
            fm.descent += extra
            fm.bottom += extra
        }
    }

    private class MissingImageSpan : ReplacementSpan() {
        override fun getSize(paint: android.graphics.Paint, text: CharSequence, start: Int, end: Int, fm: android.graphics.Paint.FontMetricsInt?): Int = paint.textSize.roundToInt()
        override fun draw(canvas: Canvas, text: CharSequence, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: android.graphics.Paint) {
            val oldColor = paint.color
            paint.color = Color.LTGRAY
            canvas.drawRect(x, top.toFloat(), x + getSize(paint, text, start, end, null), bottom.toFloat(), paint)
            paint.color = oldColor
        }
    }

    @SuppressLint("WrongConstant", "NewApi")
    private fun applyJustification(builder: StaticLayout.Builder, enabled: Boolean) {
        if (Build.VERSION.SDK_INT >= 26 && enabled) {
            // Chinese prose normally has no spaces. INTER_WORD leaves the unused
            // fraction of a character at every line end, which looks like a wider
            // right margin even though both numeric paddings are identical.
            // Android 15 added the correct inter-character justification mode.
            val mode = if (Build.VERSION.SDK_INT >= 35) {
                Layout.JUSTIFICATION_MODE_INTER_CHARACTER
            } else {
                Layout.JUSTIFICATION_MODE_INTER_WORD
            }
            builder.setJustificationMode(mode)
        }
    }

    private class TitleSpan(private val face: Typeface?) : MetricAffectingSpan() {
        override fun updateDrawState(paint: TextPaint) = apply(paint)
        override fun updateMeasureState(paint: TextPaint) = apply(paint)
        private fun apply(paint: TextPaint) {
            paint.typeface = face ?: Typeface.DEFAULT_BOLD
            paint.textSize *= TITLE_FONT_SCALE
        }
    }

    private class TitleTypefaceSpan(private val face: Typeface?) : MetricAffectingSpan() {
        override fun updateDrawState(paint: TextPaint) = apply(paint)
        override fun updateMeasureState(paint: TextPaint) = apply(paint)
        private fun apply(paint: TextPaint) {
            val existingStyle = paint.typeface?.style ?: Typeface.NORMAL
            paint.typeface = Typeface.create(face ?: Typeface.DEFAULT, existingStyle)
        }
    }

    private fun show(target: Int) {
        if (target !in starts.indices || target == page) return
        val direction = target.compareTo(page)
        page = target
        onPageChanged?.invoke(page, pageCount)
        animateCurrentPage(direction)
    }

    private fun resetPageAnimation() {
        animate().cancel()
        translationX = 0f
        alpha = 1f
    }

    private fun releaseRichImages() {
        richImages.values.distinct().forEach { bitmap ->
            if (!bitmap.isRecycled) bitmap.recycle()
        }
        richImages = emptyMap()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (layouts.isEmpty()) return
        val density = resources.displayMetrics.density
        val pageTop = starts[page].toFloat()
        val pageBottom = starts.getOrNull(page + 1)?.toFloat() ?: contentHeight.toFloat()
        canvas.save()
        val top = (style.topPaddingDp * density).roundToInt().toFloat()
        val bottom = (style.bottomPaddingDp * density).roundToInt().toFloat()
        // Clip in device coordinates first, then translate the layout into that
        // exact viewport. This keeps the two horizontal margins truly symmetric.
        canvas.clipRect(contentLeft.toFloat(), top, (width - contentRight).toFloat(), height - bottom)
        canvas.translate(contentLeft.toFloat(), top - pageTop)
        canvas.clipRect(0f, pageTop, (width - contentLeft - contentRight).coerceAtLeast(1).toFloat(), pageBottom)
        layouts.forEach { positioned ->
            val layoutBottom = positioned.top + positioned.value.getLineTop(positioned.lineCount)
            if (positioned.top < pageBottom && layoutBottom > pageTop) {
                canvas.save()
                canvas.translate(0f, positioned.top.toFloat())
                canvas.clipRect(0f, 0f, positioned.value.width.toFloat(), (layoutBottom - positioned.top).toFloat())
                positioned.value.draw(canvas)
                canvas.restore()
            }
        }
        canvas.restore()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.action != MotionEvent.ACTION_UP) return true
        when {
            event.x < width * .3f -> previous()
            event.x > width * .7f -> next()
            else -> onCenter?.invoke()
        }
        performClick()
        return true
    }

    override fun performClick(): Boolean { super.performClick(); return true }

    override fun onDetachedFromWindow() {
        releaseRichImages()
        super.onDetachedFromWindow()
    }
}
