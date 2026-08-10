package xyz.alumos.lumosreader.core

import android.os.Handler
import android.os.Looper
import uniffi.lumos_core.ApiClient
import uniffi.lumos_core.Book
import uniffi.lumos_core.ComicPage
import uniffi.lumos_core.Bookshelf
import uniffi.lumos_core.ShelvesState
import uniffi.lumos_core.ReadingStats
import uniffi.lumos_core.ServerFont
import uniffi.lumos_core.LumosException
import uniffi.lumos_core.ServerInfo
import uniffi.lumos_core.SessionState
import uniffi.lumos_core.createClient
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

object LumosSession {
    private val main = Handler(Looper.getMainLooper())
    private val io: ExecutorService = Executors.newFixedThreadPool(3) { runnable ->
        Thread(runnable, "lumos-io").apply { priority = Thread.NORM_PRIORITY - 1 }
    }

    @Volatile
    var client: ApiClient? = null
        private set

    @Volatile
    var selectedBook: Book? = null

    @Volatile
    var selectedCollection: List<Book> = emptyList()

    fun connect(address: String, cookie: String?, callback: (Result<Pair<ServerInfo, SessionState>>) -> Unit) {
        task(callback) {
            val candidate = createClient(address, cookie)
            val result = candidate.discover() to candidate.session()
            client = candidate
            result
        }
    }

    fun login(password: String, callback: (Result<SessionState>) -> Unit) = withClient(callback) { it.login(password) }

    fun books(callback: (Result<List<Book>>) -> Unit) = withClient(callback) { it.books() }

    fun scan(callback: (Result<Unit>) -> Unit) = withClient(callback) { it.scan() }

    fun logout(callback: (Result<Unit>) -> Unit = {}) = withClient(callback) { it.logout() }

    fun stats(callback: (Result<ReadingStats>) -> Unit) = withClient(callback) { it.stats() }

    fun fonts(callback: (Result<List<ServerFont>>) -> Unit) = withClient(callback) { it.fonts() }

    fun uploadFont(path: String, name: String, callback: (Result<Unit>) -> Unit) =
        withClient(callback) { it.uploadFont(path, name) }

    fun shelves(callback: (Result<ShelvesState>) -> Unit) = withClient(callback) { it.shelves() }

    fun saveShelves(shelves: List<Bookshelf>, callback: (Result<Unit>) -> Unit) =
        withClient(callback) { it.saveShelves(shelves) }

    fun saveMetadata(
        bookId: String,
        favorite: Boolean,
        tags: List<String>,
        callback: (Result<Book>) -> Unit,
    ) = withClient(callback) { it.saveMetadata(bookId, favorite, tags) }

    fun comicPages(bookId: String, callback: (Result<List<ComicPage>>) -> Unit) =
        withClient(callback) { it.comicPages(bookId) }

    fun bytes(path: String, callback: (Result<ByteArray>) -> Unit) = withClient(callback) { it.getBytes(path) }

    fun rangeBlocking(path: String, start: Long, endInclusive: Long): ByteArray =
        requireNotNull(client) { "尚未连接服务器" }.getRange(path, start.toULong(), endInclusive.toULong())

    fun download(path: String, destination: String, callback: (Result<Unit>) -> Unit) =
        withClient(callback) { it.download(path, destination) }

    fun bytesWithProgress(path: String, size: Long, progress: (Int) -> Unit, callback: (Result<ByteArray>) -> Unit) {
        val current = client ?: return callback(Result.failure(IllegalStateException("尚未连接服务器")))
        io.execute {
            val result = runCatching {
                if (size <= 0) return@runCatching current.getBytes(path)
                val output = java.io.ByteArrayOutputStream(size.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
                var start = 0L
                while (start < size) {
                    val end = minOf(size - 1, start + 256L * 1024L - 1)
                    output.write(current.getRange(path, start.toULong(), end.toULong()))
                    start = end + 1
                    val percent = (start * 100 / size).toInt().coerceIn(0, 100)
                    main.post { progress(percent) }
                }
                output.toByteArray()
            }
            main.post { callback(result) }
        }
    }

    fun saveProgress(bookId: String, position: Double, locator: String = "", callback: ((Result<Unit>) -> Unit)? = null) {
        val client = client ?: return
        task(callback ?: {}) { client.saveProgress(bookId, position.coerceIn(0.0, 1.0), locator); Unit }
    }

    fun addReadingTime(bookId: String, seconds: Int) {
        val client = client ?: return
        task<Unit>({}) { client.addReadingTime(bookId, seconds.coerceIn(1, 300).toUInt()) }
    }

    fun cookie(): String? = client?.sessionCookie()

    fun clear() { client = null }

    fun <T> task(callback: (Result<T>) -> Unit, block: () -> T) {
        io.execute {
            val result = runCatching(block)
            main.post { callback(result) }
        }
    }

    private fun <T> withClient(callback: (Result<T>) -> Unit, block: (ApiClient) -> T) {
        val current = client
        if (current == null) callback(Result.failure(IllegalStateException("尚未连接服务器")))
        else task(callback) { block(current) }
    }

    fun friendlyError(error: Throwable): String = when (error) {
        is UnsatisfiedLinkError -> "客户端核心组件加载失败，请重新安装应用"
        is LumosException.InvalidAddress -> "请输入完整的 HTTP 或 HTTPS 服务端根地址"
        is LumosException.IncompatibleServer -> "服务端 API 版本不兼容，需要 API v4"
        is LumosException.Unauthorized -> "登录已失效，请重新输入密码"
        is LumosException.Timeout -> "连接超时，请检查服务器地址、端口和网络"
        is LumosException.Network -> "无法连接服务器，请检查地址和网络"
        is LumosException.Server -> "服务端返回错误"
        is LumosException.InvalidResponse -> "服务端响应无法识别，请确认服务端版本"
        is LumosException.Io -> "读取本地数据失败"
        else -> error.message ?: "发生未知错误"
    }
}
