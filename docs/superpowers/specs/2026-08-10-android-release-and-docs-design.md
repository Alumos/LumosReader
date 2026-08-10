# 安卓整理、跨端文档与发布设计

## 目标

在保留当前已完成的 Android 书库分页、最近阅读、收藏/标签同步、阅读进度定位与 native 加载优化的前提下，完成一次可验证的 0.1.7 发布：

1. 让卡片收藏标记在图片背景上始终清晰；普通屏使用荧光黄收藏色与半透明深色圆底，E-INK 使用黑白高对比。
2. 将 Android 构建工具与已使用依赖升级到 2026 年 7 月前的最新稳定版本，并迁移弃用的 Kotlin 编译 DSL。
3. 只做能由编译、测试或 lint 证明安全的低风险代码整理，不重写现有阅读器、网络层或状态架构。
4. 用 UTF-8 重写根目录 README，并在 CHANGELOG 中分别记录服务端、Web、Android 的 0.1.7 变更。
5. 构建低并发 APK，推送 `main`，使用 `v0.1.7` 触发镜像构建，使用 `android-v0.1.7` 触发 APK Release。

## 已确认版本

截至 2026-07-31 的稳定版本：

- Android Gradle Plugin `9.3.1`
- Gradle wrapper `9.6.1`
- Kotlin `2.4.10`；`2.4.20` 在查询时仍为 Beta，不采用
- Compose BOM `2026.06.01`
- `androidx.activity:activity-compose` `1.13.0`
- JNA `5.19.1`
- compile/target SDK `36`，min SDK `23`，Java/Kotlin JVM target `17`

## 实现边界

- 收藏状态继续沿用现有 `Book.favorite` 与服务端 metadata API；不添加新的后端接口。
- 星标点击仍只触发收藏保存，不改变卡片主体打开阅读器的行为。
- 不引入新的 Android 依赖，不将 Handler/Executor 盲目替换为协程，不拆分大型 Activity 作为本次发布条件。
- 不删除用户当前工作区的未提交改动；生成的 APK、native `.so` 和构建目录不加入 Git。
- 发行 tag 只在完整验证后创建；不强制推送，远端认证或 workflow 失败时保留本地 commit/tag 并报告实际状态。

## 验收

- `cargo test --offline` 通过。
- Android 全部单元测试、lint、debug APK 构建通过，并验证两种 ABI 的 APK 签名。
- Web `npm run build`、Go `go test ./...`、`go vet ./...` 通过。
- README 与 CHANGELOG 可按 UTF-8 正常显示，且只描述仓库中已实现的行为。
- `main`、`v0.1.7`、`android-v0.1.7` 推送后，分别观察 image/android workflow 的触发状态。
