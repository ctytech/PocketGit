package com.pocketgit.host.server

import org.bouncycastle.asn1.DEROctetString
import org.bouncycastle.asn1.x500.X500NameBuilder
import org.bouncycastle.asn1.x500.style.BCStyle
import org.bouncycastle.asn1.x509.BasicConstraints
import org.bouncycastle.asn1.x509.ExtendedKeyUsage
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.asn1.x509.GeneralName
import org.bouncycastle.asn1.x509.GeneralNames
import org.bouncycastle.asn1.x509.KeyPurposeId
import org.bouncycastle.asn1.x509.KeyUsage
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo
import org.bouncycastle.cert.X509v3CertificateBuilder
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.io.File
import java.io.FileOutputStream
import java.math.BigInteger
import java.net.InetAddress
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Security
import java.security.cert.X509Certificate
import java.util.Date

/**
 * Generates the self-signed PKCS12 keystore for optional HTTPS.
 * Used only when the admin enables HTTPS; the cert is shown as self-signed
 * in the GUI so clients know to trust it explicitly.
 */
object CertGenerator {
    private const val ALIAS = "pocketgit"
    private const val VALIDITY_DAYS = 730L
    // A certificate is replaced this long before it expires, so the server
    // never presents an expired one.
    private const val RENEW_BEFORE_MS = 30L * 24 * 60 * 60 * 1000
    private val IPV4 = Regex("""^\d{1,3}(\.\d{1,3}){3}$""")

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

    /**
     * Makes sure [keystoreFile] holds a certificate this device can serve.
     * It is created when missing, and replaced when unreadable (a half-
     * written file, a changed password), issued for another [commonName],
     * or about to expire.
     */
    fun ensureValidKeystore(keystoreFile: File, password: CharArray, commonName: String) {
        val existing = if (keystoreFile.isFile) runCatching { load(keystoreFile, password) }.getOrNull() else null
        val certificate = existing?.getCertificate(ALIAS) as? X509Certificate
        val usable = certificate != null && runCatching {
            existing.isKeyEntry(ALIAS)
            existing.getKey(ALIAS, password)
            certificate.checkValidity(Date(System.currentTimeMillis() + RENEW_BEFORE_MS))
            covers(certificate, commonName)
        }.getOrDefault(false)
        if (!usable) generate(keystoreFile, password, commonName)
    }

    fun load(keystoreFile: File, password: CharArray): KeyStore =
        KeyStore.getInstance("PKCS12").apply { keystoreFile.inputStream().use { load(it, password) } }

    /** SHA-256 of the served certificate, as shown in the pairing QR code. Null without HTTPS. */
    fun fingerprint(keystoreFile: File, password: CharArray): String? = runCatching {
        (load(keystoreFile, password).getCertificate(ALIAS) as? X509Certificate)
            ?.let { com.pocketgit.host.util.Security.hex(com.pocketgit.host.util.Security.sha256Bytes(it.encoded)) }
    }.getOrNull()

    fun generate(keystoreFile: File, password: CharArray, commonName: String): KeyStore {
        ensureProviderRegistered()
        val keyGen = KeyPairGenerator.getInstance("RSA", BouncyCastleProvider.PROVIDER_NAME)
        keyGen.initialize(2048)
        val keyPair = keyGen.generateKeyPair()

        val notBefore = Date(System.currentTimeMillis() - 24L * 60 * 60 * 1000)
        val notAfter = Date(System.currentTimeMillis() + VALIDITY_DAYS * 24 * 60 * 60 * 1000)
        // Built name by name: a server name containing a comma or '=' would
        // otherwise be misparsed as LDAP syntax.
        val subject = X500NameBuilder(BCStyle.INSTANCE)
            .addRDN(BCStyle.CN, commonName.trim().ifEmpty { "PocketGit" })
            .addRDN(BCStyle.O, "PocketGit")
            .build()
        val publicKey = SubjectPublicKeyInfo.getInstance(keyPair.public.encoded)
        val builder = X509v3CertificateBuilder(
            subject,
            BigInteger(63, SecureRandom()),
            notBefore,
            notAfter,
            subject,
            publicKey,
        )
            .addExtension(Extension.basicConstraints, true, BasicConstraints(true))
            .addExtension(
                Extension.keyUsage, true,
                KeyUsage(KeyUsage.digitalSignature or KeyUsage.keyEncipherment or KeyUsage.keyCertSign),
            )
            .addExtension(Extension.extendedKeyUsage, false, ExtendedKeyUsage(KeyPurposeId.id_kp_serverAuth))
            // Browsers match the connection's host against this extension,
            // not the CN: without it a self-signed certificate cannot even be
            // clicked through. Name the device plus loopback (adb reverse).
            .addExtension(Extension.subjectAlternativeName, false, alternativeNames(commonName))
        val signer = JcaContentSignerBuilder("SHA256WithRSA").build(keyPair.private)
        val certificate: X509Certificate = JcaX509CertificateConverter()
            .setProvider(BouncyCastleProvider.PROVIDER_NAME).getCertificate(builder.build(signer))

        val keyStore = KeyStore.getInstance("PKCS12", BouncyCastleProvider.PROVIDER_NAME)
        keyStore.load(null, null)
        keyStore.setKeyEntry(ALIAS, keyPair.private as PrivateKey, password, arrayOf(certificate))
        // Written beside the target and moved into place, so a crash or a
        // full disk never leaves a half-written keystore behind.
        keystoreFile.parentFile?.mkdirs()
        val temp = File(keystoreFile.parentFile, keystoreFile.name + ".tmp")
        try {
            FileOutputStream(temp).use { out ->
                keyStore.store(out, password)
                out.fd.sync()
            }
            Files.move(
                temp.toPath(), keystoreFile.toPath(),
                StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE,
            )
        } finally {
            temp.delete()
        }
        return keyStore
    }

    private fun alternativeNames(commonName: String): GeneralNames {
        val names = ArrayList<GeneralName>()
        names += GeneralName(GeneralName.dNSName, "localhost")
        names += ipAddress("127.0.0.1")
        val name = commonName.trim()
        if (name.isNotEmpty()) {
            if (IPV4.matches(name)) names += ipAddress(name)
            else names += GeneralName(GeneralName.dNSName, name)
        }
        return GeneralNames(names.toTypedArray())
    }

    /** BC wants an IP as its 4 or 16 octets, not as text. */
    private fun ipAddress(text: String): GeneralName =
        GeneralName(GeneralName.iPAddress, DEROctetString(InetAddress.getByName(text).address))

    /** True when the certificate names [commonName] among its subjectAltName entries. */
    private fun covers(certificate: X509Certificate, commonName: String): Boolean {
        val names = runCatching { certificate.subjectAlternativeNames }.getOrNull()
            ?.mapNotNull { it.getOrNull(1)?.toString() } ?: return false
        val wanted = canonicalHost(commonName)
        return names.any { canonicalHost(it) == wanted }
    }

    // IPv6 has several spellings of one address; compare the canonical form
    // of IP literals. getByName never resolves a literal over the network.
    private fun canonicalHost(name: String): String {
        val trimmed = name.trim()
        val literal = if (IPV4.matches(trimmed)) trimmed else if (trimmed.contains(':')) trimmed.removePrefix("[").removeSuffix("]") else null
        return literal?.let { runCatching { InetAddress.getByName(it).hostAddress }.getOrNull() } ?: trimmed.lowercase()
    }
}
