# Android EPUB Layout and Cache Filename Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Restore correct Android EPUB typography for both styled and plain books, and publish full-book caches under their source filenames without losing collision-safe internal caching.

**Architecture:** Keep the existing DOM/CSS subset, `NativeRichText`, `SpannableStringBuilder`, `StaticLayout`, `ReaderCache`, and MediaStore flow. Extend the pure rich-text model just enough to distinguish unspecified indentation and preserve block margins; calculate effective spacing once in testable pure functions; keep ID/hash names private while mapping public cache rows to sanitized source filenames.

**Tech Stack:** Kotlin/JVM 17, Android API 23–36, Android `StaticLayout`/spans, MediaStore Downloads, SharedPreferences, JUnit 4, Gradle 9.6.1.

## Global Constraints

- Android only; do not change the server API, Web reader, Rust/UniFFI `Book`, or format routing.
- Add no dependency, database table, WebView, Foliate integration, or general CSS engine.
- Preserve private cache, EPUB index, and Range-block ID/version hash names.
- Author CSS explicitly specified on a block wins; otherwise use the reader setting.
- Run Gradle with JBR 21, the installed Android SDK, `--no-daemon`, and `--max-workers=1`.
- Do not commit EPUBs, screenshots, APKs, logs, generated bindings, build outputs, or device data.

---

### Task 1: Preserve the block CSS values the renderer needs

**Files:**
- Modify: `clients/android/reader-native/src/main/java/xyz/alumos/lumosreader/reader/nativeview/NativeRichText.kt`
- Modify: `clients/android/reader-native/src/main/java/xyz/alumos/lumosreader/reader/nativeview/LocalBookParser.kt:419`
- Modify: `clients/android/reader-native/src/main/java/xyz/alumos/lumosreader/reader/nativeview/NativeTextPageView.kt:268`
- Test: `clients/android/reader-native/src/test/java/xyz/alumos/lumosreader/reader/nativeview/LocalBookParserTest.kt:45`

**Interfaces:**
- `NativeTextStyle.indentEm: Float?` uses `null` for “not specified” and `0f` for explicit `text-indent: 0`.
- `NativeBlock.marginTopEm` and `marginBottomEm` store non-inherited margins relative to that block’s rendered font size.
- `parseLineHeight(value, fontScale)` returns a multiplier relative to the element’s current font size.
- `parseBlockMargins(declarations, fontScale)` returns top/bottom element-em values from longhand or CSS shorthand.

- [ ] **Step 1: Extend the EPUB fixture with failing indentation, line-height, margin, and no-CSS assertions**

In `keepsMixedImageAndTextChapterOnTextPath`, replace the fixture CSS with:

```kotlin
entry("OPS/Styles/style.css", """
    body { line-height: 130%; text-align: justify; }
    .imgh img { width: 100%; }
    p { font-size: 2em !important; text-indent: 2em; line-height: 130%; }
    p.no-indent { text-indent: 0; }
    p.normal-height { line-height: normal; }
    h1.part-title { text-align: center; font-size: 1.3em; line-height: 200%; margin: 1em 0 1.5em; }
    span.szbig { font-size: 1.5em; }
""".trimIndent())
```

Add `<p class="no-indent">不缩进</p><p class="normal-height">正常行高</p>` before the heading and assert:

```kotlin
val prose = rich.blocks.first { block ->
    block.inlines.filterIsInstance<NativeInline.Text>().any { it.value.contains("所有人都会死") }
}
val noIndent = rich.blocks.first { block ->
    block.inlines.filterIsInstance<NativeInline.Text>().any { it.value.contains("不缩进") }
}
val normalHeight = rich.blocks.first { block ->
    block.inlines.filterIsInstance<NativeInline.Text>().any { it.value.contains("正常行高") }
}
val title = rich.blocks.first { it.style.alignment == "center" }
assertEquals(4f, prose.style.indentEm!!, .001f) // 2em at a 2em font = 4 base em
assertEquals(1.3f, prose.style.lineHeight!!, .001f)
assertEquals(0f, noIndent.style.indentEm!!, .001f)
assertEquals(null, normalHeight.style.lineHeight)
assertEquals(2f, title.style.lineHeight!!, .001f)
assertEquals(1f, title.marginTopEm, .001f)
assertEquals(1.5f, title.marginBottomEm, .001f)
```

In `parsesEpubSpineAndRelativePaths`, add:

```kotlin
val plainParagraph = requireNotNull(parsed.chapterAt(0).richText).blocks.first { block ->
    block.inlines.filterIsInstance<NativeInline.Text>().any { it.value.contains("你好&世界") }
}
assertEquals(null, plainParagraph.style.indentEm)
assertEquals(null, plainParagraph.style.alignment)
assertEquals(null, plainParagraph.style.lineHeight)
assertEquals(0f, plainParagraph.marginTopEm, .001f)
assertEquals(0f, plainParagraph.marginBottomEm, .001f)
```

- [ ] **Step 2: Run the focused tests and verify RED**

```powershell
$env:JAVA_HOME='C:\Users\Administrator\.jdks\jbr-21.0.11'
$env:ANDROID_HOME='C:\Users\Administrator\AppData\Local\Android\Sdk'
Push-Location clients/android
.\gradlew.bat --no-daemon --max-workers=1 :reader-native:testDebugUnitTest --tests "xyz.alumos.lumosreader.reader.nativeview.LocalBookParserTest.keepsMixedImageAndTextChapterOnTextPath" --tests "xyz.alumos.lumosreader.reader.nativeview.LocalBookParserTest.parsesEpubSpineAndRelativePaths"
Pop-Location
```

Expected: FAIL because margins are absent and an unspecified indent is currently `0f`.

- [ ] **Step 3: Make the minimal rich model change**

Change `NativeRichText.kt` to:

```kotlin
data class NativeTextStyle(
    val fontScale: Float = 1f,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val color: Int? = null,
    val alignment: String? = null,
    val indentEm: Float? = null,
    val lineHeight: Float? = null,
)

data class NativeBlock(
    val inlines: List<NativeInline>,
    val style: NativeTextStyle = NativeTextStyle(),
    val marginTopEm: Float = 0f,
    val marginBottomEm: Float = 0f,
)
```

No caller receives a default indent merely because the rich model exists.

Keep the existing renderer compiling until Task 2 adds user fallback by changing its current direct comparison to a nullable author-only application:

```kotlin
value.indentEm?.takeIf { it != 0f }?.let { indent ->
    result.setSpan(
        LeadingMarginSpan.Standard((indent * paint.textSize).roundToInt(), 0),
        start,
        end,
        Spanned.SPAN_PARAGRAPH,
    )
}
```

- [ ] **Step 4: Parse computed indentation, line height, and block margins**

In `resolveTextStyle`, calculate `scale` first. Preserve inheritance for an absent/invalid declaration but let explicit `normal` reset an inherited author line height:

```kotlin
indentEm = declarations["text-indent"]?.let { parseIndentBaseEm(it, scale) } ?: inherited.indentEm,
lineHeight = when (val value = declarations["line-height"]) {
    null -> inherited.lineHeight
    else -> if (value.substringBefore('!').trim().equals("normal", true)) null
        else parseLineHeight(value, scale) ?: inherited.lineHeight
},
```

Implement the converters:

```kotlin
private fun parseIndentBaseEm(value: String, fontScale: Float): Float? {
    val raw = value.substringBefore('!').trim().lowercase()
    return when {
        raw.endsWith("rem") -> raw.removeSuffix("rem").toFloatOrNull()
        raw.endsWith("em") -> raw.removeSuffix("em").toFloatOrNull()?.times(fontScale)
        raw.endsWith("px") -> raw.removeSuffix("px").toFloatOrNull()?.div(16f)
        raw == "0" -> 0f
        else -> null
    }?.coerceIn(-8f, 8f)
}

private fun parseLineHeight(value: String, fontScale: Float): Float? {
    val raw = value.substringBefore('!').trim().lowercase()
    return when {
        raw == "normal" -> null
        raw.endsWith("rem") -> raw.removeSuffix("rem").toFloatOrNull()?.div(fontScale)
        raw.endsWith("em") -> raw.removeSuffix("em").toFloatOrNull()
        raw.endsWith("px") -> raw.removeSuffix("px").toFloatOrNull()?.div(16f * fontScale)
        raw.endsWith("%") -> raw.removeSuffix("%").toFloatOrNull()?.div(100f)
        else -> raw.toFloatOrNull()
    }?.coerceIn(.7f, 4f)
}
```

Parse non-inherited block margins from `margin-top`, `margin-bottom`, or the 1/2/3/4-value `margin` shorthand:

```kotlin
private fun parseBlockMargins(declarations: Map<String, String>, fontScale: Float): Pair<Float, Float> {
    val shorthand = declarations["margin"]?.substringBefore('!')?.trim()?.split(Regex("\\s+"))
        ?.filter(String::isNotEmpty).orEmpty()
    val shorthandTop = shorthand.getOrNull(0)
    val shorthandBottom = when (shorthand.size) {
        1, 2 -> shorthand.getOrNull(0)
        3, 4 -> shorthand.getOrNull(2)
        else -> null
    }
    return parseMarginEm(declarations["margin-top"] ?: shorthandTop, fontScale) to
        parseMarginEm(declarations["margin-bottom"] ?: shorthandBottom, fontScale)
}

private fun parseMarginEm(value: String?, fontScale: Float): Float {
    val raw = value?.substringBefore('!')?.trim()?.lowercase().orEmpty()
    return when {
        raw.endsWith("rem") -> raw.removeSuffix("rem").toFloatOrNull()?.div(fontScale)
        raw.endsWith("em") -> raw.removeSuffix("em").toFloatOrNull()
        raw.endsWith("px") -> raw.removeSuffix("px").toFloatOrNull()?.div(16f * fontScale)
        raw == "0" || raw == "auto" -> 0f
        else -> null
    }?.coerceIn(0f, 8f) ?: 0f
}
```

In `renderBlock`, create inline blocks first, then apply the current element’s outer margins only to the first and last emitted block:

```kotlin
val (marginTop, marginBottom) = parseBlockMargins(declarations, blockStyle.fontScale)
if (blocks.isNotEmpty()) {
    blocks[0] = blocks[0].copy(marginTopEm = maxOf(blocks[0].marginTopEm, marginTop))
    val last = blocks.lastIndex
    blocks[last] = blocks[last].copy(marginBottomEm = maxOf(blocks[last].marginBottomEm, marginBottom))
}
```

- [ ] **Step 5: Run parser tests and verify GREEN**

```powershell
$env:JAVA_HOME='C:\Users\Administrator\.jdks\jbr-21.0.11'
$env:ANDROID_HOME='C:\Users\Administrator\AppData\Local\Android\Sdk'
Push-Location clients/android
.\gradlew.bat --no-daemon --max-workers=1 :reader-native:testDebugUnitTest --tests "xyz.alumos.lumosreader.reader.nativeview.LocalBookParserTest"
Pop-Location
```

Expected: all parser tests pass, including image-only, mixed-image, large-NCX, special-size, explicit-zero-indent, and no-CSS cases.

- [ ] **Step 6: Commit the parser checkpoint**

```powershell
git add clients/android/reader-native/src/main/java/xyz/alumos/lumosreader/reader/nativeview/NativeRichText.kt clients/android/reader-native/src/main/java/xyz/alumos/lumosreader/reader/nativeview/LocalBookParser.kt clients/android/reader-native/src/main/java/xyz/alumos/lumosreader/reader/nativeview/NativeTextPageView.kt clients/android/reader-native/src/test/java/xyz/alumos/lumosreader/reader/nativeview/LocalBookParserTest.kt
git -c user.name=Alumos -c user.email=1281610535@qq.com commit -m "fix(android): preserve epub block typography"
```

### Task 2: Apply user and author spacing exactly once

**Files:**
- Modify: `clients/android/reader-native/src/main/java/xyz/alumos/lumosreader/reader/nativeview/NativeRichText.kt`
- Modify: `clients/android/reader-native/src/main/java/xyz/alumos/lumosreader/reader/nativeview/NativeTextPageView.kt:170`
- Create: `clients/android/reader-native/src/test/java/xyz/alumos/lumosreader/reader/nativeview/NativeRichTextTest.kt`

**Interfaces:**
- `effectiveLineHeight(user, author)` returns the larger legal multiplier; it never multiplies the inputs.
- `effectiveParagraphSpacing(userPx, previousBottomPx, nextTopPx)` collapses the three values with `max`.
- `effectiveIndent(userCharacters, authorEm, alignment, imageOnly)` preserves explicit zero and applies user indentation only to left/justified text blocks.
- `ParagraphSpacingSpan(extraPx)` adds descent only at the block separator.

- [ ] **Step 1: Write the failing pure layout-policy test**

Create `NativeRichTextTest.kt`:

```kotlin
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
}
```

- [ ] **Step 2: Run the new test and verify RED**

```powershell
$env:JAVA_HOME='C:\Users\Administrator\.jdks\jbr-21.0.11'
$env:ANDROID_HOME='C:\Users\Administrator\AppData\Local\Android\Sdk'
Push-Location clients/android
.\gradlew.bat --no-daemon --max-workers=1 :reader-native:testDebugUnitTest --tests "xyz.alumos.lumosreader.reader.nativeview.NativeRichTextTest"
Pop-Location
```

Expected: FAIL to compile because the policy functions do not exist.

- [ ] **Step 3: Add the three pure policy functions**

Add to `NativeRichText.kt`:

```kotlin
internal fun effectiveLineHeight(user: Float, author: Float?): Float =
    maxOf(user, author ?: user).coerceIn(.7f, 4f)

internal fun effectiveParagraphSpacing(userPx: Int, previousBottomPx: Int, nextTopPx: Int): Int =
    maxOf(userPx, previousBottomPx, nextTopPx).coerceAtLeast(0)

internal fun effectiveIndent(userCharacters: Int, authorEm: Float?, alignment: String, imageOnly: Boolean): Float =
    authorEm ?: if (!imageOnly && (alignment == "left" || alignment == "justify")) userCharacters.coerceIn(0, 8).toFloat() else 0f
```

Run the focused test again:

```powershell
$env:JAVA_HOME='C:\Users\Administrator\.jdks\jbr-21.0.11'
$env:ANDROID_HOME='C:\Users\Administrator\AppData\Local\Android\Sdk'
Push-Location clients/android
.\gradlew.bat --no-daemon --max-workers=1 :reader-native:testDebugUnitTest --tests "xyz.alumos.lumosreader.reader.nativeview.NativeRichTextTest"
Pop-Location
```

Expected: PASS.

- [ ] **Step 4: Render rich blocks using one effective line height**

In `NativeTextPageView.rebuild`, reuse one word-spacing helper for both paths and stop passing paragraph spacing to every line:

```kotlin
private fun wordSpaced(value: String): String =
    if (style.wordSpacing > 1f) value.replace(" ", " ".repeat(style.wordSpacing.toInt().coerceIn(1, 4))) else value

private fun layoutAlignment(value: String): Layout.Alignment = when (value) {
    "center" -> Layout.Alignment.ALIGN_CENTER
    "right" -> Layout.Alignment.ALIGN_OPPOSITE
    else -> Layout.Alignment.ALIGN_NORMAL
}

// Inside rebuild:
val body = content.lineSequence().joinToString("\n") { line ->
    val spaced = wordSpaced(line)
    if (style.indentCharacters > 0 && spaced.isNotBlank()) {
        "　".repeat(style.indentCharacters.coerceIn(0, 8)) + spaced
    } else spaced
}
val renderedText = if (chapterTitle.isBlank()) body else "$chapterTitle\n\n$body"
val contentWidth = (width - contentLeft - contentRight).coerceAtLeast(1)
val rich = richText
val rendered: CharSequence = rich?.let { buildRichText(it, contentWidth) } ?: buildPlainText(renderedText)
val builder = StaticLayout.Builder.obtain(rendered, 0, rendered.length, paint, contentWidth)
    .setAlignment(layoutAlignment(style.alignment))
    .setLineSpacing(0f, 1f)
    .setIncludePad(false)
```

Replace `buildRichText` and `applyBlockStyle` with the block-aware version below. Apply the line-height span at higher span priority so it runs before the separator-only paragraph span and cannot multiply paragraph spacing:

```kotlin
private fun buildRichText(value: NativeRichText, contentWidth: Int): SpannableStringBuilder {
    val result = SpannableStringBuilder()
    val showTitle = chapterTitle.isNotBlank() && !value.plainText.trimStart().startsWith(chapterTitle)
    if (showTitle) {
        val start = result.length
        result.append(chapterTitle).append("\n\n")
        result.setSpan(TitleSpan(style.titleTypeface), start, start + chapterTitle.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        result.setSpan(
            RelativeLineHeightSpan(style.lineSpacing),
            start,
            result.length,
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE or (1 shl Spanned.SPAN_PRIORITY_SHIFT),
        )
    }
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

        val next = value.blocks.getOrNull(index + 1)
        val separator = result.length
        if (next != null) result.append('\n')
        val alignment = block.style.alignment ?: style.alignment
        val imageOnly = block.inlines.none { it is NativeInline.Text && it.value.isNotBlank() }
        applyBlockStyle(
            result,
            blockStart,
            result.length,
            alignment,
            effectiveIndent(style.indentCharacters, block.style.indentEm, alignment, imageOnly),
            effectiveLineHeight(style.lineSpacing, block.style.lineHeight),
        )

        if (next != null) {
            val previousBottomPx = (block.marginBottomEm * block.style.fontScale * paint.textSize).roundToInt()
            val nextTopPx = (next.marginTopEm * next.style.fontScale * paint.textSize).roundToInt()
            val userPx = (style.paragraphSpacingDp * resources.displayMetrics.density).roundToInt()
            val extra = effectiveParagraphSpacing(userPx, previousBottomPx, nextTopPx)
            if (extra > 0) {
                result.setSpan(ParagraphSpacingSpan(extra), separator, separator + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
    }
    return result
}

private fun applyBlockStyle(
    result: SpannableStringBuilder,
    start: Int,
    end: Int,
    alignment: String,
    indentEm: Float,
    lineHeight: Float,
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
        RelativeLineHeightSpan(lineHeight),
        start,
        end,
        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE or (1 shl Spanned.SPAN_PRIORITY_SHIFT),
    )
}
```

Update `RelativeLineHeightSpan.chooseHeight` to skip only its line-height scaling when the current line contains a `ReplacementSpan`; the separator span can still add the intended paragraph gap beneath an image block:

```kotlin
private class RelativeLineHeightSpan(private val multiplier: Float) : LineHeightSpan {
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
        val current = fm.descent - fm.ascent
        val target = (current * multiplier.coerceIn(.7f, 4f)).roundToInt()
        val extra = target - current
        fm.descent += extra / 2
        fm.bottom += extra / 2
        fm.ascent -= extra - extra / 2
        fm.top -= extra - extra / 2
    }
}
```

- [ ] **Step 5: Put paragraph spacing only on block separators**

Keep `ParagraphSpacingSpan` deliberately small; it affects only the separator selected in Step 4:

```kotlin
private class ParagraphSpacingSpan(private val extraPx: Int) : LineHeightSpan {
    override fun chooseHeight(text: CharSequence, start: Int, end: Int, spanstartv: Int, v: Int, fm: android.graphics.Paint.FontMetricsInt) {
        fm.descent += extraPx
        fm.bottom += extraPx
    }
}
```

Build the plain `SpannableString` with the existing title span and mark only newlines between two nonblank lines:

```kotlin
private fun buildPlainText(value: String): SpannableString = SpannableString(value).apply {
    if (chapterTitle.isNotBlank()) {
        setSpan(TitleSpan(style.titleTypeface), 0, chapterTitle.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
    setSpan(
        RelativeLineHeightSpan(style.lineSpacing),
        0,
        value.length,
        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE or (1 shl Spanned.SPAN_PRIORITY_SHIFT),
    )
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
```

Leave `applyJustification` in place; the resolved `AlignmentSpan` keeps centered/right-aligned author blocks out of the body alignment while unspecified blocks use the reader setting.

- [ ] **Step 6: Run all reader-native tests and compile the app**

```powershell
$env:JAVA_HOME='C:\Users\Administrator\.jdks\jbr-21.0.11'
$env:ANDROID_HOME='C:\Users\Administrator\AppData\Local\Android\Sdk'
Push-Location clients/android
.\gradlew.bat --no-daemon --max-workers=1 :reader-native:testDebugUnitTest :app:compileDebugKotlin
Pop-Location
```

Expected: all tests pass and nullable indentation has no compiler errors in the app or renderer.

- [ ] **Step 7: Commit the renderer checkpoint**

```powershell
git add clients/android/reader-native/src/main/java/xyz/alumos/lumosreader/reader/nativeview/NativeRichText.kt clients/android/reader-native/src/main/java/xyz/alumos/lumosreader/reader/nativeview/NativeTextPageView.kt clients/android/reader-native/src/test/java/xyz/alumos/lumosreader/reader/nativeview/NativeRichTextTest.kt
git -c user.name=Alumos -c user.email=1281610535@qq.com commit -m "fix(android): normalize epub paragraph layout"
```

### Task 3: Publish public caches under safe source filenames

**Files:**
- Modify: `clients/android/app/src/main/java/xyz/alumos/lumosreader/AppStorage.kt:167`
- Test: `clients/android/app/src/test/java/xyz/alumos/lumosreader/CacheModelTest.kt`

**Interfaces:**
- `sourceCacheName(fileName, bookId, format, version)` returns the normalized source basename or the existing hash fallback.
- `conflictingCacheName(name, bookId)` inserts a deterministic short ID before the extension.
- SharedPreferences keys `public_cache_name:<cacheKey>` and `public_cache_uri:<cacheKey>` identify one public object without changing its visible filename.
- `publicNameOwnedByOther(book, name)` prevents a same-size, same-name book from adopting or deleting another mapped cache.
- `availablePublicName(fileName, bookId, format, version, occupied)` returns source name, then short-ID conflict name, then the existing hash fallback.
- `publicMediaUris(name, expectedSize, requireComplete, includePending)` queries one explicit visible name.
- `validPublicMediaUri(uri, expectedSize, requireComplete)` validates a saved URI before reuse.
- `resolvePublicMediaUri(book, requireComplete)` performs mapped, legacy-hash, source-name, and conflict-name lookup/migration in that order.
- `resolvePublicLegacyFile(book, requireComplete)` applies the same rules on Android 9 and below.

- [ ] **Step 1: Write failing source-name and collision tests**

Replace the three hash-only expectations in `CacheModelTest` only where public display names are concerned; retain the existing `publicCacheName` tests because private cache naming must not change. Add:

```kotlin
@Test fun sourceCacheNamePreservesChineseSourceFilename() {
    assertEquals(
        "诡秘之主 - 爱潜水的乌贼.epub",
        sourceCacheName("诡秘之主 - 爱潜水的乌贼.epub", "abc123", "EPUB", "v1"),
    )
}

@Test fun sourceCacheNameRemovesPathsAndUnsafeCharacters() {
    assertEquals("书_名.epub", sourceCacheName("../目录/书?名.epub", "abc123", "epub", "v1"))
}

@Test fun sourceCacheNameFallsBackForWrongExtension() {
    assertEquals(
        publicCacheName("abc123", "epub", "v1"),
        sourceCacheName("book.pdf", "abc123", "epub", "v1"),
    )
    assertEquals(
        publicCacheName("abc123", "epub", "v1"),
        sourceCacheName("", "abc123", "epub", "v1"),
    )
}

@Test fun conflictingCacheNameAddsShortBookIdBeforeExtension() {
    assertEquals("同名-ab12cd34.epub", conflictingCacheName("同名.epub", "ab12cd34ef56"))
    assertEquals(
        "同名-ab12cd34.epub",
        availablePublicName("同名.epub", "ab12cd34ef56", "epub", "v1") { it == "同名.epub" },
    )
}
```

- [ ] **Step 2: Run cache tests and verify RED**

```powershell
$env:JAVA_HOME='C:\Users\Administrator\.jdks\jbr-21.0.11'
$env:ANDROID_HOME='C:\Users\Administrator\AppData\Local\Android\Sdk'
Push-Location clients/android
.\gradlew.bat --no-daemon --max-workers=1 :app:testDebugUnitTest --tests "xyz.alumos.lumosreader.CacheModelTest"
Pop-Location
```

Expected: FAIL to compile because the new name functions do not exist.

- [ ] **Step 3: Implement source and conflict names without changing private names**

Add beside `publicCacheName`:

```kotlin
private val INVALID_BOOK_CACHE_NAME = Regex("[\\u0000-\\u001f<>:\"/\\\\|?*]")

internal fun sourceCacheName(fileName: String, bookId: String, format: String, version: String = ""): String {
    val extension = safeCacheFormat(format)
    val base = Normalizer.normalize(
        fileName.replace('\\', '/').substringAfterLast('/').trim(),
        Normalizer.Form.NFC,
    ).replace(INVALID_BOOK_CACHE_NAME, "_").trim(' ', '.')
    return base.takeIf { it.isNotEmpty() && it.substringAfterLast('.', "").equals(extension, true) }
        ?: publicCacheName(bookId, format, version)
}

internal fun conflictingCacheName(name: String, bookId: String): String {
    val suffix = bookId.filter(Char::isLetterOrDigit).take(8).ifBlank { "book" }
    val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
    return name.substring(0, dot) + "-$suffix" + name.substring(dot)
}

internal fun availablePublicName(
    fileName: String,
    bookId: String,
    format: String,
    version: String = "",
    occupied: (String) -> Boolean,
): String {
    val source = sourceCacheName(fileName, bookId, format, version)
    if (!occupied(source)) return source
    val conflict = conflictingCacheName(source, bookId)
    return if (!occupied(conflict)) conflict else publicCacheName(bookId, format, version)
}
```

Run the focused cache test again:

```powershell
$env:JAVA_HOME='C:\Users\Administrator\.jdks\jbr-21.0.11'
$env:ANDROID_HOME='C:\Users\Administrator\AppData\Local\Android\Sdk'
Push-Location clients/android
.\gradlew.bat --no-daemon --max-workers=1 :app:testDebugUnitTest --tests "xyz.alumos.lumosreader.CacheModelTest"
Pop-Location
```

Expected: PASS.

- [ ] **Step 4: Add stable public name/URI mapping and validated lookup**

Inside `ReaderCache`, add exact key helpers and one shared three-candidate selector. The final hash fallback is reached only if both the source and short-ID names are occupied, so publishing never overwrites an unrelated cache:

```kotlin
private fun publicMapKey(book: Book) = cacheKey(book.id, book.modified)
private fun publicNameKey(book: Book) = "public_cache_name:${publicMapKey(book)}"
private fun publicUriKey(book: Book) = "public_cache_uri:${publicMapKey(book)}"
private fun mappedPublicName(book: Book) = prefs.getString(publicNameKey(book), null)
private fun mappedPublicUri(book: Book) = prefs.getString(publicUriKey(book), null)?.let(Uri::parse)
private fun publicNameOwnedByOther(book: Book, name: String): Boolean = prefs.all.any { (key, value) ->
    key.startsWith("public_cache_name:") && key != publicNameKey(book) && value == name
}
private fun rememberPublic(book: Book, name: String, uri: Uri? = null) {
    prefs.edit().putString(publicNameKey(book), name).apply {
        if (uri == null) remove(publicUriKey(book)) else putString(publicUriKey(book), uri.toString())
    }.apply()
}
private fun forgetPublic(book: Book) = prefs.edit().remove(publicNameKey(book)).remove(publicUriKey(book)).apply()

private fun availablePublicName(book: Book, occupied: (String) -> Boolean): String {
    return availablePublicName(book.fileName, book.id, book.format, book.modified) { name ->
        publicNameOwnedByOther(book, name) || occupied(name)
    }
}
```

Refactor the MediaStore query so it accepts an explicit display name:

```kotlin
private fun publicMediaUris(
    name: String,
    expectedSize: Long,
    requireComplete: Boolean,
    includePending: Boolean = false,
): List<Uri> = runCatching {
    context.contentResolver.query(
        DOWNLOADS_URI,
        arrayOf(MEDIA_ID, MEDIA_SIZE, MEDIA_IS_PENDING),
        "$MEDIA_RELATIVE_PATH = ? AND $MEDIA_DISPLAY_NAME = ?",
        arrayOf(BOOK_CACHE_RELATIVE_PATH, name),
        "$MEDIA_ID DESC",
    )?.use { cursor ->
        buildList {
            while (cursor.moveToNext()) {
                if (!includePending && !cursor.isNull(2) && cursor.getInt(2) != 0) continue
                if (!requireComplete || expectedSize <= 0L || cursor.getLong(1) == expectedSize) {
                    add(ContentUris.withAppendedId(DOWNLOADS_URI, cursor.getLong(0)))
                }
            }
        }
    }.orEmpty()
}.getOrDefault(emptyList())

private fun validPublicMediaUri(uri: Uri, expectedSize: Long, requireComplete: Boolean): Boolean = runCatching {
    context.contentResolver.query(uri, arrayOf(MEDIA_SIZE, MEDIA_IS_PENDING), null, null, null)?.use { cursor ->
        cursor.moveToFirst() && (cursor.isNull(1) || cursor.getInt(1) == 0) &&
            (!requireComplete || expectedSize <= 0L || cursor.getLong(0) == expectedSize)
    } == true
}.getOrDefault(false)
```

Implement the lookup order literally. A complete old-hash row is renamed in place when its target is free; an untracked source/conflict row is adopted only with an exact positive-size match:

```kotlin
private fun resolvePublicMediaUri(book: Book, requireComplete: Boolean): Uri? {
    val expected = book.size.toLong()
    mappedPublicUri(book)
        ?.takeIf { validPublicMediaUri(it, expected, requireComplete) }
        ?.let { return it }

    mappedPublicName(book)?.let { name ->
        publicMediaUris(name, expected, requireComplete).firstOrNull()?.let { uri ->
            rememberPublic(book, name, uri)
            return uri
        }
    }

    val oldName = publicCacheName(book.id, book.format, book.modified)
    publicMediaUris(oldName, expected, requireComplete = true).firstOrNull()?.let { uri ->
        val targetName = availablePublicName(book) { name ->
            publicMediaUris(name, expected, requireComplete = false, includePending = true).any { it != uri }
        }
        val finalName = if (targetName == oldName) oldName else runCatching {
            val values = android.content.ContentValues().apply { put(MEDIA_DISPLAY_NAME, targetName) }
            if (context.contentResolver.update(uri, values, null, null) == 1) targetName else oldName
        }.getOrDefault(oldName)
        rememberPublic(book, finalName, uri)
        return uri
    }

    if (expected > 0L) {
        val source = sourceCacheName(book.fileName, book.id, book.format, book.modified)
        listOf(source, conflictingCacheName(source, book.id)).distinct().forEach { name ->
            if (publicNameOwnedByOther(book, name)) return@forEach
            publicMediaUris(name, expected, requireComplete = true).firstOrNull()?.let { uri ->
                rememberPublic(book, name, uri)
                return uri
            }
        }
    }
    forgetPublic(book)
    return null
}
```

- [ ] **Step 5: Use the mapped public name in publish, restore, delete, and legacy paths**

Replace the four public-cache entry points with mapped lookup. Private `file(...)` remains unchanged and therefore keeps its ID/version hash name:

```kotlin
fun isPublicCached(book: Book): Boolean =
    (Build.VERSION.SDK_INT >= 29 && resolvePublicMediaUri(book, true) != null) ||
        resolvePublicLegacyFile(book, true) != null

fun publishDownloadedBook(book: Book, source: File): Boolean {
    require(source.isFile)
    val expected = book.size.toLong()
    require(expected <= 0L || source.length() == expected) { "downloaded book size mismatch" }
    return if (Build.VERSION.SDK_INT >= 29) publishMediaStore(book, source) else publishLegacy(book, source)
}

fun deletePublicCache(book: Book): Boolean {
    val media = if (Build.VERSION.SDK_INT >= 29) resolvePublicMediaUri(book, false) else null
    val legacy = if (media == null) resolvePublicLegacyFile(book, false) else null
    val privateFile = file(book.id, book.format, book.modified)
    var deleted = privateFile.delete()
    File(privateFile.parentFile, "${privateFile.name}.part").takeIf(File::exists)?.let {
        deleted = it.delete() || deleted
    }
    media?.let { deleted = context.contentResolver.delete(it, null, null) > 0 || deleted }
    if (Build.VERSION.SDK_INT >= 29) {
        val oldName = publicCacheName(book.id, book.format, book.modified)
        publicMediaUris(oldName, book.size.toLong(), false, includePending = true)
            .filterNot { it == media }
            .forEach { deleted = context.contentResolver.delete(it, null, null) > 0 || deleted }
    }
    legacy?.takeIf(File::exists)?.let { deleted = it.delete() || deleted }
    publicLegacyFile(publicCacheName(book.id, book.format, book.modified)).takeIf(File::exists)?.let {
        deleted = it.delete() || deleted
    }
    forgetPublic(book)
    return deleted
}

fun restorePublicCache(book: Book): Boolean {
    val target = file(book.id, book.format, book.modified)
    val expected = book.size.toLong()
    if (target.isFile && (expected <= 0L || target.length() == expected)) return true
    if (Build.VERSION.SDK_INT >= 29) {
        resolvePublicMediaUri(book, true)?.let { uri ->
            runCatching { context.contentResolver.openInputStream(uri) }.getOrNull()?.let { input ->
                return atomicCopy(input, target, expected)
            }
        }
    }
    resolvePublicLegacyFile(book, true)?.inputStream()?.let { return atomicCopy(it, target, expected) }
    return false
}
```

Resolve the final MediaStore name before inserting the random pending row. Remember the new URI only after its size and non-pending state validate; then remove only the previously resolved URI and this book/version’s hash row:

```kotlin
private fun publishMediaStore(book: Book, source: File): Boolean {
    val resolver = context.contentResolver
    val previous = resolvePublicMediaUri(book, true)
    val expected = book.size.toLong()
    val finalName = mappedPublicName(book) ?: availablePublicName(book) { name ->
        publicMediaUris(name, expected, false, includePending = true).any { it != previous }
    }
    val values = android.content.ContentValues().apply {
        put(MEDIA_DISPLAY_NAME, "$finalName.${UUID.randomUUID()}.part")
        put(MEDIA_RELATIVE_PATH, BOOK_CACHE_RELATIVE_PATH)
        put(MEDIA_MIME_TYPE, bookMime(book.format))
        put(MEDIA_IS_PENDING, 1)
    }
    val uri = requireNotNull(resolver.insert(DOWNLOADS_URI, values))
    try {
        val copied = resolver.openOutputStream(uri, "w")?.use { output ->
            source.inputStream().use { it.copyTo(output) }
        } ?: error("cannot open public cache")
        check(copied == source.length()) { "cannot publish public cache" }
        values.clear()
        values.put(MEDIA_DISPLAY_NAME, finalName)
        values.put(MEDIA_RELATIVE_PATH, BOOK_CACHE_RELATIVE_PATH)
        values.put(MEDIA_MIME_TYPE, bookMime(book.format))
        values.put(MEDIA_IS_PENDING, 0)
        check(resolver.update(uri, values, null, null) == 1) { "cannot publish public cache" }
        check(validPublicMediaUri(uri, source.length(), true)) { "cannot verify public cache" }
        rememberPublic(book, finalName, uri)
    } catch (error: Throwable) {
        resolver.delete(uri, null, null)
        throw error
    }
    previous?.takeIf { it != uri }?.let { runCatching { resolver.delete(it, null, null) } }
    val oldName = publicCacheName(book.id, book.format, book.modified)
    publicMediaUris(oldName, expected, false, includePending = true)
        .filterNot { it == uri }
        .forEach { runCatching { resolver.delete(it, null, null) } }
    return true
}
```

For Android 9 and below, use the same name selector and migrate a complete old hash with `File.renameTo`. A failed rename keeps and records the old file; publishing copies to a `.part` and uses the existing `replaceFile` rollback:

```kotlin
private fun publicLegacyFile(name: String) = File(BOOK_CACHE_LEGACY_DIRECTORY, name)

private fun validPublicLegacyFile(file: File, expected: Long, requireComplete: Boolean): Boolean =
    file.isFile && (!requireComplete || expected <= 0L || file.length() == expected)

private fun resolvePublicLegacyFile(book: Book, requireComplete: Boolean): File? {
    val expected = book.size.toLong()
    mappedPublicName(book)?.let { name ->
        publicLegacyFile(name).takeIf { validPublicLegacyFile(it, expected, requireComplete) }?.let { file ->
            rememberPublic(book, name)
            return file
        }
    }

    val oldName = publicCacheName(book.id, book.format, book.modified)
    val old = publicLegacyFile(oldName)
    if (validPublicLegacyFile(old, expected, requireComplete = true)) {
        val targetName = availablePublicName(book) { name ->
            publicLegacyFile(name).let { it.exists() && it != old }
        }
        val target = publicLegacyFile(targetName)
        val selected = if (target != old && !target.exists() && old.renameTo(target)) target else old
        rememberPublic(book, selected.name)
        return selected
    }

    if (expected > 0L) {
        val source = sourceCacheName(book.fileName, book.id, book.format, book.modified)
        listOf(source, conflictingCacheName(source, book.id)).distinct().forEach { name ->
            if (publicNameOwnedByOther(book, name)) return@forEach
            publicLegacyFile(name).takeIf { validPublicLegacyFile(it, expected, requireComplete = true) }?.let { file ->
                rememberPublic(book, name)
                return file
            }
        }
    }
    forgetPublic(book)
    return null
}

private fun publishLegacy(book: Book, source: File): Boolean {
    BOOK_CACHE_LEGACY_DIRECTORY.mkdirs()
    val previous = resolvePublicLegacyFile(book, true)
    val finalName = mappedPublicName(book) ?: availablePublicName(book) { name ->
        publicLegacyFile(name).let { it.exists() && it != previous }
    }
    val target = publicLegacyFile(finalName)
    val part = File(target.parentFile, "${target.name}.part")
    part.delete()
    source.copyTo(part, overwrite = true)
    check(part.length() == source.length()) { "cannot publish public cache" }
    replaceFile(part, target)
    rememberPublic(book, finalName)
    previous?.takeIf { it != target }?.delete()
    return true
}
```

Remove the old `publicMediaUri(book, ...)`, `publicMediaUris(book, ...)`, and `publicLegacyFile(book)` helpers. At the end of `clearPublic`, remove only cache mappings from the shared reader preferences; do not clear settings:

```kotlin
val editor = prefs.edit()
prefs.all.keys
    .filter { it.startsWith("public_cache_name:") || it.startsWith("public_cache_uri:") }
    .forEach(editor::remove)
editor.apply()
```

- [ ] **Step 6: Run app tests and compile**

```powershell
$env:JAVA_HOME='C:\Users\Administrator\.jdks\jbr-21.0.11'
$env:ANDROID_HOME='C:\Users\Administrator\AppData\Local\Android\Sdk'
Push-Location clients/android
.\gradlew.bat --no-daemon --max-workers=1 :app:testDebugUnitTest :app:compileDebugKotlin
Pop-Location
```

Expected: cache tests and existing library/settings tests pass; private cache callers still compile unchanged.

- [ ] **Step 7: Commit the cache checkpoint**

```powershell
git add clients/android/app/src/main/java/xyz/alumos/lumosreader/AppStorage.kt clients/android/app/src/test/java/xyz/alumos/lumosreader/CacheModelTest.kt
git -c user.name=Alumos -c user.email=1281610535@qq.com commit -m "fix(android): preserve source names for book caches"
```

### Task 4: Verify on the supplied book and connected phone

**Files:**
- No source changes unless a failing check exposes a defect.
- Do not add diagnostic artifacts to Git.

**Interfaces:**
- Verifies the exact 17,701,552-byte, 1445-chapter EPUB that reproduced the regression.
- Verifies the public MediaStore display name and offline restore path on the connected `2509FPN0BC` device.

- [ ] **Step 1: Run the complete Android verification set**

```powershell
$env:JAVA_HOME='C:\Users\Administrator\.jdks\jbr-21.0.11'
$env:ANDROID_HOME='C:\Users\Administrator\AppData\Local\Android\Sdk'
$env:CARGO_BUILD_JOBS='1'
Push-Location clients/android
.\gradlew.bat --no-daemon --max-workers=1 :reader-native:testDebugUnitTest :app:testDebugUnitTest lint assembleDebug
Pop-Location
```

Expected: tests, lint, and debug APK build pass. The known optional UniFFI `ktlint` executable warning may remain; there must be no compiler, test, or lint failure.

- [ ] **Step 2: Install the debug APK while preserving app data**

```powershell
& 'C:\Users\Administrator\Downloads\platform-tools\adb.exe' devices -l
& 'C:\Users\Administrator\Downloads\platform-tools\adb.exe' install -r 'clients\android\app\build\outputs\apk\debug\app-arm64-v8a-debug.apk'
```

Expected: the existing debug package is replaced successfully and its connection/settings remain available.

- [ ] **Step 3: Reopen the same EPUB and capture evidence**

Open the current test chapter, then collect only the app process logs:

```powershell
$adb='C:\Users\Administrator\Downloads\platform-tools\adb.exe'
$appPid=(& $adb shell pidof xyz.alumos.lumosreader.debug).Trim()
if (!$appPid) { throw 'LumosReader debug process is not running' }
& $adb logcat -d -v threadtime --pid=$appPid -s LumosOpen:V LumosReader:V AndroidRuntime:E
$remoteShot='/data/local/tmp/lumos-epub-layout.png'
$localShot=Join-Path ([IO.Path]::GetTempPath()) 'lumos-epub-layout.png'
& $adb shell screencap -p $remoteShot
& $adb pull $remoteShot $localShot
```

Inspect `$localShot`. Verify: ordinary paragraph lines no longer have hundreds of pixels of whitespace; the chapter page count drops materially from 30; body text is justified and indented two characters; the heading remains centered; `.szbig` remains enlarged; the image keeps its aspect ratio and natural block height. Then clean both temporary copies:

```powershell
Remove-Item -LiteralPath $localShot -Force
& $adb shell rm -f $remoteShot
```

- [ ] **Step 4: Verify public cache naming, collision behavior, and offline reading**

Cache the current book from the long-press action, then query the exact MediaStore directory:

```powershell
$adb='C:\Users\Administrator\Downloads\platform-tools\adb.exe'
& $adb shell content query --uri content://media/external/downloads --projection _display_name:_size:relative_path --where "relative_path='Download/LumosReader/BooksCache/'"
```

Confirm the 17,701,552-byte row is named `诡秘之主 - 爱潜水的乌贼.epub`, not an ID/hash. The focused `CacheModelTest` is the mandatory collision check; if two distinct library books with the same source basename are already available, cache both and confirm only the second uses `-<short-id>`—do not create or commit a server fixture for this Android-only fix.

Prove the public row, rather than the still-present private download, can restore offline. Resolve exactly one private full EPUB by expected size and reject any unexpected path before deleting it:

```powershell
$matches=@(& $adb shell run-as xyz.alumos.lumosreader.debug find cache/reader -maxdepth 1 -type f -name '*.epub' -size 17701552c) | Where-Object { $_.Trim() }
if ($matches.Count -ne 1) { throw "Expected one 17,701,552-byte private EPUB, found $($matches.Count)" }
$privateCache=$matches[0].Trim()
if ($privateCache -notmatch '^cache/reader/[A-Za-z0-9-]+\.epub$') { throw "Unsafe private cache path: $privateCache" }
& $adb shell run-as xyz.alumos.lumosreader.debug rm -f -- $privateCache
```

Record the current Wi-Fi/mobile-data state, disable both, reopen the same book, and confirm it succeeds and recreates the validated private file from public cache. Restore both network states immediately in a `finally` block. Delete the cache through the app, rerun the MediaStore query, and confirm only this book’s public row and private full file disappear.

- [ ] **Step 5: Check the final diff and repository state**

```powershell
git diff --check
git status --short --branch
git log -6 --oneline --decorate
```

Expected: only the planned Kotlin/tests/docs commits are present; no EPUB, screenshot, APK, log, generated binding, or build output is tracked.
