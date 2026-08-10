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
}
