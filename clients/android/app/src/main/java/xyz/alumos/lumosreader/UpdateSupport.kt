package xyz.alumos.lumosreader

import android.os.Build
import org.json.JSONObject

internal data class ReleaseAsset(
    val name: String,
    val url: String,
    val size: Long,
)

internal data class ReleaseInfo(
    val version: String,
    val url: String,
    val assets: List<ReleaseAsset>,
)

internal fun parseRelease(json: String): ReleaseInfo {
    val root = JSONObject(json)
    val assets = root.optJSONArray("assets")?.let { values ->
        buildList {
            for (index in 0 until values.length()) {
                val asset = values.optJSONObject(index) ?: continue
                val name = asset.optString("name").trim()
                val url = asset.optString("browser_download_url").trim()
                if (name.isNotEmpty() && url.isNotEmpty()) add(ReleaseAsset(name, url, asset.optLong("size", 0L)))
            }
        }
    }.orEmpty()
    val tag = root.optString("tag_name").trim()
    return ReleaseInfo(
        version = requireNotNull(extractVersion(tag)) { "无法识别 Release 版本：$tag" },
        url = root.optString("html_url").trim().ifBlank { RELEASES_PAGE },
        assets = assets,
    )
}

internal fun deviceUpdateAbi(): String? = Build.SUPPORTED_ABIS.firstOrNull { it == "arm64-v8a" || it == "armeabi-v7a" }

internal fun selectUpdateAsset(assets: List<ReleaseAsset>, abi: String): ReleaseAsset? {
    val exactName = "LumosReader-$abi.apk"
    return assets.firstOrNull { it.name.equals(exactName, ignoreCase = true) }
        ?: assets.firstOrNull {
            it.name.endsWith(".apk", ignoreCase = true) &&
                it.name.contains(abi, ignoreCase = true)
        }
}

internal fun updateDownloadUrls(url: String): List<String> = if (url.startsWith("https://gh-proxy.com/")) {
    listOf(url)
} else {
    listOf("https://gh-proxy.com/$url", url).distinct()
}

internal fun updateFileName(version: String, abi: String): String {
    val safeVersion = version.replace(Regex("[^0-9A-Za-z.+-]"), "_")
    return "LumosReader-$safeVersion-$abi.apk"
}

internal fun extractVersion(value: String): String? = Regex(
    "(?i)(?:android-)?v?(\\d+(?:\\.\\d+){1,3}(?:[-+][0-9A-Za-z.-]+)?)",
).find(value.trim())?.groupValues?.get(1)

internal fun isVersionNewer(candidate: String, current: String): Boolean {
    fun parts(value: String) = extractVersion(value).orEmpty()
        .substringBefore('-').substringBefore('+')
        .split('.')
        .map { it.toIntOrNull() ?: 0 }
    val left = parts(candidate)
    val right = parts(current)
    repeat(maxOf(left.size, right.size)) { index ->
        val comparison = left.getOrElse(index) { 0 }.compareTo(right.getOrElse(index) { 0 })
        if (comparison != 0) return comparison > 0
    }
    return false
}

internal const val RELEASES_PAGE = "https://github.com/Alumos/LumosReader/releases"
