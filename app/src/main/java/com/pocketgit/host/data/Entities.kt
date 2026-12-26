package com.pocketgit.host.data

import androidx.room.Entity
import androidx.room.PrimaryKey
import kotlinx.serialization.Serializable

@Serializable
enum class UserRole { ADMIN, USER }
@Serializable
enum class Visibility { PUBLIC, PRIVATE }
@Serializable
enum class ServerRole { PRIMARY, REPLICA }
@Serializable
enum class IssueState { OPEN, CLOSED }
@Serializable
enum class PullRequestState { OPEN, MERGED, CLOSED }
@Serializable
enum class CollaboratorRole { READ, WRITE, ADMIN }
@Serializable
enum class OrgRole { OWNER, MEMBER }

@Serializable
@Entity(tableName = "users")
data class UserEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val username: String,
    val passwordHash: String, // hex
    val passwordSalt: String, // hex
    val role: UserRole = UserRole.USER,
    val enabled: Boolean = true,
    val createdAt: Long = System.currentTimeMillis(),
)

@Serializable
@Entity(tableName = "invites")
data class InviteEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val codeHash: String,
    val createdBy: Long,
    val createdAt: Long = System.currentTimeMillis(),
    val expiresAt: Long,
    val usedBy: Long? = null,
)

@Serializable
@Entity(tableName = "sessions")
data class SessionEntity(
    @PrimaryKey val tokenHash: String,
    val userId: Long,
    val createdAt: Long = System.currentTimeMillis(),
    val expiresAt: Long,
)

@Serializable
@Entity(tableName = "personal_access_tokens")
data class PersonalAccessTokenEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val userId: Long,
    val name: String,
    val tokenHash: String,
    val prefix: String,
    val createdAt: Long = System.currentTimeMillis(),
    val lastUsedAt: Long? = null,
)

@Serializable
@Entity(tableName = "ssh_keys")
data class SshKeyEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val userId: Long,
    val title: String,
    val publicKey: String,
    val fingerprint: String,
    val createdAt: Long = System.currentTimeMillis(),
)

@Serializable
@Entity(tableName = "repos")
data class RepoEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val ownerId: Long,
    val name: String,
    val description: String = "",
    val visibility: Visibility = Visibility.PUBLIC,
    val defaultBranch: String = "main",
    // Org-owned repos: ownerId is 0 and ownerOrgId names the owning org.
    val ownerOrgId: Long? = null,
    // Forks: forkOfId is the immediate parent repo; forkNetworkId is the
    // root repo of the fork network (null for non-forks).
    val forkOfId: Long? = null,
    val forkNetworkId: Long? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
)

@Serializable
@Entity(tableName = "collaborators", primaryKeys = ["repoId", "userId"])
data class CollaboratorEntity(
    val repoId: Long,
    val userId: Long,
    val role: CollaboratorRole,
)

@Serializable
@Entity(tableName = "issues")
data class IssueEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val repoId: Long,
    val number: Int,
    val authorId: Long,
    val title: String,
    val body: String = "",
    val state: IssueState = IssueState.OPEN,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
)

@Serializable
@Entity(tableName = "issue_comments")
data class IssueCommentEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val issueId: Long,
    val authorId: Long,
    val body: String,
    val createdAt: Long = System.currentTimeMillis(),
)

@Serializable
@Entity(tableName = "labels", primaryKeys = ["repoId", "name"])
data class LabelEntity(
    val repoId: Long,
    val name: String,
    val color: String = "#2563eb",
)

@Serializable
@Entity(tableName = "issue_labels", primaryKeys = ["issueId", "labelName"])
data class IssueLabelEntity(
    val issueId: Long,
    val labelName: String,
)

@Serializable
@Entity(tableName = "pull_requests")
data class PullRequestEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val repoId: Long,
    val number: Int,
    val authorId: Long,
    val title: String,
    val body: String = "",
    val headBranch: String,
    val baseBranch: String,
    // Cross-repo PRs: headRepoId is the fork whose branch is merged into
    // this (base) repo. Null means the head branch lives in this repo.
    val headRepoId: Long? = null,
    val state: PullRequestState = PullRequestState.OPEN,
    val mergedSha: String? = null,
    val mergedBy: Long? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
)

@Serializable
@Entity(tableName = "pr_comments")
data class PrCommentEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val pullRequestId: Long,
    val authorId: Long,
    val body: String,
    val createdAt: Long = System.currentTimeMillis(),
)

@Serializable
@Entity(tableName = "releases")
data class ReleaseEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val repoId: Long,
    val authorId: Long,
    val tag: String,
    val name: String,
    val body: String = "",
    val createdAt: Long = System.currentTimeMillis(),
)

@Serializable
@Entity(tableName = "release_assets")
data class ReleaseAssetEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val releaseId: Long,
    val filename: String,
    val sizeBytes: Long,
    val storagePath: String, // relative to StorageManager.assetsRoot
    val createdAt: Long = System.currentTimeMillis(),
)

@Serializable
@Entity(tableName = "webhooks")
data class WebhookEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val repoId: Long,
    val url: String,
    val secret: String = "",
    val events: String = "push", // comma-separated
    val enabled: Boolean = true,
    val createdAt: Long = System.currentTimeMillis(),
)

@Serializable
@Entity(tableName = "webhook_deliveries")
data class WebhookDeliveryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val webhookId: Long,
    val event: String,
    val payload: String,
    val responseCode: Int? = null,
    val success: Boolean = false,
    // Why the receiver could not be reached; null when there was a response.
    val error: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
)

/** Metadata for Git LFS objects; the bytes live under StorageManager.lfsRoot. */
@Serializable
@Entity(tableName = "lfs_objects", primaryKeys = ["repoId", "oid"])
data class LfsObjectEntity(
    val repoId: Long,
    val oid: String,
    val size: Long,
    val createdAt: Long = System.currentTimeMillis(),
)

@Serializable
@Entity(tableName = "backup_peers")
data class BackupPeerEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val label: String,
    val url: String,
    val tokenHash: String,
    // Raw per-device token is device-local only (backup_peers is never part
    // of the snapshot). It is needed to send an authenticated sync request
    // to that replica. Deleting the row revokes this device immediately.
    val token: String = "",
    val pairedAt: Long = System.currentTimeMillis(),
    val lastSyncAt: Long? = null,
    val lastSyncOk: Boolean? = null,
)

@Serializable
@Entity(tableName = "orgs")
data class OrgEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val description: String = "",
    val createdAt: Long = System.currentTimeMillis(),
)

@Serializable
@Entity(tableName = "org_members", primaryKeys = ["orgId", "userId"])
data class OrgMemberEntity(
    val orgId: Long,
    val userId: Long,
    val role: OrgRole = OrgRole.MEMBER,
)

@Serializable
@Entity(tableName = "teams")
data class TeamEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val orgId: Long,
    val name: String,
    val description: String = "",
    val createdAt: Long = System.currentTimeMillis(),
)

@Serializable
@Entity(tableName = "team_members", primaryKeys = ["teamId", "userId"])
data class TeamMemberEntity(
    val teamId: Long,
    val userId: Long,
)

@Serializable
@Entity(tableName = "team_repos", primaryKeys = ["teamId", "repoId"])
data class TeamRepoEntity(
    val teamId: Long,
    val repoId: Long,
    val access: CollaboratorRole,
)

@Serializable
@Entity(tableName = "stars", primaryKeys = ["userId", "repoId"])
data class StarEntity(
    val userId: Long,
    val repoId: Long,
    val createdAt: Long = System.currentTimeMillis(),
)

@Serializable
@Entity(tableName = "watches", primaryKeys = ["userId", "repoId"])
data class WatchEntity(
    val userId: Long,
    val repoId: Long,
    val createdAt: Long = System.currentTimeMillis(),
)

@Serializable
@Entity(tableName = "activities")
data class ActivityEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val repoId: Long,
    val actorId: Long,
    val kind: String, // PUSH, ISSUE_OPENED, ISSUE_COMMENTED, PR_OPENED, PR_MERGED, PR_COMMENTED, RELEASE_CREATED, FORKED
    val summary: String,
    val createdAt: Long = System.currentTimeMillis(),
)

@Serializable
@Entity(tableName = "settings")
data class SettingEntity(
    @PrimaryKey val key: String,
    val value: String,
)
