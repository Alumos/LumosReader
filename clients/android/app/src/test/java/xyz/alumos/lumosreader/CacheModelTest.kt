package xyz.alumos.lumosreader

import org.junit.Assert.assertEquals
import org.junit.Test

class CacheModelTest {
    @Test fun publicCacheNameUsesSafeBookIdAndFormat() {
        assertEquals("epub", publicCacheName("book/123", "EPUB").substringAfterLast('.'))
    }

    @Test fun publicCacheNameDoesNotCollapseDifferentBookIds() {
        assertEquals(false, publicCacheName("a/b", "epub") == publicCacheName("ab", "epub"))
    }

    @Test fun publicCacheNameChangesWhenBookVersionChanges() {
        assertEquals(false, publicCacheName("book", "epub", "v1") == publicCacheName("book", "epub", "v2"))
    }

    @Test fun sourceCacheNamePreservesChineseSourceFilename() {
        assertEquals(
            "诡秘之主 - 爱潜水的乌贼.epub",
            sourceCacheName("诡秘之主 - 爱潜水的乌贼.epub", "abc123", "EPUB", "v1"),
        )
    }

    @Test fun sourceCacheNameRemovesPathsAndUnsafeCharacters() {
        assertEquals("书_名.epub", sourceCacheName("../目录/书?名.epub", "abc123", "epub", "v1"))
    }

    @Test fun sourceCacheNameFallsBackForWrongExtension() {
        assertEquals(
            publicCacheName("abc123", "epub", "v1"),
            sourceCacheName("book.pdf", "abc123", "epub", "v1"),
        )
        assertEquals(
            publicCacheName("abc123", "epub", "v1"),
            sourceCacheName("", "abc123", "epub", "v1"),
        )
    }

    @Test fun conflictingCacheNameAddsShortBookIdBeforeExtension() {
        assertEquals("同名-ab12cd34.epub", conflictingCacheName("同名.epub", "ab12cd34ef56"))
        assertEquals(
            "同名-ab12cd34.epub",
            availablePublicName("同名.epub", "ab12cd34ef56", "epub", "v1") { it == "同名.epub" },
        )
    }
}
