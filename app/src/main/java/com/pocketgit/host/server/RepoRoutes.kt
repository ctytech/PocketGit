package com.pocketgit.host.server

import androidx.room.withTransaction
import com.pocketgit.host.data.*
import com.pocketgit.host.git.ArchiveTooLargeException
import com.pocketgit.host.git.BlobTooLargeException
import com.pocketgit.host.git.CommitInfo
import com.pocketgit.host.git.DiffFile
import com.pocketgit.host.git.GitException
import com.pocketgit.host.git.GitService
import com.pocketgit.host.util.PayloadTooLargeException
import com.pocketgit.host.util.safeChild
import com.pocketgit.host.util.spoolToTemp
import io.ktor.http.*
import io.ktor.http.content.*
import io.ktor.server.application.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import io.ktor.utils.io.jvm.javaio.toInputStream
import org.eclipse.jgit.lib.Repository
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.Base64
import kotlin.coroutines.cancellation.CancellationException

// One archive uploaded through the web UI, before GitService's expansion cap applies.
private const val MAX_UPLOAD_BYTES = 256L * 1024 * 1024
// One release asset.
private const val MAX_ASSET_BYTES = 512L * 1024 * 1024
private const val MAX_COMMIT_LIST = 500
private const val MAX_TITLE_CHARS = 512
private const val MAX_TEXT_CHARS = 64 * 1024
private const val MAX_SEARCH_HITS = 100
// Delivery attempts listed for one webhook by default, and at most.
private const val DEFAULT_DELIVERIES = 20
private const val MAX_DELIVERIES = 50

/** The visibility a request names, or null when the name is unknown. */
internal fun parseVisibility(raw: String?): Visibility? = when (raw?.trim()?.lowercase()) {
    "public" -> Visibility.PUBLIC
    "private" -> Visibility.PRIVATE
    else -> null
}

/**
 * A release tag has to be a valid git tag and addressable as one path
 * segment. A leading dash is legal to JGit but a hazard on git command lines.
 */
internal fun isValidReleaseTag(tag: String): Boolean =
    tag.isNotBlank() && '/' !in tag && !tag.startsWith('-') && Repository.isValidRefName("refs/tags/$tag")

/** A webhook target: an http(s) URL with a host. */
internal fun isHttpUrl(url: String): Boolean = runCatching {
    val uri = java.net.URI(url.trim())
    uri.scheme?.lowercase() in setOf("http", "https") && !uri.host.isNullOrBlank()
}.getOrDefault(false)

private fun UserEntity.gitEmail() = "$username@pocketgit.local"

private fun commitDto(it: CommitInfo) =
    CommitDto(it.sha, it.shortSha, it.message, it.shortMessage, it.authorName, it.authorEmail, it.authorTime, it.parentShas)

private fun diffDto(it: DiffFile) = DiffFileDto(it.path, it.oldPath, it.newPath, it.changeType, it.patch, it.truncated)

/**
 * The first file part of a multipart body, spooled to a temporary file
 * instead of the heap. Returns the file and the client's file name; the
 * caller deletes the file.
 */
private suspend fun spoolFirstFile(multipart: MultiPartData, prefix: String, suffix: String, maxBytes: Long): Pair<File, String>? {
    var spooled: File? = null
    var name = ""
    try {
        multipart.forEachPart { part ->
            if (part is PartData.FileItem) {
                // Never trust the multipart filename: keep only the last path component.
                name = File((part.originalFileName ?: "upload.bin").replace('\\', '/')).name.trim().ifBlank { "upload.bin" }
                spooled?.delete()
                spooled = null
                spooled = part.provider().toInputStream().use { spoolToTemp(it, prefix, suffix, maxBytes) }
            }
            part.dispose()
        }
    } catch (e: Throwable) {
        spooled?.delete()
        throw e
    }
    return spooled?.let { it to name }
}

fun Route.repoRoutes(s: ServerServices) {
    suspend fun ApplicationCall.repoOr404(owner: String, repo: String): Pair<RepoEntity, String> =
        s.requireRepo(owner, repo)

    suspend fun ApplicationCall.fail(status: HttpStatusCode, message: String) {
        respond(status, ErrorDto(message))
    }

    route("/api/v1/repos") {
        get {
            val user = call.resolveUser(s)
            // One permission read for the whole list, not three queries per repository.
            val access = s.auth.accessIndex(user)
            var visible = s.db.repos().all().filter { access.canView(it) }
            val ownerFilter = call.request.queryParameters["owner"]
            if (ownerFilter != null) {
                val org = s.db.orgs().byName(ownerFilter)
                visible = if (org != null) visible.filter { it.ownerOrgId == org.id }
                else {
                    val ownerUser = s.db.users().byUsername(ownerFilter)
                        ?: return@get call.respond(emptyList<RepoDto>())
                    visible.filter { it.ownerOrgId == null && it.ownerId == ownerUser.id }
                }
            }
            call.respond(s.repoDtos(visible, user))
        }

        post {
            val user = call.requireUser(s)
            call.requirePrimary(s)
            val body = call.receive<CreateRepoRequest>()
            if (!GitService.isValidName(body.name)) {
                return@post call.fail(HttpStatusCode.BadRequest, "Invalid repository name")
            }
            // Refused rather than widened to public.
            val visibility = parseVisibility(body.visibility)
                ?: return@post call.fail(HttpStatusCode.BadRequest, "Visibility must be public or private")
            if (s.db.repos().byOwnerAndName(user.id, body.name) != null) {
                return@post call.fail(HttpStatusCode.Conflict, "Repository ${body.name} already exists")
            }
            try {
                s.git.createBare(user.username, body.name, body.initializeReadme, user.username, user.gitEmail())
            } catch (e: GitException) {
                return@post call.fail(HttpStatusCode.Conflict, e.message ?: "Could not create repository")
            }
            val repo = RepoEntity(
                ownerId = user.id, name = body.name, description = body.description, visibility = visibility,
            )
            val id = try {
                s.db.repos().insert(repo)
            } catch (e: Exception) {
                // No row will point at this directory; the name must stay usable.
                runCatching { s.git.delete(user.username, body.name) }
                throw e
            }
            call.respond(HttpStatusCode.Created, s.repoDtos(listOf(repo.copy(id = id)), user).single())
        }

        route("/{owner}/{repo}") {
            // The repository of the request's path, with its owner's canonical name.
            suspend fun ApplicationCall.repo(): Pair<RepoEntity, String> =
                repoOr404(parameters["owner"].orEmpty(), parameters["repo"].orEmpty())

            fun ApplicationCall.number(): Int = parameters["number"]?.toIntOrNull() ?: -1

            suspend fun ApplicationCall.issue(repoId: Long): IssueEntity? = s.db.issues().byNumber(repoId, number())

            suspend fun ApplicationCall.pull(repoId: Long): PullRequestEntity? = s.db.pullRequests().byNumber(repoId, number())

            get {
                val (repo, owner) = call.repo()
                val user = call.requireViewRepo(s, repo)
                call.respond(s.repoDto(repo, owner, user))
            }
            // ---- Forks ----
            post("/fork") {
                val (repo, owner) = call.repo()
                val user = call.requireUser(s)
                call.requirePrimary(s)
                if (!s.auth.canView(user, repo)) {
                    return@post call.fail(HttpStatusCode.Forbidden, "Access denied")
                }
                val existing = s.db.repos().forksOf(repo.id).firstOrNull {
                    it.ownerOrgId == null && it.ownerId == user.id
                }
                if (existing != null) {
                    call.respond(ForkResultDto(s.repoDto(existing, user.username, user))); return@post
                }
                val networkId = repo.forkNetworkId ?: repo.id
                // A repository of that name may already exist unrecorded (an interrupted fork).
                if (s.db.repos().byOwnerAndName(user.id, repo.name) != null) {
                    return@post call.fail(HttpStatusCode.Conflict, "Repository ${repo.name} already exists")
                }
                try {
                    s.git.forkRepo(owner, repo.name, user.username, repo.name)
                } catch (e: GitException) {
                    return@post call.fail(HttpStatusCode.Conflict, e.message ?: "Fork failed")
                }
                val fork = RepoEntity(
                    ownerId = user.id, name = repo.name, description = repo.description,
                    visibility = repo.visibility, defaultBranch = repo.defaultBranch,
                    forkOfId = repo.id, forkNetworkId = networkId,
                )
                val id = try {
                    s.db.repos().insert(fork)
                } catch (e: Exception) {
                    runCatching { s.git.delete(user.username, repo.name) }
                    throw e
                }
                s.recordActivity(repo.id, user.id, "FORKED", "${user.username} forked ${owner}/${repo.name}")
                call.respond(HttpStatusCode.Created, ForkResultDto(s.repoDtos(listOf(fork.copy(id = id)), user).single()))
            }
            post("/sync") {
                val (repo, owner) = call.repo()
                val user = call.requireWriteRepo(s, repo)
                val parentId = repo.forkOfId ?: return@post call.fail(HttpStatusCode.BadRequest, "Not a fork")
                val parent = s.db.repos().byId(parentId) ?: return@post call.fail(HttpStatusCode.NotFound, "Upstream not found")
                val parentOwner = s.ownerNameFor(parent) ?: return@post call.fail(HttpStatusCode.NotFound, "Upstream owner not found")
                val updated = try {
                    s.git.syncFork(owner, repo.name, parentOwner, parent.name)
                } catch (e: GitException) {
                    return@post call.fail(HttpStatusCode.BadRequest, e.message ?: "Sync failed")
                }
                s.repoChanged(user, repo, owner, "synced ${updated.size} branch(es) from ${parentOwner}/${parent.name}")
                call.respond(mapOf("syncedBranches" to updated))
            }

            // ---- Stars / watches ----
            get("/star") {
                val (repo, _) = call.repo()
                val user = call.requireViewRepo(s, repo)
                call.respond(StarStatusDto(user != null && s.db.stars().isStarred(user.id, repo.id), s.db.stars().countForRepo(repo.id)))
            }
            post("/star") {
                val (repo, _) = call.repo()
                val user = call.requireUser(s)
                call.requirePrimary(s)
                call.requireViewRepo(s, repo)
                s.db.stars().insert(StarEntity(user.id, repo.id))
                call.respond(StarStatusDto(true, s.db.stars().countForRepo(repo.id)))
            }
            delete("/star") {
                val (repo, _) = call.repo()
                val user = call.requireUser(s)
                call.requirePrimary(s)
                s.db.stars().delete(user.id, repo.id)
                call.respond(StarStatusDto(false, s.db.stars().countForRepo(repo.id)))
            }
            get("/watch") {
                val (repo, _) = call.repo()
                val user = call.requireViewRepo(s, repo)
                call.respond(WatchStatusDto(user != null && s.db.watches().isWatching(user.id, repo.id)))
            }
            post("/watch") {
                val (repo, _) = call.repo()
                val user = call.requireUser(s)
                call.requirePrimary(s)
                call.requireViewRepo(s, repo)
                s.db.watches().insert(WatchEntity(user.id, repo.id))
                call.respond(WatchStatusDto(true))
            }
            delete("/watch") {
                val (repo, _) = call.repo()
                val user = call.requireUser(s)
                call.requirePrimary(s)
                call.requireViewRepo(s, repo)
                s.db.watches().delete(user.id, repo.id)
                call.respond(WatchStatusDto(false))
            }

            patch {
                val (repo, _) = call.repo()
                call.requireManageRepo(s, repo)
                val body = call.receive<UpdateRepoRequest>()
                val visibility = body.visibility?.let { raw ->
                    parseVisibility(raw) ?: return@patch call.fail(HttpStatusCode.BadRequest, "Visibility must be public or private")
                }
                s.db.repos().update(repo.copy(description = body.description ?: repo.description, visibility = visibility ?: repo.visibility))
                call.respond(HttpStatusCode.NoContent)
            }
            delete {
                val (repo, owner) = call.repo()
                call.requireManageRepo(s, repo)
                // Every row goes in one step: an interrupted cascade left issues
                // and webhooks behind that pointed at no repository.
                s.db.withTransaction {
                    s.db.issues().deleteAllComments(repo.id)
                    s.db.issues().deleteAllLabels(repo.id)
                    s.db.issues().deleteAll(repo.id)
                    s.db.pullRequests().deleteAllComments(repo.id)
                    s.db.pullRequests().deleteAll(repo.id)
                    s.db.releases().deleteAllAssets(repo.id)
                    s.db.releases().deleteAll(repo.id)
                    s.db.webhooks().deleteDeliveriesForRepo(repo.id)
                    s.db.webhooks().deleteAll(repo.id)
                    s.db.collaborators().deleteAll(repo.id)
                    s.db.teamRepos().deleteAllForRepo(repo.id)
                    s.db.stars().deleteAllForRepo(repo.id)
                    s.db.watches().deleteAllForRepo(repo.id)
                    s.db.activities().deleteAllForRepo(repo.id)
                    s.db.labels().deleteAll(repo.id)
                    s.db.lfsObjects().deleteForRepo(repo.id)
                    s.db.repos().delete(repo.id)
                }
                // Now that nothing refers to it, the working copy and its files.
                runCatching { s.git.delete(owner, repo.name) }
                    .onFailure { s.logBuffer.log("ERROR", "Repository directory of $owner/${repo.name} could not be deleted: ${it.message}") }
                runCatching { s.lfs.deleteForRepo(repo.id) }
                runCatching { File(s.storage.assetsRoot, repo.id.toString()).deleteRecursively() }
                call.respond(HttpStatusCode.NoContent)
            }

            get("/tree") {
                val (repo, owner) = call.repo()
                call.requireViewRepo(s, repo)
                val ref = call.request.queryParameters["ref"] ?: repo.defaultBranch
                val path = call.request.queryParameters["path"] ?: ""
                try {
                    call.respond(s.git.listTree(owner, repo.name, ref, path).map {
                        FileEntryDto(it.name, it.path, it.isDirectory, it.size, it.sha)
                    })
                } catch (e: GitException) {
                    call.fail(HttpStatusCode.NotFound, e.message ?: "Ref not found")
                }
            }
            get("/blob") {
                val (repo, owner) = call.repo()
                call.requireViewRepo(s, repo)
                val ref = call.request.queryParameters["ref"] ?: repo.defaultBranch
                val path = call.request.queryParameters["path"] ?: return@get call.fail(HttpStatusCode.BadRequest, "path required")
                val bytes = try {
                    // Bounded: one huge file must not take the heap with it.
                    s.git.readBlob(owner, repo.name, ref, path, GitService.MAX_BLOB_BYTES)
                } catch (e: BlobTooLargeException) {
                    return@get call.fail(HttpStatusCode.PayloadTooLarge, e.message ?: "File too large")
                } catch (e: GitException) {
                    return@get call.fail(HttpStatusCode.NotFound, e.message ?: "File not found")
                } ?: return@get call.fail(HttpStatusCode.NotFound, "File not found")
                call.respond(BlobDto(path, Base64.getEncoder().encodeToString(bytes), bytes.size.toLong()))
            }
            get("/commits") {
                val (repo, owner) = call.repo()
                call.requireViewRepo(s, repo)
                val ref = call.request.queryParameters["ref"] ?: repo.defaultBranch
                val path = call.request.queryParameters["path"]
                val limit = (call.request.queryParameters["limit"]?.toIntOrNull() ?: 100).coerceIn(1, MAX_COMMIT_LIST)
                try {
                    call.respond(s.git.listCommits(owner, repo.name, ref, path, limit).map(::commitDto))
                } catch (e: GitException) {
                    call.fail(HttpStatusCode.NotFound, e.message ?: "Ref not found")
                }
            }
            get("/commits/{sha}") {
                val (repo, owner) = call.repo()
                call.requireViewRepo(s, repo)
                try {
                    call.respond(commitDto(s.git.getCommit(owner, repo.name, call.parameters["sha"].orEmpty())))
                } catch (e: GitException) {
                    call.fail(HttpStatusCode.NotFound, e.message ?: "Commit not found")
                }
            }
            get("/diff") {
                val (repo, owner) = call.repo()
                call.requireViewRepo(s, repo)
                val from = call.request.queryParameters["from"] ?: return@get call.fail(HttpStatusCode.BadRequest, "from required")
                val to = call.request.queryParameters["to"] ?: return@get call.fail(HttpStatusCode.BadRequest, "to required")
                try {
                    call.respond(s.git.diff(owner, repo.name, from, to).map(::diffDto))
                } catch (e: GitException) {
                    call.fail(HttpStatusCode.BadRequest, e.message ?: "Diff failed")
                }
            }
            get("/branches") {
                val (repo, owner) = call.repo()
                call.requireViewRepo(s, repo)
                call.respond(s.git.listBranches(owner, repo.name).map { BranchDto(it.name, it.sha) })
            }
            get("/tags") {
                val (repo, owner) = call.repo()
                call.requireViewRepo(s, repo)
                call.respond(s.git.listTags(owner, repo.name).map { TagDto(it.name, it.sha) })
            }
            post("/tags") {
                val (repo, owner) = call.repo()
                val user = call.requireWriteRepo(s, repo)
                val body = call.receive<CreateTagRequest>()
                val sha = try {
                    // Tagged as the acting user, not as the server.
                    s.git.createTag(owner, repo.name, body.name, body.ref, user.username, user.gitEmail())
                } catch (e: GitException) {
                    return@post call.fail(HttpStatusCode.BadRequest, e.message ?: "Tag creation failed")
                }
                s.repoChanged(user, repo, owner, "created tag ${body.name}")
                call.respond(HttpStatusCode.Created, TagDto(body.name, sha))
            }
            delete("/tags/{name}") {
                val (repo, owner) = call.repo()
                val user = call.requireWriteRepo(s, repo)
                val name = call.parameters["name"].orEmpty()
                // A missing tag is 404, so a typo is not reported as success.
                if (!s.git.deleteTag(owner, repo.name, name)) return@delete call.fail(HttpStatusCode.NotFound, "Tag not found")
                s.repoChanged(user, repo, owner, "deleted tag $name")
                call.respond(HttpStatusCode.NoContent)
            }
            get("/lfs") {
                val (repo, _) = call.repo()
                call.requireViewRepo(s, repo)
                call.respond(lfsStatusDto(s, repo.id))
            }
            get("/collaborators") {
                val (repo, _) = call.repo()
                call.requireManageRepo(s, repo)
                val users = s.db.users().all().associateBy { it.id }
                call.respond(s.db.collaborators().byRepo(repo.id).mapNotNull { c ->
                    users[c.userId]?.let { CollaboratorDto(it.id, it.username, c.role.name) }
                })
            }
            put("/collaborators/{username}") {
                val (repo, _) = call.repo()
                call.requireManageRepo(s, repo)
                val target = s.db.users().byUsername(call.parameters["username"].orEmpty())
                    ?: return@put call.fail(HttpStatusCode.NotFound, "User not found")
                val body = call.receive<UpsertCollaboratorRequest>()
                val role = runCatching { CollaboratorRole.valueOf(body.role.trim().uppercase()) }.getOrNull()
                    ?: return@put call.fail(HttpStatusCode.BadRequest, "Invalid role")
                s.db.collaborators().upsert(CollaboratorEntity(repo.id, target.id, role))
                call.respond(CollaboratorDto(target.id, target.username, role.name))
            }
            delete("/collaborators/{username}") {
                val (repo, _) = call.repo()
                call.requireManageRepo(s, repo)
                val target = s.db.users().byUsername(call.parameters["username"].orEmpty())
                    ?: return@delete call.fail(HttpStatusCode.NotFound, "User not found")
                s.db.collaborators().delete(repo.id, target.id)
                call.respond(HttpStatusCode.NoContent)
            }
            post("/upload") {
                val (repo, owner) = call.repo()
                val user = call.requireWriteRepo(s, repo)
                // Multipart framing aside the file, an early answer beats reading hundreds of MB.
                if ((call.declaredBodyBytes() ?: 0) > MAX_UPLOAD_BYTES + 1024 * 1024) {
                    return@post call.fail(HttpStatusCode.PayloadTooLarge, "Upload exceeds the $MAX_UPLOAD_BYTES-byte limit")
                }
                // Streamed to a file: the old path held the whole archive in the heap.
                val uploaded = try {
                    spoolFirstFile(call.receiveMultipart(), "pocketgit-upload", ".archive", MAX_UPLOAD_BYTES)
                } catch (e: PayloadTooLargeException) {
                    return@post call.fail(HttpStatusCode.PayloadTooLarge, "Upload exceeds the ${e.limit}-byte limit")
                } ?: return@post call.fail(HttpStatusCode.BadRequest, "No file uploaded")
                val (archive, filename) = uploaded
                try {
                    val isTarGz = filename.endsWith(".tar.gz", ignoreCase = true) || filename.endsWith(".tgz", ignoreCase = true)
                    val sha = try {
                        s.git.commitArchiveFile(owner, repo.name, archive, isTarGz, "Web upload: $filename", user.username, user.gitEmail())
                    } catch (e: ArchiveTooLargeException) {
                        return@post call.fail(HttpStatusCode.PayloadTooLarge, e.message ?: "Archive too large")
                    } catch (e: GitException) {
                        return@post call.fail(HttpStatusCode.BadRequest, e.message ?: "Upload failed")
                    }
                    s.repoChanged(user, repo, owner, "uploaded $filename")
                    call.respond(HttpStatusCode.Created, mapOf("sha" to sha))
                } finally {
                    archive.delete()
                }
            }
            get("/archive") {
                val (repo, owner) = call.repo()
                call.requireViewRepo(s, repo)
                val ref = call.request.queryParameters["ref"] ?: repo.defaultBranch
                // Checked before the first byte goes out: a streamed response cannot change status later.
                if (s.git.resolveCommit(owner, repo.name, ref) == null) return@get call.fail(HttpStatusCode.NotFound, "Ref not found")
                val safeRef = ref.replace(Regex("[^A-Za-z0-9._-]"), "_")
                call.response.header(HttpHeaders.ContentDisposition, "attachment; filename=\"${repo.name}-$safeRef.zip\"")
                call.response.header(HttpHeaders.CacheControl, "no-store")
                // Bound to a local first: a lambda literal in this argument fails to type under the Android build.
                val write: suspend (OutputStream) -> Unit = { out ->
                    s.git.writeArchiveZip(owner, repo.name, ref, out)
                    out.flush()
                }
                try {
                    call.respondOutputStream(contentType = ContentType.parse("application/zip"), producer = write)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: GitException) {
                    if (!call.response.isCommitted) call.fail(HttpStatusCode.NotFound, e.message ?: "Ref not found")
                } catch (e: IOException) {
                    // The client gave up on the download.
                }
            }

            // ---- Issues ----
            get("/issues") {
                val (repo, _) = call.repo()
                call.requireViewRepo(s, repo)
                val state = call.request.queryParameters["state"]
                val users = s.db.users().all().associateBy { it.id }
                call.respond(
                    s.db.issues().byRepo(repo.id)
                        .filter { state == null || state == "all" || it.state.name.lowercase() == state }
                        .map { s.issueDto(it, users[it.authorId]?.username ?: "") },
                )
            }
            post("/issues") {
                val (repo, _) = call.repo()
                val user = call.requireAnyView(s, repo)
                call.requirePrimary(s)
                val body = call.receive<CreateIssueRequest>()
                if (body.title.isBlank() || body.title.length > MAX_TITLE_CHARS) {
                    return@post call.fail(HttpStatusCode.BadRequest, "Title must be 1-$MAX_TITLE_CHARS characters")
                }
                // Number and row in one transaction: two issues opened at once must not share a number.
                val inserted = s.db.withTransaction {
                    val number = s.db.repos().nextIssueNumber(repo.id)
                    val id = s.db.issues().insert(
                        IssueEntity(repoId = repo.id, number = number, authorId = user.id, title = body.title.trim(), body = body.body),
                    )
                    id to number
                }
                val (id, number) = inserted
                s.recordActivity(repo.id, user.id, "ISSUE_OPENED", "${user.username} opened issue #$number: ${body.title}")
                call.respond(
                    HttpStatusCode.Created,
                    s.issueDto(IssueEntity(id, repo.id, number, user.id, body.title, body.body), user.username),
                )
            }
            get("/issues/{number}") {
                val (repo, _) = call.repo()
                call.requireViewRepo(s, repo)
                val issue = call.issue(repo.id) ?: return@get call.fail(HttpStatusCode.NotFound, "Issue not found")
                call.respond(s.issueDto(issue, s.db.users().byId(issue.authorId)?.username ?: ""))
            }
            patch("/issues/{number}") {
                val (repo, _) = call.repo()
                val issue = call.issue(repo.id) ?: return@patch call.fail(HttpStatusCode.NotFound, "Issue not found")
                val user = call.requireUser(s)
                if (user.id != issue.authorId && !s.auth.canManageRepo(user, repo)) {
                    return@patch call.fail(HttpStatusCode.Forbidden, "Only the author or repo admin can edit")
                }
                call.requirePrimary(s)
                val body = call.receive<UpdateIssueRequest>()
                if (body.title != null && (body.title.isBlank() || body.title.length > MAX_TITLE_CHARS)) {
                    return@patch call.fail(HttpStatusCode.BadRequest, "Title must be 1-$MAX_TITLE_CHARS characters")
                }
                // An unknown state is refused below rather than ignored.
                val state = body.state?.let { raw ->
                    runCatching { IssueState.valueOf(raw.trim().uppercase()) }.getOrNull()
                        ?: return@patch call.fail(HttpStatusCode.BadRequest, "State must be open or closed")
                }
                s.db.issues().update(
                    issue.copy(title = body.title?.trim() ?: issue.title, body = body.body ?: issue.body, state = state ?: issue.state),
                )
                call.respond(HttpStatusCode.NoContent)
            }
            post("/issues/{number}/comments") {
                val (repo, _) = call.repo()
                val issue = call.issue(repo.id) ?: return@post call.fail(HttpStatusCode.NotFound, "Issue not found")
                val user = call.requireAnyView(s, repo)
                call.requirePrimary(s)
                val body = call.receive<CreateCommentRequest>()
                if (body.body.isBlank() || body.body.length > MAX_TEXT_CHARS) {
                    return@post call.fail(HttpStatusCode.BadRequest, "Comment must be 1-$MAX_TEXT_CHARS characters")
                }
                val id = s.db.issues().insertComment(IssueCommentEntity(issueId = issue.id, authorId = user.id, body = body.body))
                s.recordActivity(repo.id, user.id, "ISSUE_COMMENTED", "${user.username} commented on issue #${issue.number}")
                call.respond(HttpStatusCode.Created, CommentDto(id, user.id, user.username, body.body, System.currentTimeMillis()))
            }
            get("/issues/{number}/comments") {
                val (repo, _) = call.repo()
                call.requireViewRepo(s, repo)
                val issue = call.issue(repo.id) ?: return@get call.fail(HttpStatusCode.NotFound, "Issue not found")
                val users = s.db.users().all().associateBy { it.id }
                call.respond(s.db.issues().comments(issue.id).map { c ->
                    CommentDto(c.id, c.authorId, users[c.authorId]?.username ?: "", c.body, c.createdAt)
                })
            }
            put("/issues/{number}/labels") {
                val (repo, _) = call.repo()
                val issue = call.issue(repo.id) ?: return@put call.fail(HttpStatusCode.NotFound, "Issue not found")
                val user = call.requireUser(s)
                if (user.id != issue.authorId && !s.auth.canManageRepo(user, repo)) {
                    return@put call.fail(HttpStatusCode.Forbidden, "Only the author or repo admin can set labels")
                }
                call.requirePrimary(s)
                val body = call.receive<SetIssueLabelsRequest>()
                val names = body.labels.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
                if (names.size > 100) return@put call.fail(HttpStatusCode.BadRequest, "Too many labels")
                // Replaced in one step, so a crash never leaves an issue without its labels.
                s.db.withTransaction {
                    s.db.labels().clearForIssue(issue.id)
                    for (name in names) s.db.labels().addToIssue(IssueLabelEntity(issue.id, name))
                }
                call.respond(HttpStatusCode.NoContent)
            }
            get("/issues/{number}/labels") {
                val (repo, _) = call.repo()
                call.requireViewRepo(s, repo)
                val issue = call.issue(repo.id) ?: return@get call.fail(HttpStatusCode.NotFound, "Issue not found")
                call.respond(s.db.labels().forIssue(issue.id))
            }
            get("/labels") {
                val (repo, _) = call.repo()
                call.requireViewRepo(s, repo)
                call.respond(s.db.labels().byRepo(repo.id).map { LabelDto(it.name, it.color) })
            }
            post("/labels") {
                val (repo, _) = call.repo()
                call.requireManageRepo(s, repo)
                val body = call.receive<CreateLabelRequest>()
                if (body.name.isBlank() || body.name.length > 100) return@post call.fail(HttpStatusCode.BadRequest, "Label name must be 1-100 characters")
                val color = body.color.trim().ifEmpty { "#2563eb" }
                if (!Regex("^#[0-9a-fA-F]{6}$").matches(color)) return@post call.fail(HttpStatusCode.BadRequest, "Color must be #rrggbb")
                s.db.labels().upsert(LabelEntity(repo.id, body.name.trim(), color))
                call.respond(HttpStatusCode.Created, LabelDto(body.name.trim(), color))
            }

            // ---- Pull requests ----
            get("/pulls") {
                val (repo, _) = call.repo()
                call.requireViewRepo(s, repo)
                val state = call.request.queryParameters["state"]
                val users = s.db.users().all().associateBy { it.id }
                call.respond(
                    s.db.pullRequests().byRepo(repo.id)
                        .filter { state == null || state == "all" || it.state.name.lowercase() == state }
                        .map { pr -> s.prDto(pr, users[pr.authorId]?.username ?: "") },
                )
            }
            post("/pulls") {
                val (repo, owner) = call.repo()
                val user = call.requireUser(s)
                call.requirePrimary(s)
                // The PR is filed in this repository: its base must be visible to the author.
                if (!s.auth.canView(user, repo)) return@post call.fail(HttpStatusCode.Forbidden, "Access denied")
                val body = call.receive<CreatePullRequestRequest>()
                if (body.title.isBlank() || body.title.length > MAX_TITLE_CHARS) {
                    return@post call.fail(HttpStatusCode.BadRequest, "Title must be 1-$MAX_TITLE_CHARS characters")
                }
                if (body.headBranch == body.baseBranch) {
                    return@post call.fail(HttpStatusCode.BadRequest, "Head and base branches must differ")
                }
                // Cross-repo (fork) PRs: head lives in another repo the
                // author can view; same-repo PRs need write access here.
                var headRepoId: Long? = null
                if (body.headOwner.isNullOrBlank() || body.headRepo.isNullOrBlank()) {
                    call.requireWriteRepo(s, repo)
                    if (s.git.resolveCommit(owner, repo.name, body.headBranch) == null ||
                        s.git.resolveCommit(owner, repo.name, body.baseBranch) == null
                    ) {
                        return@post call.fail(HttpStatusCode.BadRequest, "Head or base branch not found")
                    }
                } else {
                    val (headRepo, headOwner) = s.findRepo(body.headOwner, body.headRepo)
                        ?: return@post call.fail(HttpStatusCode.NotFound, "Head repository not found")
                    if (!s.auth.canView(user, headRepo)) {
                        return@post call.fail(HttpStatusCode.Forbidden, "Access denied to head repository")
                    }
                    if (s.git.resolveCommit(headOwner, headRepo.name, body.headBranch) == null ||
                        s.git.resolveCommit(owner, repo.name, body.baseBranch) == null
                    ) {
                        return@post call.fail(HttpStatusCode.BadRequest, "Head or base branch not found")
                    }
                    headRepoId = headRepo.id
                }
                val inserted = s.db.withTransaction {
                    val number = s.db.repos().nextPrNumber(repo.id)
                    val id = s.db.pullRequests().insert(
                        PullRequestEntity(
                            repoId = repo.id, number = number, authorId = user.id, title = body.title.trim(),
                            body = body.body, headBranch = body.headBranch, baseBranch = body.baseBranch,
                            headRepoId = headRepoId,
                        ),
                    )
                    id to number
                }
                val (id, number) = inserted
                s.recordActivity(repo.id, user.id, "PR_OPENED", "${user.username} opened pull request #$number: ${body.title}")
                call.respond(
                    HttpStatusCode.Created,
                    s.prDto(PullRequestEntity(id, repo.id, number, user.id, body.title, body.body, body.headBranch, body.baseBranch, headRepoId), user.username),
                )
            }
            get("/pulls/{number}") {
                val (repo, _) = call.repo()
                call.requireViewRepo(s, repo)
                val pr = call.pull(repo.id) ?: return@get call.fail(HttpStatusCode.NotFound, "Pull request not found")
                call.respond(s.prDto(pr, s.db.users().byId(pr.authorId)?.username ?: ""))
            }
            patch("/pulls/{number}") {
                val (repo, _) = call.repo()
                val pr = call.pull(repo.id) ?: return@patch call.fail(HttpStatusCode.NotFound, "Pull request not found")
                val user = call.requireUser(s)
                if (user.id != pr.authorId && !s.auth.canManageRepo(user, repo)) {
                    return@patch call.fail(HttpStatusCode.Forbidden, "Only the author or repo admin can edit")
                }
                call.requirePrimary(s)
                val body = call.receive<UpdatePullRequestRequest>()
                if (body.title != null && (body.title.isBlank() || body.title.length > MAX_TITLE_CHARS)) {
                    return@patch call.fail(HttpStatusCode.BadRequest, "Title must be 1-$MAX_TITLE_CHARS characters")
                }
                val state = body.state?.let { raw ->
                    when (raw.trim().uppercase()) {
                        "OPEN" -> PullRequestState.OPEN
                        "CLOSED" -> PullRequestState.CLOSED
                        else -> return@patch call.fail(HttpStatusCode.BadRequest, "State must be open or closed")
                    }
                }
                if (state == PullRequestState.OPEN && pr.state == PullRequestState.MERGED) {
                    return@patch call.fail(HttpStatusCode.Conflict, "A merged pull request cannot be reopened")
                }
                s.db.pullRequests().update(
                    pr.copy(
                        title = body.title?.trim() ?: pr.title, body = body.body ?: pr.body,
                        state = state ?: pr.state, updatedAt = System.currentTimeMillis(),
                    ),
                )
                call.respond(HttpStatusCode.NoContent)
            }
            get("/pulls/{number}/diff") {
                val (repo, owner) = call.repo()
                call.requireViewRepo(s, repo)
                val pr = call.pull(repo.id) ?: return@get call.fail(HttpStatusCode.NotFound, "Pull request not found")
                try {
                    val headOwner = pr.headRepoId?.let { s.db.repos().byId(it)?.let { head -> s.ownerNameFor(head) } } ?: owner
                    val headRepo = pr.headRepoId?.let { s.db.repos().byId(it)?.name } ?: repo.name
                    call.respond(s.git.diffCrossRepo(owner, repo.name, headOwner, headRepo, pr.baseBranch, pr.headBranch).map(::diffDto))
                } catch (e: GitException) {
                    call.fail(HttpStatusCode.BadRequest, e.message ?: "Diff failed")
                }
            }
            post("/pulls/{number}/comments") {
                val (repo, _) = call.repo()
                val pr = call.pull(repo.id) ?: return@post call.fail(HttpStatusCode.NotFound, "Pull request not found")
                val user = call.requireAnyView(s, repo)
                call.requirePrimary(s)
                val body = call.receive<CreateCommentRequest>()
                if (body.body.isBlank() || body.body.length > MAX_TEXT_CHARS) {
                    return@post call.fail(HttpStatusCode.BadRequest, "Comment must be 1-$MAX_TEXT_CHARS characters")
                }
                val id = s.db.pullRequests().insertComment(PrCommentEntity(pullRequestId = pr.id, authorId = user.id, body = body.body))
                s.recordActivity(repo.id, user.id, "PR_COMMENTED", "${user.username} commented on pull request #${pr.number}")
                call.respond(HttpStatusCode.Created, CommentDto(id, user.id, user.username, body.body, System.currentTimeMillis()))
            }
            get("/pulls/{number}/comments") {
                val (repo, _) = call.repo()
                call.requireViewRepo(s, repo)
                val pr = call.pull(repo.id) ?: return@get call.fail(HttpStatusCode.NotFound, "Pull request not found")
                val users = s.db.users().all().associateBy { it.id }
                call.respond(s.db.pullRequests().comments(pr.id).map { c ->
                    CommentDto(c.id, c.authorId, users[c.authorId]?.username ?: "", c.body, c.createdAt)
                })
            }
            post("/pulls/{number}/merge") {
                val (repo, owner) = call.repo()
                val user = call.requireWriteRepo(s, repo)
                val pr = call.pull(repo.id) ?: return@post call.fail(HttpStatusCode.NotFound, "Pull request not found")
                if (pr.state != PullRequestState.OPEN) {
                    return@post call.fail(HttpStatusCode.Conflict, "Pull request is not open")
                }
                val message = "Merge pull request #${pr.number}: ${pr.headBranch} into ${pr.baseBranch}"
                val mergedSha = try {
                    if (pr.headRepoId != null) {
                        val headRepo = s.db.repos().byId(pr.headRepoId)
                            ?: return@post call.fail(HttpStatusCode.NotFound, "Head repository not found")
                        val headOwner = s.ownerNameFor(headRepo)
                            ?: return@post call.fail(HttpStatusCode.NotFound, "Head repository owner not found")
                        s.git.mergeCrossRepo(
                            owner, repo.name, headOwner, headRepo.name,
                            pr.baseBranch, pr.headBranch, user.username, user.gitEmail(), message,
                        )
                    } else {
                        s.git.mergeInRepository(owner, repo.name, pr.baseBranch, pr.headBranch, user, message)
                    }
                } catch (e: GitException) {
                    return@post call.fail(HttpStatusCode.Conflict, e.message ?: "Merge failed")
                }
                val now = System.currentTimeMillis()
                s.db.pullRequests().update(pr.copy(state = PullRequestState.MERGED, mergedSha = mergedSha, mergedBy = user.id, updatedAt = now))
                s.db.repos().update(repo.copy(updatedAt = now))
                s.recordActivity(repo.id, user.id, "PR_MERGED", "${user.username} merged pull request #${pr.number}: ${pr.headBranch} into ${pr.baseBranch}")
                // A merge moves a ref behind git's back: hooks and replicas hear of it like a push.
                s.pushHandler.handle(user.id, repo.id, owner, repo.name, "merged pull request #${pr.number} into ${pr.baseBranch}")
                call.respond(MergeResultDto(merged = true, sha = mergedSha))
            }

            // ---- Releases ----
            get("/releases") {
                val (repo, _) = call.repo()
                call.requireViewRepo(s, repo)
                call.respond(s.db.releases().byRepo(repo.id).map { s.releaseDto(it) })
            }
            post("/releases") {
                val (repo, owner) = call.repo()
                val user = call.requireWriteRepo(s, repo)
                val body = call.receive<CreateReleaseRequest>()
                val tag = body.tag.trim()
                // A tag with a slash could never be addressed through the routes below.
                if (!isValidReleaseTag(tag)) return@post call.fail(HttpStatusCode.BadRequest, "Invalid tag name")
                if (s.db.releases().byTag(repo.id, tag) != null) {
                    return@post call.fail(HttpStatusCode.Conflict, "A release for tag '$tag' already exists")
                }
                val created = s.git.listTags(owner, repo.name).none { it.name == tag }
                if (created) {
                    // No release row without its tag.
                    try {
                        s.git.createTag(owner, repo.name, tag, repo.defaultBranch, user.username, user.gitEmail())
                    } catch (e: GitException) {
                        return@post call.fail(HttpStatusCode.BadRequest, e.message ?: "Tag could not be created")
                    }
                }
                val name = body.name.trim().ifEmpty { tag }
                val id = s.db.releases().insert(
                    ReleaseEntity(repoId = repo.id, authorId = user.id, tag = tag, name = name, body = body.body),
                )
                s.recordActivity(repo.id, user.id, "RELEASE_CREATED", "${user.username} created release $tag")
                if (created) s.repoChanged(user, repo, owner, "created tag $tag")
                call.respond(HttpStatusCode.Created, s.releaseDto(ReleaseEntity(id, repo.id, user.id, tag, name, body.body)))
            }
            get("/releases/{tag}") {
                val (repo, _) = call.repo()
                call.requireViewRepo(s, repo)
                val release = s.db.releases().byTag(repo.id, call.parameters["tag"].orEmpty())
                    ?: return@get call.fail(HttpStatusCode.NotFound, "Release not found")
                call.respond(
                    ReleaseDetailDto(
                        s.releaseDto(release),
                        s.db.releases().assets(release.id).map { ReleaseAssetDto(it.id, it.filename, it.sizeBytes, it.createdAt) },
                    ),
                )
            }
            post("/releases/{tag}/assets") {
                val (repo, _) = call.repo()
                val user = call.requireWriteRepo(s, repo)
                val release = s.db.releases().byTag(repo.id, call.parameters["tag"].orEmpty())
                    ?: return@post call.fail(HttpStatusCode.NotFound, "Release not found")
                if ((call.declaredBodyBytes() ?: 0) > MAX_ASSET_BYTES + 1024 * 1024) {
                    return@post call.fail(HttpStatusCode.PayloadTooLarge, "Asset exceeds the $MAX_ASSET_BYTES-byte limit")
                }
                val uploaded = try {
                    spoolFirstFile(call.receiveMultipart(), "pocketgit-asset", ".part", MAX_ASSET_BYTES)
                } catch (e: PayloadTooLargeException) {
                    return@post call.fail(HttpStatusCode.PayloadTooLarge, "Asset exceeds the ${e.limit}-byte limit")
                } ?: return@post call.fail(HttpStatusCode.BadRequest, "No file uploaded")
                val (spooled, filename) = uploaded
                try {
                    // Prefixed with the repository and release, so same-named assets never overwrite.
                    val relative = "${repo.id}/${release.id}/${System.currentTimeMillis()}-$filename"
                    val dest = safeChild(s.storage.assetsRoot, relative)
                        ?: return@post call.fail(HttpStatusCode.BadRequest, "Invalid file name")
                    dest.parentFile?.mkdirs()
                    // Moved into place whole: a failed upload never leaves half an asset behind.
                    try {
                        java.nio.file.Files.move(spooled.toPath(), dest.toPath())
                    } catch (e: IOException) {
                        return@post call.fail(HttpStatusCode.InternalServerError, "Asset could not be stored")
                    }
                    val id = s.db.releases().insertAsset(
                        ReleaseAssetEntity(releaseId = release.id, filename = filename, sizeBytes = dest.length(), storagePath = relative),
                    )
                    s.db.repos().update(repo.copy(updatedAt = System.currentTimeMillis()))
                    call.respond(HttpStatusCode.Created, ReleaseAssetDto(id, filename, dest.length(), System.currentTimeMillis()))
                } finally {
                    spooled.delete()
                }
            }
            get("/releases/{tag}/assets/{assetId}/download") {
                val (repo, _) = call.repo()
                call.requireViewRepo(s, repo)
                val release = s.db.releases().byTag(repo.id, call.parameters["tag"].orEmpty())
                    ?: return@get call.fail(HttpStatusCode.NotFound, "Release not found")
                val assetId = call.parameters["assetId"]?.toLongOrNull()
                    ?: return@get call.fail(HttpStatusCode.BadRequest, "Invalid asset id")
                // Scoped to this release (and therefore this repo) instead of trusting a global asset id.
                val asset = s.db.releases().assets(release.id).firstOrNull { it.id == assetId }
                    ?: return@get call.fail(HttpStatusCode.NotFound, "Asset not found")
                // storagePath came from an upload or a snapshot; it must stay inside the assets root.
                val file = safeChild(s.storage.assetsRoot, asset.storagePath)?.takeIf { it.isFile }
                    ?: return@get call.fail(HttpStatusCode.NotFound, "Asset file missing")
                call.respondFile(file)
            }

            // ---- Webhooks ----
            get("/webhooks") {
                val (repo, _) = call.repo()
                call.requireManageRepo(s, repo)
                call.respond(s.db.webhooks().byRepo(repo.id).map { WebhookDto(it.id, it.repoId, it.url, it.events, it.enabled, it.createdAt) })
            }
            post("/webhooks") {
                val (repo, _) = call.repo()
                call.requireManageRepo(s, repo)
                val body = call.receive<CreateWebhookRequest>()
                // Anything but an http(s) URL would make the server fail on every push, or worse.
                if (!isHttpUrl(body.url)) return@post call.fail(HttpStatusCode.BadRequest, "Webhook URL must be an http(s) URL")
                val events = body.events.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
                if (events.isEmpty()) return@post call.fail(HttpStatusCode.BadRequest, "At least one event is required")
                val id = s.db.webhooks().insert(
                    WebhookEntity(repoId = repo.id, url = body.url.trim(), secret = body.secret, events = events.joinToString(",")),
                )
                call.respond(HttpStatusCode.Created, WebhookDto(id, repo.id, body.url.trim(), events.joinToString(","), true, System.currentTimeMillis()))
            }
            delete("/webhooks/{id}") {
                val (repo, _) = call.repo()
                call.requireManageRepo(s, repo)
                val id = call.parameters["id"]?.toLongOrNull() ?: throw ApiException(HttpStatusCode.BadRequest, "Invalid id")
                val hook = s.db.webhooks().byId(id)
                if (hook == null || hook.repoId != repo.id) {
                    return@delete call.fail(HttpStatusCode.NotFound, "Webhook not found")
                }
                // The hook's delivery history goes with it.
                s.db.withTransaction {
                    s.db.webhooks().deleteDeliveries(id)
                    s.db.webhooks().delete(id)
                }
                call.respond(HttpStatusCode.NoContent)
            }
            get("/webhooks/{id}/deliveries") {
                val (repo, _) = call.repo()
                call.requireManageRepo(s, repo)
                val id = call.parameters["id"]?.toLongOrNull() ?: throw ApiException(HttpStatusCode.BadRequest, "Invalid id")
                val hook = s.db.webhooks().byId(id)
                if (hook == null || hook.repoId != repo.id) {
                    return@get call.fail(HttpStatusCode.NotFound, "Webhook not found")
                }
                val limit = (call.request.queryParameters["limit"]?.toIntOrNull() ?: DEFAULT_DELIVERIES).coerceIn(1, MAX_DELIVERIES)
                call.respond(s.db.webhooks().deliveriesFor(id, limit).map {
                    WebhookDeliveryDto(
                        it.id, it.event, it.success, it.responseCode, it.error,
                        it.payload.toByteArray(Charsets.UTF_8).size, it.createdAt,
                    )
                })
            }
        }
    }

    route("/api/v1/search") {
        get {
            val query = call.request.queryParameters["q"]?.trim().orEmpty()
            if (query.isBlank()) return@get call.respond(SearchResultDto("repos"))
            val type = call.request.queryParameters["type"] ?: "repos"
            val user = call.resolveUser(s)
            val access = s.auth.accessIndex(user)
            val visible = s.db.repos().all().filter { access.canView(it) }
            when (type) {
                "code" -> {
                    val hits = mutableListOf<CodeHitDto>()
                    for (repo in visible) {
                        if (hits.size >= MAX_SEARCH_HITS) break
                        val owner = s.ownerNameFor(repo) ?: continue
                        bestEffort {
                            s.git.searchCode(owner, repo.name, repo.defaultBranch, query, MAX_SEARCH_HITS).take(MAX_SEARCH_HITS - hits.size).forEach {
                                hits += CodeHitDto("${owner}/${repo.name}", it.path, it.sha, it.snippet)
                            }
                        }
                    }
                    call.respond(SearchResultDto("code", codeHits = hits))
                }
                "commits" -> {
                    val commits = mutableListOf<CommitDto>()
                    for (repo in visible) {
                        if (commits.size >= MAX_SEARCH_HITS) break
                        val owner = s.ownerNameFor(repo) ?: continue
                        bestEffort {
                            s.git.searchCommits(owner, repo.name, query, MAX_SEARCH_HITS)
                                .take(MAX_SEARCH_HITS - commits.size).forEach { commits += commitDto(it) }
                        }
                    }
                    call.respond(SearchResultDto("commits", commits = commits))
                }
                else -> {
                    val needle = query.lowercase()
                    val matched = visible.filter { it.name.lowercase().contains(needle) || it.description.lowercase().contains(needle) }
                    call.respond(SearchResultDto("repos", repos = s.repoDtos(matched, user)))
                }
            }
        }
    }
}

/**
 * Records that [user] changed a repository's history through the API (a
 * merge, an upload, a tag): the activity feed, webhooks and replicas all
 * treat it like a push, which it is as far as git clients are concerned.
 */
private suspend fun ServerServices.repoChanged(user: UserEntity, repo: RepoEntity, owner: String, summary: String) {
    db.repos().byId(repo.id)?.let { db.repos().update(it.copy(updatedAt = System.currentTimeMillis())) }
    recordActivity(repo.id, user.id, "PUSH", "${user.username} $summary")
    pushHandler.handle(user.id, repo.id, owner, repo.name, summary)
}

/**
 * Merges [headBranch] into [baseBranch] inside one repository: a fast
 * forward when it can be, a merge commit otherwise. A head that is already
 * in the base needs no merge at all and is reported as the base tip.
 */
private fun GitService.mergeInRepository(
    owner: String, repo: String, baseBranch: String, headBranch: String, user: UserEntity, message: String,
): String {
    val baseSha = resolveCommit(owner, repo, baseBranch)?.name()
    val headSha = resolveCommit(owner, repo, headBranch)?.name()
    if (baseSha == null || headSha == null) throw GitException("Head or base branch not found")
    if (isAncestor(owner, repo, headSha, baseSha)) return baseSha
    if (isAncestor(owner, repo, baseSha, headSha)) {
        return mergeBranches(owner, repo, baseBranch, headBranch, user.username, user.gitEmail(), message)
    }
    return mergeCommit(owner, repo, baseBranch, headBranch, user.username, user.gitEmail(), message)
}
