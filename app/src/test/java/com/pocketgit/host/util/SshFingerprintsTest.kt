package com.pocketgit.host.util

import org.junit.Assert.*
import org.junit.Test
import java.security.KeyPairGenerator
import java.util.Base64

class SshFingerprintsTest {

    @Test fun `matches ssh-keygen fingerprint for ed25519`() {
        // Generated with ssh-keygen; `ssh-keygen -lf` reports SHA256:e6rCnFX...
        val pub = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIP25WBgE1voSJ7j39IA9n5cVS24N9iq4TLQ+H1ZAua4X cty@Mac.lan"
        assertEquals("SHA256:e6rCnFXxcMzRGLUUrSozE0MXt6vHrsgxFkGlHE7fJfg", SshFingerprints.fromOpenSshKey(pub))
    }

    @Test fun `java key and openssh line agree for ed25519`() {
        val keyPair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
        val blob = SshFingerprints.toSshBlob(keyPair.public)
        val line = "ssh-ed25519 " + Base64.getEncoder().encodeToString(blob) + " test"
        assertEquals(SshFingerprints.fromJavaPublicKey(keyPair.public), SshFingerprints.fromOpenSshKey(line))
    }

    @Test fun `java key and openssh line agree for rsa`() {
        val keyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val blob = SshFingerprints.toSshBlob(keyPair.public)
        val line = "ssh-rsa " + Base64.getEncoder().encodeToString(blob) + " test"
        assertEquals(SshFingerprints.fromJavaPublicKey(keyPair.public), SshFingerprints.fromOpenSshKey(line))
    }

    @Test fun `java key and openssh line agree for ec p-256`() {
        val keyPair = KeyPairGenerator.getInstance("EC").apply {
            initialize(java.security.spec.ECGenParameterSpec("secp256r1"))
        }.generateKeyPair()
        val blob = SshFingerprints.toSshBlob(keyPair.public)
        val line = "ecdsa-sha2-nistp256 " + Base64.getEncoder().encodeToString(blob) + " test"
        assertEquals(SshFingerprints.fromJavaPublicKey(keyPair.public), SshFingerprints.fromOpenSshKey(line))
    }

    @Test fun `malformed keys are rejected`() {
        assertThrows(IllegalArgumentException::class.java) { SshFingerprints.fromOpenSshKey("not-a-key") }
        assertThrows(IllegalArgumentException::class.java) { SshFingerprints.fromOpenSshKey("ssh-ed25519 !!!") }
    }
}
