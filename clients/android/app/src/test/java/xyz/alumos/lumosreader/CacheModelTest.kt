package xyz.alumos.lumosreader

import org.junit.Assert.assertEquals
import org.junit.Test

class CacheModelTest {
    @Test fun publicCacheNameUsesSafeBookIdAndFormat() {
        assertEquals("book123.epub", publicCacheName("book/123", "EPUB"))
    }
}
