# Native EPUB, Web Fixes, and Unified Version Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Deliver the confirmed native EPUB rich renderer, restore direct favorite actions for Web book cards, remove the Foliate sandbox warning, and make the server/Web/Android release version contract consistent.

**Architecture:** Keep Android on the existing lazy `NativeDocument` + `StaticLayout` path. Parse only a small, safe EPUB XHTML/CSS subset into a platform-neutral rich model, then materialize Android spans and current-chapter `ImageSpan`s in the existing reader. Keep Web changes local to the card action and Vite Foliate compatibility transform. Make `internal/version/VERSION` the single release value; Go embeds it, Gradle reads it, Web package metadata is checked against it, and both release workflows consume the same `vX.Y.Z` tag.

**Tech Stack:** Kotlin/Android API 23–36, Android `StaticLayout`/Spans/`BitmapFactory`, secure XML DOM, Go `go:embed`, React/TypeScript/Vite, GitHub Actions, JUnit 4.

## Global Constraints

- Native Android EPUB rendering must not use WebView, Foliate, or a new EPUB dependency.
- Preserve EPUB lazy chapter loading, remote ZIP Range reads, existing private/public cache recovery, and TXT/MOBI/AZW3/PDF/CBZ behavior.
- Only the current rich-text chapter may decode images; image bytes and ZIP/network reads stay off the main thread.
- A single development value is `0.1.8-dev`; a formal release uses one tag `v0.1.8` for server image and Android APK release.
- The untracked test EPUB `诡秘之主 - 爱潜水的乌贼.epub` remains untracked and is never added to Git.
- Do not push GitHub from this session; local commits are allowed for checkpoints.
- Gradle verification/build commands use `--no-daemon --max-workers=1`.

---

### Task 1: Establish the unified version contract

**Files:**
- Create: `internal/version/VERSION`
- Create: `internal/version/version.go`
- Create: `internal/version/version_test.go`
- Create: `scripts/check-version.mjs`
- Modify: `internal/server/runtime.go`
- Modify: `internal/server/app.go`
- Modify: `web/package.json`
- Modify: `web/package-lock.json`
- Modify: `clients/android/app/build.gradle.kts`
- Modify: `clients/android/rust/Cargo.toml`
- Modify: `clients/android/rust/Cargo.lock`
- Modify: `README.md`
- Modify: `CHANGELOG.md`
- Modify: `.github/workflows/android.yml`

**Interfaces:**
- Produces `version.Value`, a trimmed embedded string consumed by `/api/server`.
- Produces `internal/version/VERSION`, containing exactly `0.1.8-dev` for the current `dev` branch.
- Produces `node scripts/check-version.mjs`, which exits non-zero if the canonical version, Web package root versions, or Cargo package version disagree.
- Produces a release workflow contract where `v0.1.8` is the common Docker/Android release tag.

- [ ] **Step 1: Write the failing version test**

Create `internal/version/version_test.go`:

```go
package version

import (
	"regexp"
	"strings"
	"testing"
)

func TestValueIsNormalizedSemver(t *testing.T) {
	if strings.TrimSpace(Value) != Value {
		t.Fatalf("version contains whitespace: %q", Value)
	}
	if !regexp.MustCompile(`^\d+\.\d+\.\d+([.-][0-9A-Za-z.-]+)?$`).MatchString(Value) {
		t.Fatalf("invalid repository version %q", Value)
	}
}
```

Run from the repository root:

```powershell
go test ./internal/version
```

Expected: FAIL because the version package and embedded source do not exist.

- [ ] **Step 2: Add the embedded source and route the server through it**

Add `internal/version/VERSION` with one line `0.1.8-dev`, then add `internal/version/version.go`:

```go
package version

import (
	_ "embed"
	"strings"
)

//go:embed VERSION
var raw string

var Value = strings.TrimSpace(raw)
```

Replace `const version = "0.5.1"` in `internal/server/runtime.go` with an import of `github.com/alumos/lumosreader/internal/version`, and replace the `/api/server` value in `internal/server/app.go` with `version.Value`.

- [ ] **Step 3: Make all client/package metadata consume the same value**

In `clients/android/app/build.gradle.kts`, replace the hardcoded fallback with:

```kotlin
val repositoryVersion = file("../../internal/version/VERSION").readText().trim()
versionName = providers.gradleProperty("versionName").orNull ?: repositoryVersion
```

Set the root Web package version and the `packages[""]` lockfile version to `0.1.8-dev`. Set the `lumos-core` package version in both `clients/android/rust/Cargo.toml` and its local package entry in `Cargo.lock` to `0.1.8-dev`.

Add `scripts/check-version.mjs`:

```js
import { readFile } from "node:fs/promises";

const root = new URL("..", import.meta.url);
const read = (path) => readFile(new URL(path, root), "utf8");
const expected = (await read("internal/version/VERSION")).trim();
const packageJson = JSON.parse(await read("web/package.json"));
const lock = JSON.parse(await read("web/package-lock.json"));
const cargo = await read("clients/android/rust/Cargo.toml");
const errors = [];
if (packageJson.version !== expected) errors.push(`web/package.json=${packageJson.version}`);
if (lock.version !== expected || lock.packages?.[""].version !== expected) errors.push("web/package-lock.json root version mismatch");
if (!new RegExp(`name = "lumos-core"\\s+version = "${expected.replaceAll(".", "\\.")}"`).test(cargo)) errors.push("Cargo.toml version mismatch");
if (errors.length) throw new Error(`version mismatch: expected ${expected}; ${errors.join(", ")}`);
console.log(`LumosReader ${expected}`);
```

- [ ] **Step 4: Normalize release workflow tags and documentation**

In `.github/workflows/android.yml`:

- Change tag trigger from `android-v*` to `v*`.
- Read `LUMOS_VERSION` from `internal/version/VERSION` instead of hardcoding `0.1.8-dev` and `0.1.6-dev`.
- Replace every release condition `startsWith(github.ref, 'refs/tags/android-v')` with `startsWith(github.ref, 'refs/tags/v')`.
- Derive the release version with `version="${GITHUB_REF_NAME#v}"`.
- Before release assembly, assert `test "$version" = "$LUMOS_VERSION"` and keep the existing semver regex.
- Use the same `v*` condition for release APK naming, notes, and GitHub Release upload.

Add `node scripts/check-version.mjs` to the repository verification commands, update the README badge to `0.1.8-dev`, and add a top `0.1.8-dev` changelog section with separate 服务端/Web/Android subsections. State that a formal release changes the canonical value and changelog header to `0.1.8`, then pushes `v0.1.8`; do not create that release tag in this session.

- [ ] **Step 5: Run the version checks**

```powershell
go test ./internal/version ./internal/server
node scripts/check-version.mjs
git diff --check
```

Expected: PASS, with `/api/server` returning `0.1.8-dev` in the existing server test setup.

- [ ] **Step 6: Commit the version checkpoint locally**

```powershell
git add internal/version scripts/check-version.mjs internal/server/runtime.go internal/server/app.go web/package.json web/package-lock.json clients/android/app/build.gradle.kts clients/android/rust/Cargo.toml clients/android/rust/Cargo.lock README.md CHANGELOG.md .github/workflows/android.yml
git commit -m "build: unify server web and android version"
```

### Task 2: Add a direct favorite action to ordinary Web book cards

**Files:**
- Modify: `web/src/App.tsx`
- Modify: `web/src/index.css`
- Modify: `scripts/ui-check.mjs`

**Interfaces:**
- Consumes the existing `PUT /api/books/{id}/metadata` endpoint.
- Produces `toggleBookFavorite(book): Promise<void>` in `App` and a `.book-favorite` button for non-series cards.
- Keeps the existing metadata/details button and series-level favorite behavior.

- [ ] **Step 1: Add a failing browser assertion**

In `scripts/ui-check.mjs`, after the first library card assertions, add:

```js
const ordinaryFavoriteButton = await evaluate("document.querySelector('.book-card:not(.series-card) .book-favorite')?.tagName === 'BUTTON'");
const ordinaryFavoriteLabel = await evaluate("document.querySelector('.book-card:not(.series-card) .book-favorite')?.getAttribute('aria-label') ?? ''");
```

Include `!ordinaryFavoriteButton || !/收藏|取消收藏/.test(ordinaryFavoriteLabel)` in the final failure condition and include both values in the failure JSON. Run the existing browser check against the local fixture; expected: FAIL because ordinary cards only expose `.book-card-details` and the static cover mark.

- [ ] **Step 2: Implement the smallest shared metadata toggle**

Add beside `toggleSeriesFavorite` in `App`:

```tsx
const toggleBookFavorite = useCallback(async (book: Book) => {
  setError("");
  try {
    const updated = await api<Book>(`/api/books/${book.id}/metadata`, {
      method: "PUT",
      body: JSON.stringify({ favorite: !book.favorite, tags: book.tags ?? [] }),
    });
    setBooks((current) => current.map((item) => item.id === updated.id ? updated : item));
  } catch (reason) {
    setError(reason instanceof Error ? reason.message : "收藏保存失败");
    await loadBooks().catch(() => undefined);
  }
}, [loadBooks]);
```

Pass `onFavorite={( ) => toggleBookFavorite(book)}` to `BookCard`. Add a local busy flag in `BookCard` and render a sibling button, never nesting it inside the existing open button:

```tsx
const [busy, setBusy] = useState(false);
const toggle = async () => { setBusy(true); try { await onFavorite(); } finally { setBusy(false); } };
<button className="book-favorite" aria-label={book.favorite ? `取消收藏${book.title}` : `收藏${book.title}`} aria-pressed={book.favorite} disabled={busy} onClick={toggle}>
  <Star size={16} fill={book.favorite ? "currentColor" : "none"} />
</button>
```

Remove the old non-interactive `favorite-mark` from the cover. Keep the metadata button and place it immediately to the left of `.book-favorite` on grid cards so both actions remain reachable.

- [ ] **Step 3: Make both actions visible and high contrast**

Add `.book-favorite` styles matching `.series-favorite` with a dark translucent circular/rounded background, a visible fluorescent-yellow pressed state, and `cursor: wait` while saving. Set `.book-card-details { right: 46px; }` for grid cards and keep list-card controls visible without overlapping the text. Add `:focus-visible` outlines for both controls.

- [ ] **Step 4: Run Web typecheck/build and the browser assertion**

```powershell
node scripts/check-version.mjs
Push-Location web
npm.cmd ci
npm.cmd run build
Pop-Location
```

Run the existing `scripts/ui-check.mjs` with the local fixture. Expected: the ordinary card has a button with the correct accessible label, and no React/runtime exception occurs while toggling it.

- [ ] **Step 5: Commit the Web favorite checkpoint locally**

```powershell
git add web/src/App.tsx web/src/index.css scripts/ui-check.mjs
git commit -m "fix(web): add favorite action to book cards"
```

### Task 3: Remove the Foliate sandbox warning without weakening the reader boundary

**Files:**
- Modify: `web/build/foliateCompatibility.ts`
- Create: `scripts/foliate-compat-check.mjs`

**Interfaces:**
- Produces `withoutUnsafeSandboxPair(code: string): string`, a pure source rewrite used by the Vite plugin.
- Keeps `allow-same-origin` for Foliate section inspection and removes only the dangerous `allow-scripts` + `allow-same-origin` combination; EPUB scripts remain disabled.

- [ ] **Step 1: Add a failing compatibility check**

Create `scripts/foliate-compat-check.mjs`:

```js
import { withoutUnsafeSandboxPair } from "../web/build/foliateCompatibility.ts";

const input = `a.setAttribute("sandbox", "allow-scripts allow-same-origin"); b.sandbox = "allow-same-origin allow-scripts";`;
const output = withoutUnsafeSandboxPair(input);
if (/allow-scripts\\s+allow-same-origin|allow-same-origin\\s+allow-scripts/.test(output)) {
  throw new Error(`unsafe sandbox pair remains: ${output}`);
}
if (!output.includes("allow-same-origin")) throw new Error("same-origin inspection capability was removed");
console.log(output);
```

Run with Node 26’s TypeScript stripping:

```powershell
node --experimental-strip-types scripts/foliate-compat-check.mjs
```

Expected: FAIL because the exported rewrite does not exist.

- [ ] **Step 2: Implement and apply the narrow source rewrite**

Add this pure function to `web/build/foliateCompatibility.ts`:

```ts
export function withoutUnsafeSandboxPair(code: string) {
  return code.replace(/allow-scripts\s+allow-same-origin|allow-same-origin\s+allow-scripts/g, "allow-same-origin");
}
```

After the existing exact compatibility patches run, set `code = withoutUnsafeSandboxPair(code);` before returning it. This handles upstream attribute order without changing unrelated `allow-scripts` uses. The existing Android `srcdoc` path already sets only `allow-same-origin`.

- [ ] **Step 3: Verify the warning fix against source and production output**

```powershell
node --experimental-strip-types scripts/foliate-compat-check.mjs
Push-Location web
npm.cmd run build
Pop-Location
rg -n "allow-scripts[[:space:]]+allow-same-origin|allow-same-origin[[:space:]]+allow-scripts" web/dist
```

Expected: the check passes and the final `rg` finds no unsafe pair. The existing UI/device check must still open both the reflowable demo EPUB and fixed-layout fixture without runtime exceptions.

- [ ] **Step 4: Commit the compatibility checkpoint locally**

```powershell
git add web/build/foliateCompatibility.ts scripts/foliate-compat-check.mjs
git commit -m "fix(web): remove unsafe Foliate sandbox pairing"
```

### Task 4: Add the platform-neutral native rich EPUB model and regression tests

**Files:**
- Create: `clients/android/reader-native/src/main/java/xyz/alumos/lumosreader/reader/nativeview/NativeRichText.kt`
- Modify: `clients/android/reader-native/src/main/java/xyz/alumos/lumosreader/reader/nativeview/LocalBookParser.kt`
- Modify: `clients/android/reader-native/src/test/java/xyz/alumos/lumosreader/reader/nativeview/LocalBookParserTest.kt`

**Interfaces:**
- Produces `NativeTextStyle`, `NativeInline.Text`, `NativeInline.Image`, `NativeBlock`, and `NativeRichText` without Android UI dependencies.
- Extends `NativeChapter` with `richText: NativeRichText?` while preserving `title`, `text`, and `imageEntry`.
- `NativeRichText.imageEntries` returns distinct resource paths in document order; `NativeRichText.plainText` is the text-only projection.

- [ ] **Step 1: Write the failing mixed-EPUB and CSS assertions**

Extend `keepsMixedImageAndTextChapterOnTextPath` with:

```kotlin
val rich = requireNotNull(chapter.richText)
assertEquals(listOf("OPS/images/header.jpg"), rich.imageEntries)
assertTrue(rich.blocks.any { block -> block.inlines.any { it is NativeInline.Image } })
assertTrue(rich.blocks.any { it.style.alignment == "center" })
assertTrue(rich.blocks.flatMap { it.inlines }.filterIsInstance<NativeInline.Text>().any { it.style.fontScale > 1f })
```

Add `OPS/Styles/style.css` to the fixture with `.imgh img { width: 100%; } h1.part-title { text-align: center; font-size: 1.3em; } span.szbig { font-size: 1.5em; }`, and include a heading/span in the XHTML. Run:

```powershell
Push-Location clients/android
.\gradlew.bat :reader-native:testDebugUnitTest --tests "xyz.alumos.lumosreader.reader.nativeview.LocalBookParserTest.keepsMixedImageAndTextChapterOnTextPath" --no-daemon --max-workers=1
Pop-Location
```

Expected: FAIL to compile because the rich model is not defined.

- [ ] **Step 2: Add the minimum pure model**

Create `NativeRichText.kt` with:

```kotlin
data class NativeTextStyle(
    val fontScale: Float = 1f,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val color: Int? = null,
    val alignment: String? = null,
    val indentEm: Float = 0f,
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
    val imageEntries: List<String> get() = blocks.flatMap { block -> block.inlines }.filterIsInstance<NativeInline.Image>().map(NativeInline.Image::entry).distinct()
    val plainText: String get() = blocks.joinToString("\n\n") { block -> block.inlines.filterIsInstance<NativeInline.Text>().joinToString("") { it.value } }.trim()
}
```

Extend `NativeChapter` with `val richText: NativeRichText? = null` and leave old constructors source-compatible.

- [ ] **Step 3: Run the model and existing tests**

```powershell
Push-Location clients/android
.\gradlew.bat :reader-native:testDebugUnitTest --no-daemon --max-workers=1
Pop-Location
```

Expected: the model compiles, the new assertions still fail because the parser has not produced rich blocks, and existing image-only/lazy tests remain runnable.

- [ ] **Step 4: Commit the test/model checkpoint locally**

```powershell
git add clients/android/reader-native/src/main/java/xyz/alumos/lumosreader/reader/nativeview/NativeRichText.kt clients/android/reader-native/src/main/java/xyz/alumos/lumosreader/reader/nativeview/LocalBookParser.kt clients/android/reader-native/src/test/java/xyz/alumos/lumosreader/reader/nativeview/LocalBookParserTest.kt
git commit -m "test(android): specify native rich EPUB model"
```

### Task 5: Parse XHTML and common CSS into the rich model

**Files:**
- Modify: `clients/android/reader-native/src/main/java/xyz/alumos/lumosreader/reader/nativeview/LocalBookParser.kt`
- Test: `clients/android/reader-native/src/test/java/xyz/alumos/lumosreader/reader/nativeview/LocalBookParserTest.kt`

**Interfaces:**
- `parseEpub` and `parseRemoteEpub` load `.css` entries once and pass one immutable stylesheet to their lazy chapter loaders.
- `parseHtmlChapter` first calls secure DOM/CSS rendering and falls back to the existing `htmlText` projection only when DOM parsing fails.
- Image-only chapters still set only `imageEntry`; mixed/multi-image chapters set `richText` and never set `imageEntry`.

- [ ] **Step 1: Implement stylesheet loading and CSS cascade**

Add private parser types/functions in `LocalBookParser.kt`:

```kotlin
private data class CssRule(val selectors: List<String>, val declarations: Map<String, String>, val order: Int)
private data class CssSheet(val rules: List<CssRule>) {
    fun declarations(element: org.w3c.dom.Element): Map<String, String> = rules
        .filter { rule -> rule.selectors.any { selector -> matches(selector, element) } }
        .sortedWith(compareBy<CssRule> { it.selectors.maxOf(::specificity) }.thenBy { it.order })
        .flatMap { it.declarations.entries }
        .associate { it.key to it.value }
}
```

The actual matcher must support the tested forms `tag`, `.class`, `tag.class`, `#id`, `tag.class descendant`, and comma-separated selectors. Strip comments and `@media`/`@import` blocks before reading `{...}` rules. Merge inline `style` declarations after stylesheet declarations. Parse `em`/`%` font sizes relative to the parent, numeric `font-weight` >= 600 as bold, `#rgb`/`#rrggbb` colors, `text-align`, `text-indent`, `line-height`, and percentage image width. Ignore unknown declarations.

- [ ] **Step 2: Implement DOM block/inline rendering**

Use `secureDocuments()` and the existing empty `EntityResolver`. Render `body` children in document order. Treat `p`, `div`, `h1`–`h6`, `section`, `article`, `blockquote`, `li`, and `pre` as block boundaries; treat `br` as a newline inline. Normalize formatting whitespace in text nodes to a single space, preserve all non-whitespace text, and never use `alt` as body text.

For each block, inherit the parent text style, resolve its CSS, collect nested inline text/images, and emit `NativeBlock`. For an image, resolve `src`, `href`, or `xlink:href` through the existing `normalizeEntry`; only emit `NativeInline.Image` when the entry exists in the EPUB entry map. Use `margin-top`/`margin-bottom` as block spacing metadata. Set `chapter.text = rich.plainText`; if it is blank and exactly one image exists, return `NativeChapter(title, "", imageEntry = entry)` with no rich model. Otherwise return `NativeChapter(title, rich.plainText, null, rich)`.

- [ ] **Step 3: Reuse the stylesheet in local and remote lazy paths**

Before cached-index early returns, load CSS entries once:

```kotlin
val styles = parseStylesheets(entries.keys.filter { it.substringAfterLast('/').endsWith(".css", true) }) { path -> entryBytes(path).toString(Charsets.UTF_8) }
```

For local ZIPs use the same function with `ZipFile.getInputStream`; capture `styles` in `localDocument`/`remoteDocument`. Do not read chapter XHTML or images while building the index.

- [ ] **Step 4: Run the parser regression suite**

```powershell
Push-Location clients/android
.\gradlew.bat :reader-native:testDebugUnitTest --tests "xyz.alumos.lumosreader.reader.nativeview.LocalBookParserTest" --no-daemon --max-workers=1
Pop-Location
```

Expected: the mixed-image CSS assertions, image-only test, NCX test, large navigation test, and lazy coalescing test all pass.

- [ ] **Step 5: Commit the parser checkpoint locally**

```powershell
git add clients/android/reader-native/src/main/java/xyz/alumos/lumosreader/reader/nativeview/LocalBookParser.kt clients/android/reader-native/src/test/java/xyz/alumos/lumosreader/reader/nativeview/LocalBookParserTest.kt
git commit -m "fix(android): preserve EPUB structure and CSS in native parser"
```

### Task 6: Materialize rich chapters with native spans and background images

**Files:**
- Modify: `clients/android/reader-native/src/main/java/xyz/alumos/lumosreader/reader/nativeview/NativeTextPageView.kt`
- Modify: `clients/android/app/src/main/java/xyz/alumos/lumosreader/ReaderActivity.kt`

**Interfaces:**
- Adds `NativeTextPageView.setChapter(title: String, rich: NativeRichText, images: Map<String, Bitmap>, fraction: Double, animate: Boolean, direction: Int)`.
- Keeps the existing `setText` and plain `setChapter(title, String, ...)` behavior unchanged.
- `ReaderActivity.showChapter` schedules `NativeRichText.imageEntries` through `doc.resource` on `LumosSession.task`, then commits the text and bitmap map on the UI callback.

- [ ] **Step 1: Add a layout-level regression guard before implementation**

Add an assertion to the parser test that the first mixed block contains an image inline before text blocks, which fails if a future renderer drops images:

```kotlin
val firstImage = rich.blocks.indexOfFirst { it.inlines.any { inline -> inline is NativeInline.Image } }
val firstText = rich.blocks.indexOfFirst { it.inlines.any { inline -> inline is NativeInline.Text && inline.value.contains("所有人都会死") } }
assertTrue(firstImage in 0 until firstText)
```

Run the focused parser test and confirm it is green from Task 5; this is the minimal executable guard for the data-to-render ordering.

- [ ] **Step 2: Build spans from the pure rich model**

In `NativeTextPageView`, keep the current `SpannableString` path for plain text and add a rich builder that:

- appends each block in order with one block separator;
- applies `RelativeSizeSpan`, `StyleSpan`, `ForegroundColorSpan`, and `LeadingMarginSpan.Standard(firstIndentPx, 0)` to inline ranges;
- applies `AlignmentSpan.Standard` to block ranges for center/right/left, leaving justify to the existing API-level justification mode;
- converts each decoded bitmap to a `BitmapDrawable`, sets a width of `contentWidth * widthFraction` while preserving aspect ratio, and applies `ImageSpan` to the object replacement character;
- uses a small neutral `ReplacementSpan` when a resource failed to decode so text remains readable;
- rebuilds only the current layout on size/style changes and recycles replaced bitmap references in `onDetachedFromWindow`/chapter replacement.

Keep the global reader settings as the base paint (font, size, line spacing, margins, color, letter spacing, animation). Rich CSS relative spans are applied on top so the user’s style controls still work.

- [ ] **Step 3: Load only current-chapter images off the main thread**

Add a generation counter in `ReaderActivity` and a helper equivalent to:

```kotlin
private fun loadRichImages(doc: NativeDocument, rich: NativeRichText): Map<String, Bitmap> = buildMap {
    for (entry in rich.imageEntries) {
        val bytes = runCatching { doc.resource(entry) }.getOrNull() ?: continue
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.let { put(entry, it) }
    }
}
```

In `showChapter`, preserve the existing image-only branch first. For a rich chapter, hide the fixed image view, schedule `loadRichImages` with `LumosSession.task`, and call the new `setChapter` only if the generation, document, and chapter still match. If an image fails, call `setChapter` with the successful subset rather than failing the whole chapter. Adjacent chapter preloading remains XHTML-only.

- [ ] **Step 4: Run Android tests, compile, and lint with one worker**

```powershell
Push-Location clients/android
.\gradlew.bat :reader-native:testDebugUnitTest :app:testDebugUnitTest --no-daemon --max-workers=1
.\gradlew.bat -PversionName=0.1.8-dev :app:compileDebugKotlin --no-daemon --max-workers=1
.\gradlew.bat -PversionName=0.1.8-dev lint --no-daemon --max-workers=1
Pop-Location
```

Expected: all existing tests pass, Kotlin compiles, and lint has no new errors.

- [ ] **Step 5: Commit the native renderer checkpoint locally**

```powershell
git add clients/android/reader-native/src/main/java/xyz/alumos/lumosreader/reader/nativeview/NativeTextPageView.kt clients/android/app/src/main/java/xyz/alumos/lumosreader/ReaderActivity.kt
git commit -m "feat(android): render EPUB rich text and images natively"
```

### Task 7: Full verification and handoff

**Files:**
- No production files unless verification exposes a regression.
- Do not add: `诡秘之主 - 爱潜水的乌贼.epub`, `web/node_modules`, `web/dist`, APKs, Gradle build directories, or test reports.

**Interfaces:**
- Verifies server, Web, Android, release-version, and native EPUB paths together.

- [ ] **Step 1: Run repository checks**

```powershell
node scripts/check-version.mjs
go test ./...
go vet ./...
Push-Location web
npm.cmd run build
Pop-Location
Push-Location clients/android
.\gradlew.bat test --no-daemon --max-workers=1
Pop-Location
git diff --check
git status --short --branch
```

- [ ] **Step 2: Run the local Web/device checks when fixtures are available**

Run the existing `scripts/ui-check.mjs` and `scripts/device-reader-check.mjs`; verify ordinary book favorite, series favorite, two reader tabs, both EPUB fixtures, and zero `Runtime.exceptionThrown` entries. Confirm the production bundle contains no unsafe sandbox token pair.

- [ ] **Step 3: Manually test the supplied EPUB**

Start the server on `7766` with the user’s temporary library, open the supplied book on Android, and verify: first-page illustration remains visible, quote remains right-aligned, `第一部/小丑` remains centered and scaled, subsequent paragraphs retain indentation/justification, page turns continue across image/text boundaries, and font/spacing controls still affect the page. Do not copy the test book into Git paths.

- [ ] **Step 4: Build the dev APK with low CPU usage**

```powershell
$env:JAVA_HOME = 'C:\Users\Administrator\.jdks\jbr-21.0.11'
$env:CARGO_BUILD_JOBS = '1'
Push-Location clients/android
.\gradlew.bat -PversionName=0.1.8-dev assembleDebug --no-daemon --max-workers=1
Pop-Location
```

If native Rust libraries are missing, use the existing CI/GitHub Actions build path rather than increasing local worker count. Keep generated APKs outside tracked paths or remove them after the user installs the artifact.

- [ ] **Step 5: Commit only source changes and report exact verification**

```powershell
git status --short --branch
git log -6 --oneline --decorate
```

Report the APK path or CI artifact path, tests run, and any manual checks that require the user’s device. Do not push or create a GitHub release/tag automatically.

