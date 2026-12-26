package com.pocketgit.host.server

import org.bouncycastle.asn1.ASN1OctetString
import org.bouncycastle.asn1.ASN1Primitive
import org.bouncycastle.asn1.ASN1String
import org.bouncycastle.asn1.DEROctetString
import org.bouncycastle.asn1.x500.X500Name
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
import org.bouncycastle.cert.jcajce.JcaX509ExtensionUtils
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.io.File
import java.io.FileOutputStream
import java.math.BigInteger
import java.net.InetAddress
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.Security
import java.security.cert.X509Certificate
import java.util.Date

/**
 * The PKCS12 keystore for optional HTTPS.
 *
 * One key pair per install signs two certificates: a root that lasts ten
 * years, and a server certificate issued by that root. The server
 * certificate names the device, loopback and the phone's addresses, so a
 * client that trusts it can verify a connection made by address. It is
 * reissued when an address is missing or it is about to expire; the root
 * stays, so a client that saved the chain once keeps verifying. Replicas pin
 * the key itself and keep working through a reissue too. Only an unreadable
 * keystore gets a new key.
 */
object CertGenerator {
    private const val ALIAS = "pocketgit"
    private const val ORGANISATION = "PocketGit"
    private const val ROOT_COMMON_NAME = "PocketGit Root"
    private const val SERVER_VALIDITY_DAYS = 730L
    private const val ROOT_VALIDITY_DAYS = 3650L
    private const val DAY_MS = 24L * 60 * 60 * 1000
    // A certificate is replaced this long before it expires, so the server
    // never presents an expired one.
    private const val RENEW_BEFORE_MS = 30L * DAY_MS
    // Addresses a certificate names at most. Old ones are kept, so a phone
    // that returns to a known network needs no new certificate.
    private const val MAX_ADDRESSES = 32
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
     * It is created when missing and reissued when unreadable (a half-written
     * file, a changed password), about to expire, or not naming an address in
     * [addresses]. Returns whether the file was written.
     */
    fun ensureValidKeystore(
        keystoreFile: File, password: CharArray, commonName: String,
        addresses: List<InetAddress> = emptyList(),
    ): Boolean {
        val existing = if (keystoreFile.isFile) runCatching { load(keystoreFile, password) }.getOrNull() else null
        val certificates = existing?.let { runCatching { chain(it) }.getOrNull() }.orEmpty()
        val server = certificates.firstOrNull()
        val root = certificates.getOrNull(1)
        val hasKey = existing != null && runCatching {
            existing.isKeyEntry(ALIAS) && existing.getKey(ALIAS, password) != null
        }.getOrDefault(false)
        val soon = Date(System.currentTimeMillis() + RENEW_BEFORE_MS)
        val usable = server != null && root != null && hasKey && runCatching {
            server.checkValidity(soon)
            root.checkValidity(soon)
            covers(server, commonName, addresses)
        }.getOrDefault(false)
        if (usable) return false
        // A readable key is reused, so replicas pinned to it stay paired.
        generate(keystoreFile, password, commonName, addresses, previous = existing?.takeIf { hasKey })
        return true
    }

    fun load(keystoreFile: File, password: CharArray): KeyStore =
        KeyStore.getInstance("PKCS12").apply { keystoreFile.inputStream().use { load(it, password) } }

    /** The chain a keystore serves: the server certificate, then the root that issued it. */
    fun chain(store: KeyStore): List<X509Certificate> =
        store.getCertificateChain(ALIAS).orEmpty().filterIsInstance<X509Certificate>()

    /** SHA-256 of the served public key, which a replica pins. Null without a readable keystore. */
    fun publicKeyFingerprint(keystoreFile: File, password: CharArray): String? = runCatching {
        (load(keystoreFile, password).getCertificate(ALIAS) as? X509Certificate)?.let(::publicKeyFingerprint)
    }.getOrNull()

    fun publicKeyFingerprint(certificate: X509Certificate): String =
        com.pocketgit.host.util.Security.hex(com.pocketgit.host.util.Security.sha256Bytes(certificate.publicKey.encoded))

    /**
     * Writes a keystore with a server certificate for [commonName] and
     * [addresses], plus loopback, issued by a root. Both are signed by
     * [previous]'s key pair when it has a usable one, and by a fresh one
     * otherwise; a root of [previous] that is still valid is kept, and so are
     * the addresses its certificate named.
     */
    fun generate(
        keystoreFile: File, password: CharArray, commonName: String,
        addresses: List<InetAddress> = emptyList(),
        previous: KeyStore? = null,
    ): KeyStore {
        ensureProviderRegistered()
        val old = previous?.takeIf {
            runCatching { it.isKeyEntry(ALIAS) && it.getKey(ALIAS, password) != null }.getOrDefault(false)
        }
        val keyPair = if (old != null) {
            KeyPair(old.getCertificate(ALIAS).publicKey, old.getKey(ALIAS, password) as PrivateKey)
        } else {
            val keyGen = KeyPairGenerator.getInstance("RSA", BouncyCastleProvider.PROVIDER_NAME)
            keyGen.initialize(2048)
            keyGen.generateKeyPair()
        }
        val previousChain = old?.let { runCatching { chain(it) }.getOrNull() }.orEmpty()
        val named = (loopbackAddresses() + addresses + previousChain.firstOrNull()?.let { namedAddresses(it) }.orEmpty())
            .distinctBy { it.address.joinToString(",") }
            .take(MAX_ADDRESSES)
        val now = System.currentTimeMillis()
        // Kept while it is valid: it is what a client that saved the chain trusts.
        val root = previousChain.getOrNull(1)?.takeIf { it.issuedBy(keyPair.public) && it.isValidIn(RENEW_BEFORE_MS) }
            ?: rootCertificate(keyPair, now)
        val server = serverCertificate(keyPair, root, subjectName(commonName), named, now)

        val keyStore = KeyStore.getInstance("PKCS12", BouncyCastleProvider.PROVIDER_NAME)
        keyStore.load(null, null)
        keyStore.setKeyEntry(ALIAS, keyPair.private as PrivateKey, password, arrayOf(server, root))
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

    private fun rootCertificate(keyPair: KeyPair, now: Long): X509Certificate {
        val subject = X500NameBuilder(BCStyle.INSTANCE)
            .addRDN(BCStyle.O, ORGANISATION)
            .addRDN(BCStyle.CN, ROOT_COMMON_NAME)
            .build()
        val builder = X509v3CertificateBuilder(
            subject,
            BigInteger(63, SecureRandom()),
            Date(now - DAY_MS),
            Date(now + ROOT_VALIDITY_DAYS * DAY_MS),
            subject,
            SubjectPublicKeyInfo.getInstance(keyPair.public.encoded),
        )
            .addExtension(Extension.basicConstraints, true, BasicConstraints(true))
            .addExtension(Extension.keyUsage, true, KeyUsage(KeyUsage.keyCertSign or KeyUsage.cRLSign))
            .addExtension(Extension.subjectKeyIdentifier, false, JcaX509ExtensionUtils().createSubjectKeyIdentifier(keyPair.public))
        return signed(builder, keyPair.private)
    }

    private fun serverCertificate(
        keyPair: KeyPair, root: X509Certificate, name: String, named: List<InetAddress>, now: Long,
    ): X509Certificate {
        // Built name by name: a server name containing a comma or '=' would
        // otherwise be misparsed as LDAP syntax.
        val subject = X500NameBuilder(BCStyle.INSTANCE)
            .addRDN(BCStyle.O, ORGANISATION)
            .addRDN(BCStyle.CN, name)
            .build()
        // Never valid for longer than the root that issued it.
        val notAfter = Date(minOf(now + SERVER_VALIDITY_DAYS * DAY_MS, root.notAfter.time))
        val builder = X509v3CertificateBuilder(
            X500Name.getInstance(root.subjectX500Principal.encoded),
            BigInteger(63, SecureRandom()),
            Date(now - DAY_MS),
            notAfter,
            subject,
            SubjectPublicKeyInfo.getInstance(keyPair.public.encoded),
        )
            .addExtension(Extension.basicConstraints, true, BasicConstraints(false))
            .addExtension(
                Extension.keyUsage, true,
                KeyUsage(KeyUsage.digitalSignature or KeyUsage.keyEncipherment),
            )
            .addExtension(Extension.extendedKeyUsage, false, ExtendedKeyUsage(KeyPurposeId.id_kp_serverAuth))
            // Browsers and git match the connection's host against this
            // extension, not the CN, and refuse a certificate without it.
            .addExtension(Extension.subjectAlternativeName, false, alternativeNames(name, named))
            .addExtension(Extension.authorityKeyIdentifier, false, JcaX509ExtensionUtils().createAuthorityKeyIdentifier(root))
        return signed(builder, keyPair.private)
    }

    private fun signed(builder: X509v3CertificateBuilder, key: PrivateKey): X509Certificate =
        JcaX509CertificateConverter().setProvider(BouncyCastleProvider.PROVIDER_NAME)
            .getCertificate(builder.build(JcaContentSignerBuilder("SHA256WithRSA").build(key)))

    /** True when this certificate's signature verifies under [key]. */
    private fun X509Certificate.issuedBy(key: PublicKey): Boolean = runCatching { verify(key) }.isSuccess

    /** True when the certificate is valid now and for the next [ms] milliseconds. */
    private fun X509Certificate.isValidIn(ms: Long): Boolean =
        runCatching { checkValidity(Date(System.currentTimeMillis() + ms)) }.isSuccess

    private fun alternativeNames(commonName: String, addresses: List<InetAddress>): GeneralNames {
        val names = ArrayList<GeneralName>()
        names += GeneralName(GeneralName.dNSName, "localhost")
        if (IPV4.matches(commonName)) names += ipAddress(InetAddress.getByName(commonName))
        else names += GeneralName(GeneralName.dNSName, commonName)
        for (address in addresses) names += ipAddress(address)
        return GeneralNames(names.toTypedArray())
    }

    /** BC wants an IP as its 4 or 16 octets, not as text. */
    private fun ipAddress(address: InetAddress): GeneralName =
        GeneralName(GeneralName.iPAddress, DEROctetString(address.address))

    private fun loopbackAddresses(): List<InetAddress> =
        listOf(InetAddress.getByName("127.0.0.1"), InetAddress.getByName("::1"))

    /** The subjectAltName entries of a certificate. */
    private fun alternativeNamesOf(certificate: X509Certificate): List<GeneralName> = runCatching {
        val extension = certificate.getExtensionValue(Extension.subjectAlternativeName.getId()) ?: return emptyList()
        val encoded = ASN1OctetString.getInstance(ASN1Primitive.fromByteArray(extension)).octets
        GeneralNames.getInstance(ASN1Primitive.fromByteArray(encoded)).names.toList()
    }.getOrDefault(emptyList())

    /**
     * How a certificate names the device; a blank name falls back to the
     * product name. It never equals the root's name: a server certificate
     * with the root's name would look self-signed, since both carry the same
     * key.
     */
    private fun subjectName(commonName: String): String {
        val name = commonName.trim().ifEmpty { ORGANISATION }
        return if (name.equals(ROOT_COMMON_NAME, ignoreCase = true)) ORGANISATION else name
    }

    /**
     * The IP addresses a certificate names. They are parsed from the DER
     * rather than read through X509Certificate.getSubjectAlternativeNames():
     * providers print an IP entry differently, and this must agree on every
     * Android version and on the JVM.
     */
    private fun namedAddresses(certificate: X509Certificate): List<InetAddress> =
        alternativeNamesOf(certificate)
            .filter { it.tagNo == GeneralName.iPAddress }
            .mapNotNull { entry ->
                val octets = (entry.name as? ASN1OctetString)?.octets ?: return@mapNotNull null
                runCatching { InetAddress.getByAddress(octets) }.getOrNull()
            }

    /** True when the certificate names [commonName] and every address in [addresses]. */
    private fun covers(certificate: X509Certificate, commonName: String, addresses: List<InetAddress>): Boolean {
        val names = alternativeNamesOf(certificate)
        val named = namedAddresses(certificate)
        if (addresses.any { it !in named }) return false
        val wanted = subjectName(commonName)
        return if (IPV4.matches(wanted)) {
            named.any { it == InetAddress.getByName(wanted) }
        } else {
            names.any { it.tagNo == GeneralName.dNSName && (it.name as? ASN1String)?.string.equals(wanted, ignoreCase = true) }
        }
    }
}
