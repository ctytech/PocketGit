package com.pocketgit.host.backup

import com.pocketgit.host.util.Security
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.X509TrustManager

/**
 * Trust for the primary's self-signed HTTPS certificate, which no system
 * store holds.
 *
 * The pairing QR code carries the SHA-256 of the primary's public key when
 * the primary serves HTTPS; otherwise the first sync learns it. From then on
 * only a certificate signed by that key is accepted: the pairing token opens
 * every private repository, so it must not be shown to whoever else answers
 * at the primary's address. The primary reissues its certificate whenever
 * the phone gains an address or the old one nears expiry, always with the
 * same key; a different key means the app was reinstalled or reset, and the
 * sync ends with a message asking to pair again.
 *
 * Pure JVM, so the pinning is unit-tested.
 */
class PinnedTrustManager : X509TrustManager {
    /** The public-key fingerprint (SHA-256 hex) every connection must present; set from settings before a sync. */
    @Volatile var pinned: String? = null

    /** The fingerprint seen while nothing was pinned; the caller persists it once the sync succeeds. */
    @Volatile var learned: String? = null

    override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) {
        val leaf = chain.firstOrNull() ?: throw CertificateException("The primary presented no certificate")
        val fingerprint = Security.hex(Security.sha256Bytes(leaf.publicKey.encoded))
        val expected = pinned
        if (expected == null) {
            learned = fingerprint
            return
        }
        if (!Security.constantTimeEquals(expected, fingerprint)) {
            throw CertificateException("The primary's HTTPS key changed. Scan its pairing code again.")
        }
    }

    override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String) {
        throw CertificateException("Not a server trust manager")
    }

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
}
