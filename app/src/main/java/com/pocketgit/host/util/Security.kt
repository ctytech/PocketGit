package com.pocketgit.host.util

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Password hashing (PBKDF2-HMAC-SHA256), random tokens, hashing, HMAC.
 * Pure JVM: no Android dependencies, unit-tested.
 */
object Security {

    private const val HEX = "0123456789abcdef"
    private val random = SecureRandom()
    const val PBKDF2_ITERATIONS = 120_000
    const val PAT_PREFIX = "pgp_"

    fun hex(bytes: ByteArray): String {
        val chars = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            val value = bytes[i].toInt() and 0xff
            chars[2 * i] = HEX[value ushr 4]
            chars[2 * i + 1] = HEX[value and 0x0f]
        }
        return String(chars)
    }

    /** Decodes a hex string (either case); null when it is malformed, so bad rows cannot crash a login. */
    fun hexToBytes(hex: String): ByteArray? {
        if (hex.length % 2 != 0) return null
        val out = ByteArray(hex.length / 2)
        for (i in out.indices) {
            val hi = Character.digit(hex[2 * i], 16)
            val lo = Character.digit(hex[2 * i + 1], 16)
            if (hi < 0 || lo < 0) return null
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }

    fun randomToken(byteCount: Int = 24): String {
        val bytes = ByteArray(byteCount)
        random.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    fun randomSalt(): ByteArray {
        val bytes = ByteArray(16)
        random.nextBytes(bytes)
        return bytes
    }

    fun hashPassword(password: String, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(password.toCharArray(), salt, PBKDF2_ITERATIONS, 256)
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    fun verifyPassword(password: String, salt: ByteArray, expectedHash: ByteArray): Boolean {
        val actual = hashPassword(password, salt)
        return MessageDigest.isEqual(actual, expectedHash)
    }

    fun sha256Hex(input: String): String = hex(sha256Bytes(input.toByteArray(StandardCharsets.UTF_8)))

    fun sha256Bytes(input: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(input)

    /** PATs and invite codes are stored only as hashes. */
    fun hashSecret(secret: String): String = sha256Hex(secret)

    /** Constant-time comparison for hashes/secrets. */
    fun constantTimeEquals(a: String, b: String): Boolean =
        MessageDigest.isEqual(a.toByteArray(StandardCharsets.UTF_8), b.toByteArray(StandardCharsets.UTF_8))

    fun newPersonalAccessToken(): String = PAT_PREFIX + randomToken(24)

    /** 8-character Crockford-base32 invite code, e.g. "K7QX-2M9P". */
    fun newInviteCode(): String {
        val alphabet = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"
        val raw = CharArray(8) { alphabet[random.nextInt(alphabet.length)] }
        return String(raw).let { "${it.substring(0, 4)}-${it.substring(4)}" }
    }

    fun hmacSha256Hex(secret: String, payload: ByteArray): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secret.toByteArray(StandardCharsets.UTF_8), "HmacSHA256"))
        return hex(mac.doFinal(payload))
    }

    /** Parses an HTTP Authorization header. Returns (username, secret) for Basic, or a Bearer token. */
    fun parseAuthorization(header: String?): AuthHeader? {
        if (header.isNullOrBlank()) return null
        return when {
            header.startsWith("Basic ", ignoreCase = true) -> {
                try {
                    val decoded = String(Base64.getDecoder().decode(header.substring(6).trim()), StandardCharsets.UTF_8)
                    val colon = decoded.indexOf(':')
                    if (colon <= 0) null else AuthHeader.Basic(decoded.substring(0, colon), decoded.substring(colon + 1))
                } catch (_: IllegalArgumentException) {
                    null
                }
            }
            header.startsWith("Bearer ", ignoreCase = true) ->
                AuthHeader.Bearer(header.substring(7).trim())
            else -> null
        }
    }

    sealed interface AuthHeader {
        data class Basic(val username: String, val secret: String) : AuthHeader
        data class Bearer(val token: String) : AuthHeader
    }
}
