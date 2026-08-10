# Android 书库分类导航与元数据 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 在保留现有阅读性能和同步能力的前提下，为 Android 增加分类级横向分页、分类内纵向滚动、完整最近阅读列表，以及 Web 兼容的收藏、标签和书籍元数据功能。

**Architecture:** 服务端保持不变，Rust/UniFFI 扩展现有 `Book` 数据契约并复用 `/api/books/{id}/metadata`。Android 将无 UI 的分类与系列分组逻辑抽到一个可测试的纯 Kotlin 文件；`MainActivity` 只负责筛选状态、分页/网格交互和元数据弹窗。

**Tech Stack:** Go 服务端现有 API、Rust + UniFFI、Kotlin 2.2.10、Jetpack Compose Material 3、JUnit 4、Gradle Android plugin 8.12.2。

## Global Constraints

- 不修改 Web UI、Go 服务端数据结构或新增服务端接口。
- 不新增 Android 依赖；JUnit 使用项目已有的 `4.13.2` 版本。
- 删除最近阅读的 `take(capacity)` 和分类的 `chunked(capacity)`，分类页内的 `LazyVerticalGrid` 必须启用垂直滚动。
- 不修改阅读器、目录加载、远程 Range 加载、进度队列或已有性能优化逻辑。
- 保留工作区当前未提交的 Android 改动；任何 Git 操作只暂存明确列出的文件，不使用 `git add .`。
- 不推送 GitHub；如需提交，只创建本地 Git commit。
- 元数据保存以服务端返回的 `Book` 为准；标签由服务端规范化。

---

## 文件地图

| 文件 | 责任 |
| --- | --- |
| `clients/android/rust/src/lumos_core.udl` | 对外暴露新增 Android 数据字段和元数据保存方法 |
| `clients/android/rust/src/lib.rs` | Rust `Book` 字段、请求体、API 调用和序列化测试 |
| `clients/android/core/src/main/java/xyz/alumos/lumosreader/core/LumosSession.kt` | Android 异步 API 包装，不改变现有进度队列 |
| `clients/android/app/src/main/java/xyz/alumos/lumosreader/LibraryModel.kt` | 纯 Kotlin 分类页、最近阅读和漫画系列分组逻辑 |
| `clients/android/app/src/main/java/xyz/alumos/lumosreader/MainActivity.kt` | 书库筛选、HorizontalPager、LazyVerticalGrid、收藏和详情弹窗 |
| `clients/android/app/src/test/java/xyz/alumos/lumosreader/LibraryModelTest.kt` | 分类拆分、空分类、不截断和最近系列完整卷册测试 |
| `clients/android/app/build.gradle.kts` | 添加现有版本的 Android 单元测试依赖 |

现有的 `ReaderActivity.kt`、`ComicReaderController.kt`、`ReaderPosition.kt` 及其测试属于用户之前的性能改动，本计划不修改。

---

### Task 1: 扩展 Rust/UniFFI 元数据契约

**Files:**
- Modify: `clients/android/rust/src/lumos_core.udl`
- Modify: `clients/android/rust/src/lib.rs`
- Test: `clients/android/rust/src/lib.rs` 的现有 `#[cfg(test)]` 模块

**Interfaces:**
- Produces `Book.favorite: bool`、`Book.tags: sequence<string>`、`Book.reading_seconds: u32`。
- Produces `ApiClient.save_metadata(book_id: String, favorite: bool, tags: Vec<String>) -> Result<Book, LumosError>`。
- Produces the generated Kotlin method `ApiClient.saveMetadata(bookId, favorite, tags)` after binding generation.

- [ ] **Step 1: Add failing Rust tests for default fields and request JSON**

在现有测试模块追加以下测试；此时新字段和 `MetadataBody` 尚不存在，测试应先因编译失败而失败：

```rust
#[test]
fn missing_book_metadata_defaults_to_empty_values() {
    let book: Book = serde_json::from_str(
        r#"{
            "id":"book",
            "title":"Title",
            "file_name":"book.epub",
            "format":"epub",
            "size":1,
            "modified":"2026-08-10T00:00:00Z"
        }"#,
    ).unwrap();

    assert!(!book.favorite);
    assert!(book.tags.is_empty());
    assert_eq!(book.reading_seconds, 0);
}

#[test]
fn metadata_body_uses_server_field_names() {
    let value = serde_json::to_value(MetadataBody {
        favorite: true,
        tags: vec!["科幻".to_owned(), "待读".to_owned()],
    }).unwrap();

    assert_eq!(value["favorite"], true);
    assert_eq!(value["tags"], serde_json::json!(["科幻", "待读"]));
}
```

- [ ] **Step 2: Run the focused Rust test to verify the failure**

Run from `clients/android`:

```powershell
cargo test --offline --manifest-path rust/Cargo.toml missing_book_metadata_defaults_to_empty_values
```

Expected: compile failure because the `Book` fields and `MetadataBody` are not defined yet.

- [ ] **Step 3: Implement the minimum data and API changes**

In `lib.rs`:

```rust
#[serde(default)]
pub favorite: bool,
#[serde(default, deserialize_with = "null_default")]
pub tags: Vec<String>,
#[serde(default)]
pub reading_seconds: u32,

#[derive(Serialize)]
struct MetadataBody {
    favorite: bool,
    tags: Vec<String>,
}

pub fn save_metadata(
    &self,
    book_id: String,
    favorite: bool,
    tags: Vec<String>,
) -> Result<Book, LumosError> {
    self.json(
        Method::PUT,
        &format!("/api/books/{book_id}/metadata"),
        Some(&MetadataBody { favorite, tags }),
    )
}
```

Add the three dictionary fields to `lumos_core.udl` with the same API names, and add this method to `interface ApiClient`:

```webidl
[Throws=LumosError] Book save_metadata(string book_id, boolean favorite, sequence<string> tags);
```

Keep all existing `Book` fields, request validation, cookie handling and response error mapping unchanged.

- [ ] **Step 4: Run Rust tests and verify the contract**

Run:

```powershell
cargo test --offline --manifest-path rust/Cargo.toml
```

Expected: all existing and new Rust tests pass.

- [ ] **Step 5: Commit only the Rust contract files locally**

```powershell
git add -- clients/android/rust/src/lumos_core.udl clients/android/rust/src/lib.rs
git commit -m "feat(android): expose book metadata API"
```

Do not stage any existing reader or progress files.

---

### Task 2: Add the Android session wrapper

**Files:**
- Modify: `clients/android/core/src/main/java/xyz/alumos/lumosreader/core/LumosSession.kt`
- Test/verification: generated UniFFI source and `:core:test`

**Interfaces:**
- Consumes `ApiClient.saveMetadata(bookId: String, favorite: Boolean, tags: List<String>): Book` generated from Task 1.
- Produces `LumosSession.saveMetadata(bookId, favorite, tags, callback: (Result<Book>) -> Unit)`.

- [ ] **Step 1: Add the single asynchronous wrapper beside the existing session methods**

Add this method without changing `ProgressUpdateQueue`, `saveProgress`, `clear`, or executor configuration:

```kotlin
fun saveMetadata(
    bookId: String,
    favorite: Boolean,
    tags: List<String>,
    callback: (Result<Book>) -> Unit,
) = withClient(callback) { it.saveMetadata(bookId, favorite, tags) }
```

- [ ] **Step 2: Generate bindings and compile the core module**

Run from `clients/android`:

```powershell
.\gradlew.bat :core:compileDebugKotlin
```

Expected: UniFFI regenerates `lumos_core.kt` and Kotlin resolves the new `saveMetadata` method.

- [ ] **Step 3: Run existing core tests**

```powershell
.\gradlew.bat :core:test
```

Expected: all existing progress queue tests pass; no progress behavior changes.

- [ ] **Step 4: Commit only the session wrapper locally**

```powershell
git add -- clients/android/core/src/main/java/xyz/alumos/lumosreader/core/LumosSession.kt
git commit -m "feat(android): wrap book metadata updates"
```

If `LumosSession.kt` contains pre-existing user changes, stage the file only after checking the diff and preserve all of those changes in the same local commit.

---

### Task 3: Extract and test library page generation

**Files:**
- Create: `clients/android/app/src/main/java/xyz/alumos/lumosreader/LibraryModel.kt`
- Create: `clients/android/app/src/test/java/xyz/alumos/lumosreader/LibraryModelTest.kt`
- Modify: `clients/android/app/build.gradle.kts`
- Modify: `clients/android/app/src/main/java/xyz/alumos/lumosreader/MainActivity.kt` to remove the moved duplicate model helpers

**Interfaces:**
- Produces `internal data class LibraryPage(key, title, subtitle, items)`.
- Produces `internal sealed interface LibraryItem` with `BookEntry` and `SeriesEntry`.
- Produces `internal fun buildLibraryPages(source: List<Book>, allBooks: List<Book>, includeRecent: Boolean): List<LibraryPage>`.
- Produces `internal fun libraryKey(item: LibraryItem): String` for stable Compose keys.

- [ ] **Step 1: Add the app's existing JUnit version and write failing model tests**

Add `testImplementation("junit:junit:4.13.2")` to `clients/android/app/build.gradle.kts`. Create the test with this helper and cases:

```kotlin
private fun book(
    id: String,
    shelfKind: String = "book",
    category: String = "爱情",
    series: String = "",
    progressTime: String = "",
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
    favorite = false,
    tags = emptyList(),
    readingSeconds = 0u,
    coverUrl = "",
)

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
```

- [ ] **Step 2: Run the new test to verify it fails before the model exists**

```powershell
.\gradlew.bat :app:testDebugUnitTest --tests xyz.alumos.lumosreader.LibraryModelTest
```

Expected: compilation failure because `LibraryPage`, `LibraryItem`, and `buildLibraryPages` do not exist.

- [ ] **Step 3: Implement the pure model and move existing helpers**

Create `LibraryModel.kt` with no Compose or Android imports. The implementation must:

```kotlin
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
```

Move the existing `LibraryItem`, `libraryKey`, and `presentWorks` definitions out of `MainActivity.kt` rather than creating a second copy. Update `presentWorks` so it emits each comic series once, uses the first matching source book as the representative, and fills the series with all matching volumes from `allBooks`.

- [ ] **Step 4: Run the focused model tests**

```powershell
.\gradlew.bat :app:testDebugUnitTest --tests xyz.alumos.lumosreader.LibraryModelTest
```

Expected: all four model tests pass.

- [ ] **Step 5: Commit only the model, tests, and app test dependency locally**

```powershell
git add -- clients/android/app/src/main/java/xyz/alumos/lumosreader/LibraryModel.kt clients/android/app/src/test/java/xyz/alumos/lumosreader/LibraryModelTest.kt clients/android/app/build.gradle.kts clients/android/app/src/main/java/xyz/alumos/lumosreader/MainActivity.kt
git commit -m "refactor(android): make library grouping testable"
```

---

### Task 4: Integrate category paging, vertical scrolling, and filters

**Files:**
- Modify: `clients/android/app/src/main/java/xyz/alumos/lumosreader/MainActivity.kt`

**Interfaces:**
- Consumes `buildLibraryPages(filtered, books, includeRecent)` and `libraryKey()` from Task 3.
- Produces a `HorizontalPager` whose pages are categories and a vertically scrollable grid inside each page.

- [ ] **Step 1: Add filter state and apply it before page generation**

Inside `LibraryScreen`, add `favoriteOnly` and `tagFilter` using `rememberSaveable`. Build tag options from `books` and reset an invalid selected tag to `全部标签`. Map blank book categories to `未分类` in the category dropdown, and make selecting `未分类` match books whose raw category is blank. Extend the existing `remember` key and predicate:

```kotlin
val tagOptions = remember(books) {
    listOf("全部标签") + books.flatMap { it.tags }.distinct().sorted()
}
val categoryNames = remember(books, shelf) {
    listOf("全部分类") + books.asSequence()
        .filter { shelf == "全部书架" || it.shelf == shelf }
        .map { it.category.ifBlank { "未分类" } }
        .distinct()
        .sorted()
        .toList()
}
val filtered = remember(books, shelf, category, query, favoriteOnly, tagFilter) {
    books.filter { book ->
        (shelf == "全部书架" || book.shelf == shelf) &&
            (category == "全部分类" ||
                (category == "未分类" && book.category.isBlank()) || book.category == category) &&
            (query.isBlank() || "${book.title} ${book.author} ${book.series}".contains(query.trim(), true)) &&
            (!favoriteOnly || book.favorite) &&
            (tagFilter == "全部标签" || tagFilter in book.tags)
    }
}
val includeRecent = shelf == "全部书架" && category == "全部分类" &&
    query.isBlank() && !favoriteOnly && tagFilter == "全部标签"
```

Add the tag dropdown and a `FilterChip` labeled `只看收藏` to the existing controls. Keep the current shelf/category reset behavior, and update the work count to call `presentWorks(filtered, books)`.

- [ ] **Step 2: Replace the capacity/chunking pager with category pages**

Change the call to `LibraryPager(filtered, Modifier...)` to pass `books` and `includeRecent`. Change its signature to:

```kotlin
private fun LibraryPager(
    source: List<Book>,
    allBooks: List<Book>,
    includeRecent: Boolean,
    modifier: Modifier,
)
```

Remove `gridHeight`, `completeCardHeight`, `rows`, `capacity`, `activeFilter`, `take(capacity)`, and `chunked(capacity)`. Build pages with `buildLibraryPages(source, allBooks, includeRecent)`.

- [ ] **Step 3: Enable vertical page content and reset the pager on filter changes**

Keep the existing responsive column calculation, but use all page items and enable vertical grid scrolling:

```kotlin
val pages = remember(source, allBooks, includeRecent) {
    buildLibraryPages(source, allBooks, includeRecent)
}
val pagerState = rememberPagerState(pageCount = { pages.size })
val pageKeys = remember(pages) { pages.map(LibraryPage::key) }
LaunchedEffect(pageKeys) {
    if (pages.isNotEmpty()) pagerState.scrollToPage(0)
}

HorizontalPager(pagerState, Modifier.fillMaxSize(), pageSpacing = 12.dp, key = { pages[it].key }) { index ->
    val page = pages[index]
    Column(Modifier.fillMaxSize()) {
        Text(page.title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Text(page.subtitle, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
        Spacer(Modifier.height(10.dp))
        LazyVerticalGrid(
            GridCells.Fixed(columns),
            Modifier.weight(1f).fillMaxWidth(),
            userScrollEnabled = true,
            verticalArrangement = Arrangement.spacedBy(10.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            items(page.items, key = ::libraryKey) { item -> BookCard(item, Modifier) }
        }
    }
}
```

Keep the existing empty-library message and E-INK styling. The horizontal pager handles horizontal gestures; the grid handles vertical gestures.

- [ ] **Step 4: Compile the app and run all app unit tests**

```powershell
.\gradlew.bat :app:testDebugUnitTest :app:compileDebugKotlin
```

Expected: the app compiles with no unresolved old `capacity`/`presentWorks` references and all model tests pass.

- [ ] **Step 5: Commit only the navigation and filter changes locally**

```powershell
git add -- clients/android/app/src/main/java/xyz/alumos/lumosreader/MainActivity.kt
git commit -m "feat(android): paginate library categories and scroll within pages"
```

---

### Task 5: Add Android metadata UI and synchronization

**Files:**
- Modify: `clients/android/app/src/main/java/xyz/alumos/lumosreader/MainActivity.kt`

**Interfaces:**
- Consumes `LumosSession.saveMetadata()` from Task 2 and the `favorite`, `tags`, `readingSeconds` fields from Task 1.
- Produces star actions, series batch updates, details editing, and local list replacement from server-returned `Book` values.

- [ ] **Step 1: Add metadata dialog and busy state without changing reader navigation**

Add activity state for the open details book and the IDs currently saving:

```kotlin
private var detailsBook by mutableStateOf<Book?>(null)
private var metadataBusyIds by mutableStateOf<Set<String>>(emptySet())
```

Render an `AlertDialog` from `LibraryScreen` when `detailsBook` is non-null. Initialize its editable state from `book.favorite` and `book.tags.joinToString(", ")`; display title, author, format, shelf, category, series, size, modified value, progress percentage, and `formatDuration(book.readingSeconds.toLong())`. The save button calls the activity save method and is disabled while the book ID is busy.

- [ ] **Step 2: Add single-book metadata saving and canonical list replacement**

Implement the following flow in `MainActivity`:

```kotlin
private fun replaceBooks(updated: List<Book>) {
    val byId = updated.associateBy(Book::id)
    books = books.map { byId[it.id] ?: it }
}

private fun saveMetadata(book: Book, favorite: Boolean, tags: List<String>, onDone: () -> Unit = {}) {
    if (book.id in metadataBusyIds) return
    metadataBusyIds += book.id
    LumosSession.saveMetadata(book.id, favorite, tags) { result ->
        metadataBusyIds -= book.id
        result.onSuccess { replaceBooks(listOf(it)); detailsBook = null; onDone() }
            .onFailure { banner = LumosSession.friendlyError(it) }
    }
}
```

Keep the dialog open on failure and use the returned `Book` on success. The tag string must be split on both `,` and `，`, trimmed, and empty values removed before calling the wrapper; server normalization remains authoritative.

- [ ] **Step 3: Add card star/details actions and series batch saving**

Wrap the cover in a `Box` and add an `IconButton` star overlay. The star action calls `saveMetadata(book, !book.favorite, book.tags)` and does not invoke `openBook`. Keep the existing card body click for opening a normal book.

For `LibraryItem.SeriesEntry`, derive `allFavorite` and `partialFavorite` from `item.books`. The series star sends one request per volume with the target favorite value and each volume's current tags. Track all IDs in `metadataBusyIds`; on complete success replace every returned book, and on any failure call `loadBooks(false)` so a partial batch cannot remain displayed.

Add a small details action on normal book cards that assigns `detailsBook = book`; a series card keeps its existing open-series behavior and uses its series star for the group action.

- [ ] **Step 4: Compile and run unit tests**

```powershell
.\gradlew.bat :app:testDebugUnitTest :app:compileDebugKotlin
```

Expected: the dialog, star, filter, and existing reader code compile together; all pure model tests pass.

- [ ] **Step 5: Perform the focused manual UI check before building APKs**

With the local server running, verify:

1. A normal card still opens the reader from its body.
2. Star taps do not open the reader and persist after `onResume` refresh.
3. A multi-volume comic shows partial/all state and updates every volume.
4. Details save favorite and tags; a failed save leaves the dialog visible.
5. Favorite and tag filters change the category page set.

- [ ] **Step 6: Commit only the metadata UI changes locally**

```powershell
git add -- clients/android/app/src/main/java/xyz/alumos/lumosreader/MainActivity.kt
git commit -m "feat(android): add favorites tags and book details"
```

---

### Task 6: Full verification and APK handoff

**Files:**
- Verify only; no source changes unless a preceding test identifies a concrete failure.

- [ ] **Step 1: Check that only intended files are modified**

```powershell
git status --short
git diff -- clients/android/rust/src/lumos_core.udl clients/android/rust/src/lib.rs clients/android/core/src/main/java/xyz/alumos/lumosreader/core/LumosSession.kt clients/android/app/src/main/java/xyz/alumos/lumosreader/LibraryModel.kt clients/android/app/src/main/java/xyz/alumos/lumosreader/MainActivity.kt clients/android/app/build.gradle.kts
```

Confirm that the user's existing reader/performance files remain present and are not reset.

- [ ] **Step 2: Run Rust and Android tests**

```powershell
cargo test --offline --manifest-path clients/android/rust/Cargo.toml
Push-Location clients/android
.\gradlew.bat :core:test :reader-native:test :app:testDebugUnitTest
Pop-Location
```

Expected: all tests pass.

- [ ] **Step 3: Run Android lint**

```powershell
Push-Location clients/android
.\gradlew.bat lint
Pop-Location
```

Expected: lint completes without errors.

- [ ] **Step 4: Build both ARM debug APKs**

```powershell
Push-Location clients/android
.\gradlew.bat :app:assembleArm64V8aDebug :app:assembleArmeabiV7aDebug
Pop-Location
```

Expected files:

```text
clients/android/app/build/outputs/apk/debug/app-arm64-v8a-debug.apk
clients/android/app/build/outputs/apk/debug/app-armeabi-v7a-debug.apk
```

- [ ] **Step 5: Verify APK signatures and record hashes**

Run `apksigner verify --verbose` for both APKs using the installed Android SDK build-tools, then run:

```powershell
Get-FileHash clients/android/app/build/outputs/apk/debug/app-arm64-v8a-debug.apk -Algorithm SHA256
Get-FileHash clients/android/app/build/outputs/apk/debug/app-armeabi-v7a-debug.apk -Algorithm SHA256
```

Report the two APK paths and hashes to the user. Do not publish or push them to GitHub.

---

## Plan self-review

- Spec coverage: navigation axes, uncapped recent/category content, `图书/分类` and `漫画/分类` labels, complete recent comic series, UniFFI fields, existing metadata endpoint, favorites, tags, details, filters, failure refresh, compatibility defaults, no new dependency, preservation of dirty reader changes, automated tests, manual acceptance, and APK handoff are all assigned to Tasks 1–6.
- Placeholder scan: every task names exact files, signatures, commands, expected outcomes, and concrete code behavior; no unresolved design decisions remain.
- Type consistency: Rust exposes `save_metadata(String, bool, Vec<String>) -> Result<Book, LumosError>`; UniFFI generates `saveMetadata(String, Boolean, List<String>): Book`; `LumosSession` returns `Result<Book>`; `MainActivity` consumes that result and `LibraryModel` uses the same generated `Book` fields.

Plan complete and saved to `docs/superpowers/plans/2026-08-10-android-library-navigation-metadata.md`. Two execution options:

1. **Subagent-Driven (recommended)** — dispatch a fresh subagent per task and review between tasks.
2. **Inline Execution** — execute tasks in this session with checkpoints.
