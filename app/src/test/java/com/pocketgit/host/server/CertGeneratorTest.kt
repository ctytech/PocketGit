package com.pocketgit.host.server

import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.nio.file.Files
import java.security.KeyStore
import java.security.Provider
import java.security.Security
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

class CertGeneratorTest {
    private val password = "pocketgit".toCharArray()

    private fun ip(text: String): InetAddress = InetAddress.getByName(text)

    private fun certificate(store: KeyStore): X509Certificate = store.getCertificate("pocketgit") as X509Certificate

    private fun chain(file: File): List<X509Certificate> = CertGenerator.chain(CertGenerator.load(file, password))

    private fun load(file: File): X509Certificate = chain(file).first()

    /** The platform's own reading of the certificate, as an independent check of what the generator wrote. */
    private fun names(certificate: X509Certificate): List<String> =
        certificate.subjectAlternativeNames.orEmpty().mapNotNull { it.getOrNull(1)?.toString() }

    private fun assertNames(certificate: X509Certificate, vararg wanted: String) {
        val present = names(certificate)
        for (name in wanted) {
            // An IPv6 address has several spellings, so those are compared as addresses.
            val found = present.any { it.equals(name, ignoreCase = true) } || (name.contains(':') &&
                present.filter { it.contains(':') }.any { runCatching { ip(it) == ip(name) }.getOrDefault(false) })
            assertTrue("$name is not named in $present", found)
        }
    }

    private fun key(certificate: X509Certificate) = CertGenerator.publicKeyFingerprint(certificate)

    private fun restoredProvider(original: Provider?) {
        Security.removeProvider(BouncyCastleProvider.PROVIDER_NAME)
        if (original != null) Security.addProvider(original)
    }

    private fun tempKeystore(): File = Files.createTempDirectory("pocketgit-keystore").toFile().resolve("server.p12")

    @Test fun `a usable keystore is kept, and a missing, damaged or renamed one is replaced`() {
        val original = Security.getProvider(BouncyCastleProvider.PROVIDER_NAME)
        val file = tempKeystore()
        try {
            // Missing: created, naming the device and loopback.
            assertTrue(CertGenerator.ensureValidKeystore(file, password, "phone.lan"))
            val first = load(file)
            assertNames(first, "phone.lan", "localhost", "127.0.0.1", "0:0:0:0:0:0:0:1")
            assertEquals(key(first), CertGenerator.publicKeyFingerprint(file, password))
            assertFalse("no leftover from an atomic write", File(file.parentFile, "server.p12.tmp").exists())

            // Present and valid: left alone.
            assertFalse(CertGenerator.ensureValidKeystore(file, password, "phone.lan"))
            assertEquals(key(first), CertGenerator.publicKeyFingerprint(file, password))

            // Renamed device, to an address: issued again, now naming it as an address.
            assertTrue(CertGenerator.ensureValidKeystore(file, password, "192.168.1.20"))
            val renamed = load(file)
            assertNotEquals(first.serialNumber, renamed.serialNumber)
            assertNames(renamed, "192.168.1.20", "localhost")

            // A half-written file is replaced rather than failing every start.
            file.writeBytes(ByteArray(37) { 7 })
            assertTrue(CertGenerator.ensureValidKeystore(file, password, "192.168.1.20"))
            val repaired = load(file)
            assertNames(repaired, "192.168.1.20", "localhost")
            assertNotEquals("a new key pair, not the damaged one", key(renamed), key(repaired))
        } finally {
            file.parentFile?.deleteRecursively()
            restoredProvider(original)
        }
    }

    @Test fun `the chain is a long-lived root and a server certificate it issued, both under one key`() {
        val original = Security.getProvider(BouncyCastleProvider.PROVIDER_NAME)
        val file = tempKeystore()
        try {
            CertGenerator.ensureValidKeystore(file, password, "PocketGit", listOf(ip("192.168.1.20")))
            val (server, root) = chain(file)
            val now = System.currentTimeMillis()

            assertEquals(key(server), key(root))
            assertEquals(X500Name.getInstance(root.subjectX500Principal.encoded), X500Name.getInstance(server.issuerX500Principal.encoded))
            assertNotEquals("the server certificate is not self-signed", server.subjectX500Principal, server.issuerX500Principal)
            server.verify(root.publicKey)
            root.verify(root.publicKey)
            assertEquals(Int.MAX_VALUE, root.basicConstraints) // a CA with no path length limit
            assertTrue(root.keyUsage[5]) // keyCertSign
            assertEquals(-1, server.basicConstraints) // not a CA
            assertTrue("the root outlives many server certificates", root.notAfter.time - now > 9 * 365L * 24 * 60 * 60 * 1000)
            assertTrue("the server certificate is not valid beyond its root", server.notAfter <= root.notAfter)
            assertNames(server, "PocketGit", "192.168.1.20", "localhost", "127.0.0.1")
        } finally {
            file.parentFile?.deleteRecursively()
            restoredProvider(original)
        }
    }

    @Test fun `a new address reissues the server certificate under the same root, key and addresses it already named`() {
        val original = Security.getProvider(BouncyCastleProvider.PROVIDER_NAME)
        val file = tempKeystore()
        try {
            CertGenerator.ensureValidKeystore(file, password, "PocketGit", listOf(ip("192.168.1.20")))
            val (firstServer, root) = chain(file)
            val key = CertGenerator.publicKeyFingerprint(file, password)

            // The phone joined another network. A client connecting by the new
            // address can only verify a certificate that names it.
            assertTrue(CertGenerator.ensureValidKeystore(file, password, "PocketGit", listOf(ip("10.0.0.8"))))
            val (server, rootAfter) = chain(file)
            assertFalse(firstServer.encoded.contentEquals(server.encoded))
            assertArrayEquals("the root a client saved stays", root.encoded, rootAfter.encoded)
            assertEquals("the key pair is kept, so replicas pinned to it stay paired", key, CertGenerator.publicKeyFingerprint(file, password))
            assertNames(server, "PocketGit", "192.168.1.20", "10.0.0.8", "localhost", "127.0.0.1")

            // Up to date now, on either network: not written again.
            assertFalse(CertGenerator.ensureValidKeystore(file, password, "PocketGit", listOf(ip("10.0.0.8"))))
            assertFalse(CertGenerator.ensureValidKeystore(file, password, "PocketGit", listOf(ip("192.168.1.20"))))
        } finally {
            file.parentFile?.deleteRecursively()
            restoredProvider(original)
        }
    }

    @Test fun `a saved chain stays valid after a reissue, and does not vouch for another install`() {
        val original = Security.getProvider(BouncyCastleProvider.PROVIDER_NAME)
        val dir = Files.createTempDirectory("pocketgit-keystore").toFile()
        val file = File(dir, "server.p12")
        try {
            CertGenerator.ensureValidKeystore(file, password, "PocketGit", listOf(ip("192.168.1.20")))
            val saved = chain(file)
            // The phone moved to another network after the client saved its chain.
            CertGenerator.generate(file, password, "PocketGit", listOf(ip("10.0.0.8")), CertGenerator.load(file, password))
            val reissued = chain(file).toTypedArray()

            // What git or curl does with the saved file as its CA: a chain validated by the platform.
            val validator = validator(saved)
            validator.checkServerTrusted(saved.toTypedArray(), "RSA")
            validator.checkServerTrusted(reissued, "RSA")

            val other = File(dir, "other.p12")
            CertGenerator.ensureValidKeystore(other, password, "PocketGit", listOf(ip("10.0.0.8")))
            assertThrows(CertificateException::class.java) { validator.checkServerTrusted(chain(other).toTypedArray(), "RSA") }
        } finally {
            dir.deleteRecursively()
            restoredProvider(original)
        }
    }

    @Test fun `a keystore from before there was a root is upgraded under its own key`() {
        val original = Security.getProvider(BouncyCastleProvider.PROVIDER_NAME)
        val file = tempKeystore()
        try {
            // One certificate and no root, as earlier versions wrote it.
            val generated = CertGenerator.generate(file, password, "PocketGit", listOf(ip("192.168.1.20")))
            val old = certificate(generated)
            val oldKey = generated.getKey("pocketgit", password)
            KeyStore.getInstance("PKCS12").apply {
                load(null, null)
                setKeyEntry("pocketgit", oldKey, password, arrayOf(old))
                file.outputStream().use { store(it, password) }
            }

            assertTrue(CertGenerator.ensureValidKeystore(file, password, "PocketGit", listOf(ip("192.168.1.20"))))
            val (server, root) = chain(file)
            assertEquals("the key is kept, so replicas pinned to it stay paired", key(old), key(server))
            server.verify(root.publicKey)
            assertNames(server, "PocketGit", "192.168.1.20", "localhost")
        } finally {
            file.parentFile?.deleteRecursively()
            restoredProvider(original)
        }
    }

    @Test fun `a blank server name is written as the product name and does not cause a rewrite on every start`() {
        val original = Security.getProvider(BouncyCastleProvider.PROVIDER_NAME)
        val file = Files.createTempFile("pocketgit-cert", ".p12").toFile()
        try {
            CertGenerator.ensureValidKeystore(file, password, "   ", listOf(ip("10.0.0.8")))
            assertNames(load(file), "PocketGit", "10.0.0.8")
            assertFalse(CertGenerator.ensureValidKeystore(file, password, "   ", listOf(ip("10.0.0.8"))))
            assertFalse("with or without surrounding whitespace", CertGenerator.ensureValidKeystore(file, password, " PocketGit ", listOf(ip("10.0.0.8"))))
            // The root's name would make the server certificate look self-signed.
            CertGenerator.ensureValidKeystore(file, password, "PocketGit Root")
            val commonName = X500Name.getInstance(load(file).subjectX500Principal.encoded)
                .getRDNs(org.bouncycastle.asn1.x500.style.BCStyle.CN).single().first.value.toString()
            assertEquals("PocketGit", commonName)
        } finally {
            file.delete()
            restoredProvider(original)
        }
    }

    @Test fun `many address changes keep naming the current addresses`() {
        val original = Security.getProvider(BouncyCastleProvider.PROVIDER_NAME)
        val file = Files.createTempFile("pocketgit-cert", ".p12").toFile()
        try {
            var previous: X509Certificate? = null
            // More moves than a certificate names addresses, on a phone that
            // keeps changing networks.
            for (i in 1..40) {
                val address = "10.0.0.$i"
                assertTrue(CertGenerator.ensureValidKeystore(file, password, "PocketGit", listOf(ip(address))))
                val certificate = load(file)
                assertNames(certificate, address, "localhost", "PocketGit")
                previous?.let { assertFalse("a new certificate each time", it.encoded.contentEquals(certificate.encoded)) }
                previous = certificate
            }
            // The device and "localhost", plus the 32 addresses a certificate names at most.
            assertEquals(34, names(load(file)).size)
        } finally {
            file.delete()
            restoredProvider(original)
        }
    }

    @Test fun `a server name with LDAP punctuation still yields a parseable certificate`() {
        val original = Security.getProvider(BouncyCastleProvider.PROVIDER_NAME)
        val file = Files.createTempFile("pocketgit-cert", ".p12").toFile()
        try {
            val certificate = certificate(CertGenerator.generate(file, "x".toCharArray(), "Doe, Jane=phone"))
            // The whole string is one CN value, not two attributes.
            val commonName = X500Name.getInstance(certificate.subjectX500Principal.encoded)
                .getRDNs(org.bouncycastle.asn1.x500.style.BCStyle.CN).single().first.value.toString()
            assertEquals("Doe, Jane=phone", commonName)
            assertNames(certificate, "Doe, Jane=phone")
            // Recognised as up to date, so it is not reissued on every start.
            assertFalse(CertGenerator.ensureValidKeystore(file, "x".toCharArray(), "Doe, Jane=phone"))
        } finally {
            file.delete()
            restoredProvider(original)
        }
    }

    @Test fun `replaces a limited BC provider and generates a usable certificate`() {
        val original = Security.getProvider(BouncyCastleProvider.PROVIDER_NAME)
        try {
            // Android has a built-in provider also called BC, but it has no
            // CertificateFactory. Reproduce that name collision on the JVM.
            Security.removeProvider(BouncyCastleProvider.PROVIDER_NAME)
            Security.addProvider(object : Provider("BC", 1.0, "limited Android BC stub") {})

            val file = Files.createTempFile("pocketgit-cert", ".p12").toFile()
            try {
                val generated = CertGenerator.generate(file, "pocketgit".toCharArray(), "PocketGit")
                assertTrue(generated.containsAlias("pocketgit"))
                assertNotNull(generated.getCertificate("pocketgit"))
                assertTrue(Security.getProvider(BouncyCastleProvider.PROVIDER_NAME) is BouncyCastleProvider)

                val loaded = KeyStore.getInstance("PKCS12").apply {
                    file.inputStream().use { load(it, "pocketgit".toCharArray()) }
                }
                assertTrue(loaded.containsAlias("pocketgit"))
                assertEquals(2, CertGenerator.chain(loaded).size)
            } finally {
                file.delete()
            }
        } finally {
            restoredProvider(original)
        }
    }

    /** A trust manager that accepts exactly the certificates given, as a client that saved them configures git. */
    private fun validator(saved: List<X509Certificate>): X509TrustManager {
        val trusted = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            saved.forEachIndexed { i, certificate -> setCertificateEntry("pocketgit-$i", certificate) }
        }
        return TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
            .apply { init(trusted) }.trustManagers.filterIsInstance<X509TrustManager>().first()
    }
}
