package com.pocketgit.host.auth

import com.pocketgit.host.data.*
import com.pocketgit.host.util.Security

/**
 * Accounts, sessions, PATs, invite codes, SSH keys, and repo permissions.
 * Passwords: PBKDF2. Sessions/PATs/invites: stored as SHA-256 hashes.
 */
class AuthService(
    private val users: UserDao,
    private val invites: InviteDao,
    private val sessions: SessionDao,
    private val tokens: TokenDao,
    private val sshKeys: SshKeyDao,
    private val repos: RepoDao,
    private val collaborators: CollaboratorDao,
    private val orgMembers: OrgMemberDao,
    private val teamMembers: TeamMemberDao,
    private val teamRepos: TeamRepoDao,
) {
    companion object {
        const val SESSION_TTL_MS = 30L * 24 * 60 * 60 * 1000 // 30 days
        const val INVITE_TTL_MS = 7L * 24 * 60 * 60 * 1000 // 7 days
        const val SESSION_COOKIE = "pocketgit_session"
    }

    suspend fun hasAnyUser(): Boolean = users.count() > 0

    suspend fun createAdmin(username: String, password: String): UserEntity {
        require(username.matches(Regex("^[A-Za-z0-9._-]{1,32}$"))) { "Username must be 1-32 letters, digits, '.', '_' or '-'" }
        require(password.length >= 8) { "Password must be at least 8 characters" }
        check(!hasAnyUser()) { "An admin account already exists" }
        return createUser(username, password, UserRole.ADMIN)
    }

    suspend fun registerWithInvite(code: String, username: String, password: String): UserEntity {
        require(username.matches(Regex("^[A-Za-z0-9._-]{1,32}$"))) { "Username must be 1-32 letters, digits, '.', '_' or '-'" }
        require(password.length >= 8) { "Password must be at least 8 characters" }
        val invite = invites.byHash(Security.hashSecret(code.trim()))
            ?: throw IllegalArgumentException("Invalid invite code")
        if (invite.usedBy != null) throw IllegalArgumentException("Invite code already used")
        if (invite.expiresAt < System.currentTimeMillis()) throw IllegalArgumentException("Invite code expired")
        check(users.byUsername(username) == null) { "Username already taken" }
        val user = createUser(username, password, UserRole.USER)
        invites.update(invite.copy(usedBy = user.id))
        return user
    }

    private suspend fun createUser(username: String, password: String, role: UserRole): UserEntity {
        val salt = Security.randomSalt()
        val user = UserEntity(
            username = username,
            passwordHash = Security.hex(salt.let { Security.hashPassword(password, it) }),
            passwordSalt = Security.hex(salt),
            role = role,
        )
        val id = users.insert(user)
        return user.copy(id = id)
    }

    suspend fun verifyPassword(user: UserEntity, password: String): Boolean {
        val salt = user.passwordSalt.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val expected = user.passwordHash.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        return Security.verifyPassword(password, salt, expected)
    }

    suspend fun authenticate(username: String, password: String): UserEntity? {
        val user = users.byUsername(username) ?: return null
        if (!user.enabled) return null
        return if (verifyPassword(user, password)) user else null
    }

    /** Creates a session, returns the raw token (sent as cookie, stored hashed). */
    suspend fun createSession(userId: Long): String {
        val token = Security.randomToken(32)
        sessions.insert(
            SessionEntity(
                tokenHash = Security.hashSecret(token),
                userId = userId,
                expiresAt = System.currentTimeMillis() + SESSION_TTL_MS,
            )
        )
        return token
    }

    suspend fun userForSessionToken(token: String?): UserEntity? {
        if (token.isNullOrBlank()) return null
        val session = sessions.byHash(Security.hashSecret(token)) ?: return null
        if (session.expiresAt < System.currentTimeMillis()) {
            sessions.delete(session.tokenHash)
            return null
        }
        return users.byId(session.userId)?.takeIf { it.enabled }
    }

    suspend fun destroySession(token: String?) {
        if (!token.isNullOrBlank()) sessions.delete(Security.hashSecret(token))
    }

    /** Auth for git HTTP: Basic password, Basic PAT-as-password, or Bearer PAT. */
    suspend fun authenticateGit(auth: Security.AuthHeader?): UserEntity? {
        return when (auth) {
            is Security.AuthHeader.Basic -> {
                val byPassword = authenticate(auth.username, auth.secret)
                if (byPassword != null) return byPassword
                val pat = tokens.byHash(Security.hashSecret(auth.secret)) ?: return null
                if (!pat.prefix.startsWith(Security.PAT_PREFIX)) return null
                users.byId(pat.userId)?.takeIf { it.enabled }?.also { tokens.update(pat.copy(lastUsedAt = System.currentTimeMillis())) }
            }
            is Security.AuthHeader.Bearer -> {
                val pat = tokens.byHash(Security.hashSecret(auth.token)) ?: return null
                if (!pat.prefix.startsWith(Security.PAT_PREFIX)) return null
                users.byId(pat.userId)?.takeIf { it.enabled }?.also { tokens.update(pat.copy(lastUsedAt = System.currentTimeMillis())) }
            }
            null -> null
        }
    }

    suspend fun createPersonalAccessToken(userId: Long, name: String): Pair<Long, String> {
        val raw = Security.newPersonalAccessToken()
        val id = tokens.insert(
            PersonalAccessTokenEntity(
                userId = userId, name = name,
                tokenHash = Security.hashSecret(raw),
                prefix = raw.take(8),
            )
        )
        return id to raw
    }

    suspend fun listTokens(userId: Long): List<PersonalAccessTokenEntity> = tokens.byUser(userId)

    suspend fun revokeToken(userId: Long, id: Long) = tokens.delete(id, userId)

    suspend fun createInvite(adminId: Long): Pair<Long, String> {
        val code = Security.newInviteCode()
        val id = invites.insert(
            InviteEntity(
                codeHash = Security.hashSecret(code),
                createdBy = adminId,
                expiresAt = System.currentTimeMillis() + INVITE_TTL_MS,
            )
        )
        return id to code
    }

    suspend fun addSshKey(userId: Long, title: String, publicKey: String): SshKeyEntity {
        val key = publicKey.trim()
        require(key.startsWith("ssh-") || key.startsWith("ecdsa-") || key.startsWith("sk-")) {
            "Public key must be an OpenSSH-format key (ssh-rsa, ssh-ed25519, ecdsa-*, sk-*)"
        }
        val fingerprint = sshFingerprint(key)
        val id = sshKeys.insert(SshKeyEntity(userId = userId, title = title, publicKey = key, fingerprint = fingerprint))
        return SshKeyEntity(id = id, userId = userId, title = title, publicKey = key, fingerprint = fingerprint)
    }

    fun sshFingerprint(publicKey: String): String =
        com.pocketgit.host.util.SshFingerprints.fromOpenSshKey(publicKey)

    /** True when the SSH public key (OpenSSH format) belongs to the user. */
    suspend fun userOwnsSshKey(userId: Long, publicKey: String): Boolean =
        sshKeys.byUser(userId).any { it.publicKey.trim() == publicKey.trim() }

    // ---- Permissions ----

    /** The caller's org role, or null if not a member. */
    suspend fun orgRole(orgId: Long, userId: Long): OrgRole? = orgMembers.find(orgId, userId)?.role

    /** Highest access granted to the user via teams linked to this repo, or null. */
    suspend fun teamAccessFor(userId: Long, repoId: Long): CollaboratorRole? {
        val teamIds = teamMembers.byUser(userId).mapTo(HashSet()) { it.teamId }
        if (teamIds.isEmpty()) return null
        val best = teamRepos.byRepo(repoId)
            .filter { it.teamId in teamIds }
            .maxByOrNull { CollaboratorRole.valueOf(it.access.name).ordinal }
        return best?.access
    }

    /**
     * Effective access to a repo: null (no access), READ, WRITE, or ADMIN.
     * Global admins get ADMIN everywhere. User-owned repos: owner -> ADMIN,
     * otherwise direct collaborators. Org-owned repos: org owners -> ADMIN,
     * otherwise the highest team access; direct collaborators still apply.
     */
    suspend fun repoAccess(user: UserEntity?, repo: RepoEntity): CollaboratorRole? {
        if (user == null) return null
        if (user.role == UserRole.ADMIN) return CollaboratorRole.ADMIN
        val direct = collaborators.find(repo.id, user.id)?.role
        val orgId = repo.ownerOrgId
        if (orgId != null) {
            if (orgRole(orgId, user.id) == OrgRole.OWNER) return CollaboratorRole.ADMIN
            val team = teamAccessFor(user.id, repo.id)
            return maxRole(direct, team)
        }
        if (user.id == repo.ownerId) return CollaboratorRole.ADMIN
        return direct
    }

    private fun maxRole(a: CollaboratorRole?, b: CollaboratorRole?): CollaboratorRole? =
        listOfNotNull(a, b).maxByOrNull { it.ordinal }

    suspend fun canView(user: UserEntity?, repo: RepoEntity): Boolean {
        if (repo.visibility == Visibility.PUBLIC) return true
        return repoAccess(user, repo) != null
    }

    suspend fun canWrite(user: UserEntity?, repo: RepoEntity): Boolean {
        val access = repoAccess(user, repo) ?: return false
        return access == CollaboratorRole.WRITE || access == CollaboratorRole.ADMIN
    }

    suspend fun isOwnerOrAdmin(user: UserEntity?, repo: RepoEntity): Boolean =
        repoAccess(user, repo) == CollaboratorRole.ADMIN

    suspend fun canManageRepo(user: UserEntity?, repo: RepoEntity): Boolean =
        repoAccess(user, repo) == CollaboratorRole.ADMIN
}
