package xyz.alumos.lumosreader

import android.Manifest
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.setContent
import androidx.activity.OnBackPressedCallback
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import xyz.alumos.lumosreader.core.LumosSession
import xyz.alumos.lumosreader.reader.nativeview.LocalBookParser
import uniffi.lumos_core.Book
import uniffi.lumos_core.Bookshelf
import uniffi.lumos_core.ReadingStats
import uniffi.lumos_core.ServerFont
import uniffi.lumos_core.ServerInfo
import uniffi.lumos_core.ShelvesState
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

private enum class AppPage { CONNECTION, LOGIN, LIBRARY, SETTINGS, STATS, FONTS, CACHE, SHELVES, ABOUT }

class MainActivity : ComponentActivity() {
    private val readerCache by lazy { ReaderCache(this) }
    private val fontStorage by lazy { FontStorage(this) }
    private val updateStorage by lazy { UpdateStorage(this) }
    private val warmupHandler = Handler(Looper.getMainLooper())
    private var indexWarmup: Runnable? = null
    private val prefs by lazy { getSharedPreferences("lumos_connection", MODE_PRIVATE) }
    private val secureCookie by lazy { SecureCookieStore(this) }
    private var page by mutableStateOf(AppPage.CONNECTION)
    private var loading by mutableStateOf(false)
    private var error by mutableStateOf("")
    private var banner by mutableStateOf<String?>(null)
    private var scanning by mutableStateOf(false)
    private var books by mutableStateOf<List<Book>>(emptyList())
    private var detailsBook by mutableStateOf<Book?>(null)
    private var actionItem by mutableStateOf<LibraryItem?>(null)
    private var cacheVolumes by mutableStateOf<List<Book>?>(null)
    private var cacheSelection by mutableStateOf<Set<String>>(emptySet())
    private var cachedBookIds by mutableStateOf<Set<String>>(emptySet())
    private var cacheStateGeneration = 0L
    private var cacheBusyIds by mutableStateOf<Set<String>>(emptySet())
    private var metadataBusyIds by mutableStateOf<Set<String>>(emptySet())
    private var server by mutableStateOf<ServerInfo?>(null)
    private var stats by mutableStateOf<ReadingStats?>(null)
    private var fonts by mutableStateOf<List<ServerFont>>(emptyList())
    private var localFonts by mutableStateOf<List<LocalFont>>(emptyList())
    private var shelves by mutableStateOf<ShelvesState?>(null)
    private var einkEnabled by mutableStateOf(false)
    private var autoScanStarted = false
    private var pendingCacheAction: (() -> Unit)? = null
    private var pendingStorageDeniedMessage = "未授予存储权限，无法缓存到 Download/LumosReader"
    private var pendingInstallUri: Uri? = null
    private var updateDownloadProgress by mutableIntStateOf(-1)
    private var updateDownloading by mutableStateOf(false)
    private val cachePermissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val action = pendingCacheAction.also { pendingCacheAction = null }
        if (granted) action?.invoke() else banner = pendingStorageDeniedMessage
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        einkEnabled = isEInk()
        refreshLocalFonts()
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = when (page) {
                AppPage.LIBRARY, AppPage.CONNECTION, AppPage.LOGIN -> finish()
                AppPage.SETTINGS -> showLibrary()
                else -> showSettings()
            }
        })
        setContent { LumosTheme(einkEnabled) { LumosApp() } }
        val address = prefs.getString("address", "").orEmpty()
        if (address.isBlank()) page = AppPage.CONNECTION else connect(address, secureCookie.read(), true)
    }

    override fun onResume() {
        super.onResume()
        pendingInstallUri?.takeIf { canInstallPackages() }?.let { uri ->
            pendingInstallUri = null
            launchInstaller(uri)
        }
        if (page == AppPage.LIBRARY && LumosSession.client != null && books.isNotEmpty()) loadBooks(false)
    }

    @Composable
    private fun LumosApp() {
        val snackbar = remember { SnackbarHostState() }
        LaunchedEffect(banner) {
            val text = banner ?: return@LaunchedEffect
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(text, duration = SnackbarDuration.Short)
            if (banner == text) banner = null
        }
        Box(Modifier.fillMaxSize()) {
            AnimatedContent(page, transitionSpec = {
                if (einkEnabled) EnterTransition.None togetherWith ExitTransition.None
                else (slideInHorizontally { it / 8 } + fadeIn()) togetherWith (slideOutHorizontally { -it / 8 } + fadeOut())
            }, label = "page") { currentPage -> when (currentPage) {
                AppPage.CONNECTION -> ConnectionScreen()
                AppPage.LOGIN -> LoginScreen()
                AppPage.LIBRARY -> LibraryScreen()
                AppPage.SETTINGS -> SettingsScreen()
                AppPage.STATS -> StatsScreen()
                AppPage.FONTS -> FontsScreen()
                AppPage.CACHE -> CacheScreen()
                AppPage.SHELVES -> ShelvesScreen()
                AppPage.ABOUT -> AboutScreen()
            } }
            if (loading) Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background.copy(alpha = .93f)) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                    CircularProgressIndicator(); Spacer(Modifier.height(16.dp)); Text("正在读取数据…")
                }
            }
            SnackbarHost(snackbar, Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(12.dp)) { data ->
                var upward by remember(data) { mutableFloatStateOf(0f) }
                Snackbar(snackbarData = data, containerColor = Color.Black, contentColor = Color.White, shape = LumosShape,
                    modifier = Modifier.pointerInput(data) { detectVerticalDragGestures(onVerticalDrag = { _, amount -> upward += amount }, onDragEnd = { if (upward < -32f) data.dismiss(); upward = 0f }) })
            }
        }
    }

    @Composable
    private fun ConnectionScreen() = CenteredPane {
        Text("微光阅", style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Bold)
        Text("连接你的书库", style = MaterialTheme.typography.titleLarge)
        var address by rememberSaveable { mutableStateOf(prefs.getString("address", "").orEmpty()) }
        OutlinedTextField(address, { address = it }, Modifier.fillMaxWidth(), label = { Text("服务器地址") }, placeholder = { Text("http://192.168.1.100:7767") }, singleLine = true)
        ErrorText()
        Button({ connect(address.trim(), null, false) }, Modifier.fillMaxWidth().height(50.dp), enabled = address.isNotBlank(), border = lumosBorder(einkEnabled), colors = lumosButtonColors(einkEnabled)) { Text("连接服务器") }
        Text("公网地址建议使用 HTTPS", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
    }

    @Composable
    private fun LoginScreen() = CenteredPane {
        Text(server?.name ?: "微光阅", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        Text("此服务器需要密码")
        var password by rememberSaveable { mutableStateOf("") }
        OutlinedTextField(password, { password = it }, Modifier.fillMaxWidth(), label = { Text("服务器密码") }, singleLine = true)
        ErrorText()
        Button({ login(password) }, Modifier.fillMaxWidth().height(50.dp), border = lumosBorder(einkEnabled), colors = lumosButtonColors(einkEnabled)) { Text("登录") }
        OutlinedButton(::disconnect, Modifier.fillMaxWidth().height(48.dp), border = lumosBorder(einkEnabled), colors = lumosOutlinedButtonColors(einkEnabled)) { Text("更换服务器") }
    }

    @OptIn(ExperimentalFoundationApi::class)
    @Composable
    private fun LibraryScreen() {
        var shelf by rememberSaveable { mutableStateOf("全部书架") }
        var category by rememberSaveable { mutableStateOf("全部分类") }
        var tagFilter by rememberSaveable { mutableStateOf("全部标签") }
        var favoriteOnly by rememberSaveable { mutableStateOf(false) }
        var query by rememberSaveable { mutableStateOf("") }
        val shelfNames = remember(books) { listOf("全部书架") + books.map(Book::shelf).filter(String::isNotBlank).distinct().sorted() }
        if (shelf !in shelfNames) shelf = "全部书架"
        val tagOptions = remember(books) { listOf("全部标签") + books.flatMap { it.tags }.distinct().sorted() }
        if (tagFilter !in tagOptions) tagFilter = "全部标签"
        val categoryNames = remember(books, shelf) { listOf("全部分类") + books.asSequence().filter { shelf == "全部书架" || it.shelf == shelf }.map { it.category.ifBlank { "未分类" } }.distinct().sorted().toList() }
        if (category !in categoryNames) category = "全部分类"
        val filtered = remember(books, shelf, category, query, favoriteOnly, tagFilter) {
            books.filter { book ->
                (shelf == "全部书架" || book.shelf == shelf) &&
                    (category == "全部分类" || (category == "未分类" && book.category.isBlank()) || book.category == category) &&
                    (query.isBlank() || "${book.title} ${book.author} ${book.series}".contains(query.trim(), true)) &&
                    (!favoriteOnly || book.favorite) &&
                    (tagFilter == "全部标签" || tagFilter in book.tags)
            }
        }
        val includeRecent = shelf == "全部书架" && category == "全部分类" && query.isBlank() && !favoriteOnly && tagFilter == "全部标签"
        val tablet = LocalConfiguration.current.smallestScreenWidthDp >= 600
        val focusManager = LocalFocusManager.current
        BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding().pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Final)
                    if (event.type == PointerEventType.Release && event.changes.none { it.isConsumed }) focusManager.clearFocus()
                }
            }
        }) {
            val wide = maxWidth >= 720.dp
            val controls: @Composable ColumnScope.() -> Unit = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("微光阅", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, maxLines = 1, modifier = Modifier.weight(1f))
                    if (einkEnabled) OutlinedButton({ scanLibrary() }, enabled = !scanning, contentPadding = PaddingValues(horizontal = 10.dp), border = lumosBorder(true), colors = lumosOutlinedButtonColors(true)) { Text(if (scanning) "扫描中" else "扫描") }
                    else FilledTonalButton({ scanLibrary() }, enabled = !scanning, contentPadding = PaddingValues(horizontal = 10.dp)) { Text(if (scanning) "扫描中" else "扫描") }
                    Spacer(Modifier.width(6.dp)); OutlinedButton(::showSettings, contentPadding = PaddingValues(horizontal = 10.dp), border = lumosBorder(einkEnabled), colors = lumosOutlinedButtonColors(einkEnabled)) { Text("设置") }
                }
                Spacer(Modifier.height(14.dp))
                if (!wide && tablet) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Box(Modifier.weight(1f)) { AdaptiveDropdown("书架", shelf, shelfNames) { shelf = it; category = "全部分类" } }
                        Box(Modifier.weight(1f)) { AdaptiveDropdown("分类", category, categoryNames) { category = it } }
                    }
                    Spacer(Modifier.height(10.dp))
                    AdaptiveDropdown("标签", tagFilter, tagOptions) { tagFilter = it }
                    Spacer(Modifier.height(10.dp)); FilterChip(favoriteOnly, { favoriteOnly = !favoriteOnly }, { Text("只看收藏") }, border = lumosBorder(einkEnabled), colors = lumosFilterChipColors(einkEnabled))
                    Spacer(Modifier.height(10.dp)); OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().heightIn(min = 52.dp), placeholder = { Text("搜索") }, singleLine = true, shape = LumosShape, keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }))
                } else if (!wide) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        AdaptiveDropdown("书架", shelf, shelfNames, Modifier.weight(1f), compact = true) { shelf = it; category = "全部分类" }
                        AdaptiveDropdown("分类", category, categoryNames, Modifier.weight(1f), compact = true) { category = it }
                        AdaptiveDropdown("标签", tagFilter, tagOptions, Modifier.weight(1f), compact = true) { tagFilter = it }
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedTextField(query, { query = it }, Modifier.weight(1f).height(48.dp), placeholder = { Text("搜索") }, singleLine = true, shape = LumosShape, keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }))
                        FilterChip(favoriteOnly, { favoriteOnly = !favoriteOnly }, { Text("收藏") }, border = lumosBorder(einkEnabled), colors = lumosFilterChipColors(einkEnabled))
                    }
                } else {
                    AdaptiveDropdown("书架", shelf, shelfNames) { shelf = it; category = "全部分类" }
                    Spacer(Modifier.height(10.dp)); AdaptiveDropdown("分类", category, categoryNames) { category = it }
                    Spacer(Modifier.height(10.dp)); AdaptiveDropdown("标签", tagFilter, tagOptions) { tagFilter = it }
                    Spacer(Modifier.height(10.dp)); FilterChip(favoriteOnly, { favoriteOnly = !favoriteOnly }, { Text("只看收藏") }, border = lumosBorder(einkEnabled), colors = lumosFilterChipColors(einkEnabled))
                    Spacer(Modifier.height(10.dp)); OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().heightIn(min = 52.dp), placeholder = { Text("搜索") }, singleLine = true, shape = LumosShape, keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }))
                }
                Spacer(Modifier.height(10.dp)); Text("${presentWorks(filtered, books).size} 部作品", style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (wide) Row(Modifier.fillMaxSize().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                Surface(Modifier.widthIn(min = 190.dp, max = 230.dp).fillMaxHeight(), shape = LumosShape, tonalElevation = if (einkEnabled) 0.dp else 2.dp, border = lumosBorder(einkEnabled)) {
                    Column(Modifier.padding(16.dp), content = controls)
                }
                LibraryPager(filtered, books, includeRecent, Modifier.weight(1f).fillMaxHeight())
            } else Column(Modifier.fillMaxSize().padding(16.dp)) {
                controls(); Spacer(Modifier.height(14.dp)); LibraryPager(filtered, books, includeRecent, Modifier.weight(1f))
            }
        }
        val currentDetailsBook = detailsBook?.let { canonicalBook(books, it) }
        if (currentDetailsBook != null) MetadataDialog(currentDetailsBook)
        actionItem?.let { BookActionDialog(it) }
        cacheVolumes?.let { VolumeCacheDialog(it) }
    }

    @Composable
    private fun BookActionDialog(item: LibraryItem) {
        val book = when (item) {
            is LibraryItem.BookEntry -> item.book
            is LibraryItem.SeriesEntry -> item.books.first()
        }
        val series = item as? LibraryItem.SeriesEntry
        val busy = when (item) {
            is LibraryItem.BookEntry -> book.id in cacheBusyIds
            is LibraryItem.SeriesEntry -> item.books.any { it.id in cacheBusyIds }
        }
        AlertDialog(
            onDismissRequest = { if (!busy) actionItem = null },
            title = { Text(if (series == null) "书籍操作" else "漫画操作") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(book.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (series != null) Text("${series.books.size} 卷 · 长按后可选择缓存卷册", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
                    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                TextButton({ detailsBook = book; actionItem = null }) { Text("查看元数据") }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton({
                        actionItem = null
                        if (series == null) {
                            if (book.id in cachedBookIds) deleteCachedBook(book)
                            else withCachePermission(action = { cacheBooksSequentially(listOf(book)) })
                        }
                        else openVolumeCache(series.books)
                    }, enabled = !busy) {
                        Text(if (series == null && book.id in cachedBookIds) "删除缓存" else if (series == null) "缓存全本" else "选择卷册缓存")
                    }
                    TextButton({ actionItem = null }, enabled = !busy) { Text("取消") }
                }
            },
        )
    }

    @Composable
    private fun VolumeCacheDialog(volumes: List<Book>) {
        val busy = volumes.any { it.id in cacheBusyIds }
        val ordered = remember(volumes) { volumes.sortedWith { left, right -> naturalCompare(left.fileName, right.fileName) } }
        AlertDialog(
            onDismissRequest = { if (!busy) { cacheVolumes = null; cacheSelection = emptySet() } },
            title = { Text("选择卷册缓存") },
            text = {
                LazyColumn(Modifier.heightIn(max = 460.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    items(ordered, key = Book::id) { book ->
                        val cached = book.id in cachedBookIds
                        val itemBusy = book.id in cacheBusyIds
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(
                                checked = book.id in cacheSelection,
                                onCheckedChange = { checked -> cacheSelection = if (checked) cacheSelection + book.id else cacheSelection - book.id },
                                enabled = !cached && !itemBusy,
                            )
                            Column(Modifier.weight(1f)) {
                                Text(book.fileName.substringBeforeLast('.'), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    when {
                                        itemBusy -> "正在缓存"
                                        cached -> "已缓存"
                                        book.progressTime.isBlank() -> "未阅读"
                                        else -> "已读 ${(book.progress * 100).toInt()}%"
                                    },
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontSize = 12.sp,
                                )
                            }
                            if (cached) TextButton({ deleteCachedBook(book) }, enabled = !itemBusy) { Text("删除") }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton({
                    val selected = ordered.filter { it.id in cacheSelection }
                    if (selected.isEmpty()) banner = "请先选择未缓存卷册"
                    else {
                        cacheVolumes = null
                        cacheSelection = emptySet()
                        withCachePermission(action = { cacheBooksSequentially(selected) })
                    }
                }, enabled = !busy) { Text("缓存所选") }
            },
            dismissButton = { TextButton({ cacheVolumes = null; cacheSelection = emptySet() }, enabled = !busy) { Text("关闭") } },
        )
    }

    @Composable
    private fun MetadataDialog(book: Book) {
        var favorite by remember(book.id, book.favorite) { mutableStateOf(book.favorite) }
        var tags by remember(book.id, book.tags) { mutableStateOf(book.tags.joinToString(", ")) }
        val busy = book.id in metadataBusyIds
        AlertDialog(
            onDismissRequest = { if (!busy) detailsBook = null },
            title = { Text(book.title) },
            text = {
                LazyColumn(Modifier.heightIn(max = 460.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(listOf(
                        "作者" to book.author,
                        "格式" to book.format.uppercase(),
                        "书架" to book.shelf,
                        "分类" to book.category,
                        "系列" to book.series,
                        "大小" to formatBytes(book.size.toLong()),
                        "修改时间" to book.modified,
                        "阅读进度" to "${(book.progress * 100).toInt()}%",
                        "阅读时长" to formatDuration(book.readingSeconds.toLong()),
                    )) { (label, value) -> Text("$label：${value.ifBlank { "—" }}", style = MaterialTheme.typography.bodySmall) }
                    item { Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(favorite, { favorite = it }); Text("收藏") } }
                    item { OutlinedTextField(tags, { tags = it }, Modifier.fillMaxWidth(), label = { Text("标签") }, supportingText = { Text("用逗号分隔") }) }
                }
            },
            confirmButton = {
                TextButton({ saveMetadata(book, favorite, tags.split(',', '，').map(String::trim).filter(String::isNotEmpty)) }, enabled = !busy) {
                    if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) else Text("保存")
                }
            },
            dismissButton = { TextButton({ detailsBook = null }, enabled = !busy) { Text("取消") } },
        )
    }

    @OptIn(ExperimentalFoundationApi::class)
    @Composable
    private fun LibraryPager(source: List<Book>, allBooks: List<Book>, includeRecent: Boolean, modifier: Modifier) {
        BoxWithConstraints(modifier) {
            val landscapeShape = maxWidth > maxHeight * 1.12f
            val minimumCardWidth = if (landscapeShape) 126.dp else 174.dp
            val columns = ((maxWidth + 16.dp) / (minimumCardWidth + 16.dp)).toInt().coerceIn(2, 7)
            val pages = remember(source, allBooks, includeRecent) { buildLibraryPages(source, allBooks, includeRecent) }
            if (pages.isEmpty()) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("没有符合条件的书籍", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            else {
                val state = rememberPagerState(pageCount = { pages.size })
                val pageKeys = remember(pages) { pages.map(LibraryPage::key) }
                LaunchedEffect(pageKeys) { state.scrollToPage(0) }
                HorizontalPager(state, Modifier.fillMaxSize(), pageSpacing = 12.dp, key = { pages[it].key }) { index ->
                    val page = pages[index]
                    Column(Modifier.fillMaxSize()) {
                        Text(page.title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                        Text(page.subtitle, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
                        Spacer(Modifier.height(10.dp))
                        LazyVerticalGrid(GridCells.Fixed(columns), Modifier.weight(1f).fillMaxWidth(), userScrollEnabled = true, verticalArrangement = Arrangement.spacedBy(10.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                            items(page.items, key = ::libraryKey) { item -> BookCard(item, Modifier) }
                        }
                    }
                }
            }
        }
    }

    @OptIn(ExperimentalFoundationApi::class)
    @Composable
    private fun BookCard(item: LibraryItem, modifier: Modifier) {
        val book = when (item) { is LibraryItem.BookEntry -> item.book; is LibraryItem.SeriesEntry -> item.books.first() }
        val title = if (item is LibraryItem.SeriesEntry) item.name else book.title
        val subtitle = if (item is LibraryItem.SeriesEntry) "${item.books.size} 卷" else "${(book.progress * 100).toInt()}% · ${book.author.ifBlank { book.format.uppercase() }}"
        val allFavorite = item is LibraryItem.SeriesEntry && item.books.all(Book::favorite)
        val partialFavorite = item is LibraryItem.SeriesEntry && !allFavorite && item.books.any(Book::favorite)
        val markedFavorite = allFavorite || item is LibraryItem.BookEntry && book.favorite
        val busy = when (item) { is LibraryItem.BookEntry -> book.id in metadataBusyIds; is LibraryItem.SeriesEntry -> item.books.any { it.id in metadataBusyIds } }
        Column(modifier.fillMaxWidth().combinedClickable(
            onClick = {
                if (item is LibraryItem.SeriesEntry) { LumosSession.selectedCollection = item.books.sortedBy(Book::fileName); startActivity(Intent(this, SeriesActivity::class.java)) }
                else openBook(book)
            },
            onLongClick = { actionItem = item },
        )) {
            Box(Modifier.fillMaxWidth().aspectRatio(.68f)) {
                Surface(Modifier.fillMaxSize(), shape = LumosShape, border = lumosBorder(einkEnabled), tonalElevation = if (einkEnabled) 0.dp else 1.dp) {
                    Cover(book, Modifier.fillMaxSize())
                }
                Box(
                    Modifier.align(Alignment.TopEnd)
                        .padding(6.dp)
                        .size(42.dp)
                        .background(if (einkEnabled) Color.Black else Color.Black.copy(alpha = .62f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    IconButton({
                        if (!busy) {
                            if (item is LibraryItem.SeriesEntry) saveSeriesMetadata(item.books, !allFavorite)
                            else saveMetadata(book, !book.favorite, book.tags)
                        }
                    }, Modifier.fillMaxSize().semantics { contentDescription = if (busy) "保存中" else if (markedFavorite) "取消收藏" else "收藏" }, enabled = true) {
                        if (busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = Color.White)
                        else Text(
                            favoriteMarker(markedFavorite, partialFavorite),
                            color = if (einkEnabled) Color.White else if (markedFavorite || partialFavorite) Color(0xFFFFE600) else Color.White,
                            fontSize = 24.sp,
                        )
                    }
                }
            }
            Spacer(Modifier.height(5.dp)); Text(title, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 13.sp, lineHeight = 16.sp)
            Spacer(Modifier.height(1.dp)); Text(subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 10.sp, lineHeight = 12.sp)
        }
    }

    @Composable
    private fun SettingsScreen() {
        val entries = listOf(
            Triple("阅读统计", "阅读时长、趋势与常读书籍", ::loadStats), Triple("书架管理", "同步目录、分类和类型", ::loadShelves),
            Triple("字体库", "下载、上传和删除本地字体", ::loadFonts), Triple("缓存管理", "查看占用并设置容量上限", { page = AppPage.CACHE }),
        )
        Scaffold { padding -> BoxWithConstraints(Modifier.fillMaxSize().padding(padding).safeDrawingPadding().padding(16.dp)) {
            val wide = maxWidth >= 720.dp
            Column(Modifier.fillMaxSize()) {
                Text("设置", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(14.dp))
                LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (wide) items(entries.chunked(2)) { row -> Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) { row.forEach { (title, body, action) -> Box(Modifier.weight(1f)) { SettingsCard(title, body, action) } }; if (row.size == 1) Spacer(Modifier.weight(1f)) } }
                    else items(entries) { (title, body, action) -> SettingsCard(title, body, action) }
                    item { Card(border = lumosBorder(einkEnabled)) { Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) { Column(Modifier.weight(1f)) { Text("E‑INK 模式", fontWeight = FontWeight.Bold); Text(if (einkEnabled) "纯黑白与统一描边" else "关闭后使用系统莫奈动态取色", fontSize = 12.sp) }; Switch(einkEnabled, { enabled -> einkEnabled = enabled; prefs.edit().putBoolean("force_eink", enabled).apply() }) } } }
                }
                Spacer(Modifier.height(12.dp))
                if (wide) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    BlackBackButton("返回书库", ::showLibrary, Modifier.weight(1f))
                    OutlinedButton({ page = AppPage.ABOUT }, Modifier.weight(1f).height(48.dp), shape = LumosShape, border = lumosBorder(einkEnabled), colors = lumosOutlinedButtonColors(einkEnabled)) { Text("关于微光阅") }
                    OutlinedButton(::disconnect, Modifier.weight(1f).height(48.dp), shape = LumosShape, border = lumosBorder(einkEnabled), colors = lumosOutlinedButtonColors(einkEnabled)) { Text("更换服务器") }
                } else Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    BlackBackButton("返回书库", ::showLibrary)
                    OutlinedButton({ page = AppPage.ABOUT }, Modifier.fillMaxWidth().height(48.dp), shape = LumosShape, border = lumosBorder(einkEnabled), colors = lumosOutlinedButtonColors(einkEnabled)) { Text("关于微光阅") }
                    OutlinedButton(::disconnect, Modifier.fillMaxWidth().height(48.dp), shape = LumosShape, border = lumosBorder(einkEnabled), colors = lumosOutlinedButtonColors(einkEnabled)) { Text("更换服务器") }
                }
            }
        } }
    }

    @Composable private fun SettingsCard(title: String, body: String, action: () -> Unit) = Card(Modifier.fillMaxWidth().clickable(onClick = action), border = lumosBorder(einkEnabled)) {
        Column(Modifier.padding(18.dp)) { Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold); Spacer(Modifier.height(4.dp)); Text(body, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp) }
    }

    @Composable
    private fun AboutScreen() {
        var checking by remember { mutableStateOf(false) }
        var updateMessage by remember { mutableStateOf("") }
        var releaseUrl by remember { mutableStateOf<String?>(null) }
        var availableUpdate by remember { mutableStateOf<ReleaseInfo?>(null) }
        Scaffold { padding -> Column(Modifier.fillMaxSize().padding(padding).safeDrawingPadding().padding(16.dp)) {
            Text("关于微光阅", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(14.dp))
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item { Card(Modifier.fillMaxWidth(), border = lumosBorder(einkEnabled)) { Column(Modifier.padding(20.dp)) {
                    Text("微光阅 LumosReader", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(8.dp)); Text("一个面向个人书库的开源阅读器，提供 Web 与 Android 客户端，支持 EPUB、漫画、阅读进度同步、自定义字体及 E‑INK 显示。", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(12.dp)); Text("当前客户端版本：${currentVersionName()}", fontWeight = FontWeight.SemiBold)
                } } }
                item { OutlinedButton({ openExternal(PROJECT_URL) }, Modifier.fillMaxWidth().height(50.dp), shape = LumosShape, border = lumosBorder(einkEnabled), colors = lumosOutlinedButtonColors(einkEnabled)) { Text("打开 GitHub 项目主页") } }
                item { Button({
                    checking = true; updateMessage = ""; releaseUrl = null; availableUpdate = null
                    checkForUpdates { result -> checking = false; result.onSuccess { info ->
                        releaseUrl = info.url
                        val current = currentVersionName()
                        updateMessage = when {
                            isVersionNewer(info.version, current) -> {
                                val abi = deviceUpdateAbi()
                                val asset = abi?.let { selectUpdateAsset(info.assets, it) }
                                availableUpdate = if (asset != null) info else null
                                if (asset == null) "发现新版本 ${info.version}，未找到适配当前设备的 APK" else "发现新版本 ${info.version}"
                            }
                            current.contains('-') -> "当前为开发版 $current；GitHub 最新正式版为 ${info.version}"
                            else -> "已是最新版本（$current）"
                        }
                    }.onFailure { updateMessage = "检查失败：${it.message ?: "无法访问 GitHub Releases"}" } }
                }, Modifier.fillMaxWidth().height(50.dp), enabled = !checking, shape = LumosShape, border = lumosBorder(einkEnabled), colors = lumosButtonColors(einkEnabled)) { if (checking) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp) else Text("检查更新") } }
                if (updateMessage.isNotBlank()) item { Card(Modifier.fillMaxWidth(), border = lumosBorder(einkEnabled)) { Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(updateMessage, Modifier.weight(1f))
                    val info = availableUpdate
                    val abi = deviceUpdateAbi()
                    val asset = if (info != null && abi != null) selectUpdateAsset(info.assets, abi) else null
                    if (info != null && asset != null && abi != null) {
                        if (updateDownloading) {
                            if (updateDownloadProgress >= 0) CircularProgressIndicator({ updateDownloadProgress / 100f }, Modifier.size(38.dp))
                            else CircularProgressIndicator(Modifier.size(38.dp))
                        } else TextButton({ downloadUpdate(info, asset, abi) }) { Text("下载更新") }
                    } else releaseUrl?.takeIf { updateMessage.startsWith("发现新版本") }?.let { url -> TextButton({ openExternal(url) }) { Text("查看 Release") } }
                } } }
            }
            Spacer(Modifier.height(10.dp)); BlackBackButton("返回设置", ::showSettings)
        } }
    }

    @Composable
    private fun StatsScreen() = ResponsivePage("阅读统计", onBack = ::showSettings, bottom = { BlackBackButton("返回设置", ::showSettings) }) { wide ->
        val value = stats
        if (value == null) Text("暂无统计数据") else if (wide) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            Column(Modifier.weight(1f)) { StatSummary(value); Spacer(Modifier.height(16.dp)); ReadingChart(value, Modifier.fillMaxWidth().height(210.dp)) }
            Column(Modifier.weight(1f)) { Text("读得最多", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold); Spacer(Modifier.height(10.dp)); TopBooks(value) }
        } else Column { StatSummary(value); Spacer(Modifier.height(16.dp)); ReadingChart(value, Modifier.fillMaxWidth().height(220.dp)); Spacer(Modifier.height(18.dp)); Text("读得最多", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold); Spacer(Modifier.height(10.dp)); TopBooks(value) }
    }

    @Composable private fun StatSummary(value: ReadingStats) = Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        listOf("今日阅读" to value.todaySeconds.toLong(), "累计阅读" to value.totalSeconds.toLong()).forEach { (label, seconds) -> Card(Modifier.weight(1f), border = lumosBorder(einkEnabled)) { Column(Modifier.padding(16.dp)) { Text(label, fontSize = 12.sp); Text(formatDuration(seconds), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold) } } }
    }
    @Composable private fun ReadingChart(value: ReadingStats, modifier: Modifier) = Card(modifier, border = lumosBorder(einkEnabled)) {
        val days = remember(value.days) { fillLastThirtyDays(value.days) }
        val max = days.maxOfOrNull { it.second }?.coerceAtLeast(1) ?: 1
        val total = days.sumOf { it.second }
        val activeDays = days.count { it.second > 0 }
        val dailyAverage = if (activeDays == 0) 0 else total / activeDays
        val primary = MaterialTheme.colorScheme.primary
        val grid = MaterialTheme.colorScheme.outlineVariant
        Column(Modifier.padding(14.dp)) { Text("近 30 日", fontWeight = FontWeight.Bold); Text("每日阅读分钟数", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("累计 ${formatDuration(total)}", fontSize = 11.sp)
                Text("活跃 $activeDays 天", fontSize = 11.sp)
                Text("日均 ${dailyAverage / 60} 分钟", fontSize = 11.sp)
            }
            Canvas(Modifier.fillMaxWidth().weight(1f).padding(top = 14.dp, bottom = 18.dp)) {
                val step = size.width / (days.size - 1).coerceAtLeast(1); val bottom = size.height
                for (level in 0..2) { val y = bottom * level / 2f; drawLine(grid, androidx.compose.ui.geometry.Offset(0f, y), androidx.compose.ui.geometry.Offset(size.width, y), 1f) }
                val points = days.mapIndexed { i, item -> androidx.compose.ui.geometry.Offset(i * step, bottom - bottom * item.second / max) }
                points.zipWithNext().forEach { (a, b) -> drawLine(primary, a, b, 4f) }
                points.forEach { drawCircle(primary, 4f, it) }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { Text(days.first().first.substring(5), fontSize = 10.sp); Text("峰值 ${max / 60} 分钟", fontSize = 10.sp); Text(days.last().first.substring(5), fontSize = 10.sp) }
        }
    }
    @Composable private fun TopBooks(value: ReadingStats) = Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { value.books.take(6).forEach { item -> val book = books.firstOrNull { it.id == item.bookId }; Card(border = lumosBorder(einkEnabled)) { Row(Modifier.fillMaxWidth().padding(9.dp), verticalAlignment = Alignment.CenterVertically) { if (book != null) Cover(book, Modifier.size(42.dp, 58.dp).clip(LumosShape)); Spacer(Modifier.width(12.dp)); Column { Text(item.title, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis); Text(formatDuration(item.seconds.toLong()), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) } } } } }

    @Composable
    private fun FontsScreen() = ResponsivePage("字体库", onBack = ::showSettings, bottom = { BlackBackButton("返回设置", ::showSettings) }) { _ ->
        val storage = fontStorage
        val locals = localFonts
        val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(::uploadFont) }
        val directoryPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri == null) return@rememberLauncherForActivityResult
            if (storage.grantDirectory(uri)) refreshLocalFonts() else banner = "无法保存字体目录授权"
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton({ picker.launch(arrayOf("font/ttf", "font/otf", "font/woff", "font/woff2", "application/octet-stream")) }, Modifier.weight(1f), border = lumosBorder(einkEnabled), colors = lumosOutlinedButtonColors(einkEnabled)) { Text("上传字体") }
            OutlinedButton({ directoryPicker.launch(storage.pickerUri()) }, Modifier.weight(1f), border = lumosBorder(einkEnabled), colors = lumosOutlinedButtonColors(einkEnabled)) { Text(if (storage.hasDirectoryAccess()) "更换字体目录" else "授权字体目录") }
        }
        Text(if (storage.hasDirectoryAccess()) "已授权目录，启动时会自动读取其中的字体" else "Android 需要一次授权才能读取你手动放入的字体；授权后会自动读取", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
        Spacer(Modifier.height(12.dp))
        val entries = mergeFonts(fonts, locals)
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { entries.forEach { entry ->
            val name = entry.name
            val remote = entry.remote
            val local = entry.local
            val installed = local != null
            var progress by remember(fontKey(name)) { mutableIntStateOf(-1) }
            Card(border = lumosBorder(einkEnabled)) { Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Aa", style = MaterialTheme.typography.headlineSmall); Spacer(Modifier.width(14.dp)); Column(Modifier.weight(1f)) { Text(name, fontWeight = FontWeight.Bold, maxLines = 1); Text(when { remote == null -> "本地字体 · ${formatBytes(local?.size ?: 0)}"; installed -> "云端字体 · 本地已存在 · ${formatBytes(local.size)}"; else -> "云端字体 · 未下载 · ${formatBytes(remote.size.toLong())}" }, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                if (progress >= 0) CircularProgressIndicator({ progress / 100f }, Modifier.size(38.dp))
                else if (installed) TextButton({ storage.delete(local.name); refreshLocalFonts() }) { Text("删除") }
                else TextButton({ remote?.let { serverFont -> progress = 0; LumosSession.bytesWithProgress(serverFont.url, serverFont.size.toLong(), { progress = it }) { result -> result.onSuccess { storage.save(name, it); refreshLocalFonts(); progress = -1 }.onFailure { progress = -1; banner = LumosSession.friendlyError(it) } } } }) { Text("下载") }
            } }
        } }
    }

    @Composable
    private fun CacheScreen() = ResponsivePage("缓存管理", onBack = ::showSettings, bottom = { BlackBackButton("返回设置", ::showSettings) }) { _ ->
        val cache = remember { ReaderCache(this@MainActivity) }
        var size by remember { mutableLongStateOf(0L) }
        var limit by remember { mutableLongStateOf(cache.limitBytes) }
        var busy by remember { mutableStateOf(true) }
        fun refresh() {
            busy = true
            LumosSession.task({ result ->
                busy = false
                result.onSuccess { size = it }.onFailure { banner = "缓存统计失败：${LumosSession.friendlyError(it)}" }
            }) { cache.totalSizeBytes() }
        }
        LaunchedEffect(cache) { refresh() }
        Card(border = lumosBorder(einkEnabled)) { Column(Modifier.fillMaxWidth().padding(18.dp)) { Text("当前缓存", color = MaterialTheme.colorScheme.onSurfaceVariant); Text(formatBytes(size), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold); Text("上限 ${formatBytes(limit)}") } }
        Spacer(Modifier.height(14.dp)); Text("缓存上限", fontWeight = FontWeight.Bold)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { items(listOf(200L, 500L, 1024L, 2048L)) { mb -> FilterChip(limit == mb * ReaderCache.MB, {
            limit = mb * ReaderCache.MB
            busy = true
            LumosSession.task({ result ->
                busy = false
                result.onSuccess { size = it }.onFailure { banner = "缓存统计失败：${LumosSession.friendlyError(it)}" }
            }) { cache.limitBytes = limit; cache.totalSizeBytes() }
        }, { Text(if (mb >= 1024) "${mb / 1024} GB" else "$mb MB") }, enabled = !busy, border = lumosBorder(einkEnabled), colors = lumosFilterChipColors(einkEnabled)) } }
        Spacer(Modifier.height(14.dp)); Button({
            busy = true
            LumosSession.task({ result ->
                busy = false
                result.onSuccess { (cleared, currentSize) ->
                    size = currentSize
                    banner = if (cleared) "缓存已清理" else "缓存清理不完整"
                }.onFailure { banner = "缓存清理失败：${LumosSession.friendlyError(it)}" }
            }) { cache.clearAll() to cache.totalSizeBytes() }
        }, enabled = !busy, border = lumosBorder(einkEnabled), colors = if (einkEnabled) ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color.Black) else ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)) { Text("清理全部缓存") }
    }

    @Composable
    private fun ShelvesScreen() = ResponsivePage("书架管理", onBack = ::showSettings, bottom = { BlackBackButton("返回设置", ::showSettings) }) { wide ->
        val state = shelves
        if (state == null) Text("暂无书架数据") else {
            var entries by remember(state) { mutableStateOf(state.shelves) }
            val editor: @Composable () -> Unit = {
                Text("书架配置", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                entries.forEachIndexed { index, shelf -> ShelfEditor(shelf, { next -> entries = entries.toMutableList().also { it[index] = next } }, { entries = entries.toMutableList().also { it.removeAt(index) } }) }
                OutlinedButton({ entries = entries + Bookshelf("", "", "auto") }, border = lumosBorder(einkEnabled), colors = lumosOutlinedButtonColors(einkEnabled)) { Text("添加书架") }
                Button({ saveShelves(entries) }, border = lumosBorder(einkEnabled), colors = lumosButtonColors(einkEnabled)) { Text("保存并扫描") }
            }
            val tree: @Composable () -> Unit = { DirectoryTree(state.directories) }
            if (wide) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(18.dp)) { Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) { editor() }; Box(Modifier.weight(1f)) { tree() } }
            else Column(verticalArrangement = Arrangement.spacedBy(10.dp)) { editor(); tree() }
        }
    }

    @Composable private fun ShelfEditor(value: Bookshelf, changed: (Bookshelf) -> Unit, remove: () -> Unit) = Card(border = lumosBorder(einkEnabled)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(value.name, { changed(Bookshelf(it, value.path, value.kind)) }, Modifier.fillMaxWidth(), label = { Text("书架名称") }, singleLine = true)
            OutlinedTextField(value.path, { changed(Bookshelf(value.name, it, value.kind)) }, Modifier.fillMaxWidth(), label = { Text("相对目录") }, singleLine = true)
            Row { listOf("自动" to "auto", "图书" to "book", "漫画" to "comic").forEach { (label, kind) -> FilterChip(value.kind == kind, { changed(Bookshelf(value.name, value.path, kind)) }, { Text(label) }, Modifier.padding(end = 6.dp), border = lumosBorder(einkEnabled), colors = lumosFilterChipColors(einkEnabled)) }; Spacer(Modifier.weight(1f)); TextButton(remove) { Text("移除") } }
        }
    }

    @Composable private fun DirectoryTree(paths: List<String>) = Card(border = lumosBorder(einkEnabled)) { Column(Modifier.fillMaxWidth().padding(16.dp)) {
        Text("已发现目录", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold); Spacer(Modifier.height(8.dp))
        if (paths.isEmpty()) Text("暂无可用目录") else paths.take(60).sorted().forEach { path -> val depth = path.replace('\\', '/').trim('/').count { it == '/' }.coerceAtMost(5); Row(Modifier.padding(start = (depth * 14).dp, top = 5.dp, bottom = 5.dp)) { Text(if (depth == 0) "▾" else "└", color = MaterialTheme.colorScheme.primary); Spacer(Modifier.width(8.dp)); Text(path.substringAfterLast('/').substringAfterLast('\\'), maxLines = 1, overflow = TextOverflow.Ellipsis) } }
    } }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable private fun ResponsivePage(title: String, onBack: () -> Unit, bottom: @Composable ColumnScope.() -> Unit, content: @Composable ColumnScope.(Boolean) -> Unit) {
        Scaffold { padding ->
            BoxWithConstraints(Modifier.fillMaxSize().padding(padding).safeDrawingPadding()) {
                val wide = maxWidth >= 720.dp
                if (wide) Row(Modifier.fillMaxSize().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                    Surface(Modifier.widthIn(min = 220.dp, max = 270.dp).fillMaxHeight(), shape = LumosShape, border = lumosBorder(einkEnabled), tonalElevation = if (einkEnabled) 0.dp else 2.dp) {
                        Column(Modifier.fillMaxSize().padding(18.dp)) {
                            Text(title, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.weight(1f))
                            Column(Modifier.fillMaxWidth(), content = bottom)
                        }
                    }
                    LazyColumn(Modifier.weight(1f).fillMaxHeight(), contentPadding = PaddingValues(vertical = 4.dp, horizontal = 2.dp)) {
                        item { Column(verticalArrangement = Arrangement.spacedBy(10.dp)) { content(true) } }
                    }
                } else Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
                    Text(title, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold, modifier = Modifier.padding(bottom = 8.dp))
                    LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(bottom = 12.dp)) { item { Column(verticalArrangement = Arrangement.spacedBy(10.dp)) { content(false) } } }
                    Column(Modifier.fillMaxWidth().padding(vertical = 10.dp), content = bottom)
                }
            }
        }
    }

    @Composable private fun BlackBackButton(label: String, action: () -> Unit, modifier: Modifier = Modifier.fillMaxWidth()) = Button(action, modifier.height(48.dp), shape = LumosShape, border = lumosBorder(einkEnabled), colors = if (einkEnabled) ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color.Black) else ButtonDefaults.buttonColors(containerColor = Color.Black, contentColor = Color.White)) { Text(label) }
    @Composable private fun ErrorText() { if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error, fontSize = 13.sp) }
    @Composable private fun CenteredPane(content: @Composable ColumnScope.() -> Unit) = Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.Center) { Column(Modifier.widthIn(max = 480.dp).fillMaxWidth().padding(24.dp), verticalArrangement = Arrangement.spacedBy(14.dp), content = content) }

    @Composable private fun AdaptiveDropdown(label: String, value: String, options: List<String>, modifier: Modifier = Modifier, compact: Boolean = false, changed: (String) -> Unit) {
        var expanded by remember { mutableStateOf(false) }
        Box(modifier) { OutlinedButton({ expanded = true }, Modifier.fillMaxWidth().height(if (compact) 40.dp else 48.dp), shape = LumosShape, contentPadding = PaddingValues(horizontal = if (compact) 6.dp else 14.dp), border = lumosBorder(einkEnabled), colors = lumosOutlinedButtonColors(einkEnabled)) { Text("$label · $value", Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = if (compact) 11.sp else 14.sp) }; DropdownMenu(expanded, { expanded = false }, containerColor = if (einkEnabled) Color.White else MenuDefaults.containerColor) { options.forEach { DropdownMenuItem({ Text(it, color = if (einkEnabled) Color.Black else Color.Unspecified) }, { changed(it); expanded = false }) } } }
    }

    @Composable private fun Cover(book: Book, modifier: Modifier) {
        var bitmap by remember(book.id, book.coverUrl) { mutableStateOf<Bitmap?>(CoverMemory.get(book.id)) }
        LaunchedEffect(book.id, book.coverUrl) {
            if (bitmap == null) {
                val path = book.coverUrl.ifBlank { "/api/books/${book.id}/cover" }
                LumosSession.bytes(path) { result ->
                    result.onSuccess { bytes ->
                        LumosSession.task({ decoded ->
                            decoded.onSuccess { CoverMemory.put(book.id, it); bitmap = it }
                                .onFailure { Log.w("LumosCover", "decode failed: ${book.id}", it) }
                        }) { decodeCover(bytes) }
                    }.onFailure { Log.w("LumosCover", "request failed: ${book.id}, $path", it) }
                }
            }
        }
        Box(modifier.background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) { if (bitmap == null) Text(book.title.take(1), style = MaterialTheme.typography.headlineLarge) else androidx.compose.foundation.Image(bitmap!!.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
    }

    private fun connect(address: String, cookie: String?, automatic: Boolean) {
        if (address.isBlank()) { error = "请输入服务器地址"; return }
        loading = true; error = ""
        LumosSession.connect(address, cookie) { result -> loading = false; result.onSuccess { (info, session) -> server = info; prefs.edit().putString("address", LumosSession.client?.baseUrl()).apply(); if (session.authenticated || !info.authRequired) { persistCookie(); loadBooks() } else page = AppPage.LOGIN }.onFailure { page = AppPage.CONNECTION; error = (if (automatic) "上次的服务器暂时无法连接：" else "") + LumosSession.friendlyError(it) } }
    }
    private fun login(password: String) { loading = true; LumosSession.login(password) { result -> loading = false; result.onSuccess { persistCookie(); loadBooks() }.onFailure { error = LumosSession.friendlyError(it) } } }
    private fun loadBooks(scanAfter: Boolean = true) { loading = true; LumosSession.books { result -> loading = false; result.onSuccess { updateBookList(it); page = AppPage.LIBRARY; scheduleRecentIndexWarmup(it); refreshFonts(); if (scanAfter && !autoScanStarted) { autoScanStarted = true; scanLibrary() } }.onFailure { error = LumosSession.friendlyError(it); if (books.isNotEmpty()) page = AppPage.LIBRARY else page = AppPage.CONNECTION } } }

    private fun scheduleRecentIndexWarmup(values: List<Book>) {
        indexWarmup?.let(warmupHandler::removeCallbacks)
        val book = values.asSequence().filter { it.format.equals("epub", true) && it.size.toLong() > 0 && it.progressTime.isNotBlank() }.maxByOrNull(Book::progressTime) ?: return
        if (readerCache.epubIndex(book.id, book.size.toLong(), book.modified) != null) return
        val task = Runnable {
            LumosSession.task({ result -> result.onFailure { Log.d("LumosOpen", "index warmup skipped book=${book.id}", it) } }) {
                if (readerCache.epubIndex(book.id, book.size.toLong(), book.modified) == null) {
                    LocalBookParser.parseRemoteEpub(book.size.toLong(), null, { bytes -> readerCache.putEpubIndex(book.id, book.size.toLong(), bytes, book.modified) }) { start, end ->
                        readerCache.blockedRange(book.id, book.size.toLong(), start, end, book.modified) { blockStart, blockEnd ->
                            LumosSession.rangeBlocking("/api/books/${book.id}/content", blockStart, blockEnd)
                        }
                    }
                }
            }
        }
        indexWarmup = task
        warmupHandler.postDelayed(task, 250)
    }

    override fun onDestroy() {
        indexWarmup?.let(warmupHandler::removeCallbacks)
        super.onDestroy()
    }
    private fun showLibrary() { page = AppPage.LIBRARY; error = "" }
    private fun showSettings() { page = AppPage.SETTINGS; error = "" }
    private fun currentVersionName(): String = packageManager.getPackageInfo(packageName, 0).versionName ?: "0.0.0"
    private fun openExternal(url: String) { runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }.onFailure { banner = "无法打开链接" } }
    private fun checkForUpdates(callback: (Result<ReleaseInfo>) -> Unit) = LumosSession.task(callback) {
        val connection = (URL(RELEASE_API).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8_000; readTimeout = 8_000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "LumosReader-Android/${currentVersionName()}")
        }
        try {
            val code = connection.responseCode
            require(code in 200..299) { "GitHub 返回 HTTP $code" }
            parseRelease(connection.inputStream.bufferedReader().use { it.readText() })
        } finally { connection.disconnect() }
    }
    private fun downloadUpdate(info: ReleaseInfo, asset: ReleaseAsset, abi: String) {
        if (updateDownloading) return
        val startDownload = {
            updateDownloading = true
            updateDownloadProgress = 0
            LumosSession.task({ result ->
                updateDownloading = false
                result.onSuccess { uri ->
                    updateDownloadProgress = 100
                    banner = "更新包已下载，正在打开安装器"
                    requestInstallAndLaunch(uri)
                }.onFailure {
                    updateDownloadProgress = -1
                    banner = "更新下载失败：${it.message ?: "未知错误"}"
                }
            }) {
                updateStorage.download(asset, info.version, abi) { percent ->
                    if (percent >= 0) runOnUiThread { updateDownloadProgress = percent }
                }
            }
        }
        withCachePermission(startDownload, "未授予存储权限，无法保存更新包到 Download/LumosReader/Updates")
    }
    private fun canInstallPackages(): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.O || packageManager.canRequestPackageInstalls()
    private fun requestInstallAndLaunch(uri: Uri) {
        if (canInstallPackages()) launchInstaller(uri) else {
            pendingInstallUri = uri
            runCatching { startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName"))) }
                .onFailure { pendingInstallUri = null; banner = "无法打开安装权限设置" }
        }
    }
    private fun launchInstaller(uri: Uri) {
        runCatching {
            startActivity(Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                clipData = ClipData.newRawUri("LumosReader update", uri)
            })
        }.onFailure { banner = "无法打开系统安装器：${it.message ?: "请手动打开更新包"}" }
    }
    private fun scanLibrary() { if (scanning) return; scanning = true; val known = books.map(Book::id).toSet(); LumosSession.scan { result -> result.onSuccess { LumosSession.books { refreshed -> scanning = false; refreshed.onSuccess { updated -> val added = updated.count { it.id !in known }; val removed = books.count { old -> updated.none { it.id == old.id } }; updateBookList(updated); banner = if (added + removed == 0) "扫描完成，书库已经是最新" else "扫描完成：新增 $added 本，移除 $removed 本" }.onFailure { banner = LumosSession.friendlyError(it) } } }.onFailure { scanning = false; banner = LumosSession.friendlyError(it) } } }
    private fun loadStats() { loading = true; LumosSession.stats { result -> loading = false; result.onSuccess { stats = it; page = AppPage.STATS }.onFailure { banner = LumosSession.friendlyError(it) } } }
    private fun refreshFonts() {
        refreshLocalFonts()
        LumosSession.fonts { result -> result.onSuccess { fonts = it } }
    }
    private fun refreshLocalFonts() {
        LumosSession.task({ result ->
            result.onSuccess { localFonts = it }
                .onFailure { Log.w("LumosFonts", "local font scan failed", it) }
        }) { fontStorage.list() }
    }
    private fun loadFonts() {
        page = AppPage.FONTS
        refreshLocalFonts()
        loading = true
        LumosSession.fonts { result ->
            loading = false
            result.onSuccess { fonts = it }.onFailure { banner = LumosSession.friendlyError(it) }
        }
    }
    private fun loadShelves() { loading = true; LumosSession.shelves { result -> loading = false; result.onSuccess { shelves = it; page = AppPage.SHELVES }.onFailure { banner = LumosSession.friendlyError(it) } } }
    private fun saveShelves(values: List<Bookshelf>) { loading = true; LumosSession.saveShelves(values.filter { it.name.isNotBlank() && it.path.isNotBlank() }) { result -> loading = false; result.onSuccess { banner = "书架已保存，正在重新扫描"; loadBooks() }.onFailure { banner = LumosSession.friendlyError(it) } } }
    private fun updateBookList(values: List<Book>) { books = values; detailsBook = canonicalBook(values, detailsBook); refreshCacheState(values) }
    private fun refreshCacheState(values: List<Book>) {
        val snapshot = values.toList()
        val generation = ++cacheStateGeneration
        LumosSession.task({ result -> result.onSuccess { if (generation == cacheStateGeneration) cachedBookIds = it } }) {
            snapshot.asSequence().filter { readerCache.isPublicCached(it) }.mapTo(mutableSetOf(), Book::id)
        }
    }

    private fun openVolumeCache(volumes: List<Book>) {
        cacheVolumes = volumes
        cacheSelection = volumes.asSequence().filterNot { it.id in cachedBookIds }.mapTo(mutableSetOf(), Book::id)
    }

    private fun withCachePermission(
        action: () -> Unit,
        deniedMessage: String = "未授予存储权限，无法缓存到 Download/LumosReader",
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q || checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED) {
            action()
        } else {
            pendingCacheAction = action
            pendingStorageDeniedMessage = deniedMessage
            cachePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
    }

    private fun cacheBooksSequentially(values: List<Book>) {
        val pending = values.filterNot { it.id in cachedBookIds }
        if (pending.isEmpty()) {
            banner = "所选内容已经缓存"
            return
        }
        fun cacheNext(index: Int) {
            if (index >= pending.size) {
                banner = "已完成 ${pending.size} 项缓存"
                return
            }
            cacheBook(pending[index]) { result -> if (result.isSuccess) cacheNext(index + 1) }
        }
        cacheNext(0)
    }

    private fun cacheBook(book: Book, finished: (Result<Unit>) -> Unit) {
        if (book.id in cacheBusyIds) return
        cacheBusyIds += book.id
        val target = readerCache.file(book.id, book.format, book.modified)
        val part = File(target.parentFile, "${target.name}.part")
        part.delete()
        LumosSession.download("/api/books/${book.id}/content", part.absolutePath) { downloadResult ->
            downloadResult.onSuccess {
                LumosSession.task({ result ->
                    cacheBusyIds -= book.id
                    result.onSuccess {
                        cacheStateGeneration++
                        cachedBookIds += book.id
                        banner = "已缓存：${book.title}"
                    }.onFailure { banner = "缓存失败：${LumosSession.friendlyError(it)}" }
                    finished(result)
                }) {
                    try {
                        val expected = book.size.toLong()
                        require(expected <= 0L || part.length() == expected) { "downloaded book size mismatch" }
                        readerCache.publishDownloadedBook(book, part)
                        target.delete()
                        check(part.renameTo(target)) { "cannot keep private reader cache" }
                        Unit
                    } catch (error: Throwable) {
                        part.delete()
                        throw error
                    }
                }
            }.onFailure {
                cacheBusyIds -= book.id
                part.delete()
                banner = "缓存失败：${LumosSession.friendlyError(it)}"
                finished(Result.failure(it))
            }
        }
    }

    private fun deleteCachedBook(book: Book) {
        if (book.id in cacheBusyIds) return
        cacheBusyIds += book.id
        LumosSession.task({ result ->
            cacheBusyIds -= book.id
            result.onSuccess { deleted ->
                cacheStateGeneration++
                cachedBookIds -= book.id
                banner = if (deleted) "已删除缓存：${book.title}" else "未找到缓存"
            }.onFailure { banner = "删除缓存失败：${LumosSession.friendlyError(it)}" }
        }) { readerCache.deletePublicCache(book) }
    }

    private fun replaceBooks(updated: List<Book>) { val byId = updated.associateBy(Book::id); updateBookList(books.map { byId[it.id] ?: it }) }
    private fun saveMetadata(book: Book, favorite: Boolean, tags: List<String>, onDone: () -> Unit = {}) {
        if (book.id in metadataBusyIds) return
        metadataBusyIds += book.id
        LumosSession.saveMetadata(book.id, favorite, tags) { result ->
            metadataBusyIds -= book.id
            result.onSuccess { replaceBooks(listOf(it)); detailsBook = null; onDone() }
                .onFailure { banner = LumosSession.friendlyError(it) }
        }
    }
    private fun saveSeriesMetadata(series: List<Book>, favorite: Boolean) {
        val ids = series.mapTo(mutableSetOf(), Book::id)
        if (ids.isEmpty() || ids.any { it in metadataBusyIds }) return
        metadataBusyIds += ids
        val updated = mutableListOf<Book>()
        var remaining = series.size
        var failure: Throwable? = null
        series.forEach { book ->
            LumosSession.saveMetadata(book.id, favorite, book.tags) { result ->
                result.onSuccess(updated::add).onFailure { if (failure == null) failure = it }
                if (--remaining == 0) {
                    metadataBusyIds -= ids
                    if (failure == null) replaceBooks(updated) else failure.let { error -> banner = LumosSession.friendlyError(error); loadBooks(false) }
                }
            }
        }
    }
    private fun openBook(book: Book) { LumosSession.selectedBook = book; LumosSession.selectedCollection = listOf(book); startActivity(Intent(this, ReaderActivity::class.java)) }
    private fun disconnect() { LumosSession.disconnect(); prefs.edit().clear().apply(); secureCookie.clear(); updateBookList(emptyList()); page = AppPage.CONNECTION }
    private fun persistCookie() = LumosSession.cookie()?.let(secureCookie::write)
    private fun uploadFont(uri: Uri) { val name = queryDisplayName(uri); if (name.substringAfterLast('.', "").lowercase() !in FontStorage.EXTENSIONS) { banner = "仅支持 TTF、OTF、WOFF 和 WOFF2 字体"; return }; val temporary = File.createTempFile("lumos-font-", ".${name.substringAfterLast('.')}", cacheDir); runCatching { contentResolver.openInputStream(uri)!!.use { input -> temporary.outputStream().use(input::copyTo) } }.onFailure { banner = "无法读取字体" }.onSuccess { loading = true; LumosSession.uploadFont(temporary.absolutePath, name) { result -> temporary.delete(); loading = false; result.onSuccess { banner = "字体已上传"; loadFonts() }.onFailure { banner = LumosSession.friendlyError(it) } } } }
    private fun queryDisplayName(uri: Uri): String { contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) return it.getString(0).substringAfterLast('/').substringAfterLast('\\') }; return "font.ttf" }
    private fun isEInk(): Boolean = prefs.getBoolean("force_eink", false)
}

private data class FontEntry(val name: String, val remote: ServerFont?, val local: LocalFont?)
private const val PROJECT_URL = "https://github.com/Alumos/LumosReader"
private const val RELEASE_API = "https://api.github.com/repos/Alumos/LumosReader/releases/latest"
private fun formatBytes(bytes: Long): String = when { bytes >= 1024L * 1024 * 1024 -> "%.1f GB".format(bytes / (1024.0 * 1024 * 1024)); bytes >= 1024L * 1024 -> "%.1f MB".format(bytes / (1024.0 * 1024)); else -> "%.0f KB".format(bytes / 1024.0) }
private fun mergeFonts(remote: List<ServerFont>, local: List<LocalFont>): List<FontEntry> {
    val server = remote.distinctBy { fontKey(it.name) }
    val localByKey = local.associateBy { fontKey(it.name) }
    val serverKeys = server.mapTo(HashSet()) { fontKey(it.name) }
    return server.map { FontEntry(it.name, it, localByKey[fontKey(it.name)]) } +
        local.filter { fontKey(it.name) !in serverKeys }.map { FontEntry(it.name, null, it) }
}
private fun formatDuration(seconds: Long): String = if (seconds < 3600) "${seconds / 60} 分钟" else "${seconds / 3600} 小时 ${(seconds % 3600) / 60} 分钟"
private fun fillLastThirtyDays(source: List<uniffi.lumos_core.ReadingDay>): List<Pair<String, Long>> {
    val values = source.associate { it.date to it.seconds.toLong() }
    val formatter = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.ROOT)
    val calendar = java.util.Calendar.getInstance()
    calendar.add(java.util.Calendar.DAY_OF_YEAR, -29)
    return List(30) {
        val date = formatter.format(calendar.time)
        calendar.add(java.util.Calendar.DAY_OF_YEAR, 1)
        date to (values[date] ?: 0L)
    }
}
private fun decodeCover(bytes: ByteArray): Bitmap { val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }; BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds); var sample = 1; while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 480) sample *= 2; return requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.RGB_565 })) }
private object CoverMemory { private val values = object : LinkedHashMap<String, Bitmap>(32, .75f, true) { override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Bitmap>?) = size > 32 }; @Synchronized fun get(id: String) = values[id]; @Synchronized fun put(id: String, bitmap: Bitmap) { values[id] = bitmap } }
