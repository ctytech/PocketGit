package com.pocketgit.host.data

import kotlinx.serialization.Serializable

@Serializable data class HealthDto(
    val ok: Boolean, val version: String, val serverName: String = "PocketGit",
    val role: String = "PRIMARY", val httpPort: Int = 8080, val sshPort: Int = 2222,
    val httpsEnabled: Boolean = false,
    // SHA256:<base64> of the SSH host key, so a first connection can be checked; null when it cannot be read.
    val sshHostKeyFingerprint: String? = null,
)
@Serializable data class UserDto(val id: Long, val username: String, val role: String, val enabled: Boolean, val createdAt: Long)
@Serializable data class ErrorDto(val error: String)
@Serializable data class LoginRequest(val username: String, val password: String)
@Serializable data class RegisterRequest(val inviteCode: String, val username: String, val password: String)
@Serializable data class RepoDto(
    val id: Long, val ownerId: Long, val ownerUsername: String, val name: String,
    val description: String, val visibility: String, val defaultBranch: String,
    val ownerOrgId: Long? = null, val forkOfId: Long? = null, val forkNetworkId: Long? = null,
    val forkParent: String? = null, // "owner/repo" of the immediate parent fork source
    val starCount: Int = 0, val starred: Boolean = false, val watching: Boolean = false,
    val createdAt: Long, val updatedAt: Long,
)
@Serializable data class CreateRepoRequest(val name: String, val description: String = "", val visibility: String = "public", val initializeReadme: Boolean = true)
@Serializable data class UpdateRepoRequest(val description: String? = null, val visibility: String? = null)
@Serializable data class FileEntryDto(val name: String, val path: String, val isDirectory: Boolean, val size: Long, val sha: String)
@Serializable data class BlobDto(val path: String, val contentBase64: String, val size: Long)
@Serializable data class CommitDto(
    val sha: String, val shortSha: String, val message: String, val shortMessage: String,
    val authorName: String, val authorEmail: String, val authorTime: Long, val parentShas: List<String>,
)
/** [truncated]: the patch was cut at the server's size limit, so the UI says so instead of showing a partial diff silently. */
@Serializable data class DiffFileDto(
    val path: String, val oldPath: String?, val newPath: String?, val changeType: String, val patch: String,
    val truncated: Boolean = false,
)
@Serializable data class DiffRequest(val from: String, val to: String)
@Serializable data class BranchDto(val name: String, val sha: String)
@Serializable data class TagDto(val name: String, val sha: String)
@Serializable data class CreateTagRequest(val name: String, val ref: String)
@Serializable data class CollaboratorDto(val userId: Long, val username: String, val role: String)
@Serializable data class UpsertCollaboratorRequest(val role: String)

@Serializable data class IssueDto(
    val id: Long, val repoId: Long, val number: Int, val authorId: Long, val authorUsername: String,
    val title: String, val body: String, val state: String, val createdAt: Long, val updatedAt: Long,
)
@Serializable data class CreateIssueRequest(val title: String, val body: String = "")
@Serializable data class UpdateIssueRequest(val title: String? = null, val body: String? = null, val state: String? = null)
@Serializable data class CommentDto(val id: Long, val authorId: Long, val authorUsername: String, val body: String, val createdAt: Long)
@Serializable data class CreateCommentRequest(val body: String)
@Serializable data class LabelDto(val name: String, val color: String)
@Serializable data class SetIssueLabelsRequest(val labels: List<String>)
@Serializable data class CreateLabelRequest(val name: String, val color: String = "#2563eb")

@Serializable data class PullRequestDto(
    val id: Long, val repoId: Long, val number: Int, val authorId: Long, val authorUsername: String,
    val title: String, val body: String, val headBranch: String, val baseBranch: String,
    val headRepoId: Long? = null, val headOwner: String? = null, val headRepo: String? = null,
    val state: String, val mergedSha: String? = null, val createdAt: Long, val updatedAt: Long,
)
@Serializable data class CreatePullRequestRequest(
    val title: String, val body: String = "", val headBranch: String, val baseBranch: String,
    val headOwner: String? = null, val headRepo: String? = null,
)
@Serializable data class UpdatePullRequestRequest(val title: String? = null, val body: String? = null, val state: String? = null)
@Serializable data class MergeResultDto(val merged: Boolean, val sha: String)

@Serializable data class ReleaseDto(
    val id: Long, val repoId: Long, val tag: String, val name: String, val body: String, val createdAt: Long,
)
@Serializable data class CreateReleaseRequest(val tag: String, val name: String, val body: String = "")
@Serializable data class ReleaseAssetDto(val id: Long, val filename: String, val sizeBytes: Long, val createdAt: Long)
@Serializable data class ReleaseDetailDto(val release: ReleaseDto, val assets: List<ReleaseAssetDto>)
@Serializable data class LfsObjectDto(val oid: String, val size: Long, val createdAt: Long)
@Serializable data class LfsStatusDto(
    val objects: List<LfsObjectDto>, val totalBytes: Long, val limitBytes: Long,
)

@Serializable data class TokenDto(val id: Long, val name: String, val prefix: String, val createdAt: Long, val lastUsedAt: Long? = null)
@Serializable data class CreateTokenRequest(val name: String)
@Serializable data class CreatedTokenDto(val id: Long, val token: String)
@Serializable data class SshKeyDto(val id: Long, val title: String, val publicKey: String, val fingerprint: String, val createdAt: Long)
@Serializable data class CreateSshKeyRequest(val title: String, val publicKey: String)

@Serializable data class InviteDto(val id: Long, val createdBy: Long, val createdAt: Long, val expiresAt: Long, val usedBy: Long? = null)
@Serializable data class CreatedInviteDto(val id: Long, val code: String, val expiresAt: Long)

@Serializable data class SearchResultDto(
    val type: String, // repos | code | commits
    val repos: List<RepoDto> = emptyList(),
    val codeHits: List<CodeHitDto> = emptyList(),
    val commits: List<CommitDto> = emptyList(),
)
@Serializable data class CodeHitDto(val repo: String, val path: String, val sha: String, val snippet: String)

@Serializable data class WebhookDto(val id: Long, val repoId: Long, val url: String, val events: String, val enabled: Boolean, val createdAt: Long)
@Serializable data class CreateWebhookRequest(val url: String, val events: List<String> = listOf("push"), val secret: String = "")
/** One delivery attempt. [responseCode] is null and [error] set when the receiver could not be reached at all. */
@Serializable data class WebhookDeliveryDto(
    val id: Long, val event: String, val success: Boolean, val responseCode: Int?, val error: String?,
    val payloadBytes: Int, val createdAt: Long,
)

@Serializable data class ServerStatusDto(
    val running: Boolean, val httpPort: Int, val httpsEnabled: Boolean, val sshPort: Int,
    val serverRole: String, val syncIntervalMinutes: Int, val storagePath: String,
    val version: String, val localUrl: String,
    val storage: StorageStatsDto? = null,
    val sshHostKeyFingerprint: String? = null,
)
@Serializable data class StorageStatsDto(
    val repoCount: Int, val gitBytes: Long, val lfsCount: Int, val lfsBytes: Long,
    val assetsBytes: Long, val freeBytes: Long,
)
@Serializable data class UpdateServerRequest(
    val httpPort: Int? = null, val httpsEnabled: Boolean? = null,
    val sshPort: Int? = null, val syncIntervalMinutes: Int? = null,
)
/** [pin] is the SHA-256 of the primary's HTTPS public key, which a replica pins; null over HTTP. */
@Serializable data class PairingDto(val url: String, val token: String, val pin: String? = null)
@Serializable data class PeerDto(val id: Long, val label: String, val url: String, val pairedAt: Long, val lastSyncAt: Long? = null, val lastSyncOk: Boolean? = null)
/** [id] rises with every entry, so a list of them has stable unique keys. */
@Serializable data class LogEntryDto(val time: Long, val level: String, val message: String, val id: Long = 0)

@Serializable data class OrgDto(
    val id: Long, val name: String, val description: String, val createdAt: Long,
    val role: String? = null, // caller's org role: OWNER | MEMBER | null
)
@Serializable data class CreateOrgRequest(val name: String, val description: String = "")
@Serializable data class OrgMemberDto(val userId: Long, val username: String, val role: String)
@Serializable data class UpsertOrgMemberRequest(val role: String = "MEMBER")
@Serializable data class TeamDto(
    val id: Long, val orgId: Long, val name: String, val description: String, val createdAt: Long,
)
@Serializable data class CreateTeamRequest(val name: String, val description: String = "")
@Serializable data class TeamMemberDto(val userId: Long, val username: String)
@Serializable data class TeamRepoDto(val repoId: Long, val owner: String, val name: String, val access: String)
@Serializable data class UpsertTeamRepoRequest(val access: String)
@Serializable data class StarStatusDto(val starred: Boolean, val count: Int)
@Serializable data class WatchStatusDto(val watching: Boolean)
@Serializable data class ActivityDto(
    val id: Long, val repoId: Long, val repo: String, val actorUsername: String,
    val kind: String, val summary: String, val createdAt: Long,
)
@Serializable data class ForkResultDto(val fork: RepoDto)
