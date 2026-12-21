package com.pocketgit.host.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QrScanScreenTest {
    @Test
    fun `parses a valid pairing payload`() {
        val parsed = parsePairing("""{"type":"pocketgit-pair","url":"http://10.0.2.15:8080","token":"abc123"}""")
        assertEquals("http://10.0.2.15:8080" to "abc123", parsed)
    }

    @Test
    fun `rejects wrong type, missing fields and non-JSON`() {
        assertNull(parsePairing("""{"type":"something-else","url":"http://x","token":"t"}"""))
        assertNull(parsePairing("""{"type":"pocketgit-pair","url":"http://x"}"""))
        assertNull(parsePairing("""{"type":"pocketgit-pair","url":"","token":"t"}"""))
        assertNull(parsePairing("not json"))
        assertNull(parsePairing(""))
    }
}
