package xyz.alumos.lumosreader.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProgressUpdateQueueTest {
    @Test
    fun keepsOnlyTheLatestUpdateForEachBook() {
        val queue = ProgressUpdateQueue()
        queue.offer("book", ProgressUpdate(0.2, "old"))
        queue.offer("book", ProgressUpdate(0.8, "new"))

        assertEquals(ProgressUpdate(0.8, "new"), queue.take("book"))
        assertNull(queue.take("book"))
    }

    @Test
    fun keepsPendingUpdatesForDifferentBooksIndependent() {
        val queue = ProgressUpdateQueue()
        queue.offer("one", ProgressUpdate(0.1, "one"))
        queue.offer("two", ProgressUpdate(0.2, "two"))

        assertEquals(ProgressUpdate(0.1, "one"), queue.take("one"))
        assertEquals(ProgressUpdate(0.2, "two"), queue.take("two"))
    }

    @Test
    fun keepsLatestUpdateAvailableWhileTheFirstRequestIsInFlight() {
        val queue = ProgressUpdateQueue()
        queue.offer("book", ProgressUpdate(0.2, "old"))

        assertTrue(queue.claim("book"))
        assertFalse(queue.claim("book"))
        assertEquals(ProgressUpdate(0.2, "old"), queue.take("book"))

        queue.offer("book", ProgressUpdate(0.8, "new"))
        assertEquals(ProgressUpdate(0.8, "new"), queue.take("book"))
        queue.release("book")
    }

    @Test
    fun keepsWorkerClaimedWhenANewerUpdateArrivesDuringDrain() {
        val queue = ProgressUpdateQueue()
        queue.offer("book", ProgressUpdate(0.2, "old"))
        assertTrue(queue.claim("book"))
        assertEquals(ProgressUpdate(0.2, "old"), queue.take("book"))

        queue.offer("book", ProgressUpdate(0.8, "new"))

        assertFalse(queue.finish("book"))
        assertEquals(ProgressUpdate(0.8, "new"), queue.take("book"))
        assertTrue(queue.finish("book"))
    }

    @Test
    fun exposesPendingBooksForSessionFlush() {
        val queue = ProgressUpdateQueue()
        queue.offer("one", ProgressUpdate(0.1, "one"))
        queue.offer("two", ProgressUpdate(0.2, "two"))

        assertEquals(setOf("one", "two"), queue.bookIds())
    }

    @Test
    fun preservesCallbacksWhenUpdatesAreCoalesced() {
        val callbacks = mutableListOf<String>()
        val queue = ProgressUpdateQueue()
        queue.offer("book", ProgressUpdate(0.2, "old") { callbacks += "old" })
        queue.offer("book", ProgressUpdate(0.8, "new") { callbacks += "new" })

        queue.take("book")!!.callback!!(Result.success(Unit))

        assertEquals(listOf("old", "new"), callbacks)
    }
}
