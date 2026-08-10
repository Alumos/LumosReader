# Android 0.1.8-dev Library Cache and Reader Fix Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Deliver an Android `0.1.8-dev` APK with compact library controls, long-press metadata/cache actions, selectable multi-volume caching, offline public-cache reading, and correct mixed-image EPUB rendering.

**Architecture:** Keep the existing Compose library, `ReaderCache`, `LumosSession`, native EPUB parser, and comic controller. Add public-cache operations to the existing storage class, restore public files into the existing private reader cache at open time, and use a small local CBZ ZIP source only when a cached CBZ is available. Mixed EPUB chapters remain on the existing native text path; image-only chapters retain the existing bitmap path.

**Tech Stack:** Kotlin, Jetpack Compose Material 3, Android MediaStore, Java `ZipFile`, existing Rust/UniFFI API client, JUnit 4.

## Global Constraints

- Target build version is `0.1.8-dev`; the implementation is pushed only to the `dev` branch for GitHub Actions; do not change the server API or Web client.
- Android 10+ uses `MediaStore.Downloads` under `Download/LumosReader/BooksCache/`; do not request `MANAGE_EXTERNAL_STORAGE`.
- Android 9 and below use the existing `WRITE_EXTERNAL_STORAGE` compatibility permission only when a user starts a cache operation.
- Do not add dependencies, replace the existing reader, or alter the user-provided untracked EPUB.
- Keep downloads, ZIP reads, file copies, and bitmap decoding off the main thread.
- Run Gradle with one worker and no daemon during verification/build to avoid disturbing the user’s CPU.

---

### Task 1: Add the failing mixed-EPUB regression test

**Files:**
- Modify: `clients/android/reader-native/src/test/java/xyz/alumos/lumosreader/reader/nativeview/LocalBookParserTest.kt`
- Test: the new test in the same file

**Interfaces:**
- Consumes: existing `LocalBookParser.parse(File, "epub")` and `NativeChapter`.
- Produces: a regression test proving a chapter containing both `<img>` and readable text is not an image-only page.

- [ ] **Step 1: Write the failing test**

Add this test beside `extractsFixedLayoutImagePage`:

```kotlin
@Test fun keepsMixedImageAndTextChapterOnTextPath() {
    val file = File.createTempFile("lumos-mixed-", ".epub")
    ZipOutputStream(file.outputStream()).use { zip ->
        fun entry(name: String, content: String) {
            zip.putNextEntry(ZipEntry(name))
            zip.write(content.toByteArray())
            zip.closeEntry()
        }
        entry("META-INF/container.xml", """
            <container><rootfiles><rootfile full-path="OPS/package.opf"/></rootfiles></container>
        """.trimIndent())
        entry("OPS/package.opf", """
            <package><manifest><item id="chapter" href="chapter.xhtml"/></manifest>
            <spine><itemref idref="chapter"/></spine></package>
        """.trimIndent())
        entry("OPS/chapter.xhtml", """
            <html><body><div><img src="images/header.jpg"/></div>
            <p>所有人都会死，包括我。</p><h1>第一部</h1></body></html>
        """.trimIndent())
        entry("OPS/images/header.jpg", "not-a-real-image")
    }
    val chapter = LocalBookParser.parse(file, "epub").chapterAt(0)
    assertTrue(chapter.text.contains("所有人都会死"))
    assertEquals(null, chapter.imageEntry)
    file.delete()
}
```

- [ ] **Step 2: Run the focused test and verify the expected failure**

Run from `clients/android`:

```powershell
.\gradlew.bat :reader-native:testDebugUnitTest --tests "xyz.alumos.lumosreader.reader.nativeview.LocalBookParserTest.keepsMixedImageAndTextChapterOnTextPath" --no-daemon --max-workers=1
```

Expected: the test fails because the current parser sets `imageEntry` for every chapter containing an image.

- [ ] **Step 3: Commit the test-only change locally**

```powershell
git add -- clients/android/reader-native/src/test/java/xyz/alumos/lumosreader/reader/nativeview/LocalBookParserTest.kt
git commit -m "test(android): reproduce mixed EPUB image page bug"
```

### Task 2: Fix EPUB image-page classification

**Files:**
- Modify: `clients/android/reader-native/src/main/java/xyz/alumos/lumosreader/reader/nativeview/LocalBookParser.kt:150-157`
- Test: `clients/android/reader-native/src/test/java/xyz/alumos/lumosreader/reader/nativeview/LocalBookParserTest.kt`

**Interfaces:**
- Consumes: the existing XHTML body extraction and image path normalization.
- Produces: `NativeChapter.imageEntry` only for an image-only chapter; mixed chapters return readable text with a null image entry.

- [ ] **Step 1: Implement the smallest root-cause fix**

After computing `text`, resolve the first image only when `text.isBlank()`:

```kotlin
val imageEntry = if (text.isBlank()) {
    imageHref?.let { normalizeEntry(href.substringBeforeLast('/', ""), it).takeIf(entries::containsKey) }
} else null
return NativeChapter(title, text, imageEntry)
```

Keep the existing text extraction and image-only behavior unchanged.

- [ ] **Step 2: Run the focused test and the existing parser tests**

```powershell
.\gradlew.bat :reader-native:testDebugUnitTest --tests "xyz.alumos.lumosreader.reader.nativeview.LocalBookParserTest" --no-daemon --max-workers=1
```

Expected: all parser tests pass, including the new mixed chapter and the existing image-only test.

- [ ] **Step 3: Commit the parser fix locally**

```powershell
git add -- clients/android/reader-native/src/main/java/xyz/alumos/lumosreader/reader/nativeview/LocalBookParser.kt clients/android/reader-native/src/test/java/xyz/alumos/lumosreader/reader/nativeview/LocalBookParserTest.kt
git commit -m "fix(android): keep mixed EPUB chapters as text"
```

### Task 3: Add selectable local CBZ page support

**Files:**
- Modify: `clients/android/reader-native/src/main/java/xyz/alumos/lumosreader/reader/nativeview/ComicReaderController.kt`
- Test: `clients/android/reader-native/src/test/java/xyz/alumos/lumosreader/reader/nativeview/ComicReaderControllerTest.kt`

**Interfaces:**
- Consumes: an optional local CBZ `File` and the existing remote `ComicPage` flow.
- Produces: deterministic image entry names, local bitmap loading when available, and the unchanged remote fallback.

- [ ] **Step 1: Write the failing local CBZ ordering test**

Create the test with a ZIP containing `10.png`, `2.png`, `cover.jpg`, `notes.txt`, and `folder/1.webp`; assert only supported image entries are returned in natural order:

```kotlin
@Test fun localComicEntriesFilterAndNaturallySortImages() {
    val file = File.createTempFile("lumos-cbz-", ".cbz")
    ZipOutputStream(file.outputStream()).use { zip ->
        listOf("10.png", "2.png", "cover.jpg", "notes.txt", "folder/1.webp").forEach { name ->
            zip.putNextEntry(ZipEntry(name)); zip.write(byteArrayOf(1)); zip.closeEntry()
        }
    }
    assertEquals(listOf("folder/1.webp", "2.png", "10.png", "cover.jpg"), localComicEntries(file))
    file.delete()
}
```

- [ ] **Step 2: Run the focused test and verify it fails because the helper does not exist**

```powershell
.\gradlew.bat :reader-native:testDebugUnitTest --tests "xyz.alumos.lumosreader.reader.nativeview.ComicReaderControllerTest.localComicEntriesFilterAndNaturallySortImages" --no-daemon --max-workers=1
```

- [ ] **Step 3: Implement local ZIP reading with the existing remote fallback**

Add an internal `localComicEntries(File)` helper using `ZipFile`, the five image extensions already accepted by the server, and the server-compatible zero-padded numeric natural key. Add `start(localFile: File? = null)` to the controller. If the local file has entries, read/decode them from the ZIP; otherwise call the existing `LumosSession.comicPages` path. Close the `ZipFile` from `close()` and keep the existing two-item bitmap prefetch cache.

- [ ] **Step 4: Run all reader-native tests**

```powershell
.\gradlew.bat :reader-native:testDebugUnitTest --no-daemon --max-workers=1
```

Expected: all parser, position, and local CBZ tests pass.

- [ ] **Step 5: Commit the local CBZ support**

```powershell
git add -- clients/android/reader-native/src/main/java/xyz/alumos/lumosreader/reader/nativeview/ComicReaderController.kt clients/android/reader-native/src/test/java/xyz/alumos/lumosreader/reader/nativeview/ComicReaderControllerTest.kt
git commit -m "feat(android): read cached CBZ pages offline"
```

### Task 4: Add public cache storage and recovery

**Files:**
- Modify: `clients/android/app/src/main/java/xyz/alumos/lumosreader/AppStorage.kt`
- Modify: `clients/android/app/src/main/AndroidManifest.xml` only if the existing legacy permission declaration needs a matching runtime guard
- Test: `clients/android/app/src/test/java/xyz/alumos/lumosreader/CacheModelTest.kt`

**Interfaces:**
- Consumes: `Book`, existing `LumosSession.download`, and `Context.contentResolver`.
- Produces: `ReaderCache.publicCacheName(Book)`, `isPublicCached(Book)`, `publishDownloadedBook(Book, File)`, `deletePublicCache(Book)`, and `restorePublicCache(Book): Boolean`.

- [ ] **Step 1: Add a pure filename test before storage code**

Create a test asserting IDs cannot escape the cache directory and extensions are normalized:

```kotlin
@Test fun publicCacheNameUsesSafeBookIdAndFormat() {
    assertEquals("book123.epub", publicCacheName("book/123", "EPUB"))
}
```

- [ ] **Step 2: Run the focused test and verify it fails**

```powershell
.\gradlew.bat :app:testDebugUnitTest --tests "xyz.alumos.lumosreader.CacheModelTest.publicCacheNameUsesSafeBookIdAndFormat" --no-daemon --max-workers=1
```

- [ ] **Step 3: Implement MediaStore and legacy storage with atomic publication**

Use `MediaStore.Downloads.EXTERNAL_CONTENT_URI` with `RELATIVE_PATH`, `DISPLAY_NAME`, `MIME_TYPE`, and `IS_PENDING`. Query by both relative path and stable display name. For API 28 and below use `Download/LumosReader/BooksCache/.part` and rename after the copy. Keep all resolver and file operations in methods called from an I/O task. Reuse the existing `ReaderCache.directory` for the private full file and the existing `file(book.id, book.format)` naming.

- [ ] **Step 4: Run the focused storage/model tests and app unit tests**

```powershell
.\gradlew.bat :app:testDebugUnitTest --tests "xyz.alumos.lumosreader.CacheModelTest" --no-daemon --max-workers=1
```

Expected: the filename test passes and existing app tests remain green.

- [ ] **Step 5: Commit storage support locally**

```powershell
git add -- clients/android/app/src/main/java/xyz/alumos/lumosreader/AppStorage.kt clients/android/app/src/test/java/xyz/alumos/lumosreader/CacheModelTest.kt clients/android/app/src/main/AndroidManifest.xml
git commit -m "feat(android): publish books to public offline cache"
```

### Task 5: Add long-press actions, compact controls, and series volume selection

**Files:**
- Modify: `clients/android/app/src/main/java/xyz/alumos/lumosreader/MainActivity.kt`
- Modify: `clients/android/app/src/main/java/xyz/alumos/lumosreader/LibraryModel.kt` only if a pure selection helper is needed
- Test: existing `clients/android/app/src/test/java/xyz/alumos/lumosreader/LibraryModelTest.kt` only if a new pure helper is added

**Interfaces:**
- Consumes: existing metadata dialog/save methods, `ReaderCache`, `LumosSession.download`, and `LibraryItem.SeriesEntry`.
- Produces: single-book and series long-press menus, cache state refresh, serial multi-volume cache/delete, and a compact phone library header.

- [ ] **Step 1: Add state for the current long-press target and cache job**

Track one action target, selected series volume IDs, active cache ID, and a short status/progress state. Do not introduce a ViewModel or new dependency; the activity already owns library state and refreshes books in `onResume`.

- [ ] **Step 2: Replace the card details button with combined click behavior**

Use `combinedClickable`: `onClick` keeps the existing book/series open action, `onLongClick` opens the action menu. Keep the nested favorite `IconButton` as the only independent card action. Remove the `TextButton("详情")` block.

- [ ] **Step 3: Add the two action dialogs**

For a single book, actions are metadata and cache/delete. For a series, actions are metadata and volume cache selection. Use existing `MetadataDialog` for the metadata action. The series volume selector lists all volumes with checkboxes, cached markers, per-volume delete buttons, and one serial “缓存所选” action.

- [ ] **Step 4: Implement serial cache operations and legacy permission guard**

Before API 29 cache writes, request `WRITE_EXTERNAL_STORAGE` if not granted; after permission returns, resume the pending single-book or selected-volume operation. Use `LumosSession.download` into a private `.part` file, publish with `ReaderCache`, update the cache state after each volume, stop at the first failure, and leave completed volumes untouched.

- [ ] **Step 5: Compact the phone header**

On narrow screens place the three existing dropdowns in a weighted row with ellipsis, put the favorite filter beside the search field on the next row, and retain the existing wide/tablet layouts. Keep filter semantics, category grouping, tags, and recent ordering unchanged.

- [ ] **Step 6: Run app unit tests and compile the debug source set**

```powershell
.\gradlew.bat :app:testDebugUnitTest :app:compileDebugKotlin --no-daemon --max-workers=1
```

- [ ] **Step 7: Commit the library UI and cache actions locally**

```powershell
git add -- clients/android/app/src/main/java/xyz/alumos/lumosreader/MainActivity.kt clients/android/app/src/main/java/xyz/alumos/lumosreader/LibraryModel.kt clients/android/app/src/test/java/xyz/alumos/lumosreader/LibraryModelTest.kt
git commit -m "feat(android): add long-press cache actions"
```

### Task 6: Restore public files before reading and set the dev version

**Files:**
- Modify: `clients/android/app/src/main/java/xyz/alumos/lumosreader/ReaderActivity.kt`
- Modify: `clients/android/app/src/main/AndroidManifest.xml` only if required by the runtime permission implementation
- Modify: `clients/android/app/build.gradle.kts` to make the default local version `0.1.8-dev`

**Interfaces:**
- Consumes: `ReaderCache.restorePublicCache(Book)` and `ComicReaderController.start(File?)`.
- Produces: offline-first opening for cached document/CBZ files without changing network fallback behavior.

- [ ] **Step 1: Restore the public file asynchronously before the existing open path**

For document readers, restore to `ReaderCache.file(book.id, book.format)` before checking the current full-file or range cache. For CBZ, pass the restored file to `ComicReaderController.start(localFile)`; if no file is available, call `start(null)` and preserve the existing remote API behavior.

- [ ] **Step 2: Set the local default version to `0.1.8-dev`**

Update only the fallback `versionName` in `clients/android/app/build.gradle.kts`; release/tag overrides remain unchanged.

- [ ] **Step 3: Run all Android unit tests**

```powershell
.\gradlew.bat :reader-native:testDebugUnitTest :app:testDebugUnitTest --no-daemon --max-workers=1
```

- [ ] **Step 4: Commit the reader and version changes locally**

```powershell
git add -- clients/android/app/src/main/java/xyz/alumos/lumosreader/ReaderActivity.kt clients/android/app/build.gradle.kts
git commit -m "feat(android): restore public cache offline"
```

### Task 7: Build and verify the `0.1.8-dev` APK in GitHub Actions

**Files:**
- Modify: `.github/workflows/android.yml` to build `dev` pushes with `0.1.8-dev` and upload debug APKs.
- Build output: GitHub Actions artifact `LumosReader-Android-<commit>` containing the two ABI APKs.
- No local full Gradle build unless GitHub Actions reports a concrete failure that requires reproducing locally.

- [ ] **Step 1: Add the dev branch trigger and version argument**

Include `dev` in the Android workflow push branches. For `refs/heads/dev`, pass `-PversionName=0.1.8-dev` to the compile, test, lint, and debug assemble Gradle invocations; keep tag release behavior unchanged. Keep the existing artifact upload and name the debug APKs with the `0.1.8-dev` version.

- [ ] **Step 2: Run formatting and diff checks**

```powershell
git diff --check
git status --short
```

Confirm the only untracked file is the user-provided EPUB and no generated test/cache files are staged.

- [ ] **Step 3: Commit the workflow change locally**

```powershell
git add -- .github/workflows/android.yml clients/android/app/build.gradle.kts
git commit -m "ci(android): build 0.1.8-dev on dev branch"
```

- [ ] **Step 4: Create and push the dev branch**

Create `dev` from the completed local commits and push it to `origin`:

```powershell
git switch -c dev
git push -u origin dev
```

Do not push `main`, create a tag, or create a GitHub Release for this development build.

- [ ] **Step 5: Wait for and inspect the GitHub Actions build**

Use the repository workflow run for `dev` and verify Rust tests, Android unit tests, compile, lint, `assembleDebug`, APK signature verification, and artifact upload all succeed. If the GitHub CLI is available, use `gh run watch` and `gh run download`; otherwise inspect the Actions run in the repository and download the artifact from the run page.

- [ ] **Step 6: Install the downloaded APK and inspect device state**

Use the provided ADB executable to install the matching ABI APK, launch the app, capture a screenshot, and collect filtered `LumosOpen`, `LumosComic`, and Android runtime logs. Do not inject touch events because this device rejects shell input injection; manual interaction remains the acceptance test.

- [ ] **Step 7: Report the APK artifact and manual acceptance checklist**

Report the exact downloaded APK path or Actions artifact URL, version, CI results, and ask the user to install and manually verify compact layout, long press, single/series caching, offline cached reading, and “诡秘之主” text/style behavior.

<!-- The local build fallback is intentionally omitted: GitHub Actions is the normal
     build path for this task, and a local Gradle build is only needed to reproduce
     a concrete CI failure. -->
