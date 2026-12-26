package com.pocketgit.host.auth

import com.pocketgit.host.data.*
import com.pocketgit.host.util.Security
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Locale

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
    private val collaborators: CollaboratorDao,
    private val orgMembers: OrgMemberDao,
    private val teamMembers: TeamMemberDao,
    private val teamRepos: TeamRepoDao,
) {
    companion object {
        const val SESSION_TTL_MS = 30L * 24 * 60 * 60 * 1000 // 30 days
        const val INVITE_TTL_MS = 7L * 24 * 60 * 60 * 1000 // 7 days
        const val SESSION_COOKIE = "pocketgit_session"
        private val USERNAME = Regex("^[A-Za-z0-9._-]{1,32}$")

        // A PAT's lastUsedAt is written at most this often; git makes several requests per push.
        private const val LAST_USED_WRITE_INTERVAL_MS = 60_000L
    }

    // Registration is check-then-insert. One registration at a time keeps
    // an invite code single-use and a username unique when requests race.
    private val registration = Mutex()

    suspend fun hasAnyUser(): Boolean = users.count() > 0

    suspend fun createAdmin(username: String, password: String): UserEntity = registration.withLock {
        require(username.matches(USERNAME)) { "Username must be 1-32 letters, digits, '.', '_' or '-'" }
        require(password.length >= 8) { "Password must be at least 8 characters" }
        check(!hasAnyUser()) { "An admin account already exists" }
        createUser(username, password, UserRole.ADMIN)
    }

    suspend fun registerWithInvite(code: String, username: String, password: String): UserEntity = registration.withLock {
        require(username.matches(USERNAME)) { "Username must be 1-32 letters, digits, '.', '_' or '-'" }
        require(password.length >= 8) { "Password must be at least 8 characters" }
        // Codes are generated in upper case; accept what people type.
        val invite = invites.byHash(Security.hashSecret(code.trim().uppercase(Locale.ROOT)))
            ?: throw IllegalArgumentException("Invalid invite code")
        if (invite.usedBy != null) throw IllegalArgumentException("Invite code already used")
        if (invite.expiresAt < System.currentTimeMillis()) throw IllegalArgumentException("Invite code expired")
        check(users.byUsername(username) == null) { "Username already taken" }
        val user = createUser(username, password, UserRole.USER)
        invites.update(invite.copy(usedBy = user.id))
        user
    }

    private suspend fun createUser(username: String, password: String, role: UserRole): UserEntity {
        val salt = Security.randomSalt()
        val user = UserEntity(
            username = username,
            passwordHash = Security.hex(Security.hashPassword(password, salt)),
            passwordSalt = Security.hex(salt),
            role = role,
        )
        val id = users.insert(user)
        return user.copy(id = id)
    }

    suspend fun verifyPassword(user: UserEntity, password: String): Boolean {
        val salt = Security.hexToBytes(user.passwordSalt)?.takeIf { it.isNotEmpty() } ?: return false
        val expected = Security.hexToBytes(user.passwordHash)?.takeIf { it.isNotEmpty() } ?: return false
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

    /** Drops expired sessions (each login adds one, so they would otherwise pile up). */
    suspend fun pruneSessions() = sessions.prune(System.currentTimeMillis())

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
    suspend fun authenticateGit(auth: Security.AuthHeader?): UserEntity? = when (auth) {
        // Tokens first: they are one hash lookup, while a password check
        // costs a PBKDF2 run. Git clients that use a PAT skip it entirely.
        is Security.AuthHeader.Basic -> userForToken(auth.secret) ?: authenticate(auth.username, auth.secret)
        is Security.AuthHeader.Bearer -> userForToken(auth.token)
        null -> null
    }

    private suspend fun userForToken(secret: String): UserEntity? {
        if (secret.isEmpty()) return null
        val pat = tokens.byHash(Security.hashSecret(secret)) ?: return null
        if (!pat.prefix.startsWith(Security.PAT_PREFIX)) return null
        val user = users.byId(pat.userId)?.takeIf { it.enabled } ?: return null
        val now = System.currentTimeMillis()
        val lastUsed = pat.lastUsedAt
        if (lastUsed == null || now - lastUsed >= LAST_USED_WRITE_INTERVAL_MS) {
            tokens.update(pat.copy(lastUsedAt = now))
        }
        return user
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

    /**
     * This user's access to every repository, read with three queries. Use
     * it when a request checks more than one repo (lists, search, activity).
     */
    inner class AccessIndex internal constructor(
        private val admin: Boolean,
        private val userId: Long,
        private val direct: Map<Long, CollaboratorRole>,
        private val team: Map<Long, CollaboratorRole>,
        private val ownedOrgs: Set<Long>,
    ) {
        fun access(repo: RepoEntity): CollaboratorRole? =
            effectiveAccess(admin, repo, userId, direct[repo.id], team[repo.id], repo.ownerOrgId in ownedOrgs)

        fun canView(repo: RepoEntity): Boolean =
            repo.visibility == Visibility.PUBLIC || access(repo) != null
    }

    suspend fun accessIndex(user: UserEntity?): AccessIndex {
        if (user == null) return AccessIndex(false, -1L, emptyMap(), emptyMap(), emptySet())
        if (user.role == UserRole.ADMIN) return AccessIndex(true, user.id, emptyMap(), emptyMap(), emptySet())
        val teamIds = teamMembers.byUser(user.id).mapTo(HashSet()) { it.teamId }
        val team = if (teamIds.isEmpty()) emptyMap() else teamIds.flatMap { teamRepos.byTeam(it) }
            .groupBy({ it.repoId }) { it.access }
            .mapValues { (_, roles) -> roles.maxBy { it.ordinal } }
        return AccessIndex(
            admin = false,
            userId = user.id,
            direct = collaborators.byUser(user.id).associate { it.repoId to it.role },
            team = team,
            ownedOrgs = orgMembers.byUser(user.id).filter { it.role == OrgRole.OWNER }.mapTo(HashSet()) { it.orgId },
        )
    }

    /**
     * Effective access to a repo: null (no access), READ, WRITE, or ADMIN.
     * Global admins get ADMIN everywhere. User-owned repos: owner -> ADMIN,
     * otherwise direct collaborators. Org-owned repos: org owners -> ADMIN,
     * otherwise the highest team access; direct collaborators still apply.
     */
    suspend fun repoAccess(user: UserEntity?, repo: RepoEntity): CollaboratorRole? {
        if (user == null) return null
        return accessIndex(user).access(repo)
    }

    private fun effectiveAccess(
        admin: Boolean, repo: RepoEntity, userId: Long,
        direct: CollaboratorRole?, team: CollaboratorRole?, ownsOrg: Boolean,
    ): CollaboratorRole? {
        if (admin) return CollaboratorRole.ADMIN
        if (repo.ownerOrgId != null) return if (ownsOrg) CollaboratorRole.ADMIN else maxRole(direct, team)
        if (repo.ownerId == userId) return CollaboratorRole.ADMIN
        return direct
    }

    private fun maxRole(a: CollaboratorRole?, b: CollaboratorRole?): CollaboratorRole? =
        listOfNotNull(a, b).maxByOrNull { it.ordinal }

    suspend fun canView(user: UserEntity?, repo: RepoEntity): Boolean = accessIndex(user).canView(repo)

    suspend fun canWrite(user: UserEntity?, repo: RepoEntity): Boolean {
        val access = repoAccess(user, repo) ?: return false
        return access == CollaboratorRole.WRITE || access == CollaboratorRole.ADMIN
    }

    suspend fun isOwnerOrAdmin(user: UserEntity?, repo: RepoEntity): Boolean =
        repoAccess(user, repo) == CollaboratorRole.ADMIN

    suspend fun canManageRepo(user: UserEntity?, repo: RepoEntity): Boolean =
        repoAccess(user, repo) == CollaboratorRole.ADMIN
}
