# Android 原生 EPUB 精排渲染设计

日期：2026-08-10  
范围：Android 客户端的可重排 EPUB；不改变服务端 API、Web 阅读器、TXT/MOBI/AZW3/PDF/CBZ 的现有路径。

## 背景与根因

当前 Android EPUB 章节解析先用正则找到 `body`，再把所有 HTML 标签删除为单一 `String`。这会同时丢失 CSS、标题层级、段落缩进、对齐、相对字号以及图片在正文中的位置。当前只要章节包含图片就尝试走图片页路径，混合章节因此出现“图片在、文字丢”或“文字在、图片丢”的问题。

测试书《诡秘之主》是普通可重排 EPUB，不是固定版式漫画。它使用 XHTML、外部 CSS、`div/p/h1/h2/span`、`br` 和 `img`，典型规则包括正文两端对齐、首行缩进、章节标题居中、相对字号和图片宽度 100%。这些正是现有纯文本路径没有保留的内容。

## 目标与非目标

### 目标

- 混合图片与文字的章节保留原始顺序，图片和文字可以在同一章内分页。
- 保留常见 XHTML 语义：段落、标题、换行、粗体/斜体、颜色、相对字号、首行缩进、左/中/右/两端对齐和图片宽度。
- 继续使用 Android `StaticLayout` 分页；用户已有的字体、字号、行距、边距、颜色和翻页动画继续有效。
- 章节 XHTML 和当前章图片均按需读取；图片解码在现有低优先级 I/O 任务中完成，不阻塞首屏和主线程。
- 纯图片章节继续使用已有 `BitmapPageView`，避免把漫画或固定版式回退到富文本路径。
- 解析失败时保留现有纯文本降级，坏书仍然可以尽可能打开。

### 非目标

- 不引入 WebView、Foliate 或新的大型 EPUB 依赖。
- 不实现 JavaScript、浮动布局、复杂分页 CSS、MathML、SVG 动画和交互式脚本。
- 不预解析 1445 个章节，不把整个 EPUB 或所有图片加载进内存。

## 方案

### 1. 解析模型

`LocalBookParser` 继续使用已加固的 XML DOM 解析器和现有 EPUB 索引。每个章节在按需加载时转换为轻量的原生模型：

- `NativeRichText`：按块保存正文顺序。
- `NativeBlock`：保存一段文本/图片内容以及该段的对齐、首行缩进、字号比例、颜色、粗体/斜体和相对行高。
- `NativeInline.Text`：保存继承 CSS 后的文字样式。
- `NativeInline.Image`：只保存 EPUB 资源路径和相对宽度，不保存图片字节。

`NativeChapter.text` 继续保留纯文本投影，供目录、测试和旧调用方使用；`NativeChapter.richText` 只在章节存在 HTML 排版信息时提供。单一图片且没有可见文字的章节仍设置 `imageEntry`，混合章节不设置 `imageEntry`。

CSS 只解析当前书常用且可安全映射到原生布局的规则：标签、class、`tag.class`、简单后代选择器和内联 `style`；支持 `text-align`、`text-indent`、`font-size`、`font-weight`、`font-style`、`color`、`line-height`、图片 `width` 以及常见块间距。选择器按 CSS specificity 和出现顺序合并。`@media`、`@import`、脚本和未知属性忽略。

样式表在打开 EPUB 元数据时读取一次并随懒加载文档闭包复用；本地和 Range 远程路径共用同一套 CSS/DOM 章节解析。

### 2. 原生渲染

`NativeTextPageView` 增加富文本入口，将 `NativeRichText` 转换为 `SpannableStringBuilder`：

- 文字样式使用 Android 自带 `RelativeSizeSpan`、`StyleSpan`、`ForegroundColorSpan`、`AlignmentSpan` 和首行 `LeadingMarginSpan`。
- 图片先作为带资源路径的占位符加入文本流；当前章的图片在后台通过既有 `NativeDocument.resource` 读取并用 `BitmapFactory` 解码，回到主线程后替换为原生 `ImageSpan`。
- 图片按正文可用宽度和 CSS 相对宽度缩放，保持原始宽高比；图片所在块保留居中/左右对齐。
- `StaticLayout` 仍负责最终分页、翻页和进度回调。视图尺寸变化只重建当前章布局，不重新解析 XHTML。

普通纯文本、MOBI/AZW3/TXT 继续走现有 `String` 入口，保证不改变旧格式行为。

### 3. 生命周期与性能

打开 EPUB 的顺序保持不变：命中索引则直接生成章节目录，当前章按需解析；当前章可见后再预加载相邻章节。富文本图片只在当前章显示前后台加载，相邻章只预解析 XHTML，不提前解码图片。`NativeTextPageView` 在切换章节或销毁时释放不再使用的 Bitmap 引用。

图片加载失败不应使整章失败：保留文字并显示轻量占位；固定版式图片仍使用原有错误提示和重试逻辑。任何本地缓存/Range 读取失败继续沿用现有远程下载回退。

## 数据流

```text
EPUB ZIP/HTTP Range
       │ 只读 container、OPF、CSS、目录索引
       ▼
NativeDocument(章节元数据 + 懒加载闭包)
       │ 当前章
       ▼
安全 XML DOM + CSS 子集
       ▼
NativeRichText(文字样式 + 图片资源路径)
       │ 后台只读当前章图片
       ▼
SpannableStringBuilder + ImageSpan
       ▼
StaticLayout 分页 / 原有阅读进度与动画
```

## 错误处理与兼容性

- XML 外部实体继续由现有安全解析配置和空实体解析器阻断。
- CSS 或 XHTML 不符合支持子集时，跳过无法识别的规则；DOM 解析失败才回退到当前 `htmlText` 纯文本提取。
- 图片路径继续经过现有 URL 解码和 ZIP 路径规范化，并且只允许读取 EPUB 条目表中的资源。
- `imageEntry` 仅代表单图章节；多图或图文混排统一进入富文本模型。
- Android API 23 至当前 API 36 只使用已有 Android 文本、图像和 XML API，不增加最低版本。

## 验证

先添加失败回归测试，再实现：

1. 混合章节的 `imageEntry == null`、纯文本投影仍包含正文，并且富文本模型保留图片资源路径。
2. CSS 对《诡秘之主》样例的 `h2.head`、`h1.part-title`、`.js p`、`.szbig` 和 `.imgh img` 产生预期块/行内样式。
3. 纯图片章节仍走 `imageEntry`，现有 TXT/MOBI/AZW3/远程 EPUB 测试不回归。
4. `reader-native` 与 `app` 单元测试通过；随后低资源构建 Android APK，并用测试书手动验证首章图片、引语、卷标题、长章节分页和样式设置。

