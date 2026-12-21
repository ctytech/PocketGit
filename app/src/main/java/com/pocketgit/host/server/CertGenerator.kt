package com.pocketgit.host.server

import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.BasicConstraints
import org.bouncycastle.asn1.x509.KeyUsage
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo
import org.bouncycastle.cert.X509ExtensionUtils
import org.bouncycastle.cert.X509v3CertificateBuilder
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.io.File
import java.io.FileOutputStream
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Security
import java.security.cert.X509Certificate
import java.util.Date

/**
 * Generates a self-signed PKCS12 keystore for optional HTTPS.
 * Used only when the admin enables HTTPS; the cert is shown as self-signed
 * in the GUI so clients know to trust it explicitly.
 */
object CertGenerator {
    private const val ALIAS = "pocketgit"

    /**
     * Android ships a limited provider named "BC" that does not have a
     * CertificateFactory. Merely checking for that name and skipping our
     * provider made the first HTTPS start fail in JcaX509CertificateConverter
     * ("no such algorithm: X.509 for provider BC"). SSH startup replaced the
     * provider, which is why starting HTTP first then HTTPS worked. Replace
     * Android's BC with the bundled BouncyCastle provider before generating.
     */
    fun ensureProviderRegistered() {
        if (Security.getProvider(BouncyCastleProvider.PROVIDER_NAME) !is BouncyCastleProvider) {
            Security.removeProvider(BouncyCastleProvider.PROVIDER_NAME)
            Security.addProvider(BouncyCastleProvider())
        }
    }

    fun generate(keystoreFile: File, password: CharArray, commonName: String): KeyStore {
        ensureProviderRegistered()
        val keyGen = KeyPairGenerator.getInstance("RSA", BouncyCastleProvider.PROVIDER_NAME)
        keyGen.initialize(2048)
        val keyPair = keyGen.generateKeyPair()

        val notBefore = Date(System.currentTimeMillis() - 24L * 60 * 60 * 1000)
        val notAfter = Date(System.currentTimeMillis() + 730L * 24 * 60 * 60 * 1000) // 2 years
        val subject = X500Name("CN=$commonName, O=PocketGit")
        val builder = X509v3CertificateBuilder(
            subject,
            BigInteger.valueOf(System.currentTimeMillis()),
            notBefore,
            notAfter,
            subject,
            SubjectPublicKeyInfo.getInstance(keyPair.public.encoded),
        )
            .addExtension(org.bouncycastle.asn1.x509.Extension.basicConstraints, true, BasicConstraints(true))
            .addExtension(
                org.bouncycastle.asn1.x509.Extension.keyUsage, true,
                KeyUsage(KeyUsage.digitalSignature or KeyUsage.keyEncipherment or KeyUsage.keyCertSign),
            )
        val signer = JcaContentSignerBuilder("SHA256WithRSA").build(keyPair.private)
        val certificate: X509Certificate = JcaX509CertificateConverter()
            .setProvider(BouncyCastleProvider.PROVIDER_NAME).getCertificate(builder.build(signer))

        val keyStore = KeyStore.getInstance("PKCS12", BouncyCastleProvider.PROVIDER_NAME)
        keyStore.load(null, null)
        keyStore.setKeyEntry(ALIAS, keyPair.private as PrivateKey, password, arrayOf(certificate))
        keystoreFile.parentFile?.mkdirs()
        FileOutputStream(keystoreFile).use { keyStore.store(it, password) }
        return keyStore
    }
}
