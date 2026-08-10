package xyz.alumos.lumosreader.reader.nativeview

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import xyz.alumos.lumosreader.core.LumosSession
import uniffi.lumos_core.Book
import uniffi.lumos_core.ComicPage
import java.util.concurrent.atomic.AtomicInteger
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.Locale
import java.util.zip.ZipFile

private val comicImageExtensions = setOf("jpg", "jpeg", "png", "webp", "gif")
private val comicDigits = Regex("\\d+")

internal fun localComicEntries(file: File): List<String> = ZipFile(file).use(::comicEntries)

private fun comicEntries(archive: ZipFile): List<String> = archive.entries().asSequence()
        .filter { !it.isDirectory && it.name.substringAfterLast('.', "").lowercase(Locale.ROOT) in comicImageExtensions }
        .map { it.name }
        .sortedBy(::comicNaturalKey)
        .toList()

private fun comicNaturalKey(value: String) = comicDigits.replace(value.lowercase(Locale.ROOT)) { it.value.padStart(20, '0') }

class ComicReaderController(
    private val book: Book,
    private val view: BitmapPageView,
    private val eink: EInkController,
    private val onPosition: (Int, Int) -> Unit,
) {
    private val closed = AtomicBoolean(false)
    private var pages: List<ComicPage> = emptyList()
    private var requested = 0
    private val generation = AtomicInteger()
    private val prefetched = object : LinkedHashMap<Int, Bitmap>(3, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, Bitmap>?): Boolean {
            if (size <= 2) return false
            eldest?.value?.takeIf { !it.isRecycled }?.recycle()
            return true
        }
    }
    private val prefetching = mutableSetOf<Int>()
    private var localArchive: ZipFile? = null
    private var localFallbackAttempted = false

    fun start(localFile: File? = null) {
        if (localFile != null && localFile.isFile) {
            LumosSession.task({ result ->
                if (closed.get()) {
                    result.getOrNull()?.first?.close()
                    return@task
                }
                result.onSuccess { (archive, entries) ->
                    localArchive = archive
                    pages = entries.mapIndexed { index, name -> ComicPage(index.toUInt(), name.substringAfterLast('/'), name) }
                    requested = restorePagePosition(book.locator, book.progress, pages.size) ?: 0
                    Log.i("LumosComic", "local manifest pages=${pages.size} initial=$requested")
                    show(requested)
                }.onFailure { Log.w("LumosComic", "local manifest failed; using remote", it); startRemote() }
            }) {
                val archive = ZipFile(localFile)
                val entries = comicEntries(archive)
                if (entries.isEmpty()) {
                    archive.close()
                    error("comic archive has no image pages")
                }
                archive to entries
            }
            return
        }
        startRemote()
    }

    private fun startRemote() {
        if (closed.get()) return
        LumosSession.comicPages(book.id) { result ->
            if (closed.get()) return@comicPages
            result.onSuccess {
                if (closed.get()) return@onSuccess
                pages = it
                requested = restorePagePosition(book.locator, book.progress, pages.size) ?: 0
                Log.i("LumosComic", "manifest pages=${pages.size} initial=$requested")
                show(requested)
            }.onFailure { Log.e("LumosComic", "manifest failed", it) }
        }
    }

    fun next() { Log.i("LumosComic", "next requested=$requested target=${requested + 1}"); show(requested + 1) }
    fun previous() { Log.i("LumosComic", "previous requested=$requested target=${requested - 1}"); show(requested - 1) }

    fun close() {
        closed.set(true)
        generation.incrementAndGet()
        prefetched.values.forEach { it.takeIf { bitmap -> !bitmap.isRecycled }?.recycle() }
        prefetched.clear()
        prefetching.clear()
        localArchive?.close()
        localArchive = null
    }

    private fun show(target: Int) {
        if (closed.get()) return
        if (target !in pages.indices) { Log.w("LumosComic", "ignored target=$target pages=${pages.size}"); return }
        val direction = target.compareTo(requested)
        requested = target
        val run = generation.incrementAndGet()
        val cached = prefetched.remove(target)
        if (cached != null) {
            Log.i("LumosComic", "memory hit target=$target")
            commit(target, cached, direction)
            preloadAround(target)
            return
        }
        Log.i("LumosComic", "load target=$target generation=$run")
        loadBitmap(target) { result ->
            if (generation.get() != run) {
                result.getOrNull()?.takeIf { !it.isRecycled }?.recycle()
                return@loadBitmap
            }
            result.onSuccess { bitmap -> commit(target, bitmap, direction); preloadAround(target) }
                .onFailure {
                    if (!fallbackFromLocal()) Log.e("LumosComic", "page load failed target=$target", it)
                }
        }
    }

    private fun fallbackFromLocal(): Boolean {
        if (localArchive == null || localFallbackAttempted) return false
        localFallbackAttempted = true
        localArchive?.close()
        localArchive = null
        prefetched.values.forEach { it.takeIf { bitmap -> !bitmap.isRecycled }?.recycle() }
        prefetched.clear()
        prefetching.clear()
        startRemote()
        return true
    }

    private fun commit(target: Int, bitmap: Bitmap, direction: Int) {
        requested = target
        view.swapPage(bitmap, direction)
        Log.i("LumosComic", "commit target=$target display=${target + 1}/${pages.size}")
        eink.onPageTurn(view)
        val position = pageProgress(target, pages.size)
        LumosSession.saveProgress(book.id, position, target.toString())
        onPosition(target + 1, pages.size)
    }

    private fun preloadAround(current: Int) {
        preload(current + 1)
        preload(current - 1)
    }

    private fun preload(target: Int) {
        if (target !in pages.indices || target in prefetched || !prefetching.add(target)) return
        loadBitmap(target) { result ->
            prefetching.remove(target)
            if (closed.get()) {
                result.getOrNull()?.takeIf { !it.isRecycled }?.recycle()
                return@loadBitmap
            }
            result.onSuccess { bitmap ->
                prefetched.put(target, bitmap)?.takeIf { !it.isRecycled }?.recycle()
                Log.d("LumosComic", "prefetched target=$target")
            }.onFailure { Log.w("LumosComic", "prefetch failed target=$target", it) }
        }
    }

    private fun loadBitmap(target: Int, callback: (Result<Bitmap>) -> Unit) {
        val archive = localArchive
        if (archive != null) {
            LumosSession.task(callback) {
                val entry = requireNotNull(archive.getEntry(pages[target].url))
                archive.getInputStream(entry).use { decode(it.readBytes()) }
            }
            return
        }
        val temporary = File.createTempFile("lumos-page-", ".img", view.context.cacheDir)
        LumosSession.download(pages[target].url, temporary.absolutePath) { result ->
            result.onSuccess {
                LumosSession.task({ decoded ->
                    temporary.delete()
                    callback(decoded)
                }) { decode(temporary) }
            }.onFailure {
                temporary.delete()
                callback(Result.failure(it))
            }
        }
    }

    private fun decode(file: File): Bitmap = decode(file.readBytes())

    private fun decode(bytes: ByteArray): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val longest = maxOf(bounds.outWidth, bounds.outHeight)
        require(longest > 0) { "invalid comic page" }
        var sample = 1
        val target = maxOf(view.width, view.height).coerceAtLeast(1600) * 2
        while (longest / sample > target) sample *= 2
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = if (isLikelyMonochrome(bytes, bounds)) Bitmap.Config.RGB_565 else Bitmap.Config.ARGB_8888
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
            ?: error("invalid comic page")
    }

    private fun isLikelyMonochrome(bytes: ByteArray, bounds: BitmapFactory.Options): Boolean {
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 48) sample *= 2
        val probe = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }) ?: return false
        var colored = 0
        var checked = 0
        for (y in 0 until probe.height step 2) for (x in 0 until probe.width step 2) {
            val pixel = probe.getPixel(x, y)
            val red = android.graphics.Color.red(pixel)
            val green = android.graphics.Color.green(pixel)
            val blue = android.graphics.Color.blue(pixel)
            if (maxOf(red, green, blue) - minOf(red, green, blue) > 10) colored++
            checked++
        }
        probe.recycle()
        return checked > 0 && colored * 50 < checked
    }
}
