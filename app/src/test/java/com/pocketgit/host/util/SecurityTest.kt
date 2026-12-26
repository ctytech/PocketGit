package com.pocketgit.host.util

import org.junit.Assert.*
import org.junit.Test
import java.util.Base64

class SecurityTest {

    @Test fun `password hash verifies and rejects wrong password`() {
        val salt = Security.randomSalt()
        val hash = Security.hashPassword("correct horse battery staple", salt)
        assertTrue(Security.verifyPassword("correct horse battery staple", salt, hash))
        assertFalse(Security.verifyPassword("wrong", salt, hash))
    }

    @Test fun `different salts give different hashes`() {
        assertNotEquals(
            Security.hashPassword("pw", Security.randomSalt()),
            Security.hashPassword("pw", Security.randomSalt()),
        )
    }

    @Test fun `tokens are unique and url-safe`() {
        val a = Security.randomToken()
        val b = Security.randomToken()
        assertNotEquals(a, b)
        assertTrue(a.matches(Regex("[A-Za-z0-9_-]+")))
    }

    @Test fun `invite codes have expected shape`() {
        val code = Security.newInviteCode()
        assertEquals(9, code.length)
        assertTrue(code[4] == '-')
    }

    @Test fun `hmac is deterministic and secret-dependent`() {
        assertEquals(
            Security.hmacSha256Hex("secret", "payload".toByteArray()),
            Security.hmacSha256Hex("secret", "payload".toByteArray()),
        )
        assertNotEquals(
            Security.hmacSha256Hex("secret", "payload".toByteArray()),
            Security.hmacSha256Hex("other", "payload".toByteArray()),
        )
    }

    @Test fun `parse basic and bearer authorization`() {
        val basic = "Basic " + Base64.getEncoder().encodeToString("alice:p@ss".toByteArray())
        assertEquals(Security.AuthHeader.Basic("alice", "p@ss"), Security.parseAuthorization(basic))
        assertEquals(Security.AuthHeader.Bearer("pgp_abc"), Security.parseAuthorization("Bearer pgp_abc"))
        assertNull(Security.parseAuthorization(null))
        assertNull(Security.parseAuthorization("Digest xyz"))
    }

    @Test fun `pat has prefix and hash differs from raw`() {
        val pat = Security.newPersonalAccessToken()
        assertTrue(pat.startsWith(Security.PAT_PREFIX))
        assertNotEquals(pat, Security.hashSecret(pat))
        assertEquals(Security.hashSecret(pat), Security.hashSecret(pat))
    }

    @Test fun `hex round-trips and rejects malformed input`() {
        val bytes = byteArrayOf(0x00, 0x0f, 0x7f, 0x80.toByte(), 0xff.toByte(), 0x10)
        assertEquals("000f7f80ff10", Security.hex(bytes))
        assertArrayEquals(bytes, Security.hexToBytes("000f7f80ff10"))
        assertArrayEquals(bytes, Security.hexToBytes("000F7F80FF10"))
        assertArrayEquals(byteArrayOf(), Security.hexToBytes(""))
        assertNull(Security.hexToBytes("abc"))
        assertNull(Security.hexToBytes("zz"))
        assertNull(Security.hexToBytes("0 1"))
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", Security.sha256Hex(""))
        // Fixed seed check against a known digest.
        assertEquals("2c26b46b68ffc68ff99b453c1d30413413422d706483bfa0f98a5e886266e7ae", Security.sha256Hex("foo"))
    }

    @Test fun `authorization header edge cases`() {
        assertNull(Security.parseAuthorization(""))
        assertNull(Security.parseAuthorization("Basic not*base64"))
        assertNull(Security.parseAuthorization("Basic " + Base64.getEncoder().encodeToString("nocolon".toByteArray())))
        // A password may contain colons; only the first one separates.
        assertEquals(Security.AuthHeader.Basic("alice", "a:b:c"), Security.parseAuthorization("Basic " + Base64.getEncoder().encodeToString("alice:a:b:c".toByteArray())))
        assertEquals(Security.AuthHeader.Bearer("tok"), Security.parseAuthorization("bearer tok"))
    }

    @Test fun `repo names are validated`() {
        assertTrue(com.pocketgit.host.git.GitService.isValidName("my-repo_1.2"))
        assertFalse(com.pocketgit.host.git.GitService.isValidName("../evil"))
        assertFalse(com.pocketgit.host.git.GitService.isValidName(".hidden"))
        assertFalse(com.pocketgit.host.git.GitService.isValidName("has space"))
        assertFalse(com.pocketgit.host.git.GitService.isValidName(""))
    }
}
