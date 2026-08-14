package xyz.alumos.lumosreader

import android.app.Activity
import android.graphics.Color
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.ProxyFileDescriptorCallback
import android.os.SystemClock
import android.os.storage.StorageManager
import android.system.ErrnoException
import android.system.OsConstants
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.*
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import xyz.alumos.lumosreader.core.LumosSession
import xyz.alumos.lumosreader.reader.nativeview.BitmapPageView
import xyz.alumos.lumosreader.reader.nativeview.ComicReaderController
import xyz.alumos.lumosreader.reader.nativeview.EInkControllers
import xyz.alumos.lumosreader.reader.nativeview.LocalBookParser
import xyz.alumos.lumosreader.reader.nativeview.NativeDocument
import xyz.alumos.lumosreader.reader.nativeview.NativeTextPageView
import xyz.alumos.lumosreader.reader.nativeview.TextAnnotationRange
import xyz.alumos.lumosreader.reader.nativeview.TextSelection
import xyz.alumos.lumosreader.reader.nativeview.pageProgress
import xyz.alumos.lumosreader.reader.nativeview.restoreChapterPosition
import xyz.alumos.lumosreader.reader.nativeview.restorePagePosition
import xyz.alumos.lumosreader.reader.nativeview.seekChapterPosition
import xyz.alumos.lumosreader.reader.nativeview.seekPagePosition
import uniffi.lumos_core.Book
import uniffi.lumos_core.Annotation
import java.io.File
import org.json.JSONObject
import java.util.LinkedHashMap
import java.util.concurrent.atomic.AtomicInteger

private const val RICH_IMAGE_MEMORY_BUDGET_BYTES = 32 * 1024 * 1024

internal fun imageSampleSize(longestSide: Int, targetSide: Int): Int {
    if (longestSide <= 0 || targetSide <= 0) return 1
    var sample = 1
    while (longestSide / sample > targetSide * 2) sample *= 2
    return sample
}

class ReaderActivity : androidx.activity.ComponentActivity() {
    private val openStartedAt = SystemClock.elapsedRealtime()
    private val book: Book by lazy { requireNotNull(LumosSession.selectedBook) }
    private val einkMode by lazy { isEInkDevice() }
    private val eink by lazy { EInkControllers.create(einkMode) }
    private val cache by lazy { ReaderCache(this) }
    private val settingsStore by lazy { ReaderSettingsStore(this) }
    private val fontStorage by lazy { FontStorage(this) }
    private val loadedTypefaces = mutableMapOf<String, Typeface>()
    private var settings by mutableStateOf(ReaderSettings(19, 1.75f, 28, ""))
    private lateinit var stage: FrameLayout
    private var pageView: BitmapPageView? = null
    private var textView: NativeTextPageView? = null
    private var documentImageView: BitmapPageView? = null
    private var comic: ComicReaderController? = null
    private var pdf: PdfController? = null
    private var document: NativeDocument? = null
    private var documentFile: File? = null
    private val fixedPageGeneration = AtomicInteger()
    private val richGeneration = AtomicInteger()
    private val fixedPageCache = object : LinkedHashMap<Int, android.graphics.Bitmap>(3, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, android.graphics.Bitmap>?): Boolean {
            if (size <= 2) return false
            eldest?.value?.takeIf { !it.isRecycled }?.recycle()
            return true
        }
    }
    private val fixedPageLoading = mutableSetOf<Int>()
    private var chapter = 0
    private var currentProgress = 0.0
    private var currentLocator = ""
    private var startedAt = 0L
    private var composeChrome by mutableStateOf(false)
    private var composeStatus by mutableStateOf("")
    private var composeProgress by mutableDoubleStateOf(0.0)
    private var readerPanel by mutableStateOf<ReaderPanel?>(null)
    private var chapterPage by mutableIntStateOf(0)
    private var chapterReverse by mutableStateOf(false)
    private var styleAdvanced by mutableStateOf(false)
    private var templateNameDraft by mutableStateOf("")
    private var templateRevision by mutableIntStateOf(0)
    private var deleteTemplateName by mutableStateOf<String?>(null)
    private var catalogKind by mutableStateOf(CatalogKind.CHAPTERS)
    private var annotations by mutableStateOf<List<Annotation>>(emptyList())
    private var annotationSelection by mutableStateOf<TextSelection?>(null)
    private var annotationNoteDraft by mutableStateOf("")
    private var annotationColorDraft by mutableStateOf("#F1CF69")
    private var annotationBusy by mutableStateOf(false)
    private var annotationError by mutableStateOf("")
    private val textChapterLoading = mutableSetOf<Int>()
    @Volatile private var readerDestroyed = false

    private enum class ReaderPanel { CHAPTERS, STYLE, ANNOTATIONS }
    private enum class CatalogKind { VOLUMES, CHAPTERS }
    private data class NativeAnnotationLocator(
        val type: String,
        val chapter: Int,
        val start: Int,
        val end: Int,
        val fraction: Double,
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        openTrace("activity created")
        settings = settingsStore.load(einkMode)
        currentProgress = book.progress.coerceIn(0.0, 1.0)
        currentLocator = book.locator
        window.statusBarColor = Color.WHITE; window.navigationBarColor = Color.WHITE
        stage = FrameLayout(this).apply { setBackgroundColor(Color.WHITE) }
        setContent { ReaderComposeShell() }
        openTrace("compose installed")
        startedAt = System.currentTimeMillis()
        loadAnnotations()
        when (book.format) {
            "cbz" -> openComic()
            "pdf" -> openPdf()
            "txt", "epub", "mobi", "azw3" -> openDocument()
            else -> showFailure("暂不支持 ${book.format.uppercase()}")
        }
    }

    private fun toggleChrome() { composeChrome = !composeChrome; eink.onMenu(stage) }

    @OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
    @Composable
    private fun ReaderComposeShell() {
        val dark = settings.background == "black" && !einkMode
        val background = when { dark -> ComposeColor(0xFF121412); settings.background == "green" && !einkMode -> ComposeColor(0xFFE8F1E5); else -> ComposeColor.White }
        val foreground = if (dark) ComposeColor.White else ComposeColor.Black
        LumosTheme(einkMode, dark) {
            val safePadding = WindowInsets.safeDrawing.asPaddingValues()
            val layoutDirection = LocalLayoutDirection.current
            // Reader pages must stay centered against the physical screen. A landscape
            // navigation bar or display cutout can make safeDrawing's start/end insets
            // asymmetric, so reserve the larger inset on both sides of the page.
            val horizontalSafePadding = maxOf(
                safePadding.calculateStartPadding(layoutDirection),
                safePadding.calculateEndPadding(layoutDirection),
            )
            Box(Modifier.fillMaxSize().background(background)) {
                AndroidView(
                    factory = { stage },
                    modifier = Modifier.fillMaxSize().padding(
                        start = horizontalSafePadding,
                        top = safePadding.calculateTopPadding(),
                        end = horizontalSafePadding,
                        bottom = safePadding.calculateBottomPadding(),
                    ),
                )
                Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                Text(
                    composeStatus,
                    Modifier.align(Alignment.BottomEnd).fillMaxWidth().padding(horizontal = 12.dp, vertical = 9.dp),
                    color = foreground,
                    maxLines = 2,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    textAlign = androidx.compose.ui.text.style.TextAlign.End,
                    style = MaterialTheme.typography.labelSmall,
                )
                if (composeChrome) Surface(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(12.dp), shape = LumosShape, border = lumosBorder(einkMode), shadowElevation = if (einkMode) 0.dp else 8.dp, color = if (dark) ComposeColor(0xFF202320) else ComposeColor.White) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(book.title, color = foreground, maxLines = 1, style = MaterialTheme.typography.titleMedium)
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(composeStatus, Modifier.weight(1f), maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, style = MaterialTheme.typography.labelMedium, color = foreground)
                            Text("${(composeProgress * 100).toInt().coerceIn(0, 100)}%", style = MaterialTheme.typography.labelMedium, color = foreground)
                        }
                        val progressInteraction = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
                        Slider(
                            value = composeProgress.toFloat(),
                            onValueChange = { composeProgress = it.toDouble(); seekTo(it.toDouble(), locator = "") },
                            onValueChangeFinished = ::saveCurrentProgress,
                            modifier = Modifier.fillMaxWidth(.82f).height(26.dp).align(Alignment.CenterHorizontally),
                            interactionSource = progressInteraction,
                            thumb = { androidx.compose.material3.SliderDefaults.Thumb(progressInteraction, Modifier.size(4.dp, 18.dp)) },
                            track = { androidx.compose.material3.SliderDefaults.Track(it, Modifier.height(2.dp)) },
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Button({ readerPanel = ReaderPanel.CHAPTERS; composeChrome = false }, Modifier.weight(1f).height(46.dp), shape = LumosShape, border = lumosBorder(einkMode), colors = lumosButtonColors(einkMode)) { Text("章节与卷册") }
                            Button({ readerPanel = ReaderPanel.STYLE; styleAdvanced = false; composeChrome = false }, Modifier.weight(1f).height(46.dp), enabled = textView?.visibility == View.VISIBLE, shape = LumosShape, border = lumosBorder(einkMode), colors = lumosButtonColors(einkMode)) { Text("样式排版") }
                            Button({ readerPanel = ReaderPanel.ANNOTATIONS; composeChrome = false }, Modifier.weight(1f).height(46.dp), shape = LumosShape, border = lumosBorder(einkMode), colors = lumosButtonColors(einkMode)) { Text("批注") }
                        }
                    }
                }
                when (readerPanel) {
                    ReaderPanel.CHAPTERS -> ChapterPanel(Modifier.align(Alignment.Center))
                    ReaderPanel.STYLE -> StylePanel(Modifier.align(Alignment.Center))
                    ReaderPanel.ANNOTATIONS -> AnnotationPanel(Modifier.align(Alignment.Center))
                    null -> Unit
                }
                }
            }
        }
    }

    @Composable
    private fun ReaderPanelFrame(title: String, modifier: Modifier, content: @Composable ColumnScope.() -> Unit) {
        Box(Modifier.fillMaxSize().background(if (einkMode) ComposeColor.Transparent else ComposeColor.Black.copy(alpha = .32f)).clickable { readerPanel = null }, contentAlignment = Alignment.Center) {
            Surface(modifier.fillMaxWidth(if (resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE) .88f else .94f).fillMaxHeight(.88f).clickable(enabled = false) {}, shape = LumosShape, border = lumosBorder(einkMode), shadowElevation = if (einkMode) 0.dp else 8.dp) {
                Column(Modifier.fillMaxSize().padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) { Text(title, style = MaterialTheme.typography.headlineSmall, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, modifier = Modifier.weight(1f)); androidx.compose.material3.TextButton({ readerPanel = null }) { Text("关闭") } }
                    Spacer(Modifier.height(8.dp)); content()
                }
            }
        }
    }

    @Composable
    private fun AnnotationPanel(modifier: Modifier) {
        ReaderPanelFrame("批注", modifier) {
            Column(
                Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                val selection = annotationSelection
                if (selection != null) {
                    Text("已选文字", fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                    Surface(
                        Modifier.fillMaxWidth(),
                        shape = LumosShape,
                        border = lumosBorder(einkMode),
                        color = MaterialTheme.colorScheme.secondaryContainer,
                    ) {
                        Text(selection.text, Modifier.padding(12.dp), maxLines = 6, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    }
                    Text("笔记", fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                    BasicTextField(
                        value = annotationNoteDraft,
                        onValueChange = { annotationNoteDraft = it.take(16000) },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 70.dp, max = 150.dp).background(MaterialTheme.colorScheme.surfaceVariant).padding(10.dp),
                        textStyle = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurface),
                        decorationBox = { input ->
                            if (annotationNoteDraft.isBlank()) Text("可选：写下这段文字的想法", color = MaterialTheme.colorScheme.onSurfaceVariant)
                            input()
                        },
                    )
                    Text("划线颜色", fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("#F1CF69" to "黄", "#9FD8A8" to "绿", "#9FC8E8" to "蓝").forEach { (value, label) ->
                            androidx.compose.material3.FilterChip(
                                selected = annotationColorDraft == value,
                                onClick = { annotationColorDraft = value },
                                label = { Text(label) },
                                border = lumosBorder(einkMode),
                                colors = lumosFilterChipColors(einkMode),
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button({ saveSelectedAnnotation("highlight") }, Modifier.weight(1f), enabled = !annotationBusy, shape = LumosShape, border = lumosBorder(einkMode), colors = lumosButtonColors(einkMode)) { Text("保存划线") }
                        Button({ saveSelectedAnnotation("note") }, Modifier.weight(1f), enabled = !annotationBusy, shape = LumosShape, border = lumosBorder(einkMode), colors = lumosButtonColors(einkMode)) { Text("保存笔记") }
                    }
                } else {
                    Text("长按正文并拖动即可选择文字，然后保存划线或笔记。", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }

                Button({ saveBookmark() }, Modifier.fillMaxWidth(), enabled = !annotationBusy, shape = LumosShape, border = lumosBorder(einkMode), colors = lumosButtonColors(einkMode)) { Text("添加当前位置书签") }
                if (annotationError.isNotBlank()) Text(annotationError, color = MaterialTheme.colorScheme.error)
                Text("本书批注 ${annotations.size}", fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                if (annotations.isEmpty()) {
                    Text("还没有保存的批注。", color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    annotations.forEach { annotation ->
                        Surface(
                            Modifier.fillMaxWidth().clickable { locateAnnotation(annotation) },
                            shape = LumosShape,
                            border = lumosBorder(einkMode),
                        ) {
                            Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(annotationLabel(annotation.kind), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium)
                                if (annotation.text.isNotBlank()) Text(annotation.text, maxLines = 4, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                if (annotation.note.isNotBlank()) Text(annotation.note, maxLines = 4, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                androidx.compose.material3.TextButton({ deleteAnnotation(annotation) }, enabled = !annotationBusy) { Text("删除") }
                            }
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun ChapterPanel(modifier: Modifier) {
        val volumeBooks = LumosSession.selectedCollection.takeIf { it.size > 1 }.orEmpty()
        val volumes = volumeBooks.map { it.fileName.substringBeforeLast('.') }
        val chapters = document?.chapters?.map { it.title }.orEmpty()
        LaunchedEffect(volumes.size, chapters.size) {
            if (chapters.isEmpty() && volumes.isNotEmpty()) catalogKind = CatalogKind.VOLUMES
            else if (volumes.isEmpty()) catalogKind = CatalogKind.CHAPTERS
        }
        if (catalogKind == CatalogKind.VOLUMES && volumes.isEmpty()) catalogKind = CatalogKind.CHAPTERS
        val source = if (catalogKind == CatalogKind.VOLUMES) volumes else chapters
        val landscape = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        val columns = if (landscape) 2 else 1
        val rows = if (landscape) 6 else 9
        val size = columns * rows
        val ordered = if (chapterReverse) source.asReversed() else source
        val pages = ((ordered.size + size - 1) / size).coerceAtLeast(1)
        chapterPage = chapterPage.coerceIn(0, pages - 1)
        var pageDraft by remember(chapterPage, pages) { mutableStateOf((chapterPage + 1).toString()) }
        val keyboard = LocalSoftwareKeyboardController.current
        fun jumpToDraft() {
            chapterPage = ((pageDraft.toIntOrNull() ?: chapterPage + 1) - 1).coerceIn(0, pages - 1)
            pageDraft = (chapterPage + 1).toString()
            keyboard?.hide()
        }
        ReaderPanelFrame("章节与卷册", modifier) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                androidx.compose.material3.FilterChip(catalogKind == CatalogKind.CHAPTERS, { catalogKind = CatalogKind.CHAPTERS; chapterPage = 0 }, { Text("章节 · ${chapters.size}") }, Modifier.weight(1f), border = lumosBorder(einkMode), colors = lumosFilterChipColors(einkMode))
                androidx.compose.material3.FilterChip(catalogKind == CatalogKind.VOLUMES, { if (volumes.isNotEmpty()) { catalogKind = CatalogKind.VOLUMES; chapterPage = 0 } }, { Text("卷册 · ${volumes.size}") }, Modifier.weight(1f), enabled = volumes.isNotEmpty(), border = lumosBorder(einkMode), colors = lumosFilterChipColors(einkMode))
            }
            Text(if (catalogKind == CatalogKind.CHAPTERS) "当前文件内部章节" else "当前作品目录下的独立卷册", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                androidx.compose.material3.FilterChip(chapterReverse, { chapterReverse = !chapterReverse; chapterPage = 0 }, { Text(if (chapterReverse) "倒序" else "正序") }, Modifier.weight(1f).height(44.dp), shape = LumosShape, border = lumosBorder(einkMode), colors = lumosFilterChipColors(einkMode))
                androidx.compose.material3.OutlinedButton({
                    val current = if (catalogKind == CatalogKind.CHAPTERS) chapter else volumeBooks.indexOfFirst { it.id == book.id }.coerceAtLeast(0)
                    val position = if (chapterReverse) source.lastIndex - current else current
                    chapterPage = (position / size).coerceAtLeast(0)
                }, Modifier.weight(1f).height(44.dp), shape = LumosShape, border = lumosBorder(einkMode), colors = lumosOutlinedButtonColors(einkMode), contentPadding = PaddingValues(horizontal = 14.dp)) { Text(if (catalogKind == CatalogKind.CHAPTERS) "定位此章节" else "定位此卷") }
            }
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                Text("第")
                BasicTextField(
                    pageDraft, { pageDraft = it.filter(Char::isDigit).take(4) },
                    Modifier.width(48.dp).height(32.dp), singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(textAlign = androidx.compose.ui.text.style.TextAlign.Center),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = androidx.compose.ui.text.input.ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { jumpToDraft() }),
                    decorationBox = { input ->
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { input() }
                            androidx.compose.material3.HorizontalDivider(thickness = 1.dp, color = MaterialTheme.colorScheme.onSurface)
                        }
                    },
                )
                Text("/$pages 页")
            }
            Spacer(Modifier.height(10.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                repeat(rows) { row -> Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    repeat(columns) { column ->
                        val visual = chapterPage * size + row * columns + column
                        val label = ordered.getOrNull(visual)
                        val actual = if (chapterReverse) source.lastIndex - visual else visual
                        val current = if (catalogKind == CatalogKind.CHAPTERS) actual == chapter else volumeBooks.getOrNull(actual)?.id == book.id
                        Surface(Modifier.weight(1f).fillMaxHeight().clickable(enabled = label != null) {
                            if (catalogKind == CatalogKind.VOLUMES) { saveCurrentProgress(); LumosSession.selectedBook = volumeBooks[actual]; recreate() }
                            else { showChapter(actual); readerPanel = null }
                        }, shape = LumosShape, border = lumosBorder(einkMode), color = if (current) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface) {
                            Row(Modifier.padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) { Text(if (label == null) "" else if (catalogKind == CatalogKind.VOLUMES) "卷 ${actual + 1}" else "${actual + 1}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant); Spacer(Modifier.width(8.dp)); Text(label.orEmpty(), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium) }
                        }
                    }
                } }
            }
            Spacer(Modifier.height(8.dp)); Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                androidx.compose.material3.OutlinedButton({ chapterPage-- }, Modifier.weight(1f), enabled = chapterPage > 0, shape = LumosShape, border = lumosBorder(einkMode), colors = lumosOutlinedButtonColors(einkMode)) { Text("上一页") }
                androidx.compose.material3.Button({ chapterPage++ }, Modifier.weight(1f), enabled = chapterPage + 1 < pages, shape = LumosShape, border = lumosBorder(einkMode), colors = lumosButtonColors(einkMode)) { Text("下一页") }
            }
        }
    }

    @Composable
    private fun StylePanel(modifier: Modifier) = ReaderPanelFrame(if (styleAdvanced) "更多设置" else "基础设置", modifier) {
        if (styleAdvanced) AdvancedStyleContent() else BasicStyleContent()
    }

    @OptIn(ExperimentalFoundationApi::class)
    @Composable
    private fun ColumnScope.BasicStyleContent() {
        val customTemplates = remember(templateRevision) { settingsStore.templates().take(3) }
        val templates = builtInTemplates().take(3).map { Triple(it.first, it.second, false) } +
            customTemplates.map { Triple(it.first, it.second, true) }
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("排版模板", fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                templates.forEach { (name, value, custom) ->
                    Surface(
                        Modifier.height(44.dp).combinedClickable(
                            onClick = { settings = value.copy(templateName = name); applyAndSave() },
                            onLongClick = { if (custom) deleteTemplateName = name },
                        ),
                        shape = LumosShape, border = lumosBorder(einkMode),
                        color = if (settings.templateName == name) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface,
                    ) { Box(Modifier.padding(horizontal = 16.dp), contentAlignment = Alignment.Center) { Text(name, maxLines = 1) } }
                }
            }
            ValueSlider("正文字号", settings.fontSize.toFloat(), 16f..45f, "${settings.fontSize} sp") { settings = settings.copy(fontSize = it.toInt().coerceIn(16, 45)); applyAndSave() }
            Text("阅读背景", fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { listOf("白色" to "white", "浅绿" to "green", "黑色" to "black").forEach { (label, value) -> androidx.compose.material3.FilterChip((if (einkMode) "white" else settings.background) == value, { if (!einkMode || value == "white") { settings = settings.copy(background = value); applyAndSave() } }, { Text(label) }, enabled = !einkMode || value == "white", border = lumosBorder(einkMode), colors = lumosFilterChipColors(einkMode)) } }
            var fonts by remember { mutableStateOf<List<LocalFont>>(emptyList()) }
            LaunchedEffect(Unit) {
                LumosSession.task({ result -> result.onSuccess { fonts = it } }) { fontStorage.list() }
            }
            Text("字体", fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
            FontDropdown("标题字体", settings.titleFontName, fonts) { settings = settings.copy(titleFontName = it); applyAndSave() }
            FontDropdown("正文字体", settings.fontName, fonts) { settings = settings.copy(fontName = it); applyAndSave() }
            Text("自定义模板", fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
            val templateControlHeight = 56.dp
            Row(Modifier.fillMaxWidth().height(templateControlHeight), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    Modifier.weight(1f).fillMaxHeight(),
                    shape = LumosShape,
                    border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    color = MaterialTheme.colorScheme.surface,
                ) {
                    BasicTextField(
                        value = templateNameDraft,
                        onValueChange = { templateNameDraft = it },
                        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                        decorationBox = { input ->
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.CenterStart) {
                                if (templateNameDraft.isBlank()) Text("新模板名称", color = MaterialTheme.colorScheme.onSurfaceVariant)
                                input()
                            }
                        },
                    )
                }
                androidx.compose.material3.Button({ val name = templateNameDraft.trim(); if (name.isNotEmpty() && customTemplates.size < 3) { settingsStore.saveTemplate(name, settings); settings = settings.copy(templateName = name); settingsStore.save(settings); templateNameDraft = ""; templateRevision++ } }, Modifier.width(96.dp).fillMaxHeight(), enabled = customTemplates.size < 3, shape = LumosShape, border = lumosBorder(einkMode), colors = lumosButtonColors(einkMode)) { Text("保存") }
            }
        }
        Spacer(Modifier.height(12.dp)); androidx.compose.material3.Button({ styleAdvanced = true }, Modifier.fillMaxWidth().height(48.dp), shape = LumosShape, border = lumosBorder(einkMode), colors = lumosButtonColors(einkMode)) { Text("更多设置") }
        deleteTemplateName?.let { name ->
            androidx.compose.material3.AlertDialog(
                onDismissRequest = { deleteTemplateName = null },
                title = { Text("删除排版模板") }, text = { Text("确定删除“$name”吗？") },
                confirmButton = { androidx.compose.material3.TextButton({
                    settingsStore.deleteTemplate(name)
                    if (settings.templateName == name) { settings = builtInTemplates().first().second; applyAndSave() }
                    deleteTemplateName = null; templateRevision++
                }) { Text("删除") } },
                dismissButton = { androidx.compose.material3.TextButton({ deleteTemplateName = null }) { Text("取消") } },
                shape = LumosShape,
            )
        }
    }

    @Composable
    private fun ColumnScope.AdvancedStyleContent() {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            Text("翻页动画", fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("平滑滑动" to "slide", "渐入渐出" to "fade", "无动画" to "none").forEach { (label, value) ->
                    androidx.compose.material3.FilterChip((if (einkMode) "none" else settings.animation) == value, { if (!einkMode) { settings = settings.copy(animation = value); applyAndSave() } }, { Text(label) }, enabled = !einkMode, border = lumosBorder(einkMode), colors = lumosFilterChipColors(einkMode))
                }
            }
            if (einkMode) Text("E‑INK 模式固定使用无动画", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
            ValueSlider("字符间距", settings.letterSpacing, -.1f.. .3f, "%.2f".format(settings.letterSpacing)) { settings = settings.copy(customSpacing = true, letterSpacing = it); applyAndSave() }
            ValueSlider("词间距", settings.wordSpacing, 0f..3f, "%.1f".format(settings.wordSpacing)) { settings = settings.copy(customSpacing = true, wordSpacing = it); applyAndSave() }
            ValueSlider("行间距", settings.lineSpacing, 1f..3f, "%.1f".format(settings.lineSpacing)) { settings = settings.copy(customSpacing = true, lineSpacing = it); applyAndSave() }
            ValueSlider("段间距", settings.paragraphSpacing, 0f..50f, "${settings.paragraphSpacing.toInt()} dp") { settings = settings.copy(customSpacing = true, paragraphSpacing = it); applyAndSave() }
            ValueSlider("段落首行缩进", settings.indent.toFloat(), 0f..8f, "${settings.indent} 字") { settings = settings.copy(indent = it.toInt()); applyAndSave() }
            ValueSlider("上边距", settings.topMargin.toFloat(), 0f..80f, "${settings.topMargin} dp") { settings = settings.copy(customMargins = true, topMargin = it.toInt()); applyAndSave() }
            ValueSlider("下边距", settings.bottomMargin.toFloat(), 0f..80f, "${settings.bottomMargin} dp") { settings = settings.copy(customMargins = true, bottomMargin = it.toInt()); applyAndSave() }
            ValueSlider("左右边距", settings.leftMargin.toFloat(), 0f..80f, "${settings.leftMargin} dp") { settings = settings.copy(customMargins = true, leftMargin = it.toInt(), rightMargin = it.toInt()); applyAndSave() }
            Text("对齐方式", fontWeight = androidx.compose.ui.text.font.FontWeight.Bold); Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { listOf("居中" to "center", "两端" to "justify", "左" to "left", "右" to "right").forEach { (label, value) -> androidx.compose.material3.FilterChip(settings.alignment == value, { settings = settings.copy(alignment = value); applyAndSave() }, { Text(label) }, border = lumosBorder(einkMode), colors = lumosFilterChipColors(einkMode)) } }
        }
        androidx.compose.material3.OutlinedButton({ styleAdvanced = false }, Modifier.fillMaxWidth(), shape = LumosShape, border = lumosBorder(einkMode), colors = lumosOutlinedButtonColors(einkMode)) { Text("返回基础设置") }
    }

    @Composable private fun ValueSlider(label: String, value: Float, range: ClosedFloatingPointRange<Float>, shown: String, changed: (Float) -> Unit) { Row { Text(label, modifier = Modifier.weight(1f)); Text(shown) }; androidx.compose.material3.Slider(value.coerceIn(range.start, range.endInclusive), changed, valueRange = range) }

    @Composable private fun FontDropdown(label: String, selected: String, fonts: List<LocalFont>, changed: (String) -> Unit) { var expanded by remember { mutableStateOf(false) }; Box { androidx.compose.material3.OutlinedButton({ expanded = true }, Modifier.fillMaxWidth().height(48.dp), shape = LumosShape, border = lumosBorder(einkMode), colors = lumosOutlinedButtonColors(einkMode)) { Text("$label · ${selected.ifBlank { "系统字体" }}", Modifier.weight(1f), maxLines = 1) }; androidx.compose.material3.DropdownMenu(expanded, { expanded = false }, containerColor = if (einkMode) ComposeColor.White else androidx.compose.material3.MenuDefaults.containerColor) { (listOf("") + fonts.map { it.name }).forEach { name -> androidx.compose.material3.DropdownMenuItem({ Text(name.ifBlank { "系统字体" }, color = if (einkMode) ComposeColor.Black else ComposeColor.Unspecified) }, { changed(name); expanded = false }) } } } }

    private fun openComic() {
        Log.i("LumosComic", "open book=${book.id} title=${book.title}")
        val view = BitmapPageView(this).also { pageView = it; it.setPageAnimation(activeAnimation()) }
        stage.addView(view, FrameLayout.LayoutParams(-1, -1))
        val controller = ComicReaderController(book, view, eink) { current, total ->
            currentProgress = pageProgress(current - 1, total); composeProgress = currentProgress; composeStatus = "第 $current 页 · 共 $total 页"
            currentLocator = (current - 1).toString()
        }
        comic = controller
        view.onPrevious = controller::previous
        view.onNext = controller::next
        view.onCenter = ::toggleChrome
        val localFile = cache.file(book.id, book.format, book.modified)
        LumosSession.task({ result ->
            if (readerDestroyed || isFinishing) return@task
            result.onSuccess {
                controller.start(localFile.takeIf { it.isFile && (book.size.toLong() <= 0L || it.length() == book.size.toLong()) })
            }.onFailure { controller.start() }
        }) { cache.restorePublicCache(book) }
        stage.isClickable = false
    }

    private fun openPdf() {
        val view = BitmapPageView(this).also { pageView = it; it.setPageAnimation(activeAnimation()) }
        stage.addView(view, FrameLayout.LayoutParams(-1, -1)); view.onCenter = ::toggleChrome
        val file = cache.file(book.id, "pdf", book.modified)
        LumosSession.task({ result ->
            if (readerDestroyed || isFinishing) return@task
            result.onSuccess {
                if (file.isFile && (book.size.toLong() <= 0L || file.length() == book.size.toLong())) {
                    runCatching {
                        attachPdf(PdfController(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY), null, null, view, eink, ::savePdfPosition))
                    }.onFailure {
                        openTrace("local PDF failed; invalidate cache and retry remote")
                        LumosSession.task({ cleanup ->
                            cleanup.onSuccess { openRemotePdf() }.onFailure { showFailure(LumosSession.friendlyError(it)) }
                        }) { cache.deletePublicCache(book) }
                    }
                } else openRemotePdf()
            }.onFailure { openRemotePdf() }
        }) { cache.restorePublicCache(book) }
    }

    private fun openRemotePdf() {
        if (Build.VERSION.SDK_INT >= 26) runCatching {
            val source = RangePdfSource(this, "/api/books/${book.id}/content", book.size.toLong())
            attachPdf(PdfController(source.descriptor, null, source, requireNotNull(pageView), eink, ::savePdfPosition))
        }.onFailure { downloadPdfFallback() } else downloadPdfFallback()
    }

    private fun downloadPdfFallback() {
        val file = cache.file(book.id, "pdf", book.modified)
        if (file.isFile && file.length() == book.size.toLong()) return attachPdf(PdfController(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY), null, null, requireNotNull(pageView), eink, ::savePdfPosition))
        val part = File(file.parentFile, "${file.name}.part")
        part.delete()
        LumosSession.download("/api/books/${book.id}/content", part.absolutePath) { result -> result.onSuccess {
            if (book.size.toLong() > 0 && part.length() != book.size.toLong()) error("下载内容不完整")
            file.delete(); check(part.renameTo(file)) { "无法保存阅读缓存" }
            cache.touch(file); attachPdf(PdfController(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY), null, null, requireNotNull(pageView), eink, ::savePdfPosition))
        }.onFailure { part.delete(); showFailure(LumosSession.friendlyError(it)) } }
    }

    private fun attachPdf(controller: PdfController) { pdf = controller; pageView?.onPrevious = controller::previous; pageView?.onNext = controller::next; controller.show(restorePagePosition(book.locator, book.progress, controller.count) ?: 0) }
    private fun savePdfPosition(current: Int, total: Int) { currentProgress = pageProgress(current - 1, total); currentLocator = (current - 1).toString(); composeProgress = currentProgress; composeStatus = "$current / $total"; LumosSession.saveProgress(book.id, currentProgress, currentLocator) }

    private fun openDocument() {
        val view = NativeTextPageView(this).also { textView = it; applyTextSettings(it) }
        stage.addView(view, FrameLayout.LayoutParams(-1, -1)); view.onCenter = ::toggleChrome
        openTrace("text view attached")
        documentImageView = BitmapPageView(this).apply {
            setPageAnimation(activeAnimation())
            visibility = View.GONE
            onPrevious = ::previous
            onNext = ::next
            onCenter = ::toggleChrome
        }.also { stage.addView(it, FrameLayout.LayoutParams(-1, -1)) }
        view.onPageChanged = { page, total -> onTextLocation(page, total) }
        view.onSelectionChanged = { selection ->
            annotationSelection = selection
            annotationNoteDraft = ""
            annotationColorDraft = "#F1CF69"
            readerPanel = ReaderPanel.ANNOTATIONS
            composeChrome = false
        }
        view.onStartReached = { if (chapter > 0) showChapter(chapter - 1, 1.0) }
        view.onEndReached = { if (chapter + 1 < (document?.chapters?.size ?: 0)) showChapter(chapter + 1, 0.0) }
        val file = cache.file(book.id, book.format, book.modified)
        documentFile = file
        fun acceptDocument(source: String, loaded: NativeDocument) {
            if (readerDestroyed || isFinishing) return
            document = loaded
            openTrace("$source metadata ready chapters=${loaded.chapters.size}")
            seekTo(book.progress)
        }
        var localRecoveryAttempted = false
        lateinit var downloadLocal: () -> Unit
        fun discardLocalCache(retry: () -> Unit) {
            LumosSession.task({ result ->
                if (readerDestroyed || isFinishing) return@task
                result.onSuccess { retry() }.onFailure { showFailure(LumosSession.friendlyError(it)) }
            }) { cache.deletePublicCache(book) }
        }
        fun parseLocal() = LumosSession.task({ result -> result.onSuccess { loaded -> acceptDocument("local", loaded) }.onFailure {
            if (localRecoveryAttempted) showFailure(it.message ?: "无法解析书籍")
            else {
                localRecoveryAttempted = true
                openTrace("local parse failed; invalidate cache and retry remote")
                discardLocalCache(downloadLocal)
            }
        } }) {
            LocalBookParser.parse(file, book.format, cache.epubIndex(book.id, book.size.toLong(), book.modified)) { bytes ->
                cache.putEpubIndex(book.id, book.size.toLong(), bytes, book.modified)
            }
        }
        downloadLocal = {
            val part = File(file.parentFile, "${file.name}.part")
            part.delete()
            LumosSession.download("/api/books/${book.id}/content", part.absolutePath) { result -> result.onSuccess {
                if (book.size.toLong() > 0 && part.length() != book.size.toLong()) error("下载内容不完整")
                file.delete(); check(part.renameTo(file)) { "无法保存阅读缓存" }
                cache.touch(file); parseLocal()
            }.onFailure { part.delete(); showFailure(LumosSession.friendlyError(it)) } }
        }
        fun openAvailable() {
            if (file.isFile && file.length() == book.size.toLong()) { openTrace("full-file cache hit bytes=${file.length()}"); cache.touch(file); parseLocal() }
            else if (book.format.equals("epub", ignoreCase = true) && book.size.toLong() > 0) {
                openTrace("using range EPUB bytes=${book.size}")
                LumosSession.task({ result -> result.onSuccess { loaded -> acceptDocument("range", loaded) }.onFailure { error -> openTrace("range parse failed=${error.javaClass.simpleName}"); downloadLocal() } }) {
                    LocalBookParser.parseRemoteEpub(
                        book.size.toLong(),
                        cache.epubIndex(book.id, book.size.toLong(), book.modified),
                        { bytes -> cache.putEpubIndex(book.id, book.size.toLong(), bytes, book.modified) },
                    ) { start, end ->
                        cache.blockedRange(book.id, book.size.toLong(), start, end, book.modified) { blockStart, blockEnd ->
                            LumosSession.rangeBlocking("/api/books/${book.id}/content", blockStart, blockEnd)
                        }
                    }
                }
            } else downloadLocal()
        }
        LumosSession.task({ result ->
            if (readerDestroyed || isFinishing) return@task
            result.onSuccess { openAvailable() }.onFailure { openAvailable() }
        }) { cache.restorePublicCache(book) }
    }

    private fun loadAnnotations() {
        LumosSession.annotations(book.id) { result ->
            if (readerDestroyed || isFinishing) return@annotations
            result.onSuccess {
                annotations = it
                annotationError = ""
                applyAnnotationRanges()
            }.onFailure { annotationError = "批注读取失败：${LumosSession.friendlyError(it)}" }
        }
    }

    private fun selectionLocator(selection: TextSelection): String = JSONObject()
        .put("type", "lumos-native")
        .put("chapter", chapter)
        .put("start", selection.start)
        .put("end", selection.end)
        .put("fraction", currentProgress)
        .toString()

    private fun bookmarkLocator(): String = JSONObject()
        .put("type", "lumos-bookmark")
        .put("chapter", chapter)
        .put("fraction", currentProgress)
        .put("locator", currentLocator)
        .toString()

    private fun parseNativeLocator(value: String): NativeAnnotationLocator? = runCatching {
        val json = JSONObject(value)
        val type = json.optString("type")
        if (type != "lumos-native" && type != "lumos-bookmark") return@runCatching null
        NativeAnnotationLocator(
            type = type,
            chapter = json.optInt("chapter", -1),
            start = json.optInt("start", -1),
            end = json.optInt("end", -1),
            fraction = json.optDouble("fraction", 0.0).coerceIn(0.0, 1.0),
        )
    }.getOrNull()

    private fun applyAnnotationRanges() {
        val ranges = annotations.mapNotNull { annotation ->
            val locator = parseNativeLocator(annotation.locator) ?: return@mapNotNull null
            if (locator.type != "lumos-native" || locator.chapter != chapter || locator.start < 0 || locator.end <= locator.start) return@mapNotNull null
            TextAnnotationRange(
                start = locator.start,
                end = locator.end,
                text = annotation.text,
                color = runCatching { Color.parseColor(annotation.color) }.getOrDefault(Color.rgb(241, 207, 105)),
            )
        }
        textView?.setAnnotationRanges(ranges)
    }

    private fun saveSelectedAnnotation(kind: String) {
        val selection = annotationSelection ?: return
        annotationBusy = true
        annotationError = ""
        LumosSession.saveAnnotation(book.id, kind, selectionLocator(selection), selection.text, annotationNoteDraft, annotationColorDraft) { result ->
            annotationBusy = false
            result.onSuccess {
                annotations = listOf(it) + annotations
                annotationSelection = null
                textView?.clearSelection()
                applyAnnotationRanges()
            }.onFailure { annotationError = "批注保存失败：${LumosSession.friendlyError(it)}" }
        }
    }

    private fun saveBookmark() {
        annotationBusy = true
        annotationError = ""
        LumosSession.saveAnnotation(book.id, "bookmark", bookmarkLocator()) { result ->
            annotationBusy = false
            result.onSuccess { annotations = listOf(it) + annotations }
                .onFailure { annotationError = "书签保存失败：${LumosSession.friendlyError(it)}" }
        }
    }

    private fun deleteAnnotation(annotation: Annotation) {
        annotationBusy = true
        annotationError = ""
        LumosSession.deleteAnnotation(book.id, annotation.id) { result ->
            annotationBusy = false
            result.onSuccess {
                annotations = annotations.filterNot { it.id == annotation.id }
                applyAnnotationRanges()
            }.onFailure { annotationError = "批注删除失败：${LumosSession.friendlyError(it)}" }
        }
    }

    private fun locateAnnotation(annotation: Annotation) {
        val locator = parseNativeLocator(annotation.locator)
        annotationSelection = null
        if (locator?.type == "lumos-native" && locator.chapter in (document?.chapters?.indices ?: IntRange.EMPTY)) {
            showChapter(locator.chapter, locator.fraction)
            textView?.post { textView?.showSelection(locator.start, locator.end, annotation.text) }
        } else if (locator?.type == "lumos-bookmark" && locator.chapter in (document?.chapters?.indices ?: IntRange.EMPTY)) {
            showChapter(locator.chapter, locator.fraction)
        } else {
            val fraction = runCatching { JSONObject(annotation.locator).optDouble("fraction", currentProgress) }.getOrDefault(currentProgress)
            seekTo(fraction, locator = "")
        }
    }

    private fun annotationLabel(kind: String) = when (kind) {
        "bookmark" -> "书签"
        "highlight" -> "划线"
        else -> "笔记"
    }

    private fun showChapter(index: Int, fraction: Double = 0.0, pageDirection: Int? = null) {
        val doc = document ?: return
        val previousChapter = chapter
        chapter = index.coerceIn(doc.chapters.indices)
        val requestedChapter = chapter
        val direction = pageDirection ?: requestedChapter.compareTo(previousChapter)
        if (doc.isLazy && !doc.isChapterLoaded(chapter)) {
            openTrace("chapter load start index=$requestedChapter")
            composeStatus = "正在加载 ${doc.chapters[chapter].title}"
            LumosSession.task({ result -> result.onSuccess { loaded ->
                if (readerDestroyed || isFinishing) return@onSuccess
                openTrace("chapter load complete index=$requestedChapter chars=${loaded.text.length}")
                if (document === doc && chapter == requestedChapter) {
                    showChapter(requestedChapter, fraction, direction)
                }
            }.onFailure { showFailure(it.message ?: "无法加载章节") } }) { doc.chapterAt(requestedChapter) }
            return
        }
        val item = doc.chapterAt(chapter)
        val imageEntry = item.imageEntry
        if (imageEntry != null) {
            richGeneration.incrementAndGet()
            textView?.clearRichImages()
            textView?.visibility = View.GONE; documentImageView?.visibility = View.VISIBLE
            composeStatus = "第 ${chapter + 1} 页 · 共 ${doc.chapters.size} 页"
            showFixedPage(doc, requestedChapter, imageEntry, direction)
        } else if (item.richText != null) {
            documentImageView?.visibility = View.GONE; textView?.visibility = View.VISIBLE
            val rich = requireNotNull(item.richText)
            val run = richGeneration.incrementAndGet()
            val imageTarget = (textView?.width ?: resources.displayMetrics.widthPixels).coerceAtLeast(720) * 2
            textView?.setChapter(item.title, rich, emptyMap(), fraction, requestedChapter != previousChapter, direction)
            applyAnnotationRanges()
            preloadTextAround(doc, requestedChapter)
            if (rich.imageEntries.isEmpty()) {
                openTrace("first rich text committed index=$requestedChapter chars=${item.text.length} pages=${textView?.pageCount}")
            } else {
                composeStatus = "正在加载章节图片"
                LumosSession.task({ result ->
                    result.onSuccess { images ->
                        if (readerDestroyed || isFinishing || richGeneration.get() != run || document !== doc || chapter != requestedChapter) {
                            images.values.distinct().forEach { bitmap -> if (!bitmap.isRecycled) bitmap.recycle() }
                            return@onSuccess
                        }
                        textView?.setRichImages(images)
                        applyAnnotationRanges()
                        openTrace("first rich text committed index=$requestedChapter chars=${item.text.length} images=${images.size} pages=${textView?.pageCount}")
                    }.onFailure { error -> showFailure(error.message ?: "无法加载章节图片") }
                }) { loadRichImages(doc, rich, imageTarget) }
            }
        } else {
            richGeneration.incrementAndGet()
            documentImageView?.visibility = View.GONE; textView?.visibility = View.VISIBLE
            textView?.setChapter(item.title, item.text, fraction, requestedChapter != previousChapter, direction)
            applyAnnotationRanges()
            openTrace("first text committed index=$requestedChapter chars=${item.text.length} pages=${textView?.pageCount}")
            preloadTextAround(doc, requestedChapter)
        }
    }

    private fun loadRichImages(doc: NativeDocument, rich: xyz.alumos.lumosreader.reader.nativeview.NativeRichText, targetSide: Int): Map<String, android.graphics.Bitmap> = buildMap {
        var usedBytes = 0
        rich.imageEntries.forEach { entry ->
            val bitmap = runCatching { doc.resource(entry) }
                .getOrNull()
                ?.let { bytes ->
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply {
                        inSampleSize = imageSampleSize(maxOf(bounds.outWidth, bounds.outHeight), targetSide)
                        inPreferredConfig = android.graphics.Bitmap.Config.ARGB_8888
                    })
                }
            if (bitmap == null) return@forEach
            val allocation = bitmap.allocationByteCount
            if (usedBytes + allocation > RICH_IMAGE_MEMORY_BUDGET_BYTES) {
                bitmap.recycle()
            } else {
                put(entry, bitmap)
                usedBytes += allocation
            }
        }
    }

    /** Preloads only adjacent text chapters after the current chapter is visible. */
    private fun preloadTextAround(doc: NativeDocument, current: Int) {
        if (!doc.isLazy) return
        listOf(current + 1, current - 1).forEach { target ->
            if (target !in doc.chapters.indices || doc.isChapterLoaded(target) || !textChapterLoading.add(target)) return@forEach
            LumosSession.task({ result ->
                textChapterLoading.remove(target)
                result.onFailure { Log.d("LumosReader", "chapter prefetch skipped index=$target", it) }
            }) { doc.chapterAt(target); Unit }
        }
    }

    private fun showFixedPage(doc: NativeDocument, target: Int, entry: String, direction: Int) {
        val run = fixedPageGeneration.incrementAndGet()
        fixedPageCache.remove(target)?.let { bitmap ->
            Log.i("LumosComic", "fixed memory hit target=$target")
            documentImageView?.swapPage(bitmap, direction)
            updateFixedPageProgress(doc, target)
            preloadFixedAround(doc, target)
            return
        }
        Log.i("LumosComic", "fixed load target=$target generation=$run entry=$entry")
        LumosSession.task({ result -> result.onSuccess { bitmap ->
            if (fixedPageGeneration.get() != run || chapter != target) bitmap.recycle()
            else {
                documentImageView?.swapPage(bitmap, direction)
                updateFixedPageProgress(doc, target)
                composeStatus = "第 ${target + 1} 页 · 共 ${doc.chapters.size} 页"
                Log.i("LumosComic", "fixed commit target=$target display=${target + 1}/${doc.chapters.size}")
                preloadFixedAround(doc, target)
            }
        }.onFailure { showFailure(it.message ?: "无法解码图片页") } }) { decodeFixedPage(doc, target) }
    }

    private fun updateFixedPageProgress(doc: NativeDocument, target: Int) {
        currentProgress = pageProgress(target, doc.chapters.size)
        currentLocator = target.toString()
        composeProgress = currentProgress
        composeStatus = "${target + 1} / ${doc.chapters.size}"
        LumosSession.saveProgress(book.id, currentProgress, currentLocator)
    }

    private fun preloadFixedAround(doc: NativeDocument, current: Int) {
        preloadFixed(doc, current + 1)
        preloadFixed(doc, current - 1)
    }

    private fun preloadFixed(doc: NativeDocument, target: Int) {
        if (target !in doc.chapters.indices || target in fixedPageCache || !fixedPageLoading.add(target)) return
        LumosSession.task({ result ->
            fixedPageLoading.remove(target)
            result.onSuccess { bitmap ->
                fixedPageCache.put(target, bitmap)?.takeIf { !it.isRecycled }?.recycle()
                Log.d("LumosComic", "fixed prefetched target=$target")
            }.onFailure { Log.w("LumosComic", "fixed prefetch failed target=$target", it) }
        }) { decodeFixedPage(doc, target) }
    }

    private fun decodeFixedPage(doc: NativeDocument, target: Int): android.graphics.Bitmap {
        val item = doc.chapterAt(target)
        val entry = requireNotNull(item.imageEntry) { "该章节不是图片页" }
        val bytes = if (doc.isLazy) doc.resource(entry) else LocalBookParser.image(requireNotNull(documentFile), entry)
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: error("图片页格式无效")
    }

    private fun onTextLocation(page: Int, total: Int) {
        val chapters = document?.chapters?.size ?: 1
        val pageFraction = if (total <= 1) 0.0 else page.toDouble() / (total - 1)
        currentProgress = (chapter + pageFraction) / chapters
        currentLocator = "$chapter:$pageFraction"
        composeProgress = currentProgress
        composeStatus = "第 ${chapter + 1}/$chapters 章 · ${document?.chapters?.getOrNull(chapter)?.title.orEmpty()} · 本章 ${page + 1}/$total 页"
        LumosSession.saveProgress(book.id, currentProgress, currentLocator)
    }

    private fun previous() { textView?.let { if (document?.chapters?.getOrNull(chapter)?.imageEntry != null) { if (chapter > 0) showChapter(chapter - 1, 1.0) } else if (it.page > 0) it.previous() else if (chapter > 0) showChapter(chapter - 1, 1.0) } ?: (comic?.previous() ?: pdf?.previous()) }
    private fun next() { textView?.let { if (document?.chapters?.getOrNull(chapter)?.imageEntry != null) { if (chapter + 1 < (document?.chapters?.size ?: 0)) showChapter(chapter + 1) } else it.next() } ?: (comic?.next() ?: pdf?.next()) }
    private fun seekTo(value: Double, locator: String = book.locator) { textView?.let { val count = document?.chapters?.size ?: 1; if (book.fixedLayout) showChapter((if (locator.isBlank()) seekPagePosition(value, count) else restorePagePosition(locator, value, count)) ?: 0) else { val position = if (locator.isBlank()) seekChapterPosition(value, count) else restoreChapterPosition(locator, value, count); showChapter(position.chapter, position.fraction) } } ?: pdf?.let { controller -> controller.show((if (locator.isBlank()) seekPagePosition(value, controller.count) else restorePagePosition(locator, value, controller.count)) ?: 0) } }

    private fun openTrace(message: String) {
        Log.i("LumosOpen", "+${SystemClock.elapsedRealtime() - openStartedAt}ms $message book=${book.id}")
    }

    private fun applyAndSave() {
        settingsStore.save(settings)
        textView?.let(::applyTextSettings)
        pageView?.setPageAnimation(activeAnimation())
        documentImageView?.setPageAnimation(activeAnimation())
    }

    private fun builtInTemplates(): List<Pair<String, ReaderSettings>> = builtInReaderTemplates(settings, einkMode)

    private fun applyTextSettings(view: NativeTextPageView) {
        val background = when (if (einkMode) "white" else settings.background) {
            "black" -> Color.rgb(18, 20, 18)
            "green" -> Color.rgb(232, 241, 229)
            else -> Color.WHITE
        }
        val foreground = if (background == Color.rgb(18, 20, 18)) Color.WHITE else Color.BLACK
        stage.setBackgroundColor(background)
        window.statusBarColor = background; window.navigationBarColor = background
        window.decorView.systemUiVisibility = if (foreground == Color.BLACK) View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR else 0
        val fonts = fontStorage.list()
        view.setPageAnimation(activeAnimation())
        fun typeface(name: String): Typeface? {
            if (name.isBlank()) return null
            loadedTypefaces[name]?.let { return it }
            val loaded = fonts.firstOrNull { fontKey(it.name) == fontKey(name) }?.let { font -> runCatching { fontStorage.open(font).use { it.typeface() } }.getOrNull() }
            if (loaded != null) loadedTypefaces[name] = loaded
            return loaded
        }
        view.applyStyle(NativeTextPageView.Style(
            textSizeSp = settings.fontSize.toFloat(), lineSpacing = settings.lineSpacing,
            leftPaddingDp = if (settings.customMargins) settings.leftMargin else settings.margin,
            rightPaddingDp = if (settings.customMargins) settings.rightMargin else settings.margin,
            topPaddingDp = if (settings.customMargins) settings.topMargin else 24,
            bottomPaddingDp = if (settings.customMargins) settings.bottomMargin else 28,
            alignment = settings.alignment,
            letterSpacing = if (settings.customSpacing) settings.letterSpacing else 0f,
            wordSpacing = if (settings.customSpacing) settings.wordSpacing else 1f,
            paragraphSpacingDp = if (settings.customSpacing) settings.paragraphSpacing else 0f,
            indentCharacters = settings.indent,
            textTypeface = typeface(settings.fontName), titleTypeface = typeface(settings.titleFontName),
            backgroundColor = background, textColor = foreground,
        ))
        applyAnnotationRanges()
    }

    private fun showFailure(message: String) { stage.removeAllViews(); stage.addView(TextView(this).apply { text = "$message\n\n返回书库"; gravity = Gravity.CENTER; textSize = 16f; setTextColor(Color.BLACK); setOnClickListener { finish() } }, FrameLayout.LayoutParams(-1, -1)) }
    private fun activeAnimation() = if (einkMode) "none" else settings.animation
    private fun saveCurrentProgress() = LumosSession.saveProgress(book.id, currentProgress, currentLocator, immediate = true)

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean = when (keyCode) {
        KeyEvent.KEYCODE_VOLUME_UP -> { previous(); true }
        KeyEvent.KEYCODE_VOLUME_DOWN -> { next(); true }
        else -> super.onKeyDown(keyCode, event)
    }
    override fun onDestroy() {
        readerDestroyed = true
        fixedPageGeneration.incrementAndGet()
        richGeneration.incrementAndGet()
        fixedPageCache.values.forEach { it.takeIf { bitmap -> !bitmap.isRecycled }?.recycle() }
        fixedPageCache.clear(); fixedPageLoading.clear()
        comic?.close(); pdf?.close(); saveCurrentProgress(); LumosSession.task<Unit>({}) { cache.trim() }
        LumosSession.addReadingTime(book.id, ((System.currentTimeMillis() - startedAt) / 1000).toInt().coerceIn(1, 300))
        super.onDestroy()
    }

    private fun isEInkDevice(): Boolean = getSharedPreferences("lumos_connection", MODE_PRIVATE).getBoolean("force_eink", false)
}

private class PdfController(private val descriptor: ParcelFileDescriptor, private val disposable: File?, private val rangeSource: AutoCloseable?, private val view: BitmapPageView, private val eink: xyz.alumos.lumosreader.reader.nativeview.EInkController, private val position: (Int, Int) -> Unit) : AutoCloseable {
    private val renderer = PdfRenderer(descriptor); val count get() = renderer.pageCount; private var requested = 0; private val generation = AtomicInteger()
    fun previous() = show(requested - 1); fun next() = show(requested + 1)
    fun show(target: Int) {
        if (target !in 0 until count) return
        val direction = target.compareTo(requested)
        requested = target
        val run = generation.incrementAndGet()
        val width = view.width.coerceAtLeast(1200)
        LumosSession.task({ result -> result.onSuccess { bitmap ->
            if (generation.get() != run) bitmap.recycle()
            else { view.swapPage(bitmap, direction); eink.onPageTurn(view); position(target + 1, count) }
        } }) { synchronized(renderer) { renderer.openPage(target).use { page ->
            val height = (width * page.height.toFloat() / page.width).toInt()
            android.graphics.Bitmap.createBitmap(width, height, android.graphics.Bitmap.Config.RGB_565).also {
                page.render(it, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            }
        } } }
    }
    override fun close() { generation.incrementAndGet(); synchronized(renderer) { renderer.close() }; descriptor.close(); rangeSource?.close(); disposable?.delete() }
}

@androidx.annotation.RequiresApi(26)
private class RangePdfSource(activity: Activity, private val path: String, private val size: Long) : ProxyFileDescriptorCallback(), AutoCloseable {
    private val thread = HandlerThread("lumos-pdf-range").apply { start() }; private val chunks = object : LinkedHashMap<Long, ByteArray>(5, .75f, true) { override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, ByteArray>?) = size > 4 }
    val descriptor: ParcelFileDescriptor = activity.getSystemService(StorageManager::class.java).openProxyFileDescriptor(ParcelFileDescriptor.MODE_READ_ONLY, this, Handler(thread.looper))
    override fun onGetSize() = size
    @Synchronized override fun onRead(offset: Long, requested: Int, data: ByteArray): Int { if (offset >= size) return 0; val count = minOf(requested.toLong(), size - offset).toInt(); var copied = 0; try { while (copied < count) { val absolute = offset + copied; val start = absolute / CHUNK * CHUNK; val chunk = chunks[start] ?: LumosSession.rangeBlocking(path, start, minOf(size - 1, start + CHUNK - 1)).also { chunks[start] = it }; val inside = (absolute - start).toInt(); val amount = minOf(count - copied, chunk.size - inside); if (amount <= 0) break; chunk.copyInto(data, copied, inside, inside + amount); copied += amount }; return copied } catch (_: Exception) { throw ErrnoException("pdf range read", OsConstants.EIO) } }
    override fun onRelease() = chunks.clear(); override fun close() { thread.quitSafely(); chunks.clear() }
    companion object { private const val CHUNK = 64L * 1024L }
}
