package xyz.alumos.lumosreader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateSupportTest {
    @Test fun selectsTheExactDeviceAbiAsset() {
        val assets = listOf(
            ReleaseAsset("LumosReader-armeabi-v7a.apk", "https://github.com/a.apk", 10),
            ReleaseAsset("LumosReader-arm64-v8a.apk", "https://github.com/b.apk", 20),
        )

        assertEquals("LumosReader-arm64-v8a.apk", selectUpdateAsset(assets, "arm64-v8a")?.name)
        assertEquals(null, selectUpdateAsset(assets, "x86_64"))
    }

    @Test fun triesGhProxyBeforeTheOriginalReleaseAssetUrl() {
        assertEquals(
            listOf(
                "https://gh-proxy.com/https://github.com/a.apk",
                "https://github.com/a.apk",
            ),
            updateDownloadUrls("https://github.com/a.apk"),
        )
    }

    @Test fun comparesReleaseNumbersWithoutTreatingDevSuffixAsASeparateMajorVersion() {
        assertTrue(isVersionNewer("v1.2.1", "1.2.0"))
        assertEquals(false, isVersionNewer("1.2.0", "1.2.0-dev"))
        assertEquals(false, isVersionNewer("1.1.9", "1.2.0"))
    }

    @Test fun createsAStableUpdateFilename() {
        assertEquals("LumosReader-1.2.1-arm64-v8a.apk", updateFileName("1.2.1", "arm64-v8a"))
    }
}
