package com.pocketgit.host.auth

import com.pocketgit.host.data.*
import kotlinx.coroutines.yield

/**
 * In-memory stand-ins for the DAOs AuthService uses. Every call yields so
 * coroutines interleave, which is what makes the race tests meaningful.
 */
internal class Rows<K, T>(private val key: (T) -> K) {
    private val lock = Any()
    private val rows = LinkedHashMap<K, T>()
    var nextId = 1L

    fun all(): List<T> = synchronized(lock) { rows.values.toList() }
    fun get(k: K): T? = synchronized(lock) { rows[k] }
    fun put(item: T): T = synchronized(lock) { rows[key(item)] = item; item }
    fun putFresh(item: T, setId: (T, Long) -> T): T = synchronized(lock) { val t = setId(item, nextId++); rows[key(t)] = t; t }
    fun remove(k: K) { synchronized(lock) { rows.remove(k) } }
    fun removeWhere(pred: (T) -> Boolean): Int = synchronized(lock) { val before = rows.size; rows.values.removeAll(pred); before - rows.size }
    fun count(): Int = synchronized(lock) { rows.size }
}

internal class FakeUserDao : UserDao {
    private val rows = Rows<Long, UserEntity> { it.id }
    override suspend fun byId(id: Long): UserEntity? { yield(); return rows.get(id) }
    override suspend fun byUsername(username: String): UserEntity? { yield(); return rows.all().firstOrNull { it.username.equals(username, ignoreCase = true) } }
    override suspend fun all(): List<UserEntity> { yield(); return rows.all().sortedBy { it.username } }
    override suspend fun count(): Int { yield(); return rows.count() }
    override suspend fun insert(user: UserEntity): Long { yield(); return rows.putFresh(user) { u, id -> u.copy(id = id) }.id }
    override suspend fun update(user: UserEntity) { yield(); rows.put(user) }
}

internal class FakeInviteDao : InviteDao {
    private val rows = Rows<Long, InviteEntity> { it.id }
    override suspend fun insert(invite: InviteEntity): Long { yield(); return rows.putFresh(invite) { i, id -> i.copy(id = id) }.id }
    override suspend fun byHash(hash: String): InviteEntity? { yield(); return rows.all().firstOrNull { it.codeHash == hash } }
    override suspend fun all(): List<InviteEntity> { yield(); return rows.all().sortedByDescending { it.createdAt } }
    override suspend fun delete(id: Long) { yield(); rows.remove(id) }
    override suspend fun update(invite: InviteEntity) { yield(); rows.put(invite) }
}

internal class FakeSessionDao : SessionDao {
    private val rows = Rows<String, SessionEntity> { it.tokenHash }
    override suspend fun insert(session: SessionEntity) { yield(); rows.put(session) }
    override suspend fun byHash(hash: String): SessionEntity? { yield(); return rows.get(hash) }
    override suspend fun delete(hash: String) { yield(); rows.remove(hash) }
    override suspend fun prune(now: Long) { yield(); rows.removeWhere { it.expiresAt < now } }
    suspend fun updateExpired(session: SessionEntity) { rows.put(session) }
}

internal class FakeTokenDao : TokenDao {
    val updates = mutableListOf<PersonalAccessTokenEntity>()
    private val rows = Rows<Long, PersonalAccessTokenEntity> { it.id }
    override suspend fun insert(token: PersonalAccessTokenEntity): Long { yield(); return rows.putFresh(token) { t, id -> t.copy(id = id) }.id }
    override suspend fun byHash(hash: String): PersonalAccessTokenEntity? { yield(); return rows.all().firstOrNull { it.tokenHash == hash } }
    override suspend fun byUser(userId: Long): List<PersonalAccessTokenEntity> { yield(); return rows.all().filter { it.userId == userId }.sortedByDescending { it.createdAt } }
    override suspend fun delete(id: Long, userId: Long) { yield(); if (rows.get(id)?.userId == userId) rows.remove(id) }
    override suspend fun update(token: PersonalAccessTokenEntity) { yield(); updates += token; rows.put(token) }
}

internal class FakeSshKeyDao : SshKeyDao {
    private val rows = Rows<Long, SshKeyEntity> { it.id }
    override suspend fun insert(key: SshKeyEntity): Long { yield(); return rows.putFresh(key) { k, id -> k.copy(id = id) }.id }
    override suspend fun byUser(userId: Long): List<SshKeyEntity> { yield(); return rows.all().filter { it.userId == userId }.sortedByDescending { it.createdAt } }
    override suspend fun delete(id: Long, userId: Long) { yield(); if (rows.get(id)?.userId == userId) rows.remove(id) }
}

internal class FakeCollaboratorDao : CollaboratorDao {
    val table = Rows<Pair<Long, Long>, CollaboratorEntity> { it.repoId to it.userId }
    override suspend fun byRepo(repoId: Long): List<CollaboratorEntity> { yield(); return table.all().filter { it.repoId == repoId } }
    override suspend fun find(repoId: Long, userId: Long): CollaboratorEntity? { yield(); return table.get(repoId to userId) }
    override suspend fun upsert(c: CollaboratorEntity) { yield(); table.put(c) }
    override suspend fun delete(repoId: Long, userId: Long) { yield(); table.remove(repoId to userId) }
    override suspend fun deleteAll(repoId: Long) { yield(); table.removeWhere { it.repoId == repoId } }
    override suspend fun byRepoAll(): List<CollaboratorEntity> { yield(); return table.all() }
    override suspend fun byUser(userId: Long): List<CollaboratorEntity> { yield(); return table.all().filter { it.userId == userId } }
    override suspend fun deleteAllRepos() { yield(); table.removeWhere { true } }
}

internal class FakeOrgMemberDao : OrgMemberDao {
    val table = Rows<Pair<Long, Long>, OrgMemberEntity> { it.orgId to it.userId }
    override suspend fun upsert(m: OrgMemberEntity) { yield(); table.put(m) }
    override suspend fun byOrg(orgId: Long): List<OrgMemberEntity> { yield(); return table.all().filter { it.orgId == orgId }.sortedBy { it.userId } }
    override suspend fun find(orgId: Long, userId: Long): OrgMemberEntity? { yield(); return table.get(orgId to userId) }
    override suspend fun byUser(userId: Long): List<OrgMemberEntity> { yield(); return table.all().filter { it.userId == userId }.sortedBy { it.orgId } }
    override suspend fun delete(orgId: Long, userId: Long) { yield(); table.remove(orgId to userId) }
    override suspend fun deleteAll(orgId: Long) { yield(); table.removeWhere { it.orgId == orgId } }
    override suspend fun ownerCount(orgId: Long): Int { yield(); return table.all().count { it.orgId == orgId && it.role == OrgRole.OWNER } }
    override suspend fun deleteAllForUser(userId: Long) { yield(); table.removeWhere { it.userId == userId } }
}

internal class FakeTeamMemberDao : TeamMemberDao {
    val table = Rows<Pair<Long, Long>, TeamMemberEntity> { it.teamId to it.userId }
    override suspend fun insert(m: TeamMemberEntity) { yield(); table.put(m) }
    override suspend fun byTeam(teamId: Long): List<TeamMemberEntity> { yield(); return table.all().filter { it.teamId == teamId }.sortedBy { it.userId } }
    override suspend fun byUser(userId: Long): List<TeamMemberEntity> { yield(); return table.all().filter { it.userId == userId } }
    override suspend fun delete(teamId: Long, userId: Long) { yield(); table.remove(teamId to userId) }
    override suspend fun deleteAll(teamId: Long) { yield(); table.removeWhere { it.teamId == teamId } }
}

internal class FakeTeamRepoDao : TeamRepoDao {
    val table = Rows<Pair<Long, Long>, TeamRepoEntity> { it.teamId to it.repoId }
    override suspend fun upsert(link: TeamRepoEntity) { yield(); table.put(link) }
    override suspend fun byTeam(teamId: Long): List<TeamRepoEntity> { yield(); return table.all().filter { it.teamId == teamId }.sortedBy { it.repoId } }
    override suspend fun byRepo(repoId: Long): List<TeamRepoEntity> { yield(); return table.all().filter { it.repoId == repoId } }
    override suspend fun delete(teamId: Long, repoId: Long) { yield(); table.remove(teamId to repoId) }
    override suspend fun deleteAll(teamId: Long) { yield(); table.removeWhere { it.teamId == teamId } }
    override suspend fun deleteAllForRepo(repoId: Long) { yield(); table.removeWhere { it.repoId == repoId } }
}

/** An AuthService wired to fresh fakes, for tests and for HTTP-level tests that need real permissions. */
internal class FakeAuth {
    val users = FakeUserDao()
    val invites = FakeInviteDao()
    val sessions = FakeSessionDao()
    val tokens = FakeTokenDao()
    val sshKeys = FakeSshKeyDao()
    val collaborators = FakeCollaboratorDao()
    val orgMembers = FakeOrgMemberDao()
    val teamMembers = FakeTeamMemberDao()
    val teamRepos = FakeTeamRepoDao()
    val service = AuthService(users, invites, sessions, tokens, sshKeys, collaborators, orgMembers, teamMembers, teamRepos)
}
