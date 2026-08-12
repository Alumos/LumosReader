package xyz.alumos.lumosreader

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL

private const val UPDATE_RELATIVE_PATH = "Download/LumosReader/Updates/"
private const val UPDATE_DIRECTORY_NAME = "Updates"
private const val UPDATE_MIME = "application/vnd.android.package-archive"

internal class UpdateStorage(private val context: Context) {
    private val resolver = context.contentResolver
    private val legacyDirectory = File(
        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
        "LumosReader/$UPDATE_DIRECTORY_NAME",
    )

    fun download(asset: ReleaseAsset, version: String, abi: String, progress: (Int) -> Unit): Uri {
        require(asset.url.startsWith("https://")) { "更新地址无效" }
        var lastError: Throwable? = null
        for (url in updateDownloadUrls(asset.url)) {
            val target = PendingTarget(context, resolver, legacyDirectory, updateFileName(version, abi))
            try {
                val connection = (URL(url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 10_000
                    readTimeout = 30_000
                    instanceFollowRedirects = true
                    requestMethod = "GET"
                    setRequestProperty("Accept", "application/vnd.android.package-archive")
                    setRequestProperty("User-Agent", "LumosReader-Android/${version}")
                }
                try {
                    val responseCode = connection.responseCode
                    require(responseCode in 200..299) { "下载服务返回 HTTP $responseCode" }
                    val expected = asset.size.takeIf { it > 0 } ?: connection.getHeaderField("Content-Length")?.toLongOrNull()?.takeIf { it > 0 }
                        ?: -1L
                    var copied = 0L
                    val firstBytes = ByteArray(4)
                    var firstCount = 0
                    connection.inputStream.use { input ->
                        target.output().use { output ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                val count = input.read(buffer)
                                if (count < 0) break
                                if (count == 0) continue
                                output.write(buffer, 0, count)
                                var offset = 0
                                while (firstCount < firstBytes.size && offset < count) {
                                    firstBytes[firstCount++] = buffer[offset++]
                                }
                                copied += count
                                val percent = if (expected > 0L) (copied * 100L / expected).toInt().coerceIn(0, 99) else -1
                                progress(percent)
                            }
                        }
                    }
                    require(copied > 0L && (expected <= 0L || copied == expected)) { "更新包大小校验失败" }
                    require(firstCount == firstBytes.size && firstBytes.contentEquals(byteArrayOf(0x50, 0x4b, 0x03, 0x04))) {
                        "下载内容不是有效 APK"
                    }
                    return target.publish().also { progress(100) }
                } finally {
                    connection.disconnect()
                }
            } catch (error: Throwable) {
                lastError = error
                target.delete()
            }
        }
        throw lastError ?: IllegalStateException("更新下载失败")
    }

    fun sizeBytes(): Long = legacyDirectory.walkTopDown().filter(File::isFile).sumOf(File::length) + mediaStoreFiles().sumOf { it.second }

    fun clear(): Boolean {
        var success = true
        if (Build.VERSION.SDK_INT >= 29) {
            mediaStoreFiles().forEach { (uri, _) ->
                if (resolver.delete(uri, null, null) <= 0) success = false
            }
        }
        if (!legacyDirectory.deleteRecursively()) success = false
        return success
    }

    private fun mediaStoreFiles(): List<Pair<Uri, Long>> = if (Build.VERSION.SDK_INT >= 29) runCatching {
        resolver.query(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            arrayOf(MediaStore.Downloads._ID, MediaStore.Downloads.SIZE),
            "${MediaStore.Downloads.RELATIVE_PATH} = ?",
            arrayOf(UPDATE_RELATIVE_PATH),
            "${MediaStore.Downloads._ID} DESC",
        )?.use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    add(
                        ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cursor.getLong(0)) to
                            cursor.getLong(1),
                    )
                }
            }
        }.orEmpty()
    }.getOrDefault(emptyList()) else emptyList()

    private class PendingTarget(
        private val context: Context,
        private val resolver: android.content.ContentResolver,
        private val legacyDirectory: File,
        private val finalName: String,
    ) {
        private val mediaUri: Uri?
        private val partFile: File?

        init {
            if (Build.VERSION.SDK_INT >= 29) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, "$finalName.part")
                    put(MediaStore.Downloads.RELATIVE_PATH, UPDATE_RELATIVE_PATH)
                    put(MediaStore.Downloads.MIME_TYPE, UPDATE_MIME)
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                mediaUri = requireNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values))
                partFile = null
            } else {
                legacyDirectory.mkdirs()
                mediaUri = null
                partFile = File(legacyDirectory, "$finalName.part").also { it.delete() }
            }
        }

        fun output(): OutputStream = mediaUri?.let { requireNotNull(resolver.openOutputStream(it, "w")) }
            ?: FileOutputStream(requireNotNull(partFile), false)

        fun publish(): Uri {
            mediaUri?.let { uri ->
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, finalName)
                    put(MediaStore.Downloads.RELATIVE_PATH, UPDATE_RELATIVE_PATH)
                    put(MediaStore.Downloads.MIME_TYPE, UPDATE_MIME)
                    put(MediaStore.Downloads.IS_PENDING, 0)
                }
                check(resolver.update(uri, values, null, null) == 1) { "无法发布更新包" }
                return uri
            }
            val part = requireNotNull(partFile)
            val target = File(legacyDirectory, finalName)
            target.delete()
            check(part.renameTo(target)) { "无法发布更新包" }
            return FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", target)
        }

        fun delete() {
            mediaUri?.let { resolver.delete(it, null, null) }
            partFile?.delete()
        }
    }
}
