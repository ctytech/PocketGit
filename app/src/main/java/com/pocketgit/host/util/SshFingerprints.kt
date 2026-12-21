package com.pocketgit.host.util

import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.security.MessageDigest
import java.security.spec.ECPoint
import java.security.PublicKey
import java.security.interfaces.ECPublicKey
import java.security.interfaces.RSAPublicKey
import java.util.Base64

/**
 * SSH public-key fingerprints in the standard "SHA256:<base64>" form,
 * computed without sshd's KeyUtils (whose digest factory references
 * javax.management, which does not exist on Android).
 *
 * Registration stores fingerprints derived from the OpenSSH wire blob.
 * SSH login receives a java.security.PublicKey; it is converted back to
 * the SSH wire blob (RSA / EC / Ed25519) and fingerprinted identically.
 */
object SshFingerprints {

    // EdECPublicKey / EdECPoint are API 33 classes. sshd on Android 10-12
    // normally hands us its i2p EdDSA key instead, but keep the JDK/API 33
    // Ed25519 branch available through reflection so loading this class does
    // not require the newer interfaces on older Android releases.
    private val edEcPublicKeyClass: Class<*>? by lazy {
        runCatching { Class.forName("java.security.interfaces.EdECPublicKey") }.getOrNull()
    }
    private val edEcPointClass: Class<*>? by lazy {
        runCatching { Class.forName("java.security.spec.EdECPoint") }.getOrNull()
    }

    fun fromOpenSshKey(publicKey: String): String {
        val parts = publicKey.trim().split(Regex("\\s+"))
        require(parts.size >= 2) { "Malformed public key" }
        val blob = try {
            Base64.getDecoder().decode(parts[1])
        } catch (_: IllegalArgumentException) {
            throw IllegalArgumentException("Malformed public key")
        }
        return fingerprintOfBlob(blob)
    }

    fun fromJavaPublicKey(key: PublicKey): String = fingerprintOfBlob(toSshBlob(key))

    fun fingerprintOfBlob(blob: ByteArray): String =
        "SHA256:" + Base64.getEncoder().withoutPadding()
            .encodeToString(MessageDigest.getInstance("SHA-256").digest(blob))

    fun toSshBlob(key: PublicKey): ByteArray {
        val out = ByteArrayOutputStream()
        when (key) {
            is RSAPublicKey -> {
                writeString(out, "ssh-rsa")
                writeMpInt(out, key.publicExponent)
                writeMpInt(out, key.modulus)
            }
            is ECPublicKey -> {
                // EllipticCurve has no name; identify by field size.
                val curveName = when (key.params.curve?.field?.fieldSize) {
                    256 -> "nistp256"
                    384 -> "nistp384"
                    521 -> "nistp521"
                    else -> throw IllegalArgumentException("Unsupported EC curve field size: ${key.params.curve?.field?.fieldSize}")
                }
                writeString(out, "ecdsa-sha2-$curveName")
                writeString(out, curveName)
                writeString(out, uncompressedPoint(key.w, when (curveName) {
                    "nistp256" -> 32
                    "nistp384" -> 48
                    else -> 66
                }))
            }
            else -> {
                if (edEcPublicKeyClass?.isInstance(key) == true) {
                    val point = edEcPublicKeyClass!!.getMethod("getPoint").invoke(key)
                        ?: throw IllegalArgumentException("Ed25519 key has no point")
                    writeString(out, "ssh-ed25519")
                    writeString(out, encodeEdPoint(point))
                } else if (key.javaClass.name == "net.i2p.crypto.eddsa.EdDSAPublicKey") {
                    // sshd decodes ssh-ed25519 keys into i2p's EdDSAPublicKey.
                    // Its X.509 encoding ends with 0x00 || 32 raw key bytes.
                    writeString(out, "ssh-ed25519")
                    val encoded = key.encoded
                    writeString(out, encoded.copyOfRange(encoded.size - 32, encoded.size))
                } else {
                    throw IllegalArgumentException("Unsupported SSH key type: ${key.algorithm}")
                }
            }
        }
        return out.toByteArray()
    }

    private fun writeString(out: ByteArrayOutputStream, value: String) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        writeInt(out, bytes.size)
        out.write(bytes)
    }

    private fun writeString(out: ByteArrayOutputStream, bytes: ByteArray) {
        writeInt(out, bytes.size)
        out.write(bytes)
    }

    private fun writeInt(out: ByteArrayOutputStream, value: Int) {
        out.write((value ushr 24) and 0xff)
        out.write((value ushr 16) and 0xff)
        out.write((value ushr 8) and 0xff)
        out.write(value and 0xff)
    }

    /** SSH mpint: minimal two's-complement big-endian, 0x00-prefixed if the top bit is set. */
    private fun writeMpInt(out: ByteArrayOutputStream, value: BigInteger) {
        var bytes = value.toByteArray()
        while (bytes.size > 1 && bytes[0] == 0.toByte() && bytes[1].toInt() and 0x80 == 0) {
            bytes = bytes.copyOfRange(1, bytes.size)
        }
        writeString(out, bytes)
    }

    private fun uncompressedPoint(point: ECPoint, fieldSize: Int): ByteArray {
        val result = ByteArray(1 + fieldSize * 2)
        result[0] = 0x04
        writeCoordinate(result, 1, point.getAffineX(), fieldSize)
        writeCoordinate(result, 1 + fieldSize, point.getAffineY(), fieldSize)
        return result
    }

    /** Compressed Edwards point: little-endian Y with the top bit encoding X oddness. */
    private fun encodeEdPoint(point: Any): ByteArray {
        val pointClass = edEcPointClass
            ?: throw IllegalArgumentException("Unsupported Ed25519 point")
        val yValue = pointClass.getMethod("getY").invoke(point) as BigInteger
        val xOdd = pointClass.getMethod("isXOdd").invoke(point) as Boolean
        val fieldSize = when (yValue.bitLength()) {
            in 0..256 -> 32
            in 257..384 -> 48
            else -> 66
        }
        val bytes = ByteArray(fieldSize)
        var y = yValue
        for (i in 0 until fieldSize) {
            bytes[i] = (y.and(BigInteger.valueOf(0xff))).toByte()
            y = y.shiftRight(8)
        }
        if (xOdd) bytes[fieldSize - 1] = (bytes[fieldSize - 1].toInt() or 0x80).toByte()
        return bytes
    }

    private fun writeCoordinate(target: ByteArray, offset: Int, value: BigInteger, fieldSize: Int) {
        var bytes = value.toByteArray()
        // Strip a sign-padding zero if present.
        if (bytes.size > fieldSize && bytes[0] == 0.toByte()) bytes = bytes.copyOfRange(1, bytes.size)
        require(bytes.size <= fieldSize) { "Coordinate too large for curve" }
        System.arraycopy(bytes, 0, target, offset + (fieldSize - bytes.size), bytes.size)
    }
}
