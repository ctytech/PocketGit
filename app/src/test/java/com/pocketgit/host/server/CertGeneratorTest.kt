package com.pocketgit.host.server

import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.security.KeyStore
import java.security.Provider
import java.security.Security

class CertGeneratorTest {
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
