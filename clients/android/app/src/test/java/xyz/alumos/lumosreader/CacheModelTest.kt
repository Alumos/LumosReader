package xyz.alumos.lumosreader

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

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

    @Test fun publicCacheLockSerializesDifferentCallers() {
        val firstEntered = CountDownLatch(1)
        val releaseFirst = CountDownLatch(1)
        val secondAttempting = CountDownLatch(1)
        val secondEntered = CountDownLatch(1)
        val first = thread {
            withPublicCacheLock {
                firstEntered.countDown()
                releaseFirst.await()
            }
        }
        assertEquals(true, firstEntered.await(1, TimeUnit.SECONDS))
        val second = thread {
            secondAttempting.countDown()
            withPublicCacheLock { secondEntered.countDown() }
        }
        try {
            assertEquals(true, secondAttempting.await(1, TimeUnit.SECONDS))
            assertEquals(false, secondEntered.await(100, TimeUnit.MILLISECONDS))
        } finally {
            releaseFirst.countDown()
            first.join(1_000)
            second.join(1_000)
        }
        assertEquals(false, first.isAlive)
        assertEquals(false, second.isAlive)
        assertEquals(0L, secondEntered.count)
    }

    @Test fun resolvedPublicDeleteRequiresVerifiedAbsence() {
        assertEquals(true, resolvedPublicDeleteSucceeded(false))
        assertEquals(false, resolvedPublicDeleteSucceeded(true))
        assertEquals(false, resolvedPublicDeleteSucceeded(null))
    }
}
