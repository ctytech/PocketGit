package com.pocketgit.host.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter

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

    @Test
    fun `pairing payload round-trips through the QR encoder and decoder`() {
        val payload = pairingPayload("http://10.0.2.15:18081", "abc123_-XYZ")
        assertEquals("http://10.0.2.15:18081" to "abc123_-XYZ", parsePairing(payload))
        val matrix = QRCodeWriter().encode(payload, BarcodeFormat.QR_CODE, 512, 512)
        val data = ByteArray(matrix.width * matrix.height) { i ->
            val x = i % matrix.width
            val y = i / matrix.width
            if (matrix.get(x, y)) 0.toByte() else 255.toByte()
        }
        assertEquals(payload, decodeQrLuminance(data, matrix.width, matrix.height))
    }

    @Test
    fun `pairing parser trims and rejects non-http schemes`() {
        assertEquals("http://10.0.2.15:8080" to "t",
            parsePairing("""{"type":"pocketgit-pair","url":" http://10.0.2.15:8080/ ","token":" t "}"""))
        assertNull(parsePairing("""{"type":"pocketgit-pair","url":"file:///etc/passwd","token":"t"}"""))
        assertNull(parsePairing("""{"type":"pocketgit-pair","url":"javascript:alert(1)","token":"t"}"""))
    }

    @Test fun `the pairing code carries the primary's certificate fingerprint when it has one`() {
        val fingerprint = "ab".repeat(32)
        val withCert = parsePairingDetails(pairingPayload("https://10.0.2.15:8443", "tok", fingerprint))!!
        assertEquals("https://10.0.2.15:8443", withCert.url)
        assertEquals("tok", withCert.token)
        assertEquals(fingerprint, withCert.cert)
        // An HTTP primary has no certificate to pin.
        assertNull(parsePairingDetails(pairingPayload("http://10.0.2.15:8080", "tok"))!!.cert)
        // Only a well-formed digest is pinned; anything else would lock the replica out.
        assertNull(parsePairingDetails("""{"type":"pocketgit-pair","url":"https://x","token":"t","cert":"nope"}""")!!.cert)
        assertEquals(fingerprint, parsePairingDetails("""{"type":"pocketgit-pair","url":"https://x","token":"t","cert":"${fingerprint.uppercase()}"}""")!!.cert)
    }
}
