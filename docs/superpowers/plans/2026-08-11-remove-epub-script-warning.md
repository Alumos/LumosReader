# Remove EPUB Script Warning Implementation Plan

> **For agentic workers:** Execute this plan inline, one checkbox at a time. Steps use checkbox (`- [ ]`) syntax.

**Goal:** Remove harmless browser warnings caused by blocked EPUB `<script>` elements while preserving the existing sandbox security boundary.

**Architecture:** Extend the existing Vite Foliate compatibility transform with one pure string sanitizer. When a Foliate section is loaded from a blob URL, fetch its already-resolved HTML, remove script elements before iframe parsing, and use the existing `srcdoc` path; sections without scripts continue using the original blob URL. Both reflowable and fixed-layout loaders receive the same behavior.

**Tech Stack:** TypeScript, Vite source transform, Node 26 TypeScript stripping, GitHub Actions, Docker Buildx.

## Global Constraints

- Never add `allow-scripts` to the sandbox.
- Do not alter EPUB files on the server or in the library.
- Preserve non-script HTML, images, styles, and Foliate's existing blob/`srcdoc` loading behavior.
- Publish the production fix from `main` so `.github/workflows/image.yml` pushes `ghcr.io/alumos/lumosreader:latest`.

### Task 1: Sanitize Foliate section HTML

**Files:**
- Modify: `web/build/foliateCompatibility.ts`
- Modify: `scripts/foliate-compat-check.mjs`
- Modify: `CHANGELOG.md`

**Interfaces:**
- Produces `withoutBookScripts(html: string): string`.
- Keeps `withoutUnsafeSandboxPair(code: string): string` unchanged.

- [ ] **Step 1: Add the failing regression assertion**

Add an import for `withoutBookScripts` and assert that paired and self-closing script elements disappear while normal markup and resource attributes remain:

```js
const inputHTML = '<html><head><script>alert(1)</script><script src="bad.js" /></head><body><p>正文</p><img src="cover.jpg"></body></html>';
const outputHTML = withoutBookScripts(inputHTML);
if (/<script\\b/i.test(outputHTML)) throw new Error(`book scripts remain: ${outputHTML}`);
if (!outputHTML.includes('<p>正文</p>') || !outputHTML.includes('src="cover.jpg"')) throw new Error(`book markup changed: ${outputHTML}`);
```

- [ ] **Step 2: Run the regression assertion and confirm RED**

Run `node --experimental-strip-types scripts/foliate-compat-check.mjs`.

Expected result: fail because `withoutBookScripts` is not exported yet.

- [ ] **Step 3: Implement the smallest sanitizer and apply it to both Foliate loaders**

Add a string-only helper that removes paired and self-closing `<script>` elements. In the existing paginator and fixed-layout compatibility patches, fetch blob HTML for all browsers, sanitize it, and only use `srcdoc` when the sanitized HTML differs; otherwise retain the original `src` path. Keep the iframe sandbox value `allow-same-origin`.

- [ ] **Step 4: Update the changelog**

Under `## [0.1.9]` → `### Web`, add that EPUB scripts are stripped before sandboxed rendering so blocked-script console warnings no longer appear, while scripts remain disabled for safety.

- [ ] **Step 5: Run the focused regression check and production build**

Run:

```powershell
node --experimental-strip-types scripts/foliate-compat-check.mjs
Push-Location web
npm.cmd ci
npm.cmd run build
Pop-Location
rg -n "allow-scripts[[:space:]]+allow-same-origin|allow-same-origin[[:space:]]+allow-scripts" web/dist
```

Expected: the focused check and build exit successfully, and the final `rg` finds no unsafe sandbox pair.

### Task 2: Verify, commit, push, and trigger the production image

**Files:**
- Verify: `web/dist/**` (generated, not committed)
- Verify: `.github/workflows/image.yml`

- [ ] **Step 1: Run repository verification**

Run `go test ./...`, `go vet ./...`, and `git diff --check`; confirm the focused Web check and Web build remain green.

- [ ] **Step 2: Review the exact diff and commit on `main`**

Run `git diff --stat`, `git diff -- web/build/foliateCompatibility.ts scripts/foliate-compat-check.mjs CHANGELOG.md`, then commit only the source, test, changelog, and plan files with `fix(web): strip blocked EPUB scripts`.

- [ ] **Step 3: Push `main` to `origin`**

Run `git push origin main` and verify the remote commit equals the local commit.

- [ ] **Step 4: Verify the Docker workflow trigger**

Because `image.yml` triggers on `main` pushes and enables the `latest` tag on the default branch, report the workflow URL/commit and poll its result with the available GitHub API or Actions interface until it completes or clearly fails.

- [ ] **Step 5: Hand off the update command**

Provide `docker compose pull && docker compose up -d --force-recreate` as the user's update command after the image workflow succeeds.
