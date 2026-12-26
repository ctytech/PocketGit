package com.pocketgit.host.server

import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.security.KeyStore
import java.security.Provider
import java.security.Security
import java.security.cert.X509Certificate

class CertGeneratorTest {
    private fun sha256(certificate: X509Certificate) =
        com.pocketgit.host.util.Security.hex(com.pocketgit.host.util.Security.sha256Bytes(certificate.encoded))

    @Test fun `a usable keystore is kept, and a missing, damaged or renamed one is replaced`() {
        val original = Security.getProvider(BouncyCastleProvider.PROVIDER_NAME)
        CertGenerator.ensureProviderRegistered()
        val dir = Files.createTempDirectory("pocketgit-keystore").toFile()
        val file = File(dir, "server.p12")
        val password = "pocketgit".toCharArray()
        try {
            // Missing: created, naming the device in the certificate.
            CertGenerator.ensureValidKeystore(file, password, "phone.lan")
            val first = CertGenerator.load(file, password).getCertificate("pocketgit") as X509Certificate
            assertTrue(CertGenerator.fingerprint(file, password) == sha256(first))
            assertTrue("subjectAltName ${first.subjectAlternativeNames}", covers(first, "phone.lan"))
            assertTrue(covers(first, "localhost"))
            assertTrue(covers(first, "127.0.0.1"))

            // Present and valid: left alone (replicas pin this certificate).
            CertGenerator.ensureValidKeystore(file, password, "phone.lan")
            assertEquals(sha256(first), CertGenerator.fingerprint(file, password))
            assertFalse("no leftover from an atomic write", File(dir, "server.p12.tmp").exists())

            // Renamed device: issued again for the new name.
            CertGenerator.ensureValidKeystore(file, password, "192.168.1.20")
            val renamed = CertGenerator.load(file, password).getCertificate("pocketgit") as X509Certificate
            assertNotEquals(sha256(first), sha256(renamed))
            assertTrue(covers(renamed, "192.168.1.20"))

            // A half-written file is replaced rather than failing every start.
            file.writeBytes(ByteArray(37) { 7 })
            CertGenerator.ensureValidKeystore(file, password, "192.168.1.20")
            val repaired = CertGenerator.load(file, password).getCertificate("pocketgit") as X509Certificate
            assertTrue(covers(repaired, "192.168.1.20"))
            assertNotEquals("a new key pair, not the damaged one", sha256(renamed), sha256(repaired))
        } finally {
            dir.deleteRecursively()
            Security.removeProvider(BouncyCastleProvider.PROVIDER_NAME)
            if (original != null) Security.addProvider(original)
        }
    }

    @Test fun `a server name with LDAP punctuation still yields a parseable certificate`() {
        CertGenerator.ensureProviderRegistered()
        val file = Files.createTempFile("pocketgit-cert", ".p12").toFile()
        try {
            val certificate = CertGenerator.generate(file, "x".toCharArray(), "Doe, Jane=phone").getCertificate("pocketgit") as X509Certificate
            // The whole string is one CN value, not two attributes.
            val commonName = org.bouncycastle.asn1.x500.X500Name.getInstance(certificate.subjectX500Principal.encoded)
                .getRDNs(org.bouncycastle.asn1.x500.style.BCStyle.CN).single().first.value.toString()
            assertEquals("Doe, Jane=phone", commonName)
            assertTrue(covers(certificate, "Doe, Jane=phone"))
        } finally {
            file.delete()
        }
    }

    private fun covers(certificate: X509Certificate, name: String): Boolean =
        certificate.subjectAlternativeNames.orEmpty().any { it.getOrNull(1)?.toString().equals(name, ignoreCase = true) }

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
            } finally {
                file.delete()
            }
        } finally {
            Security.removeProvider(BouncyCastleProvider.PROVIDER_NAME)
            if (original != null) Security.addProvider(original)
        }
    }
}
