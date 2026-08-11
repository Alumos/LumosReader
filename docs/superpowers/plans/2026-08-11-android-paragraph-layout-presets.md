# Android Paragraph Layout and Presets Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Stop paragraph indentation/alignment from accumulating across EPUB blocks and provide three consistent Chinese-reading presets.

**Architecture:** Keep the existing parser, rich-text model, `SpannableStringBuilder`, and `StaticLayout`. Compute final block ranges from transformed block lengths, append the whole chapter first, and only then attach paragraph spans; move built-in preset construction to a pure settings function so exact values are testable and cannot inherit stale spacing.

**Tech Stack:** Kotlin/JVM 17, Android API 23–36, Android text spans, JUnit 4, Gradle 9.6.1.

## Global Constraints

- Android only; no server, Web reader, Rust core, format routing, or cache changes.
- No book-title, book-ID, chapter-index, or EPUB-specific compatibility rules.
- Add no dependency, WebView, CSS engine, or persistence table.
- Preserve explicit author indentation/alignment and all current rich inline styles.
- Use JBR 21, the installed Android SDK, `--no-daemon`, and `--max-workers=1`.
- Do not commit APKs, screenshots, EPUBs, logs, generated bindings, or build output.

---

### Task 1: Isolate rich paragraph span ranges

**Files:**
- Modify: `clients/android/reader-native/src/main/java/xyz/alumos/lumosreader/reader/nativeview/NativeRichText.kt`
- Modify: `clients/android/reader-native/src/main/java/xyz/alumos/lumosreader/reader/nativeview/NativeTextPageView.kt:227-288`
- Test: `clients/android/reader-native/src/test/java/xyz/alumos/lumosreader/reader/nativeview/NativeRichTextTest.kt`

**Interfaces:**
- Produce `NativeBlockRange(start: Int, end: Int, separator: Int?)`.
- Produce `nativeBlockRanges(prefixLength: Int, blockLengths: List<Int>): List<NativeBlockRange>`; `end` includes the one newline separator when present.

- [ ] **Step 1: Write the failing range regression**

Add a test with a two-character prefix and block lengths `3, 4, 2`. Assert end-exclusive ranges `[2, 6)` with separator `5`, `[6, 11)` with separator `10`, and `[11, 13)` with no separator. Also assert every range ends at or before the next range starts.

- [ ] **Step 2: Run the focused test and verify RED**

```powershell
$env:JAVA_HOME='C:\Users\Administrator\.jdks\jbr-21.0.11'
$env:ANDROID_HOME='C:\Users\Administrator\AppData\Local\Android\Sdk'
.\gradlew.bat --no-daemon --max-workers=1 :reader-native:testDebugUnitTest --tests "xyz.alumos.lumosreader.reader.nativeview.NativeRichTextTest"
```

Expected: compilation fails because `nativeBlockRanges` and `NativeBlockRange` do not exist.

- [ ] **Step 3: Add the minimum range planner**

In `NativeRichText.kt`, add the immutable range data class and a linear function that advances a cursor by each non-negative content length plus one separator except after the final block. Clamp the initial prefix to non-negative.

- [ ] **Step 4: Defer paragraph styles until construction is complete**

In `buildRichText`, remember the prefix length, append inline content for every block, record each transformed block content length, and append the existing single newline between blocks. After no further text will be appended, call `nativeBlockRanges` and run the existing `applyBlockStyle` and `ParagraphSpacingSpan` logic once per final range. Do not change inline span flags, line-height calculation, image handling, or CSS precedence.

- [ ] **Step 5: Run the focused test and verify GREEN**

Run the Step 2 command. Expected: `NativeRichTextTest` passes.

- [ ] **Step 6: Commit the renderer checkpoint**

```powershell
git add clients/android/reader-native/src/main/java/xyz/alumos/lumosreader/reader/nativeview/NativeRichText.kt clients/android/reader-native/src/main/java/xyz/alumos/lumosreader/reader/nativeview/NativeTextPageView.kt clients/android/reader-native/src/test/java/xyz/alumos/lumosreader/reader/nativeview/NativeRichTextTest.kt
git -c user.name=Alumos -c user.email=1281610535@qq.com commit -m "fix(android): isolate paragraph span ranges"
```

### Task 2: Normalize the three built-in reading presets

**Files:**
- Modify: `clients/android/app/src/main/java/xyz/alumos/lumosreader/ReaderSettings.kt`
- Modify: `clients/android/app/src/main/java/xyz/alumos/lumosreader/ReaderActivity.kt:727-731`
- Create: `clients/android/app/src/test/java/xyz/alumos/lumosreader/ReaderSettingsTest.kt`

**Interfaces:**
- Produce `builtInReaderTemplates(base: ReaderSettings, einkMode: Boolean): List<Pair<String, ReaderSettings>>`.
- Preserve base font names and animation; explicitly set font size, line spacing, horizontal margin, custom-spacing state, letter spacing, word spacing, paragraph spacing, indent, alignment, custom-margin state, and background.

- [ ] **Step 1: Write the failing preset regression**

Construct a base setting with deliberately stale values (`letterSpacing=.3f`, `wordSpacing=3f`, `paragraphSpacing=50f`, `indent=8`, `alignment="right"`). Assert the three literal presets from the design table, including `indent=2`, `alignment="justify"`, and normal word spacing for all three.

- [ ] **Step 2: Run the app test and verify RED**

```powershell
$env:JAVA_HOME='C:\Users\Administrator\.jdks\jbr-21.0.11'
$env:ANDROID_HOME='C:\Users\Administrator\AppData\Local\Android\Sdk'
.\gradlew.bat --no-daemon --max-workers=1 :app:testDebugUnitTest --tests "xyz.alumos.lumosreader.ReaderSettingsTest"
```

Expected: compilation fails because `builtInReaderTemplates` does not exist.

- [ ] **Step 3: Implement the pure preset function and use it**

Add the pure function to `ReaderSettings.kt` with these exact values: 舒适 `19/1.60/28/0/1/2/2/justify/white`; 大字护眼 `23/1.65/32/.01/1/3/2/justify/green` (white on E-INK); 紧凑 `17/1.42/22/0/1/0/2/justify/white`. Here the numeric sequence is font size, line height, margin, letter spacing, word spacing, paragraph gap, and indent. Replace the activity’s private list body with `builtInReaderTemplates(settings, einkMode)`.

- [ ] **Step 4: Run the app test and verify GREEN**

Run the Step 2 command. Expected: `ReaderSettingsTest` passes.

- [ ] **Step 5: Commit the preset checkpoint**

```powershell
git add clients/android/app/src/main/java/xyz/alumos/lumosreader/ReaderSettings.kt clients/android/app/src/main/java/xyz/alumos/lumosreader/ReaderActivity.kt clients/android/app/src/test/java/xyz/alumos/lumosreader/ReaderSettingsTest.kt
git -c user.name=Alumos -c user.email=1281610535@qq.com commit -m "fix(android): normalize reading presets"
```

### Task 3: Verify on both reported EPUB paths

**Files:** No source changes unless a failing verification exposes a root-cause defect.

- [ ] **Step 1: Run the complete Android gate**

```powershell
$env:JAVA_HOME='C:\Users\Administrator\.jdks\jbr-21.0.11'
$env:ANDROID_HOME='C:\Users\Administrator\AppData\Local\Android\Sdk'
$env:CARGO_BUILD_JOBS='1'
.\gradlew.bat --no-daemon --max-workers=1 :reader-native:testDebugUnitTest :app:testDebugUnitTest lint assembleDebug
git diff --check
```

Expected: all tests pass, lint has no error, debug APK builds, and the diff check is empty.

- [ ] **Step 2: Install while preserving user data**

```powershell
& 'C:\Users\Administrator\Downloads\platform-tools\adb.exe' -s 2345b891 install -r 'app\build\outputs\apk\debug\app-arm64-v8a-debug.apk'
```

- [ ] **Step 3: Verify 《武炼巅峰》**

Select “舒适”, reopen chapter 1496 page 1, and capture the app-process log and screenshot. Every ordinary paragraph must begin at the same two-character offset, continuation lines at the page margin, with stable 1.60 line height and 2dp paragraph gap.

- [ ] **Step 4: Verify styled 《诡秘之主》**

Reopen the original styled chapter. Confirm ordinary paragraphs use a single two-character fallback only when CSS omits indentation, explicit zero-indent/centered/right-aligned blocks remain unindented, special font sizes remain visible, images keep natural height, and no cumulative spacing appears.

- [ ] **Step 5: Check repository state**

```powershell
git status --short --branch
git log -8 --oneline --decorate
```

Expected: only planned source, test, spec, and plan commits are present; no diagnostic artifact is tracked.
