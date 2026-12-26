package com.pocketgit.host.backup

import com.pocketgit.host.server.CertGenerator
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.InetAddress
import java.security.KeyStore
import java.security.cert.CertificateException
import java.security.cert.X509Certificate

class PinnedTrustManagerTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun certificate(store: KeyStore): X509Certificate = store.getCertificate("pocketgit") as X509Certificate

    private fun key(certificate: X509Certificate) = CertGenerator.publicKeyFingerprint(certificate)

    @Test fun `nothing pinned yet trusts the first certificate and reports its key`() {
        val trust = PinnedTrustManager()
        val first = certificate(CertGenerator.generate(tmp.newFile("first.p12"), "x".toCharArray(), "first"))
        trust.checkServerTrusted(arrayOf(first), "RSA")
        assertEquals(key(first), trust.learned)
    }

    @Test fun `the pinned key is accepted through a reissued certificate, and any other key is refused`() {
        val trust = PinnedTrustManager()
        val store = CertGenerator.generate(tmp.newFile("pinned.p12"), "x".toCharArray(), "phone.lan")
        val pinned = certificate(store)
        trust.pinned = key(pinned)
        trust.checkServerTrusted(arrayOf(pinned), "RSA")
        assertNull("nothing new is learned once a pin exists", trust.learned)

        // The primary joined another network and reissued its certificate for the new address.
        val reissued = certificate(
            CertGenerator.generate(tmp.newFile("reissued.p12"), "x".toCharArray(), "phone.lan", listOf(InetAddress.getByName("10.0.0.8")), store)
        )
        assertFalse("a different certificate", pinned.encoded.contentEquals(reissued.encoded))
        trust.checkServerTrusted(arrayOf(reissued), "RSA")

        val impostor = certificate(CertGenerator.generate(tmp.newFile("impostor.p12"), "x".toCharArray(), "phone.lan"))
        val refused = assertThrows(CertificateException::class.java) { trust.checkServerTrusted(arrayOf(impostor), "RSA") }
        assertTrue(refused.message!!.contains("pairing code"))
    }

    @Test fun `an empty chain and a client role are refused`() {
        val trust = PinnedTrustManager()
        assertThrows(CertificateException::class.java) { trust.checkServerTrusted(emptyArray(), "RSA") }
        assertThrows(CertificateException::class.java) { trust.checkClientTrusted(arrayOf(certificate(CertGenerator.generate(tmp.newFile("c.p12"), "x".toCharArray(), "c"))), "RSA") }
        assertEquals(0, trust.acceptedIssuers.size)
    }
}
