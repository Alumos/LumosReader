package xyz.alumos.lumosreader.reader.nativeview

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.system.measureTimeMillis

class LocalBookParserTest {
    @Test fun parsesEpubSpineAndRelativePaths() {
        val file = File.createTempFile("lumos-parser-", ".epub")
        ZipOutputStream(file.outputStream()).use { zip ->
            fun entry(name: String, content: String) { zip.putNextEntry(ZipEntry(name)); zip.write(content.toByteArray()); zip.closeEntry() }
            entry("META-INF/container.xml", """<container><rootfiles><rootfile full-path="OPS/package.opf"/></rootfiles></container>""")
            entry("OPS/package.opf", """<package xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><manifest><item id="one" href="text/../text/one.xhtml"/><item id="two" href="text/two.xhtml"/></manifest><spine><itemref idref="one"/><itemref idref="two"/></spine></package>""")
            entry("OPS/text/one.xhtml", "<html><head><title>第一章</title></head><body><h1>标题</h1><p>你好&amp;世界</p></body></html>")
            entry("OPS/text/two.xhtml", "<html><head><title>第二章</title></head><body><p>结尾</p></body></html>")
        }
        val parsed = LocalBookParser.parse(file, "epub")
        assertTrue(parsed.isLazy)
        assertEquals("第一章", parsed.chapterAt(0).title)
        assertEquals("第二章", parsed.chapterAt(1).title)
        assertTrue(parsed.chapterAt(0).text.contains("你好&世界"))
        val plainParagraph = requireNotNull(parsed.chapterAt(0).richText).blocks.first { block ->
            block.inlines.filterIsInstance<NativeInline.Text>().any { it.value.contains("你好&世界") }
        }
        assertEquals(null, plainParagraph.style.indentEm)
        assertEquals(null, plainParagraph.style.alignment)
        assertEquals(null, plainParagraph.style.lineHeight)
        assertEquals(0f, plainParagraph.marginTopEm, .001f)
        assertEquals(0f, plainParagraph.marginBottomEm, .001f)
        file.delete()
    }

    @Test fun extractsFixedLayoutImagePage() {
        val file = File.createTempFile("lumos-image-parser-", ".epub")
        ZipOutputStream(file.outputStream()).use { zip ->
            fun entry(name: String, content: ByteArray) { zip.putNextEntry(ZipEntry(name)); zip.write(content); zip.closeEntry() }
            entry("META-INF/container.xml", """<container><rootfiles><rootfile full-path="OPS/package.opf"/></rootfiles></container>""".toByteArray())
            entry("OPS/package.opf", """<package><manifest><item id="page" href="page.xhtml"/></manifest><spine><itemref idref="page"/></spine></package>""".toByteArray())
            entry("OPS/page.xhtml", "<html><body><img src=\"images/page.jpg\"/></body></html>".toByteArray())
            entry("OPS/images/page.jpg", byteArrayOf(1, 2, 3, 4))
        }
        val entry = LocalBookParser.parse(file, "epub").chapterAt(0).imageEntry
        assertEquals(4, LocalBookParser.image(file, requireNotNull(entry)).size)
        file.delete()
    }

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
            entry("OPS/Styles/style.css", """
                body { line-height: 130%; text-align: justify; }
                .imgh img { width: 100%; }
                p { font-size: 2em !important; text-indent: 2em; line-height: 130%; }
                p.no-indent { text-indent: 0; }
                p.normal-height { line-height: normal; }
                h1.part-title { text-align: center; font-size: 1.3em; line-height: 200%; margin-top: 0; margin: 1em 0 1.5em; }
                span.szbig { font-size: 1.5em; }
            """.trimIndent())
            entry("OPS/Styles/other.css", "p { font-size: .5em; }")
            entry("OPS/chapter.xhtml", """
                <!DOCTYPE html PUBLIC "-//W3C//DTD XHTML 1.1//EN" "http://www.w3.org/TR/xhtml11/DTD/xhtml11.dtd">
                <html xmlns="http://www.w3.org/1999/xhtml"><head><link rel="stylesheet" href="Styles/style.css"/></head><body><div class="imgh"><img src="images/header.jpg"/></div>
                <p><strong>bold</strong><em>italic</em>所有人都会死，包括我。</p><p class="no-indent">不缩进</p><p class="normal-height">正常行高</p><h1 class="part-title">第一部<br/><span class="szbig">小丑</span></h1></body></html>
            """.trimIndent())
            entry("OPS/images/header.jpg", "not-a-real-image")
        }
        val chapter = LocalBookParser.parse(file, "epub").chapterAt(0)
        assertTrue(chapter.text.contains("所有人都会死"))
        assertEquals(null, chapter.imageEntry)
        val rich = requireNotNull(chapter.richText)
        assertEquals(listOf("OPS/images/header.jpg"), rich.imageEntries)
        assertTrue(rich.blocks.any { block -> block.inlines.any { it is NativeInline.Image } })
        assertTrue(rich.blocks.any { it.style.alignment == "center" })
        assertTrue(rich.blocks.any { it.style.fontScale == 2f })
        assertTrue(rich.blocks.flatMap { it.inlines }.any { it is NativeInline.Text && it.value == "bold" && it.style.bold })
        assertTrue(rich.blocks.flatMap { it.inlines }.any { it is NativeInline.Text && it.value == "italic" && it.style.italic })
        assertTrue(rich.blocks.flatMap { it.inlines }.filterIsInstance<NativeInline.Text>().any { it.style.fontScale > 1f })
        val prose = rich.blocks.first { block ->
            block.inlines.filterIsInstance<NativeInline.Text>().any { it.value.contains("所有人都会死") }
        }
        val noIndent = rich.blocks.first { block ->
            block.inlines.filterIsInstance<NativeInline.Text>().any { it.value.contains("不缩进") }
        }
        val normalHeight = rich.blocks.first { block ->
            block.inlines.filterIsInstance<NativeInline.Text>().any { it.value.contains("正常行高") }
        }
        val title = rich.blocks.first { it.style.alignment == "center" }
        assertTrue(title.isTitle)
        assertTrue(prose.isTitle.not())
        assertEquals(4f, prose.style.indentEm!!, .001f)
        assertEquals(1.3f, prose.style.lineHeight!!, .001f)
        assertEquals(0f, noIndent.style.indentEm!!, .001f)
        assertEquals(null, normalHeight.style.lineHeight)
        assertEquals(2f, title.style.lineHeight!!, .001f)
        assertEquals(1f, title.marginTopEm, .001f)
        assertEquals(1.5f, title.marginBottomEm, .001f)
        val firstImage = rich.blocks.indexOfFirst { it.inlines.any { inline -> inline is NativeInline.Image } }
        val firstText = rich.blocks.indexOfFirst { it.inlines.any { inline -> inline is NativeInline.Text && inline.value.contains("所有人都会死") } }
        assertTrue(firstImage in 0 until firstText)
        file.delete()
    }

    @Test fun normalizesNestedBlockMarginsToTheChildFontScale() {
        val file = File.createTempFile("lumos-nested-margin-", ".epub")
        ZipOutputStream(file.outputStream()).use { zip ->
            fun entry(name: String, content: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray())
                zip.closeEntry()
            }
            entry("META-INF/container.xml", """<container><rootfiles><rootfile full-path="OPS/package.opf"/></rootfiles></container>""")
            entry("OPS/package.opf", """<package><manifest><item id="chapter" href="chapter.xhtml"/></manifest><spine><itemref idref="chapter"/></spine></package>""")
            entry("OPS/chapter.xhtml", """<html><body><div style="margin: 1em 0"><h1>Title</h1></div></body></html>""")
        }
        val title = requireNotNull(LocalBookParser.parse(file, "epub").chapterAt(0).richText).blocks.single()
        assertEquals(1.5f, title.style.fontScale, .001f)
        assertEquals(2f / 3f, title.marginTopEm, .001f)
        assertEquals(2f / 3f, title.marginBottomEm, .001f)
        file.delete()
    }

    @Test fun usesEpub2NcxChapterTitlesInsteadOfFileNumbers() {
        val file = File.createTempFile("lumos-ncx-", ".epub")
        ZipOutputStream(file.outputStream()).use { zip ->
            fun entry(name: String, content: String) { zip.putNextEntry(ZipEntry(name)); zip.write(content.toByteArray()); zip.closeEntry() }
            entry("META-INF/container.xml", """<container><rootfiles><rootfile full-path="OPS/content.opf"/></rootfiles></container>""")
            entry("OPS/content.opf", """<package><manifest><item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/><item id="c1" href="001.xhtml"/><item id="c2" href="002.xhtml"/></manifest><spine toc="ncx"><itemref idref="c1"/><itemref idref="c2"/></spine></package>""")
            entry("OPS/toc.ncx", """<ncx><navMap><navPoint><navLabel><text>第一章 开始</text></navLabel><content src="001.xhtml"/></navPoint><navPoint><navLabel><text>第二章 继续</text></navLabel><content src="002.xhtml"/></navPoint></navMap></ncx>""")
            entry("OPS/001.xhtml", "<html><head><title>001</title></head><body>正文一</body></html>")
            entry("OPS/002.xhtml", "<html><head><title>002</title></head><body>正文二</body></html>")
        }
        val parsed = LocalBookParser.parse(file, "epub")
        assertEquals(listOf("第一章 开始", "第二章 继续"), parsed.chapters.map(NativeChapter::title))
        file.delete()
    }

    @Test fun parsesLargeEpub2NavigationInLinearTime() {
        val count = 6_100
        val file = File.createTempFile("lumos-large-ncx-", ".epub")
        ZipOutputStream(file.outputStream()).use { zip ->
            fun entry(name: String, content: String) { zip.putNextEntry(ZipEntry(name)); zip.write(content.toByteArray()); zip.closeEntry() }
            val manifest = buildString {
                append("<item id=\"ncx\" href=\"toc.ncx\" media-type=\"application/x-dtbncx+xml\"/>")
                repeat(count) { append("<item id=\"c$it\" href=\"$it.xhtml\"/>") }
            }
            val spine = buildString { repeat(count) { append("<itemref idref=\"c$it\"/>") } }
            val ncx = buildString {
                append("<ncx><navMap>")
                repeat(count) { append("<navPoint><navLabel><text>Chapter $it</text></navLabel><content src=\"$it.xhtml\"/></navPoint>") }
                append("</navMap></ncx>")
            }
            entry("META-INF/container.xml", """<container><rootfiles><rootfile full-path="OPS/content.opf"/></rootfiles></container>""")
            entry("OPS/content.opf", "<package><manifest>$manifest</manifest><spine toc=\"ncx\">$spine</spine></package>")
            entry("OPS/toc.ncx", ncx)
            repeat(count) { entry("OPS/$it.xhtml", "<html><body>Body $it</body></html>") }
        }
        lateinit var parsed: NativeDocument
        var index: ByteArray? = null
        val elapsed = measureTimeMillis { parsed = LocalBookParser.parse(file, "epub", onEpubIndex = { index = it }) }
        assertEquals(count, parsed.chapters.size)
        assertEquals("Chapter 6099", parsed.chapters.last().title)
        assertTrue("large NCX parse took ${elapsed}ms", elapsed < 3_000)
        val indexedElapsed = measureTimeMillis { parsed = LocalBookParser.parse(file, "epub", index) }
        assertEquals("Chapter 6099", parsed.chapters.last().title)
        assertTrue("cached index parse took ${indexedElapsed}ms", indexedElapsed < elapsed)
        file.delete()
    }

    @Test fun rejectsUnsupportedFormat() {
        val file = File.createTempFile("lumos-parser-", ".bin")
        val error = runCatching { LocalBookParser.parse(file, "docx") }.exceptionOrNull()
        assertTrue(error?.message.orEmpty().contains("暂不支持"))
        file.delete()
    }

    @Test fun lazyDocumentCoalescesConcurrentReadsOfTheSameChapter() {
        val loads = AtomicInteger()
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val document = NativeDocument(listOf(NativeChapter("第一章", "")), chapterLoader = {
            loads.incrementAndGet()
            started.countDown()
            release.await()
            NativeChapter("第一章", "正文")
        })
        val results = arrayOfNulls<NativeChapter>(2)
        val first = Thread { results[0] = document.chapterAt(0) }.apply { start() }
        started.await()
        val second = Thread { results[1] = document.chapterAt(0) }.apply { start() }
        release.countDown()
        first.join(); second.join()
        assertEquals(1, loads.get())
        assertEquals("正文", results[0]?.text)
        assertEquals(results[0], results[1])
    }
}
