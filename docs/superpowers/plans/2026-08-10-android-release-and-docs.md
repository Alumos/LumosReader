# 安卓整理、跨端文档与发布 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 在不破坏已完成的阅读与同步功能的前提下，完成 Android 低风险整理、清晰收藏星标、三端文档更新和 0.1.7 自动发布。

**Architecture:** 复用现有 `LibraryModel` 的纯 Kotlin 逻辑和 `MainActivity` 的卡片 UI，只增加可测试的星标状态文字映射与视觉样式；构建工具链只替换版本和弃用 DSL，不改变运行时架构。README/CHANGELOG 描述当前 Go 服务端、Web 前端和 Android 客户端，发布复用现有 GitHub Actions。

**Tech Stack:** Rust/UniFFI、Go、React/Vite、Kotlin 2.4.10、Jetpack Compose BOM 2026.06.01、AGP 9.3.1、Gradle 9.6.1、JUnit 4.13.2。

## Global Constraints

- 保留工作区已有 Android 改动，尤其是进度定位、native 库、分类分页、收藏标签与服务端同步。
- 不添加 Android 依赖；不做无测试依据的大规模 Activity/ViewModel/协程重构。
- 使用截至 2026-07-31 的稳定版本：AGP 9.3.1、Gradle 9.6.1、Kotlin 2.4.10、Compose BOM 2026.06.01、Activity Compose 1.13.0、JNA 5.19.1。
- compile/target SDK 保持 36，min SDK 保持 23，Java/Kotlin JVM target 保持 17。
- 构建低并发：`CARGO_BUILD_JOBS=1`，Gradle 使用 `--no-daemon --max-workers=1`。
- 不将 `build/`、`.gradle/`、native `.so` 或实验依赖提交到仓库。
- 只有新测试、全量验证均通过后才创建并推送 `v0.1.7` 与 `android-v0.1.7`。

---

### Task 1: 为收藏标记状态补最小回归测试

**Files:**
- Modify: `clients/android/app/src/main/java/xyz/alumos/lumosreader/LibraryModel.kt`
- Modify: `clients/android/app/src/test/java/xyz/alumos/lumosreader/LibraryModelTest.kt`

**Interfaces:**
- Produces `favoriteMarker(favorite: Boolean, partial: Boolean): String`，返回 `★`、`◐` 或 `☆`，供卡片 UI 使用。

- [ ] **Step 1: Write the failing test**

在 `LibraryModelTest` 增加：

```kotlin
@Test
fun favoriteMarkerDistinguishesAllStates() {
    assertEquals("★", favoriteMarker(true, false))
    assertEquals("◐", favoriteMarker(false, true))
    assertEquals("☆", favoriteMarker(false, false))
}
```

- [ ] **Step 2: Run the focused test and verify it fails for the missing helper**

```powershell
Push-Location clients/android
.\gradlew.bat --no-daemon --max-workers=1 :app:testDebugUnitTest --tests xyz.alumos.lumosreader.LibraryModelTest.favoriteMarkerDistinguishesAllStates
Pop-Location
```

Expected: Kotlin test compilation fails because `favoriteMarker` has not been defined。

- [ ] **Step 3: Implement the minimum helper**

在 `LibraryModel.kt` 增加一个三分支函数，并把 `MainActivity` 中等价的内联 `when` 改为调用它；不增加状态类或额外 UI 抽象。

- [ ] **Step 4: Run the focused test and verify it passes**

重复上面的 Gradle 命令，预期该测试通过。

### Task 2: 修复卡片收藏星标可见性

**Files:**
- Modify: `clients/android/app/src/main/java/xyz/alumos/lumosreader/MainActivity.kt`

**Interfaces:**
- 复用 Task 1 的 marker；不改变 `saveMetadata`、`saveSeriesMetadata`、卡片主体 click 或服务端 API。

- [ ] **Step 1: 在 `BookCard` 保留现有状态计算**

继续使用普通书的 `book.favorite`、系列的 `allFavorite`/`partialFavorite` 和 `metadataBusyIds`，将 marker 计算集中到 Task 1 helper。

- [ ] **Step 2: 加入最小高对比视觉层**

把星标按钮放进右上角约 `40.dp` 的圆形底座，普通屏底色使用半透明深色，收藏/部分收藏 marker 使用 `Color(0xFFFFE600)`，未收藏使用白色；E-INK 使用纯黑底和白色 marker。为底座保留内边距，避免点击区域被封面内容吞掉；busy 时仍显示现有进度圈。

- [ ] **Step 3: 运行 app 单元测试与编译检查**

```powershell
Push-Location clients/android
.\gradlew.bat --no-daemon --max-workers=1 :app:testDebugUnitTest :app:compileDebugKotlin
Pop-Location
```

预期无编译错误，Task 1 测试通过。

### Task 3: 升级 Android 工具链并迁移弃用 DSL

**Files:**
- Modify: `clients/android/build.gradle.kts`
- Modify: `clients/android/gradle/wrapper/gradle-wrapper.properties`
- Modify: `clients/android/app/build.gradle.kts`
- Modify: `clients/android/core/build.gradle.kts`
- Modify: `clients/android/reader-native/build.gradle.kts`

**Interfaces:**
- 运行时接口不变；仅构建插件、依赖版本和 Kotlin 编译配置变化。

- [ ] **Step 1: 更新版本号**

将版本改为 AGP `9.3.1`、Kotlin 插件 `2.4.10`、Gradle `9.6.1`、Compose BOM `2026.06.01`、Activity Compose `1.13.0`、JNA `5.19.1`。

- [ ] **Step 2: 迁移 `kotlinOptions`**

在三个 Android module 使用 `kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }`，并增加所需 Kotlin Gradle API import；删除对应的 `kotlinOptions { jvmTarget = "17" }`。保留 Java 17 compileOptions。

- [ ] **Step 3: 低并发执行编译与测试**

```powershell
$env:CARGO_BUILD_JOBS = '1'
Push-Location clients/android
.\gradlew.bat --no-daemon --max-workers=1 :core:test :reader-native:test :app:testDebugUnitTest :app:compileDebugKotlin
Pop-Location
```

预期版本可解析、UniFFI 自动绑定生成成功、所有 Android 测试通过。

### Task 4: 重写 UTF-8 README 与三端 CHANGELOG

**Files:**
- Modify: `README.md`
- Modify: `CHANGELOG.md`

**Interfaces:**
- 文档必须与当前源码和 workflow 一致，不改变运行时代码。

- [ ] **Step 1: 根据仓库实际能力编写 README**

README 采用“二次元大佬风格”但保持可执行：项目定位、三端架构、格式支持、最近阅读/进度/收藏/标签同步、漫画系列、Range/按需加载、字体、E-INK、Docker Compose、环境变量、API 概览、本地开发、Android 构建、发布方式、目录结构和安全提示均使用真实名称与命令。

- [ ] **Step 2: 编写 `0.1.7` 三端日志**

在 CHANGELOG 顶部增加日期为 `2026-08-10` 的 `0.1.7`：分别列出服务端、Web、Android。服务端/Web 只记录当前 `origin/main` 已实现的远程阅读、Range、按需加载、分类/收藏/元数据等变更；Android 记录本轮已验证的分页、同步、进度定位、星标和工具链整理，不夸大未实现的功能。

- [ ] **Step 3: 验证编码与内容**

```powershell
$readme = [System.IO.File]::ReadAllText('README.md')
$changelog = [System.IO.File]::ReadAllText('CHANGELOG.md')
if ($readme.Contains([char]0xFFFD) -or $changelog.Contains([char]0xFFFD)) { throw '文档包含替换字符' }
rg -n '0\.1\.7|服务端|Web|Android|docker compose|gradlew' README.md CHANGELOG.md
```

### Task 5: 全量验证、提交和发布

**Files:**
- Verify: all repository source and workflow files
- Create locally: `v0.1.7` and `android-v0.1.7` tags only after verification

- [ ] **Step 1: Run Go/Web/Rust checks**

```powershell
go test ./...
go vet ./...
Push-Location web
npm run build
Pop-Location
cargo test --offline --manifest-path clients/android/rust/Cargo.toml
```

- [ ] **Step 2: Run low-CPU Android verification and assemble both debug APKs**

```powershell
$env:CARGO_BUILD_JOBS = '1'
Push-Location clients/android
.\gradlew.bat --no-daemon --max-workers=1 test lint assembleDebug
Pop-Location
```

验证 `app-arm64-v8a-debug.apk` 与 `app-armeabi-v7a-debug.apk` 存在，并用 `apksigner verify` 检查签名。

- [ ] **Step 3: Inspect diff and release inputs**

确认没有构建产物、字体、临时依赖、凭据或无关删除；确认版本名默认仍为 `0.1.6-dev`，tag 构建由 workflow 通过 `-PversionName` 注入 `0.1.7`。

- [ ] **Step 4: Commit the verified release**

```powershell
git add -- README.md CHANGELOG.md docs/superpowers/specs/2026-08-10-android-release-and-docs-design.md docs/superpowers/plans/2026-08-10-android-release-and-docs.md clients/android
git commit -m "release: prepare LumosReader 0.1.7"
```

提交前再次确认 `git diff --cached --stat` 只包含源码、测试、构建配置和文档。

- [ ] **Step 5: Push main and release tags**

```powershell
git push origin main
git tag -a v0.1.7 -m "LumosReader v0.1.7"
git tag -a android-v0.1.7 -m "LumosReader Android v0.1.7"
git push origin v0.1.7 android-v0.1.7
```

不强制推送；推送后检查 GitHub Actions 是否触发 `Build image` 与 `Build Android`，并等待 Release workflow 返回结果。

## Plan self-review

- 已覆盖收藏星标、最新稳定 Android 组件、弃用 DSL、README、三端 CHANGELOG、低并发验证、APK 构建、main 推送、镜像 tag 与 Android Release tag。
- 已明确保留现有 dirty worktree 功能，不覆盖阅读、进度、native、Web 或服务端实现。
- 未引入未定义 API、占位符或新的 Android 依赖；所有发布版本和命令均已具体化。
