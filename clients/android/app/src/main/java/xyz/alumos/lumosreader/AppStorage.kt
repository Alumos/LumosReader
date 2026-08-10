package xyz.alumos.lumosreader

import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import java.io.File
import java.text.Normalizer
import java.util.Locale
import java.security.MessageDigest
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.UUID
import android.os.SystemClock
import android.util.Log
import uniffi.lumos_core.Book

private val DOWNLOADS_URI by lazy { Uri.parse("content://media/external/downloads") }
private const val MEDIA_ID = "_id"
private const val MEDIA_DISPLAY_NAME = "_display_name"
private const val MEDIA_SIZE = "_size"
private const val MEDIA_RELATIVE_PATH = "relative_path"
private const val MEDIA_MIME_TYPE = "mime_type"
private const val MEDIA_IS_PENDING = "is_pending"

data class LocalFont(val name: String, val size: Long, val uri: Uri)

class FontStorage(private val context: Context) {
    private val resolver = context.contentResolver
    private val prefs = context.getSharedPreferences("lumos_fonts", Context.MODE_PRIVATE)
    private val legacyDirectory = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "LumosReader/Fonts")

    fun list(): List<LocalFont> {
        val fonts = linkedMapOf<String, LocalFont>()
        fun add(font: LocalFont) { if (!fonts.containsKey(fontKey(font.name))) fonts[fontKey(font.name)] = font }
        queryTree(directoryUri()).forEach(::add)
        queryMediaStore().forEach(::add)
        legacyDirectory.listFiles()
            ?.filter { it.isFile && isFontFile(it.name) }
            ?.forEach { add(LocalFont(it.name, it.length(), Uri.fromFile(it))) }
        return fonts.values.sortedBy { fontKey(it.name) }
    }

    fun directoryUri(): Uri? = prefs.getString(DIRECTORY_URI, null)?.let(Uri::parse)

    fun pickerUri(): Uri? = directoryUri() ?: runCatching {
        DocumentsContract.buildTreeDocumentUri("com.android.externalstorage.documents", "primary:Download/LumosReader/Fonts")
    }.getOrNull()

    fun hasDirectoryAccess() = directoryUri()?.let { uri ->
        resolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission }
    } == true

    fun grantDirectory(uri: Uri): Boolean {
        val read = Intent.FLAG_GRANT_READ_URI_PERMISSION
        val write = Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        val granted = runCatching { resolver.takePersistableUriPermission(uri, read or write); true }
            .getOrElse { runCatching { resolver.takePersistableUriPermission(uri, read); true }.getOrDefault(false) }
        if (granted) prefs.edit().putString(DIRECTORY_URI, uri.toString()).apply()
        return granted
    }

    private fun queryTree(tree: Uri?): List<LocalFont> = tree?.let { uri -> runCatching {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(uri, DocumentsContract.getTreeDocumentId(uri))
        resolver.query(
            children,
            arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_SIZE),
            null,
            null,
            "${DocumentsContract.Document.COLUMN_DISPLAY_NAME} COLLATE NOCASE",
        )?.use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val name = cursor.getString(1) ?: continue
                    if (!isFontFile(name)) continue
                    val size = if (cursor.isNull(2)) 0L else cursor.getLong(2)
                    add(LocalFont(name, size, DocumentsContract.buildDocumentUriUsingTree(uri, cursor.getString(0))))
                }
            }
        }.orEmpty()
    }.getOrDefault(emptyList()) }.orEmpty()

    private fun queryMediaStore(): List<LocalFont> = if (Build.VERSION.SDK_INT >= 29) runCatching {
        val collection = DOWNLOADS_URI
        resolver.query(
            collection,
            arrayOf(MEDIA_ID, MEDIA_DISPLAY_NAME, MEDIA_SIZE),
            "$MEDIA_RELATIVE_PATH = ?",
            arrayOf(RELATIVE_PATH),
            "$MEDIA_DISPLAY_NAME COLLATE NOCASE",
        )?.use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val name = cursor.getString(1) ?: continue
                    if (isFontFile(name)) add(LocalFont(name, cursor.getLong(2), ContentUris.withAppendedId(collection, cursor.getLong(0))))
                }
            }
        }.orEmpty()
    }.getOrDefault(emptyList()) else emptyList()

    fun save(name: String, bytes: ByteArray) {
        val safe = File(name).name
        require(safe == name && safe.substringAfterLast('.', "").lowercase() in EXTENSIONS)
        delete(safe)
        if (Build.VERSION.SDK_INT >= 29) {
            val values = android.content.ContentValues().apply {
                put(MEDIA_DISPLAY_NAME, safe)
                put(MEDIA_RELATIVE_PATH, RELATIVE_PATH)
                put(MEDIA_MIME_TYPE, mime(safe))
                put(MEDIA_IS_PENDING, 1)
            }
            val uri = requireNotNull(context.contentResolver.insert(DOWNLOADS_URI, values))
            try {
                context.contentResolver.openOutputStream(uri, "w")!!.use { it.write(bytes) }
                values.clear(); values.put(MEDIA_IS_PENDING, 0)
                context.contentResolver.update(uri, values, null, null)
            } catch (error: Throwable) {
                context.contentResolver.delete(uri, null, null)
                throw error
            }
        } else {
            legacyDirectory.mkdirs()
            File(legacyDirectory, safe).writeBytes(bytes)
        }
    }

    fun delete(name: String): Boolean {
        val font = list().firstOrNull { fontKey(it.name) == fontKey(name) } ?: return false
        return if (font.uri.scheme == "file") File(requireNotNull(font.uri.path)).delete()
        else context.contentResolver.delete(font.uri, null, null) > 0
    }

    fun open(font: LocalFont) = if (font.uri.scheme == "file") ParcelFont(File(requireNotNull(font.uri.path))) else ParcelFont(context.contentResolver.openFileDescriptor(font.uri, "r"))

    class ParcelFont private constructor(private val parcel: android.os.ParcelFileDescriptor?, private val file: File?) : AutoCloseable {
        constructor(parcel: android.os.ParcelFileDescriptor?) : this(parcel, null)
        constructor(file: File) : this(null, file)
        val descriptor get() = parcel?.fileDescriptor
        fun typeface(): android.graphics.Typeface = file?.let(android.graphics.Typeface::createFromFile)
            ?: if (Build.VERSION.SDK_INT >= 26) modernTypeface(requireNotNull(descriptor)) else error("此系统无法打开内容字体")
        @androidx.annotation.RequiresApi(26)
        private fun modernTypeface(descriptor: java.io.FileDescriptor) = android.graphics.Typeface.Builder(descriptor).build()
        override fun close() { parcel?.close() }
    }

    companion object {
        const val RELATIVE_PATH = "Download/LumosReader/Fonts/"
        val EXTENSIONS = setOf("ttf", "otf", "woff", "woff2")
        private fun mime(name: String) = when (name.substringAfterLast('.').lowercase()) {
            "otf" -> "font/otf"; "woff" -> "font/woff"; "woff2" -> "font/woff2"; else -> "font/ttf"
        }
    }
}

private const val DIRECTORY_URI = "font_directory_uri"

private fun isFontFile(name: String) = name.substringAfterLast('.', "").lowercase(Locale.ROOT) in FontStorage.EXTENSIONS

fun fontKey(name: String): String = Normalizer.normalize(
    name.trim().substringAfterLast('/').substringAfterLast('\\'),
    Normalizer.Form.NFC,
).lowercase(Locale.ROOT)

private val BOOK_CACHE_FORMATS = setOf("epub", "pdf", "cbz", "txt")

private fun safeCacheFormat(format: String) = format.lowercase(Locale.ROOT).takeIf { it in BOOK_CACHE_FORMATS } ?: "bin"

private fun cacheKey(bookId: String, version: String = ""): String {
    val readable = bookId.filter(Char::isLetterOrDigit).take(48).ifBlank { "book" }
    val digest = MessageDigest.getInstance("SHA-256")
        .digest((bookId + '\u0000' + version).toByteArray(StandardCharsets.UTF_8))
        .take(8)
        .joinToString("") { "%02x".format(it.toInt() and 0xff) }
    return "$readable-$digest"
}

fun publicCacheName(bookId: String, format: String, version: String = ""): String =
    "${cacheKey(bookId, version)}.${safeCacheFormat(format)}"

private const val BOOK_CACHE_RELATIVE_PATH = "Download/LumosReader/BooksCache/"
private val BOOK_CACHE_LEGACY_DIRECTORY by lazy {
    File(
        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
        "LumosReader/BooksCache",
    )
}

private fun bookMime(format: String) = when (format.lowercase(Locale.ROOT)) {
    "epub" -> "application/epub+zip"
    "pdf" -> "application/pdf"
    "cbz" -> "application/zip"
    "txt" -> "text/plain"
    else -> "application/octet-stream"
}

class ReaderCache(private val context: Context) {
    private val prefs = context.getSharedPreferences("lumos_reader", Context.MODE_PRIVATE)
    private val rangeLocks = ConcurrentHashMap<String, Any>()
    val directory = File(context.cacheDir, "reader").apply { mkdirs() }
    var limitBytes: Long
        get() = prefs.getLong("cache_limit", 500L * MB)
        set(value) { prefs.edit().putLong("cache_limit", value).apply(); trim() }

    fun sizeBytes(): Long = context.cacheDir.walkTopDown().filter(File::isFile).sumOf(File::length)
    fun totalSizeBytes(): Long = sizeBytes() + publicSizeBytes()
    private fun managedSizeBytes(): Long = directory.walkTopDown().filter(File::isFile).sumOf(File::length)
    fun file(bookId: String, extension: String, version: String = ""): File = File(directory, publicCacheName(bookId, extension, version))

    fun isPublicCached(book: Book): Boolean = (Build.VERSION.SDK_INT >= 29 && publicMediaUri(book, true) != null) || publicLegacyFile(book).let {
        it.isFile && (book.size.toLong() <= 0L || it.length() == book.size.toLong())
    }

    fun publishDownloadedBook(book: Book, source: File): Boolean {
        require(source.isFile)
        val expected = book.size.toLong()
        require(expected <= 0L || source.length() == expected) { "downloaded book size mismatch" }
        return if (Build.VERSION.SDK_INT >= 29) publishMediaStore(book, source) else publishLegacy(book, source)
    }

    fun deletePublicCache(book: Book): Boolean {
        val privateFile = file(book.id, book.format, book.modified)
        var deleted = privateFile.delete()
        File(privateFile.parentFile, "${privateFile.name}.part").takeIf(File::exists)?.let { deleted = it.delete() || deleted }
        if (Build.VERSION.SDK_INT >= 29) {
            publicMediaUris(book, false, includePending = true).forEach { deleted = context.contentResolver.delete(it, null, null) > 0 || deleted }
        }
        publicLegacyFile(book).takeIf(File::exists)?.let { deleted = it.delete() || deleted }
        return deleted
    }

    fun restorePublicCache(book: Book): Boolean {
        val target = file(book.id, book.format, book.modified)
        val expected = book.size.toLong()
        if (target.isFile && (expected <= 0L || target.length() == expected)) return true
        if (Build.VERSION.SDK_INT >= 29) {
            publicMediaUri(book, true)?.let { uri ->
                runCatching { context.contentResolver.openInputStream(uri) }.getOrNull()?.let { input ->
                    return atomicCopy(input, target, expected)
                }
            }
        }
        publicLegacyFile(book).takeIf { it.isFile && (expected <= 0L || it.length() == expected) }?.inputStream()?.let {
            return atomicCopy(it, target, expected)
        }
        return false
    }

    private fun publishMediaStore(book: Book, source: File): Boolean {
        val resolver = context.contentResolver
        val finalName = publicCacheName(book.id, book.format, book.modified)
        val values = android.content.ContentValues().apply {
            put(MEDIA_DISPLAY_NAME, "$finalName.${UUID.randomUUID()}.part")
            put(MEDIA_RELATIVE_PATH, BOOK_CACHE_RELATIVE_PATH)
            put(MEDIA_MIME_TYPE, bookMime(book.format))
            put(MEDIA_IS_PENDING, 1)
        }
        val uri = requireNotNull(resolver.insert(DOWNLOADS_URI, values))
        try {
            val copied = resolver.openOutputStream(uri, "w")?.use { output -> source.inputStream().use { it.copyTo(output) } }
                ?: error("cannot open public cache")
            check(copied == source.length()) { "cannot publish public cache" }
            values.clear()
            values.put(MEDIA_DISPLAY_NAME, finalName)
            values.put(MEDIA_RELATIVE_PATH, BOOK_CACHE_RELATIVE_PATH)
            values.put(MEDIA_MIME_TYPE, bookMime(book.format))
            values.put(MEDIA_IS_PENDING, 0)
            check(resolver.update(uri, values, null, null) == 1) { "cannot publish public cache" }
        } catch (error: Throwable) {
            resolver.delete(uri, null, null)
            throw error
        }
        publicMediaUris(book, false).filterNot { it == uri }.forEach { old -> runCatching { resolver.delete(old, null, null) } }
        return true
    }

    private fun publishLegacy(book: Book, source: File): Boolean {
        BOOK_CACHE_LEGACY_DIRECTORY.mkdirs()
        val target = publicLegacyFile(book)
        val part = File(target.parentFile, "${target.name}.part")
        part.delete()
        source.copyTo(part, overwrite = true)
        check(part.length() == source.length()) { "cannot publish public cache" }
        replaceFile(part, target)
        return true
    }

    private fun replaceFile(part: File, target: File) {
        val backup = File(target.parentFile, "${target.name}.old")
        backup.delete()
        val hadTarget = target.isFile
        if (hadTarget) check(target.renameTo(backup)) { "cannot replace cache" }
        try {
            check(part.renameTo(target)) { "cannot replace cache" }
            backup.delete()
        } catch (error: Throwable) {
            target.delete()
            if (hadTarget) backup.renameTo(target)
            throw error
        }
    }

    private fun atomicCopy(input: java.io.InputStream, target: File, expected: Long): Boolean {
        val part = File(target.parentFile, "${target.name}.part")
        return try {
            part.delete()
            input.use { stream -> part.outputStream().use { stream.copyTo(it) } }
            check(expected <= 0L || part.length() == expected) { "public cache size mismatch" }
            replaceFile(part, target)
            touch(target)
            true
        } catch (_: Throwable) {
            part.delete()
            false
        }
    }

    private fun publicLegacyFile(book: Book) = File(BOOK_CACHE_LEGACY_DIRECTORY, publicCacheName(book.id, book.format, book.modified))

    private fun publicMediaUri(book: Book, requireComplete: Boolean): Uri? = publicMediaUris(book, requireComplete).firstOrNull()

    private fun publicMediaUris(book: Book, requireComplete: Boolean, includePending: Boolean = false): List<Uri> = runCatching {
        val resolver = context.contentResolver
        resolver.query(
            DOWNLOADS_URI,
            arrayOf(MEDIA_ID, MEDIA_SIZE, MEDIA_IS_PENDING),
            "$MEDIA_RELATIVE_PATH = ? AND $MEDIA_DISPLAY_NAME = ?",
            arrayOf(BOOK_CACHE_RELATIVE_PATH, publicCacheName(book.id, book.format, book.modified)),
            "$MEDIA_ID DESC",
        )?.use { cursor ->
            val matches = mutableListOf<Uri>()
            while (cursor.moveToNext()) {
                if (!includePending && !cursor.isNull(2) && cursor.getInt(2) != 0) continue
                val size = cursor.getLong(1)
                if (!requireComplete || book.size.toLong() <= 0L || size == book.size.toLong()) {
                    matches += ContentUris.withAppendedId(DOWNLOADS_URI, cursor.getLong(0))
                }
            }
            matches
        }
    }.getOrNull().orEmpty()
    fun epubIndex(bookId: String, bookSize: Long, version: String = ""): ByteArray? {
        val target = epubIndexFile(bookId, bookSize, version)
        return target.takeIf(File::isFile)?.let { runCatching { it.readBytes().also { touch(target) } }.getOrNull() }
    }
    fun putEpubIndex(bookId: String, bookSize: Long, bytes: ByteArray, version: String = "") {
        require(bytes.isNotEmpty())
        val target = epubIndexFile(bookId, bookSize, version)
        val part = File(target.parentFile, "${target.name}.part")
        part.delete(); part.writeBytes(bytes); target.delete()
        check(part.renameTo(target)) { "无法保存 EPUB 索引" }
        touch(target)
    }
    private fun epubIndexFile(bookId: String, bookSize: Long, version: String) = File(directory, "${cacheKey(bookId, version)}-$bookSize.epub-index")
    fun range(bookId: String, start: Long, endInclusive: Long, version: String = "", loader: () -> ByteArray): ByteArray {
        val ranges = File(directory, "${cacheKey(bookId, version)}.ranges").apply { mkdirs() }
        val expected = endInclusive - start + 1
        val target = File(ranges, "$start-$endInclusive.bin")
        val key = target.absolutePath
        // Locks live only for this ReaderCache instance. Keeping them avoids a
        // remove/recreate race while another thread is waiting for the same block.
        // ConcurrentHashMap.computeIfAbsent requires Android 7; retain API 23.
        val candidate = Any()
        val lock = rangeLocks.putIfAbsent(key, candidate) ?: candidate
        return synchronized(lock) {
            if (target.isFile && target.length() == expected) {
                val started = SystemClock.elapsedRealtime()
                val bytes = target.readBytes()
                Log.i("LumosOpen", "range cache hit start=$start bytes=$expected readMs=${SystemClock.elapsedRealtime() - started}")
                touch(target)
                return@synchronized bytes
            }
            val started = SystemClock.elapsedRealtime()
            val bytes = loader()
            Log.i("LumosOpen", "range network start=$start bytes=$expected loadMs=${SystemClock.elapsedRealtime() - started}")
            require(bytes.size.toLong() == expected) { "Range 响应长度无效" }
            val part = File(ranges, "${target.name}.part")
            part.delete(); part.writeBytes(bytes); target.delete()
            check(part.renameTo(target)) { "无法保存流式缓存" }
            // Avoid walking the entire cache on every streamed block. The cache
            // is trimmed when reading closes and whenever its limit changes.
            touch(target); bytes
        }
    }

    /**
     * Serves arbitrary EPUB ZIP reads from aligned blocks. ZIP metadata causes many
     * tiny adjacent reads; grouping them removes most HTTP round trips and makes
     * subsequent opens fully cache-backed without downloading the whole book.
     */
    fun blockedRange(
        bookId: String,
        fileSize: Long,
        start: Long,
        endInclusive: Long,
        version: String = "",
        loader: (Long, Long) -> ByteArray,
    ): ByteArray {
        require(start >= 0 && endInclusive >= start && endInclusive < fileSize)
        val requestedSize = endInclusive - start + 1
        require(requestedSize <= Int.MAX_VALUE) { "Range 请求过大" }
        val output = java.io.ByteArrayOutputStream(requestedSize.toInt())
        var position = start
        while (position <= endInclusive) {
            val blockStart = position / RANGE_BLOCK_BYTES * RANGE_BLOCK_BYTES
            val blockEnd = minOf(fileSize - 1, blockStart + RANGE_BLOCK_BYTES - 1)
            val block = range(bookId, blockStart, blockEnd, version) { loader(blockStart, blockEnd) }
            val from = (position - blockStart).toInt()
            val through = minOf(blockEnd, endInclusive)
            output.write(block, from, (through - position + 1).toInt())
            position = through + 1
        }
        return output.toByteArray()
    }
    fun touch(file: File) { file.setLastModified(System.currentTimeMillis()) }
    fun clear(): Boolean = context.cacheDir.listFiles()?.map { it.deleteRecursively() }?.all { it } != false
    fun clearAll(): Boolean {
        val privateCleared = clear()
        val publicCleared = clearPublic()
        return privateCleared && publicCleared
    }

    private fun publicSizeBytes(): Long {
        val legacy = BOOK_CACHE_LEGACY_DIRECTORY.walkTopDown().filter(File::isFile).sumOf(File::length)
        if (Build.VERSION.SDK_INT < 29) return legacy
        val media = runCatching {
            context.contentResolver.query(
                DOWNLOADS_URI,
                arrayOf(MEDIA_SIZE),
                "$MEDIA_RELATIVE_PATH = ?",
                arrayOf(BOOK_CACHE_RELATIVE_PATH),
                null,
            )?.use { cursor ->
                var total = 0L
                while (cursor.moveToNext()) total += cursor.getLong(0)
                total
            } ?: 0L
        }.getOrDefault(0L)
        return legacy + media
    }

    private fun clearPublic(): Boolean {
        var success = true
        if (Build.VERSION.SDK_INT >= 29) {
            val uris = runCatching {
                context.contentResolver.query(
                    DOWNLOADS_URI,
                    arrayOf(MEDIA_ID),
                    "$MEDIA_RELATIVE_PATH = ?",
                    arrayOf(BOOK_CACHE_RELATIVE_PATH),
                    null,
                )?.use { cursor ->
                    buildList {
                        while (cursor.moveToNext()) add(ContentUris.withAppendedId(DOWNLOADS_URI, cursor.getLong(0)))
                    }
                }.orEmpty()
            }.getOrElse { success = false; emptyList() }
            uris.forEach { if (context.contentResolver.delete(it, null, null) <= 0) success = false }
        }
        if (!BOOK_CACHE_LEGACY_DIRECTORY.deleteRecursively()) success = false
        return success
    }

    @Synchronized fun trim() {
        var total = managedSizeBytes()
        directory.walkTopDown().filter(File::isFile).sortedBy(File::lastModified).forEach {
            if (total <= limitBytes) return
            val size = it.length()
            if (it.delete()) total -= size
        }
    }

    companion object {
        const val MB = 1024L * 1024L
        private const val RANGE_BLOCK_BYTES = 512L * 1024L
    }
}
