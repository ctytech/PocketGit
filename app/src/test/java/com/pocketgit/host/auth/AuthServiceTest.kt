package com.pocketgit.host.auth

import com.pocketgit.host.data.*
import com.pocketgit.host.util.Security
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class AuthServiceTest {
    private suspend fun FakeAuth.user(name: String, role: UserRole = UserRole.USER): UserEntity =
        users.insert(UserEntity(username = name, passwordHash = "", passwordSalt = "", role = role)).let { users.byId(it)!! }

    @Test fun `an invite code admits exactly one registration even when requests race`(): Unit = runBlocking {
        val f = FakeAuth()
        val admin = f.service.createAdmin("admin", "password123")
        val code = f.service.createInvite(admin.id).second
        val attempts = (1..8).map { n ->
            async(Dispatchers.Default) { runCatching { f.service.registerWithInvite(code, "user$n", "password123") }.isSuccess }
        }.awaitAll()
        assertEquals(1, attempts.count { it })
        assertEquals(2, f.users.count())
        assertThrows(IllegalArgumentException::class.java) { runBlocking { f.service.registerWithInvite(code, "later", "password123") } }
    }

    @Test fun `a username is registered once even when requests race`(): Unit = runBlocking {
        val f = FakeAuth()
        val admin = f.service.createAdmin("admin", "password123")
        val codes = (1..6).map { f.service.createInvite(admin.id).second }
        val attempts = codes.map { code ->
            async(Dispatchers.Default) { runCatching { f.service.registerWithInvite(code, "same-name", "password123") }.isSuccess }
        }.awaitAll()
        assertEquals(1, attempts.count { it })
        assertEquals(2, f.users.count())
    }

    @Test fun `only one admin is created when setup is submitted twice`(): Unit = runBlocking {
        val f = FakeAuth()
        val attempts = (1..4).map { n -> async(Dispatchers.Default) { runCatching { f.service.createAdmin("admin$n", "password123") }.isSuccess } }.awaitAll()
        assertEquals(1, attempts.count { it })
        assertEquals(1, f.users.count())
    }

    @Test fun `invite codes are accepted in either case but must be unused and unexpired`(): Unit = runBlocking {
        val f = FakeAuth()
        val admin = f.service.createAdmin("admin", "password123")
        val code = f.service.createInvite(admin.id).second
        val user = f.service.registerWithInvite("  " + code.lowercase() + " ", "alice", "password123")
        assertEquals(UserRole.USER, user.role)
        assertEquals(user.id, f.invites.all().single().usedBy)
        val short = f.service.createInvite(admin.id).second
        assertThrows(IllegalArgumentException::class.java) { runBlocking { f.service.registerWithInvite(short, "bob", "short") } }
        val expired = f.service.createInvite(admin.id)
        f.invites.update(f.invites.all().first { it.id == expired.first }.copy(expiresAt = System.currentTimeMillis() - 1))
        assertThrows(IllegalArgumentException::class.java) { runBlocking { f.service.registerWithInvite(expired.second, "carol", "password123") } }
        assertThrows(IllegalArgumentException::class.java) { runBlocking { f.service.registerWithInvite("ZZZZ-ZZZZ", "dan", "password123") } }
        assertEquals(2, f.users.count())
    }

    @Test fun `passwords verify and a damaged hash row denies instead of crashing`(): Unit = runBlocking {
        val f = FakeAuth()
        val admin = f.service.createAdmin("admin", "correct horse battery staple")
        assertEquals("admin", f.service.authenticate("ADMIN", "correct horse battery staple")?.username)
        assertNull(f.service.authenticate("admin", "wrong"))
        val damaged = admin.copy(passwordHash = "not-hex", passwordSalt = "abc")
        assertFalse(f.service.verifyPassword(damaged, "correct horse battery staple"))
        val odd = admin.copy(passwordHash = admin.passwordHash.dropLast(1))
        assertFalse(f.service.verifyPassword(odd, "correct horse battery staple"))
        assertNull(f.service.authenticate("admin.copy(enabled = false)".let { admin.copy(enabled = false) }.username.let { _ ->
            f.users.update(admin.copy(enabled = false)); "wrong-user" }, "x"))
    }

    @Test fun `git auth accepts a PAT as the Basic password and as Bearer`(): Unit = runBlocking {
        val f = FakeAuth()
        val alice = f.user("alice")
        val (id, raw) = f.service.createPersonalAccessToken(alice.id, "laptop")
        assertEquals("alice", f.service.authenticateGit(Security.AuthHeader.Basic("alice", raw))?.username)
        assertEquals("alice", f.service.authenticateGit(Security.AuthHeader.Basic("git", raw))?.username)
        assertEquals("alice", f.service.authenticateGit(Security.AuthHeader.Bearer(raw))?.username)
        assertNull(f.service.authenticateGit(Security.AuthHeader.Bearer("pgp_nope")))
        assertNull(f.service.authenticateGit(Security.AuthHeader.Bearer(alice.passwordHash)))
        assertNull(f.service.authenticateGit(Security.AuthHeader.Basic("alice", "not-a-pat")))
        assertNull(f.service.authenticateGit(null))
        // lastUsedAt is recorded, but not rewritten on every request.
        assertEquals(1, f.tokens.updates.size)
        repeat(5) { f.service.authenticateGit(Security.AuthHeader.Bearer(raw)) }
        assertEquals(1, f.tokens.updates.size)
        f.users.update(alice.copy(enabled = false))
        assertNull(f.service.authenticateGit(Security.AuthHeader.Bearer(raw)))
        f.users.update(alice)
        f.service.revokeToken(alice.id, id)
        assertNull(f.service.authenticateGit(Security.AuthHeader.Bearer(raw)))
    }

    @Test fun `sessions expire and are pruned`(): Unit = runBlocking {
        val f = FakeAuth()
        val alice = f.user("alice")
        val token = f.service.createSession(alice.id)
        assertEquals("alice", f.service.userForSessionToken(token)?.username)
        assertNull(f.service.userForSessionToken(null))
        assertNull(f.service.userForSessionToken("bogus"))
        val old = f.service.createSession(alice.id)
        val row = f.sessions.byHash(Security.hashSecret(old))!!
        f.sessions.updateExpired(row.copy(expiresAt = System.currentTimeMillis() - 1))
        assertNull(f.service.userForSessionToken(old))
        assertNull(f.sessions.byHash(Security.hashSecret(old)))
        val stale = f.service.createSession(alice.id)
        f.sessions.updateExpired(f.sessions.byHash(Security.hashSecret(stale))!!.copy(expiresAt = 1))
        f.service.pruneSessions()
        assertEquals("alice", f.service.userForSessionToken(token)?.username)
        assertNull(f.sessions.byHash(Security.hashSecret(stale)))
        f.service.destroySession(token)
        assertNull(f.service.userForSessionToken(token))
    }

    @Test fun `access index matches per-repo checks for every role combination`(): Unit = runBlocking {
        val f = FakeAuth()
        val owner = f.user("owner")
        val member = f.user("member")
        val outsider = f.user("outsider")
        val admin = f.user("root", UserRole.ADMIN)
        val own = RepoEntity(id = 1, ownerId = owner.id, name = "own", visibility = Visibility.PRIVATE)
        val shared = RepoEntity(id = 2, ownerId = owner.id, name = "shared", visibility = Visibility.PRIVATE)
        val orgRepo = RepoEntity(id = 3, ownerId = 0, ownerOrgId = 7, name = "org", visibility = Visibility.PRIVATE)
        val orgOther = RepoEntity(id = 4, ownerId = 0, ownerOrgId = 8, name = "org-other", visibility = Visibility.PRIVATE)
        val secret = RepoEntity(id = 5, ownerId = owner.id, name = "secret", visibility = Visibility.PRIVATE)
        val public = RepoEntity(id = 6, ownerId = owner.id, name = "public", visibility = Visibility.PUBLIC)
        f.collaborators.upsert(CollaboratorEntity(2, member.id, CollaboratorRole.WRITE))
        f.teamRepos.upsert(TeamRepoEntity(10, 3, CollaboratorRole.READ))
        f.teamMembers.insert(TeamMemberEntity(10, member.id))
        f.orgMembers.upsert(OrgMemberEntity(7, outsider.id, OrgRole.OWNER))
        f.orgMembers.upsert(OrgMemberEntity(7, member.id, OrgRole.MEMBER))
        f.orgMembers.upsert(OrgMemberEntity(8, member.id, OrgRole.OWNER))

        val repos = listOf(own, shared, orgRepo, orgOther, secret, public)
        val users = listOf(owner, member, outsider, admin, null)
        for (user in users) {
            val index = f.service.accessIndex(user)
            for (repo in repos) {
                assertEquals("${user?.username} on ${repo.name}", f.service.repoAccess(user, repo), index.access(repo))
                assertEquals("view ${user?.username} on ${repo.name}", f.service.canView(user, repo), index.canView(repo))
            }
        }
        assertEquals(CollaboratorRole.ADMIN, f.service.repoAccess(owner, own))
        assertEquals(CollaboratorRole.WRITE, f.service.repoAccess(member, shared))
        assertEquals(CollaboratorRole.READ, f.service.repoAccess(member, orgRepo))
        assertEquals(CollaboratorRole.ADMIN, f.service.repoAccess(member, orgOther))
        assertEquals(CollaboratorRole.ADMIN, f.service.repoAccess(outsider, orgRepo))
        assertNull(f.service.repoAccess(outsider, secret))
        assertNull(f.service.repoAccess(member, secret))
        assertFalse(f.service.canWrite(member, orgRepo))
        assertTrue(f.service.canWrite(member, shared))
        assertTrue(f.service.canView(outsider, public))
        assertNull(f.service.repoAccess(outsider, public))
        assertEquals(CollaboratorRole.ADMIN, f.service.repoAccess(admin, secret))
        assertNull(f.service.repoAccess(null, own))
    }
}
