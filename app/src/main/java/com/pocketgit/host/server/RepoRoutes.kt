package com.pocketgit.host.server

import com.pocketgit.host.data.*
import com.pocketgit.host.git.GitException
import com.pocketgit.host.git.GitService
import io.ktor.http.*
import io.ktor.http.content.*
import io.ktor.server.application.*
import io.ktor.utils.io.readRemaining
import kotlinx.io.readByteArray
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.util.Base64

fun Route.repoRoutes(s: ServerServices) {
    suspend fun ApplicationCall.repoOr404(owner: String, repo: String): Pair<RepoEntity, String> =
        s.requireRepo(owner, repo)

    route("/api/v1/repos") {
        get {
            val user = call.resolveUser(s)
            val ownerFilter = call.request.queryParameters["owner"]
            val all = s.db.repos().all()
            val visible = all.filter { s.auth.canView(user, it) }
            val filtered = if (ownerFilter != null) {
                val org = s.db.orgs().byName(ownerFilter)
                if (org != null) visible.filter { it.ownerOrgId == org.id }
                else {
                    val ownerUser = s.db.users().byUsername(ownerFilter) ?: return@get call.respond(emptyList<RepoDto>())
                    visible.filter { it.ownerOrgId == null && it.ownerId == ownerUser.id }
                }
            } else visible
            call.respond(filtered.map { repo ->
                val ownerName = s.ownerNameFor(repo) ?: ""
                s.repoDto(repo, ownerName, user)
            })
        }

        post {
            val user = call.requireUser(s)
            call.requirePrimary(s)
            val body = call.receive<CreateRepoRequest>()
            if (!GitService.isValidName(body.name)) {
                return@post call.respond(HttpStatusCode.BadRequest, ErrorDto("Invalid repository name"))
            }
            if (s.db.repos().byOwnerAndName(user.id, body.name) != null) {
                return@post call.respond(HttpStatusCode.Conflict, ErrorDto("Repository ${body.name} already exists"))
            }
            try {
                s.git.createBare(user.username, body.name, body.initializeReadme, user.username, "${user.username}@pocketgit.local")
            } catch (e: GitException) {
                return@post call.respond(HttpStatusCode.Conflict, ErrorDto(e.message ?: "Could not create repository"))
            }
            val repo = RepoEntity(
                ownerId = user.id, name = body.name, description = body.description,
                visibility = runCatching { Visibility.valueOf(body.visibility.uppercase()) }.getOrDefault(Visibility.PUBLIC),
            )
            val id = s.db.repos().insert(repo)
            call.respond(HttpStatusCode.Created, s.repoDto(repo.copy(id = id), user.username))
        }

        route("/{owner}/{repo}") {
            get {
                val (repo, owner) = call.repoOr404(call.parameters["owner"]!!, call.parameters["repo"]!!)
                val user = call.requireViewRepo(s, repo)
                call.respond(s.repoDto(repo, owner, user))
            }
            // ---- Forks ----
            post("/fork") {
                val (repo, owner) = call.repoOr404(call.parameters["owner"]!!, call.parameters["repo"]!!)
                val user = call.requireUser(s)
                call.requirePrimary(s)
                if (!s.auth.canView(user, repo)) {
                    return@post call.respond(HttpStatusCode.Forbidden, ErrorDto("Access denied"))
                }
                val existing = s.db.repos().forksOf(repo.id).firstOrNull {
                    it.ownerOrgId == null && it.ownerId == user.id
                }
                if (existing != null) {
                    call.respond(ForkResultDto(s.repoDto(existing, user.username, user))); return@post
                }
                val networkId = repo.forkNetworkId ?: repo.id
                try {
                    s.git.forkRepo(owner, repo.name, user.username, repo.name)
                } catch (e: GitException) {
                    return@post call.respond(HttpStatusCode.Conflict, ErrorDto(e.message ?: "Fork failed"))
                }
                val fork = RepoEntity(
                    ownerId = user.id, name = repo.name, description = repo.description,
                    visibility = repo.visibility, defaultBranch = repo.defaultBranch,
                    forkOfId = repo.id, forkNetworkId = networkId,
                )
                val id = s.db.repos().insert(fork)
                s.recordActivity(repo.id, user.id, "FORKED", "${user.username} forked ${owner}/${repo.name}")
                call.respond(HttpStatusCode.Created, ForkResultDto(s.repoDto(fork.copy(id = id), user.username, user)))
            }
            post("/sync") {
                val (repo, owner) = call.repoOr404(call.parameters["owner"]!!, call.parameters["repo"]!!)
                call.requireWriteRepo(s, repo)
                call.requirePrimary(s)
                val parentId = repo.forkOfId ?: return@post call.respond(HttpStatusCode.BadRequest, ErrorDto("Not a fork"))
                val parent = s.db.repos().byId(parentId) ?: return@post call.respond(HttpStatusCode.NotFound, ErrorDto("Upstream not found"))
                val parentOwner = s.ownerNameFor(parent) ?: return@post call.respond(HttpStatusCode.NotFound, ErrorDto("Upstream owner not found"))
                val updated = try {
                    s.git.syncFork(owner, repo.name, parentOwner, parent.name)
                } catch (e: GitException) {
                    return@post call.respond(HttpStatusCode.BadRequest, ErrorDto(e.message ?: "Sync failed"))
                }
                call.respond(mapOf("syncedBranches" to updated))
            }

            // ---- Stars / watches ----
            get("/star") {
                val (repo, _) = call.repoOr404(call.parameters["owner"]!!, call.parameters["repo"]!!)
                val user = call.requireViewRepo(s, repo)
                call.respond(StarStatusDto(user != null && s.db.stars().isStarred(user.id, repo.id), s.db.stars().countForRepo(repo.id)))
            }
            post("/star") {
                val (repo, _) = call.repoOr404(call.parameters["owner"]!!, call.parameters["repo"]!!)
                val user = call.requireUser(s)
                call.requirePrimary(s)
                call.requireViewRepo(s, repo)
                s.db.stars().insert(StarEntity(user.id, repo.id))
                call.respond(StarStatusDto(true, s.db.stars().countForRepo(repo.id)))
            }
            delete("/star") {
                val (repo, _) = call.repoOr404(call.parameters["owner"]!!, call.parameters["repo"]!!)
                val user = call.requireUser(s)
                call.requirePrimary(s)
                s.db.stars().delete(user.id, repo.id)
                call.respond(StarStatusDto(false, s.db.stars().countForRepo(repo.id)))
            }
            get("/watch") {
                val (repo, _) = call.repoOr404(call.parameters["owner"]!!, call.parameters["repo"]!!)
                val user = call.requireViewRepo(s, repo)
                call.respond(WatchStatusDto(user != null && s.db.watches().isWatching(user.id, repo.id)))
            }
            post("/watch") {
                val (repo, _) = call.repoOr404(call.parameters["owner"]!!, call.parameters["repo"]!!)
                val user = call.requireUser(s)
                call.requirePrimary(s)
                call.requireViewRepo(s, repo)
                s.db.watches().insert(WatchEntity(user.id, repo.id))
                call.respond(WatchStatusDto(true))
            }
            delete("/watch") {
                val (repo, _) = call.repoOr404(call.parameters["owner"]!!, call.parameters["repo"]!!)
                val user = call.requireUser(s)
                call.requirePrimary(s)
                call.requireViewRepo(s, repo)
                s.db.watches().delete(user.id, repo.id)
                call.respond(WatchStatusDto(false))
            }

            patch {
                val (repo, _) = call.repoOr404(call.parameters["owner"]!!, call.parameters["repo"]!!)
                call.requireManageRepo(s, repo)
                val body = call.receive<UpdateRepoRequest>()
                val updated = repo.copy(
                    description = body.description ?: repo.description,
                    visibility = body.visibility?.let { runCatching { Visibility.valueOf(it.uppercase()) }.getOrNull() } ?: repo.visibility,
                    updatedAt = System.currentTimeMillis(),
                )
                s.db.repos().update(updated)
                call.respond(HttpStatusCode.NoContent)
            }
            delete {
                val (repo, owner) = call.repoOr404(call.parameters["owner"]!!, call.parameters["repo"]!!)
                call.requireManageRepo(s, repo)
                runCatching { s.git.delete(owner, repo.name) }
                s.db.issues().deleteAllComments(repo.id)
                s.db.issues().deleteAllLabels(repo.id)
                s.db.issues().deleteAll(repo.id)
                s.db.pullRequests().deleteAllComments(repo.id)
                s.db.pullRequests().deleteAll(repo.id)
                s.db.releases().deleteAllAssets(repo.id)
                s.db.releases().deleteAll(repo.id)
                s.db.webhooks().deleteAll(repo.id)
                s.db.collaborators().deleteAll(repo.id)
                s.db.teamRepos().deleteAllForRepo(repo.id)
                s.db.stars().deleteAllForRepo(repo.id)
                s.db.watches().deleteAllForRepo(repo.id)
                s.db.activities().deleteAllForRepo(repo.id)
                s.db.labels().deleteAll(repo.id)
                s.db.repos().delete(repo.id)
                runCatching { s.lfs.deleteForRepo(repo.id) }
                runCatching { java.io.File(s.storage.assetsRoot, repo.id.toString()).deleteRecursively() }
                call.respond(HttpStatusCode.NoContent)
            }

            get("/tree") {
                val (repo, owner) = call.repoOr404(call.parameters["owner"]!!, call.parameters["repo"]!!)
                call.requireViewRepo(s, repo)
                val ref = call.request.queryParameters["ref"] ?: repo.defaultBranch
                val path = call.request.queryParameters["path"] ?: ""
                try {
                    call.respond(s.git.listTree(owner, repo.name, ref, path).map {
                        FileEntryDto(it.name, it.path, it.isDirectory, it.size, it.sha)
                    })
                } catch (e: GitException) {
                    call.respond(HttpStatusCode.NotFound, ErrorDto(e.message ?: "Ref not found"))
                }
            }
            get("/blob") {
                val (repo, owner) = call.repoOr404(call.parameters["owner"]!!, call.parameters["repo"]!!)
                call.requireViewRepo(s, repo)
                val ref = call.request.queryParameters["ref"] ?: repo.defaultBranch
                val path = call.request.queryParameters["path"] ?: return@get call.respond(HttpStatusCode.BadRequest, ErrorDto("path required"))
                val bytes = s.git.readBlob(owner, repo.name, ref, path)
                    ?: return@get call.respond(HttpStatusCode.NotFound, ErrorDto("File not found"))
                call.respond(BlobDto(path, Base64.getEncoder().encodeToString(bytes), bytes.size.toLong()))
            }
            get("/commits") {
                val (repo, owner) = call.repoOr404(call.parameters["owner"]!!, call.parameters["repo"]!!)
                call.requireViewRepo(s, repo)
                val ref = call.request.queryParameters["ref"] ?: repo.defaultBranch
                val path = call.request.queryParameters["path"]
                val limit = call.request.queryParameters["limit"]?.toIntOrNull() ?: 100
                try {
                    call.respond(s.git.listCommits(owner, repo.name, ref, path, limit).map {
                        CommitDto(it.sha, it.shortSha, it.message, it.shortMessage, it.authorName, it.authorEmail, it.authorTime, it.parentShas)
                    })
                } catch (e: GitException) {
                    call.respond(HttpStatusCode.NotFound, ErrorDto(e.message ?: "Ref not found"))
                }
            }
            get("/commits/{sha}") {
                val (repo, owner) = call.repoOr404(call.parameters["owner"]!!, call.parameters["repo"]!!)
                call.requireViewRepo(s, repo)
                try {
                    val c = s.git.getCommit(owner, repo.name, call.parameters["sha"]!!)
                    call.respond(CommitDto(c.sha, c.shortSha, c.message, c.shortMessage, c.authorName, c.authorEmail, c.authorTime, c.parentShas))
                } catch (e: GitException) {
                    call.respond(HttpStatusCode.NotFound, ErrorDto(e.message ?: "Commit not found"))
                }
            }
            get("/diff") {
                val (repo, owner) = call.repoOr404(call.parameters["owner"]!!, call.parameters["repo"]!!)
                call.requireViewRepo(s, repo)
                val from = call.request.queryParameters["from"] ?: return@get call.respond(HttpStatusCode.BadRequest, ErrorDto("from required"))
                val to = call.request.queryParameters["to"] ?: return@get call.respond(HttpStatusCode.BadRequest, ErrorDto("to required"))
                try {
                    call.respond(s.git.diff(owner, repo.name, from, to).map {
                        DiffFileDto(it.path, it.oldPath, it.newPath, it.changeType, it.patch)
                    })
                } catch (e: GitException) {
                    call.respond(HttpStatusCode.BadRequest, ErrorDto(e.message ?: "Diff failed"))
                }
            }
            get("/branches") {
                val (repo, owner) = call.repoOr404(call.parameters["owner"]!!, call.parameters["repo"]!!)
                call.requireViewRepo(s, repo)
                call.respond(s.git.listBranches(owner, repo.name).map { BranchDto(it.name, it.sha) })
            }
            get("/tags") {
                val (repo, owner) = call.repoOr404(call.parameters["owner"]!!, call.parameters["repo"]!!)
                call.requireViewRepo(s, repo)
                call.respond(s.git.listTags(owner, repo.name).map { TagDto(it.name, it.sha) })
            }
            post("/tags") {
                val (repo, owner) = call.repoOr404(call.parameters["owner"]!!, call.parameters["repo"]!!)
                call.requireWriteRepo(s, repo)
                val body = call.receive<CreateTagRequest>()
                try {
                    val sha = s.git.createTag(owner, repo.name, body.name, body.ref)
                    call.respond(HttpStatusCode.Created, TagDto(body.name, sha))
                } catch (e: GitException) {
                    call.respond(HttpStatusCode.BadRequest, ErrorDto(e.message ?: "Tag creation failed"))
                }
            }
            delete("/tags/{name}") {
                val (repo, owner) = call.repoOr404(call.parameters["owner"]!!, call.parameters["repo"]!!)
                call.requireWriteRepo(s, repo)
                s.git.deleteTag(owner, repo.name, call.parameters["name"]!!)
                call.respond(HttpStatusCode.NoContent)
            }
            get("/lfs") {
                val (repo, _) = call.repoOr404(call.parameters["owner"]!!, call.parameters["repo"]!!)
                call.requireViewRepo(s, repo)
                call.respond(lfsStatusDto(s, repo.id))
            }
            get("/collaborators") {
                val (repo, _) = call.repoOr404(call.parameters["owner"]!!, call.parameters["repo"]!!)
                call.requireManageRepo(s, repo)
                call.respond(s.db.collaborators().byRepo(repo.id).mapNotNull { c ->
                    s.db.users().byId(c.userId)?.let { CollaboratorDto(it.id, it.username, c.role.name) }
                })
            }
            put("/collaborators/{username}") {
                val (repo, _) = call.repoOr404(call.parameters["owner"]!!, call.parameters["repo"]!!)
                call.requireManageRepo(s, repo)
                val target = s.db.users().byUsername(call.parameters["username"]!!)
                    ?: return@put call.respond(HttpStatusCode.NotFound, ErrorDto("User not found"))
                val body = call.receive<UpsertCollaboratorRequest>()
                val role = runCatching { CollaboratorRole.valueOf(body.role.uppercase()) }.getOrNull()
                    ?: return@put call.respond(HttpStatusCode.BadRequest, ErrorDto("Invalid role"))
                s.db.collaborators().upsert(CollaboratorEntity(repo.id, target.id, role))
                call.respond(CollaboratorDto(target.id, target.username, role.name))
            }
            delete("/collaborators/{username}") {
                val (repo, _) = call.repoOr404(call.parameters["owner"]!!, call.parameters["repo"]!!)
                call.requireManageRepo(s, repo)
                val target = s.db.users().byUsername(call.parameters["username"]!!)
                    ?: return@delete call.respond(HttpStatusCode.NotFound, ErrorDto("User not found"))
                s.db.collaborators().delete(repo.id, target.id)
                call.respond(HttpStatusCode.NoContent)
            }
            post("/upload") {
                val (repo, owner) = call.repoOr404(call.parameters["owner"]!!, call.parameters["repo"]!!)
                val user = call.requireWriteRepo(s, repo)
                val multipart = call.receiveMultipart()
                var archive: ByteArray? = null
                var filename = ""
                multipart.forEachPart { part ->
                    if (part is PartData.FileItem) {
                        filename = part.originalFileName ?: "upload.zip"
                        archive = part.provider().readRemaining().readByteArray()
                    }
                    part.dispose()
                }
                val bytes = archive ?: return@post call.respond(HttpStatusCode.BadRequest, ErrorDto("No file uploaded"))
                val isTarGz = filename.endsWith(".tar.gz", ignoreCase = true) || filename.endsWith(".tgz", ignoreCase = true)
                try {
                    val sha = s.git.commitArchive(owner, repo.name, bytes, isTarGz, "Web upload: $filename", user.username, "${user.username}@pocketgit.local")
                    s.db.repos().update(repo.copy(updatedAt = System.currentTimeMillis()))
                    call.respond(HttpStatusCode.Created, mapOf("sha" to sha))
                } catch (e: GitException) {
                    call.respond(HttpStatusCode.BadRequest, ErrorDto(e.message ?: "Upload failed"))
                }
            }
            get("/archive") {
                val (repo, owner) = call.repoOr404(call.parameters["owner"]!!, call.parameters["repo"]!!)
                call.requireViewRepo(s, repo)
                val ref = call.request.queryParameters["ref"] ?: repo.defaultBranch
                try {
                    val bytes = s.git.archiveZip(owner, repo.name, ref)
                    val safeRef = ref.replace(Regex("[^A-Za-z0-9._-]"), "_")
                    call.response.header(HttpHeaders.ContentDisposition, "attachment; filename=\"${repo.name}-$safeRef.zip\"")
                    call.response.header(HttpHeaders.CacheControl, "no-store")
                    call.respondBytes(bytes, ContentType.parse("application/zip"))
                } catch (e: GitException) {
                    call.respond(HttpStatusCode.NotFound, ErrorDto(e.message ?: "Ref not found"))
                }
            }

            // ---- Issues ----
            get("/issues") {
                val (repo, _) = call.repoOr404(call.parameters["owner"]!!, call.parameters["repo"]!!)
                call.requireViewRepo(s, repo)
                val state = call.request.queryParameters["state"]
                val issues = s.db.issues().byRepo(repo.id)
                    .filter { state == null || state == "all" || it.state.name.lowercase() == state }
                call.respond(issues.map { issue ->
                    val author = s.db.users().byId(issue.authorId)?.username ?: ""
                    s.issueDto(issue, author)
                })
            }
            post("/issues") {
                val (repo, _) = call.repoOr404(call.parameters["owner"]!!, call.parameters["repo"]!!)
                val user = call.requireAnyView(s, repo)
                call.requirePrimary(s)
                val body = call.receive<CreateIssueRequest>()
                val number = s.db.repos().nextIssueNumber(repo.id) + 1
                val id = s.db.issues().insert(
                    IssueEntity(repoId = repo.id, number = number, authorId = user.id, title = body.title, body = body.body)
                )
                s.recordActivity(repo.id, user.id, "ISSUE_OPENED", "${user.username} opened issue #$number: ${body.title}")
                call.respond(HttpStatusCode.Created, s.issueDto(IssueEntity(id, repo.id, number, user.id, body.title, body.body), user.username))
            }
            get("/issues/{number}") {
                val (repo, _) = call.repoOr404(call.parameters["owner"]!!, call.parameters["repo"]!!)
                call.requireViewRepo(s, repo)
                val issue = s.db.issues().byRepo(repo.id).firstOrNull { it.number == (call.parameters["number"]?.toIntOrNull() ?: -1) }
                    ?: return@get call.respond(HttpStatusCode.NotFound, ErrorDto("Issue not found"))
                val author = s.db.users().byId(issue.authorId)?.username ?: ""
                call.respond(s.issueDto(issue, author))
            }
            patch("/issues/{number}") {
                val (repo, _) = call.repoOr404(call.parameters["owner"]!!, call.parameters["repo"]!!)
                val issue = s.db.issues().byRepo(repo.id).firstOrNull { it.number == (call.parameters["number"]?.toIntOrNull() ?: -1) }
                    ?: return@patch call.respond(HttpStatusCode.NotFound, ErrorDto("Issue not found"))
                val user = call.requireUser(s)
                if (user.id != issue.authorId && !s.auth.canManageRepo(user, repo)) {
                    return@patch call.respond(HttpStatusCode.Forbidden, ErrorDto("Only the author or repo admin can edit"))
                }
                call.requirePrimary(s)
                val body = call.receive<UpdateIssueRequest>()
                val updated = issue.copy(
                    title = body.title ?: issue.title,
                    body = body.body ?: issue.body,
                    state = body.state?.let { runCatching { IssueState.valueOf(it.uppercase()) }.getOrNull() } ?: issue.state,
                    updatedAt = System.currentTimeMillis(),
                )
                s.db.issues().update(updated)
                call.respond(HttpStatusCode.NoContent)
            }
            post("/issues/{number}/comments") {
                val (repo, _) = call.repoOr404(call.parameters["owner"]!!, call.parameters["repo"]!!)
                val issue = s.db.issues().byRepo(repo.id).firstOrNull { it.number == (call.parameters["number"]?.toIntOrNull() ?: -1) }
                    ?: return@post call.respond(HttpStatusCode.NotFound, ErrorDto("Issue not found"))
                val user = call.requireAnyView(s, repo)
                call.requirePrimary(s)
                val body = call.receive<CreateCommentRequest>()
                val id = s.db.issues().insertComment(IssueCommentEntity(issueId = issue.id, authorId = user.id, body = body.body))
                s.recordActivity(repo.id, user.id, "ISSUE_COMMENTED", "${user.username} commented on issue #${issue.number}")
                call.respond(HttpStatusCode.Created, CommentDto(id, user.id, user.username, body.body, System.currentTimeMillis()))
            }
            get("/issues/{number}/comments") {
                val (repo, _) = call.repoOr404(call.parameters["owner"]!!, call.parameters["repo"]!!)
                call.requireViewRepo(s, repo)
                val issue = s.db.issues().byRepo(repo.id).firstOrNull { it.number == (call.parameters["number"]?.toIntOrNull() ?: -1) }
                    ?: return@get call.respond(HttpStatusCode.NotFound, ErrorDto("Issue not found"))
                call.respond(s.db.issues().comments(issue.id).map { c ->
                    CommentDto(c.id, c.authorId, s.db.users().byId(c.authorId)?.username ?: "", c.body, c.createdAt)
                })
            }
            put("/issues/{number}/labels") {
                val (repo, _) = call.repoOr404(call.parameters["owner"]!!, call.parameters["repo"]!!)
                val issue = s.db.issues().byRepo(repo.id).firstOrNull { it.number == (call.parameters["number"]?.toIntOrNull() ?: -1) }
                    ?: return@put call.respond(HttpStatusCode.NotFound, ErrorDto("Issue not found"))
                val user = call.requireUser(s)
                if (user.id != issue.authorId && !s.auth.canManageRepo(user, repo)) {
                    return@put call.respond(HttpStatusCode.Forbidden, ErrorDto("Only the author or repo admin can set labels"))
                }
                call.requirePrimary(s)
                val body = call.receive<SetIssueLabelsRequest>()
                s.db.labels().clearForIssue(issue.id)
                for (name in body.labels) s.db.labels().addToIssue(IssueLabelEntity(issue.id, name))
                call.respond(HttpStatusCode.NoContent)
            }
            get("/issues/{number}/labels") {
                val (repo, _) = call.repoOr404(call.parameters["owner"]!!, call.parameters["repo"]!!)
                call.requireViewRepo(s, repo)
                val issue = s.db.issues().byRepo(repo.id).firstOrNull { it.number == (call.parameters["number"]?.toIntOrNull() ?: -1) }
                    ?: return@get call.respond(HttpStatusCode.NotFound, ErrorDto("Issue not found"))
                call.respond(s.db.labels().forIssue(issue.id))
            }
            get("/labels") {
                val (repo, _) = call.repoOr404(call.parameters["owner"]!!, call.parameters["repo"]!!)
                call.requireViewRepo(s, repo)
                call.respond(s.db.labels().byRepo(repo.id).map { LabelDto(it.name, it.color) })
            }
            post("/labels") {
                val (repo, _) = call.repoOr404(call.parameters["owner"]!!, call.parameters["repo"]!!)
                call.requireManageRepo(s, repo)
                val body = call.receive<CreateLabelRequest>()
                s.db.labels().upsert(LabelEntity(repo.id, body.name, body.color))
                call.respond(HttpStatusCode.Created, LabelDto(body.name, body.color))
            }

            // ---- Pull requests ----
            get("/pulls") {
                val (repo, _) = call.repoOr404(call.parameters["owner"]!!, call.parameters["repo"]!!)
                call.requireViewRepo(s, repo)
                val state = call.request.queryParameters["state"]
                call.respond(
                    s.db.pullRequests().byRepo(repo.id)
                        .filter { state == null || state == "all" || it.state.name.lowercase() == state }
                        .map { pr -> s.prDto(pr, s.db.users().byId(pr.authorId)?.username ?: "") },
                )
            }
            post("/pulls") {
                val (repo, owner) = call.repoOr404(call.parameters["owner"]!!, call.parameters["repo"]!!)
                val user = call.requireUser(s)
                call.requirePrimary(s)
                val body = call.receive<CreatePullRequestRequest>()
                if (body.headBranch == body.baseBranch) {
                    return@post call.respond(HttpStatusCode.BadRequest, ErrorDto("Head and base branches must differ"))
                }
                // Cross-repo (fork) PRs: head lives in another repo the
                // author can view; same-repo PRs need write access here.
                var headRepoId: Long? = null
                if (!body.headOwner.isNullOrBlank() && !body.headRepo.isNullOrBlank()) {
                    val (headRepo, _) = runCatching { s.requireRepo(body.headOwner, body.headRepo) }
                        .getOrElse { return@post call.respond(HttpStatusCode.NotFound, ErrorDto("Head repository not found")) }
                    if (!s.auth.canView(user, headRepo)) {
                        return@post call.respond(HttpStatusCode.Forbidden, ErrorDto("Access denied to head repository"))
                    }
                    if (s.git.resolveCommit(body.headOwner, body.headRepo, body.headBranch) == null ||
                        s.git.resolveCommit(owner, repo.name, body.baseBranch) == null
                    ) {
                        return@post call.respond(HttpStatusCode.BadRequest, ErrorDto("Head or base branch not found"))
                    }
                    headRepoId = headRepo.id
                } else {
                    call.requireWriteRepo(s, repo)
                    if (s.git.resolveCommit(owner, repo.name, body.headBranch) == null ||
                        s.git.resolveCommit(owner, repo.name, body.baseBranch) == null
                    ) {
                        return@post call.respond(HttpStatusCode.BadRequest, ErrorDto("Head or base branch not found"))
                    }
                }
                val number = s.db.repos().nextPrNumber(repo.id) + 1
                val id = s.db.pullRequests().insert(
                    PullRequestEntity(
                        repoId = repo.id, number = number, authorId = user.id, title = body.title,
                        body = body.body, headBranch = body.headBranch, baseBranch = body.baseBranch,
                        headRepoId = headRepoId,
                    )
                )
                s.recordActivity(repo.id, user.id, "PR_OPENED", "${user.username} opened pull request #$number: ${body.title}")
                call.respond(
                    HttpStatusCode.Created,
                    s.prDto(PullRequestEntity(id, repo.id, number, user.id, body.title, body.body, body.headBranch, body.baseBranch, headRepoId), user.username),
                )
            }
            get("/pulls/{number}") {
                val (repo, _) = call.repoOr404(call.parameters["owner"]!!, call.parameters["repo"]!!)
                call.requireViewRepo(s, repo)
                val pr = s.db.pullRequests().byRepo(repo.id).firstOrNull { it.number == (call.parameters["number"]?.toIntOrNull() ?: -1) }
                    ?: return@get call.respond(HttpStatusCode.NotFound, ErrorDto("Pull request not found"))
                call.respond(s.prDto(pr, s.db.users().byId(pr.authorId)?.username ?: ""))
            }
            get("/pulls/{number}/diff") {
                val (repo, owner) = call.repoOr404(call.parameters["owner"]!!, call.parameters["repo"]!!)
                call.requireViewRepo(s, repo)
                val pr = s.db.pullRequests().byRepo(repo.id).firstOrNull { it.number == (call.parameters["number"]?.toIntOrNull() ?: -1) }
                    ?: return@get call.respond(HttpStatusCode.NotFound, ErrorDto("Pull request not found"))
                try {
                    val headOwner = pr.headRepoId?.let { s.db.repos().byId(it)?.let { head -> s.ownerNameFor(head) } } ?: owner
                    val headRepo = pr.headRepoId?.let { s.db.repos().byId(it)?.name } ?: repo.name
                    call.respond(
                        s.git.diffCrossRepo(owner, repo.name, headOwner, headRepo, pr.baseBranch, pr.headBranch).map {
                            DiffFileDto(it.path, it.oldPath, it.newPath, it.changeType, it.patch)
                        },
                    )
                } catch (e: GitException) {
                    call.respond(HttpStatusCode.BadRequest, ErrorDto(e.message ?: "Diff failed"))
                }
            }
            post("/pulls/{number}/comments") {
                val (repo, _) = call.repoOr404(call.parameters["owner"]!!, call.parameters["repo"]!!)
                val pr = s.db.pullRequests().byRepo(repo.id).firstOrNull { it.number == (call.parameters["number"]?.toIntOrNull() ?: -1) }
                    ?: return@post call.respond(HttpStatusCode.NotFound, ErrorDto("Pull request not found"))
                val user = call.requireAnyView(s, repo)
                call.requirePrimary(s)
                val body = call.receive<CreateCommentRequest>()
                val id = s.db.pullRequests().insertComment(PrCommentEntity(pullRequestId = pr.id, authorId = user.id, body = body.body))
                s.recordActivity(repo.id, user.id, "PR_COMMENTED", "${user.username} commented on pull request #${pr.number}")
                call.respond(HttpStatusCode.Created, CommentDto(id, user.id, user.username, body.body, System.currentTimeMillis()))
            }
            get("/pulls/{number}/comments") {
                val (repo, _) = call.repoOr404(call.parameters["owner"]!!, call.parameters["repo"]!!)
                call.requireViewRepo(s, repo)
                val pr = s.db.pullRequests().byRepo(repo.id).firstOrNull { it.number == (call.parameters["number"]?.toIntOrNull() ?: -1) }
                    ?: return@get call.respond(HttpStatusCode.NotFound, ErrorDto("Pull request not found"))
                call.respond(s.db.pullRequests().comments(pr.id).map { c ->
                    CommentDto(c.id, c.authorId, s.db.users().byId(c.authorId)?.username ?: "", c.body, c.createdAt)
                })
            }
            post("/pulls/{number}/merge") {
                val (repo, owner) = call.repoOr404(call.parameters["owner"]!!, call.parameters["repo"]!!)
                val user = call.requireWriteRepo(s, repo)
                val pr = s.db.pullRequests().byRepo(repo.id).firstOrNull { it.number == (call.parameters["number"]?.toIntOrNull() ?: -1) }
                    ?: return@post call.respond(HttpStatusCode.NotFound, ErrorDto("Pull request not found"))
                if (pr.state != PullRequestState.OPEN) {
                    return@post call.respond(HttpStatusCode.Conflict, ErrorDto("Pull request is not open"))
                }
                val message = "Merge pull request #${pr.number}: ${pr.headBranch} into ${pr.baseBranch}"
                val mergedSha = try {
                    if (pr.headRepoId != null) {
                        val headRepo = s.db.repos().byId(pr.headRepoId)
                            ?: return@post call.respond(HttpStatusCode.NotFound, ErrorDto("Head repository not found"))
                        val headOwner = s.ownerNameFor(headRepo)
                            ?: return@post call.respond(HttpStatusCode.NotFound, ErrorDto("Head repository owner not found"))
                        s.git.mergeCrossRepo(
                            owner, repo.name, headOwner, headRepo.name,
                            pr.baseBranch, pr.headBranch, user.username, "${user.username}@pocketgit.local", message,
                        )
                    } else {
                        val baseSha = s.git.resolveCommit(owner, repo.name, pr.baseBranch)?.name()
                        val headSha = s.git.resolveCommit(owner, repo.name, pr.headBranch)?.name()
                        if (baseSha != null && headSha != null && s.git.isAncestor(owner, repo.name, baseSha, headSha)) {
                            s.git.mergeBranches(owner, repo.name, pr.baseBranch, pr.headBranch, user.username, "${user.username}@pocketgit.local", message)
                        } else {
                            try {
                                s.git.mergeBranches(owner, repo.name, pr.baseBranch, pr.headBranch, user.username, "${user.username}@pocketgit.local", message)
                            } catch (_: GitException) {
                                s.git.mergeCommit(owner, repo.name, pr.baseBranch, pr.headBranch, user.username, "${user.username}@pocketgit.local", message)
                            }
                        }
                    }
                } catch (e: GitException) {
                    return@post call.respond(HttpStatusCode.Conflict, ErrorDto(e.message ?: "Merge failed"))
                }
                s.db.pullRequests().update(pr.copy(state = PullRequestState.MERGED, mergedSha = mergedSha, mergedBy = user.id, updatedAt = System.currentTimeMillis()))
                s.db.repos().update(repo.copy(updatedAt = System.currentTimeMillis()))
                s.recordActivity(repo.id, user.id, "PR_MERGED", "${user.username} merged pull request #${pr.number}: ${pr.headBranch} into ${pr.baseBranch}")
                call.respond(MergeResultDto(merged = true, sha = mergedSha))
            }

            // ---- Releases ----
            get("/releases") {
                val (repo, _) = call.repoOr404(call.parameters["owner"]!!, call.parameters["repo"]!!)
                call.requireViewRepo(s, repo)
                call.respond(s.db.releases().byRepo(repo.id).map { s.releaseDto(it) })
            }
            post("/releases") {
                val (repo, owner) = call.repoOr404(call.parameters["owner"]!!, call.parameters["repo"]!!)
                val user = call.requireWriteRepo(s, repo)
                val body = call.receive<CreateReleaseRequest>()
                if (body.tag.isBlank()) {
                    return@post call.respond(HttpStatusCode.BadRequest, ErrorDto("Tag is required"))
                }
                if (s.db.releases().byTag(repo.id, body.tag) != null) {
                    return@post call.respond(HttpStatusCode.Conflict, ErrorDto("A release for tag '${body.tag}' already exists"))
                }
                runCatching { s.git.createTag(owner, repo.name, body.tag, repo.defaultBranch) }
                val id = s.db.releases().insert(
                    ReleaseEntity(repoId = repo.id, authorId = user.id, tag = body.tag, name = body.name, body = body.body)
                )
                s.recordActivity(repo.id, user.id, "RELEASE_CREATED", "${user.username} created release ${body.tag}")
                call.respond(HttpStatusCode.Created, s.releaseDto(ReleaseEntity(id, repo.id, user.id, body.tag, body.name, body.body)))
            }
            get("/releases/{tag}") {
                val (repo, _) = call.repoOr404(call.parameters["owner"]!!, call.parameters["repo"]!!)
                call.requireViewRepo(s, repo)
                val release = s.db.releases().byTag(repo.id, call.parameters["tag"]!!)
                    ?: return@get call.respond(HttpStatusCode.NotFound, ErrorDto("Release not found"))
                call.respond(
                    ReleaseDetailDto(
                        s.releaseDto(release),
                        s.db.releases().assets(release.id).map { ReleaseAssetDto(it.id, it.filename, it.sizeBytes, it.createdAt) },
                    )
                )
            }
            post("/releases/{tag}/assets") {
                val (repo, owner) = call.repoOr404(call.parameters["owner"]!!, call.parameters["repo"]!!)
                val user = call.requireWriteRepo(s, repo)
                val release = s.db.releases().byTag(repo.id, call.parameters["tag"]!!)
                    ?: return@post call.respond(HttpStatusCode.NotFound, ErrorDto("Release not found"))
                val multipart = call.receiveMultipart()
                var stored: ReleaseAssetDto? = null
                multipart.forEachPart { part ->
                    if (part is PartData.FileItem) {
                        // Never trust the multipart filename: strip any path
                        // components so an uploaded name cannot escape the
                        // release-assets directory. Prefix the storage path
                        // to keep same-named assets from overwriting.
                        val filename = java.io.File(
                            (part.originalFileName ?: "asset.bin").replace('\\', '/')
                        ).name.trim().takeIf { it.isNotEmpty() && it != "." && it != ".." } ?: "asset.bin"
                        val relative = "${repo.id}/${release.id}/${System.currentTimeMillis()}-$filename"
                        val dest = java.io.File(s.storage.assetsRoot, relative).canonicalFile
                        if (!dest.path.startsWith(s.storage.assetsRoot.canonicalPath + java.io.File.separator)) {
                            part.dispose()
                            return@forEachPart
                        }
                        dest.parentFile?.mkdirs()
                        dest.writeBytes(part.provider().readRemaining().readByteArray())
                        val id = s.db.releases().insertAsset(
                            ReleaseAssetEntity(releaseId = release.id, filename = filename, sizeBytes = dest.length(), storagePath = relative)
                        )
                        stored = ReleaseAssetDto(id, filename, dest.length(), System.currentTimeMillis())
                    }
                    part.dispose()
                }
                val result = stored ?: return@post call.respond(HttpStatusCode.BadRequest, ErrorDto("No file uploaded"))
                call.respond(HttpStatusCode.Created, result)
            }
            get("/releases/{tag}/assets/{assetId}/download") {
                val (repo, _) = call.repoOr404(call.parameters["owner"]!!, call.parameters["repo"]!!)
                call.requireViewRepo(s, repo)
                val release = s.db.releases().byTag(repo.id, call.parameters["tag"]!!)
                    ?: return@get call.respond(HttpStatusCode.NotFound, ErrorDto("Release not found"))
                val assetId = call.parameters["assetId"]?.toLongOrNull()
                    ?: return@get call.respond(HttpStatusCode.BadRequest)
                // Scope the lookup to this release (and therefore this repo)
                // instead of trusting a global asset id.
                val asset = s.db.releases().assets(release.id).firstOrNull { it.id == assetId }
                    ?: return@get call.respond(HttpStatusCode.NotFound, ErrorDto("Asset not found"))
                val file = java.io.File(s.storage.assetsRoot, asset.storagePath)
                if (!file.exists()) return@get call.respond(HttpStatusCode.NotFound, ErrorDto("Asset file missing"))
                call.respondFile(file)
            }

            // ---- Webhooks ----
            get("/webhooks") {
                val (repo, _) = call.repoOr404(call.parameters["owner"]!!, call.parameters["repo"]!!)
                call.requireManageRepo(s, repo)
                call.respond(s.db.webhooks().byRepo(repo.id).map { WebhookDto(it.id, it.repoId, it.url, it.events, it.enabled, it.createdAt) })
            }
            post("/webhooks") {
                val (repo, _) = call.repoOr404(call.parameters["owner"]!!, call.parameters["repo"]!!)
                call.requireManageRepo(s, repo)
                val body = call.receive<CreateWebhookRequest>()
                val id = s.db.webhooks().insert(
                    WebhookEntity(repoId = repo.id, url = body.url, secret = body.secret, events = body.events.joinToString(","))
                )
                call.respond(HttpStatusCode.Created, WebhookDto(id, repo.id, body.url, body.events.joinToString(","), true, System.currentTimeMillis()))
            }
            delete("/webhooks/{id}") {
                val (repo, _) = call.repoOr404(call.parameters["owner"]!!, call.parameters["repo"]!!)
                call.requireManageRepo(s, repo)
                val id = call.parameters["id"]?.toLongOrNull() ?: throw ApiException(HttpStatusCode.BadRequest, "Invalid id")
                val hook = s.db.webhooks().byId(id)
                if (hook == null || hook.repoId != repo.id) {
                    return@delete call.respond(HttpStatusCode.NotFound, ErrorDto("Webhook not found"))
                }
                s.db.webhooks().delete(id)
                call.respond(HttpStatusCode.NoContent)
            }
        }
    }

    route("/api/v1/search") {
        get {
            val query = call.request.queryParameters["q"]?.trim().orEmpty()
            if (query.isBlank()) return@get call.respond(SearchResultDto("repos"))
            val type = call.request.queryParameters["type"] ?: "repos"
            val user = call.resolveUser(s)
            val visible = s.db.repos().all().filter { s.auth.canView(user, it) }
            when (type) {
                "code" -> {
                    val hits = mutableListOf<CodeHitDto>()
                    for (repo in visible) {
                        val owner = s.ownerNameFor(repo) ?: continue
                        runCatching {
                            s.git.searchCode(owner, repo.name, repo.defaultBranch, query).take(10).forEach {
                                hits += CodeHitDto("${owner}/${repo.name}", it.path, it.sha, it.snippet)
                            }
                        }
                    }
                    call.respond(SearchResultDto("code", codeHits = hits))
                }
                "commits" -> {
                    val commits = mutableListOf<CommitDto>()
                    for (repo in visible) {
                        val owner = s.ownerNameFor(repo) ?: continue
                        runCatching {
                            s.git.searchCommits(owner, repo.name, query).take(10).forEach {
                                commits += CommitDto(it.sha, it.shortSha, it.message, it.shortMessage, it.authorName, it.authorEmail, it.authorTime, it.parentShas)
                            }
                        }
                    }
                    call.respond(SearchResultDto("commits", commits = commits))
                }
                else -> {
                    val needle = query.lowercase()
                    call.respond(
                        SearchResultDto(
                            "repos",
                            repos = visible.filter { it.name.lowercase().contains(needle) || it.description.lowercase().contains(needle) }
                                .map { repo -> s.repoDto(repo, s.ownerNameFor(repo) ?: "", user) },
                        )
                    )
                }
            }
        }
    }
}
