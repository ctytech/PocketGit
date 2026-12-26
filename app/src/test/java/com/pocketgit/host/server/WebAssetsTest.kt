package com.pocketgit.host.server

import org.junit.Assert.*
import org.junit.Test

class WebAssetsTest {
    @Test fun `gzip is accepted only when the client allows it`() {
        assertFalse(acceptsGzip(null))
        assertFalse(acceptsGzip(""))
        assertFalse(acceptsGzip("identity"))
        assertFalse(acceptsGzip("br, deflate"))
        assertTrue(acceptsGzip("gzip"))
        assertTrue(acceptsGzip("GZIP, deflate, br"))
        assertTrue(acceptsGzip("br, gzip;q=0.5"))
        assertTrue(acceptsGzip("*"))
        assertTrue(acceptsGzip("x-gzip"))
        // Explicitly refused, even though the word appears.
        assertFalse(acceptsGzip("gzip;q=0"))
        assertFalse(acceptsGzip("gzip;q=0.0, identity"))
        assertFalse(acceptsGzip("deflate, gzip ; q=0"))
        // A named entry wins over the wildcard.
        assertTrue(acceptsGzip("*;q=0, gzip"))
        assertFalse(acceptsGzip("*;q=1, gzip;q=0"))
    }

    @Test fun `assets are loaded once and the least recently used go first`() {
        var loads = 0
        val cache = AssetCache<String>(10)
        fun asset(name: String): ByteArray? = cache.get(name) { loads++; ByteArray(name.length) { name[it].code.toByte() } }

        assertArrayEquals("abc".toByteArray(), asset("abc"))
        assertArrayEquals("abc".toByteArray(), asset("abc"))
        assertEquals(1, loads)

        // 3 + 4 + 5 bytes against a budget of 10: "abc", the oldest, goes.
        asset("abcd")
        asset("abcde")
        assertEquals(3, loads)
        // ...which a later request loads again; this time "abcd" is the oldest.
        asset("abc")
        assertEquals(4, loads)
        asset("abcde")
        assertEquals(4, loads)
        asset("abcd")
        assertEquals("abcd was evicted", 5, loads)
    }

    @Test fun `a missing asset is remembered as missing and an oversized one is not kept`() {
        var missingLoads = 0
        val cache = AssetCache<String>(5)
        assertNull(cache.get("gone") { missingLoads++; null })
        assertNull(cache.get("gone") { missingLoads++; null })
        assertEquals(1, missingLoads)

        var bigLoads = 0
        // Larger than the whole budget: served every time, never stored.
        repeat(2) { assertNotNull(cache.get("huge") { bigLoads++; ByteArray(6) }) }
        assertEquals(2, bigLoads)
    }
}
