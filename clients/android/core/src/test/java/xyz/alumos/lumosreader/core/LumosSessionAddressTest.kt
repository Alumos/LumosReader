package xyz.alumos.lumosreader.core

import org.junit.Assert.assertEquals
import org.junit.Test

class LumosSessionAddressTest {
    @Test
    fun bareAddressTriesHttpThenHttps() {
        assertEquals(
            listOf("http://read.alumos.xyz:16666", "https://read.alumos.xyz:16666"),
            connectionCandidates(" read.alumos.xyz:16666 "),
        )
    }

    @Test
    fun explicitSchemeIsNotChanged() {
        assertEquals(listOf("https://read.alumos.xyz:16666"), connectionCandidates("https://read.alumos.xyz:16666"))
    }
}
