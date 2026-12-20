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

    @Test fun `repo names are validated`() {
        assertTrue(com.pocketgit.host.git.GitService.isValidName("my-repo_1.2"))
        assertFalse(com.pocketgit.host.git.GitService.isValidName("../evil"))
        assertFalse(com.pocketgit.host.git.GitService.isValidName(".hidden"))
        assertFalse(com.pocketgit.host.git.GitService.isValidName("has space"))
        assertFalse(com.pocketgit.host.git.GitService.isValidName(""))
    }
}
