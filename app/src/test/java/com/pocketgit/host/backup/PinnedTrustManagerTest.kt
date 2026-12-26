package com.pocketgit.host.backup

import com.pocketgit.host.server.CertGenerator
import com.pocketgit.host.util.Security
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.security.cert.CertificateException
import java.security.cert.X509Certificate

class PinnedTrustManagerTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun certificate(name: String): X509Certificate =
        CertGenerator.generate(tmp.newFile("c-$name.p12"), "x".toCharArray(), name).getCertificate("pocketgit") as X509Certificate

    private fun fingerprint(certificate: X509Certificate) = Security.hex(Security.sha256Bytes(certificate.encoded))

    @Test fun `nothing pinned yet trusts the first certificate and reports it`() {
        val trust = PinnedTrustManager()
        val first = certificate("first")
        trust.checkServerTrusted(arrayOf(first), "RSA")
        assertEquals(fingerprint(first), trust.learned)
    }

    @Test fun `the pinned certificate is accepted and any other is refused`() {
        val trust = PinnedTrustManager()
        val pinned = certificate("pinned")
        trust.pinned = fingerprint(pinned)
        trust.checkServerTrusted(arrayOf(pinned), "RSA")
        assertNull("nothing new is learned once a pin exists", trust.learned)
        val impostor = certificate("impostor")
        val refused = assertThrows(CertificateException::class.java) { trust.checkServerTrusted(arrayOf(impostor), "RSA") }
        assertTrue(refused.message!!.contains("pairing code"))
    }

    @Test fun `an empty chain and a client role are refused`() {
        val trust = PinnedTrustManager()
        assertThrows(CertificateException::class.java) { trust.checkServerTrusted(emptyArray(), "RSA") }
        assertThrows(CertificateException::class.java) { trust.checkClientTrusted(arrayOf(certificate("c")), "RSA") }
        assertEquals(0, trust.acceptedIssuers.size)
    }
}
