package com.pocketgit.host.server

import com.pocketgit.host.data.ErrorDto
import com.pocketgit.host.data.LfsObjectDto
import com.pocketgit.host.data.LfsStatusDto
import com.pocketgit.host.data.RepoEntity
import com.pocketgit.host.data.UserEntity
import com.pocketgit.host.data.httpPort
import com.pocketgit.host.data.httpsEnabled
import com.pocketgit.host.lfs.LfsObjectMismatchException
import com.pocketgit.host.lfs.LfsObjectTooLargeException
import com.pocketgit.host.lfs.isValidLfsOid
import com.pocketgit.host.util.Security
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val LfsJson = Json { ignoreUnknownKeys = true; encodeDefaults = false; explicitNulls = false }
private val LfsMediaType = ContentType.parse("application/vnd.git-lfs+json")
private val HOST_HEADER = Regex("""^[A-Za-z0-9.\-:\[\]]+$""")

@Serializable private data class LfsBatchRequest(val operation: String, val objects: List<LfsRequestObject> = emptyList())
@Serializable private data class LfsRequestObject(val oid: String, val size: Long)
@Serializable private data class LfsAction(val href: String)
@Serializable private data class LfsActions(val upload: LfsAction? = null, val download: LfsAction? = null)
@Serializable private data class LfsObjectError(val code: Int, val message: String)
@Serializable private data class LfsResponseObject(
    val oid: String, val size: Long, val actions: LfsActions? = null, val error: LfsObjectError? = null,
)
@Serializable private data class LfsBatchResponse(val transfer: String = "basic", val objects: List<LfsResponseObject>)
@Serializable private data class LfsUploadResult(val oid: String, val size: Long)

/**
 * Git LFS 2.x basic-transfer protocol, served beside smart HTTP:
 *
 *   POST /<owner>/<repo>.git/info/lfs/objects/batch
 *   PUT  /<owner>/<repo>.git/info/lfs/objects/<oid>
 *   GET  /<owner>/<repo>.git/info/lfs/objects/<oid>
 *
 * Credentials are the same as git HTTP (password, PAT, or a pairing token
 * for read-only replica access). Uploads require write access on a primary.
 * The batch response uses absolute URLs, built from the Host header and the
 * server's HTTPS setting, so it also works through the local TLS proxy.
 * Locking endpoints are intentionally out of scope for this single-user host.
 */
fun Route.lfsRoutes(s: ServerServices) {
    fun ApplicationCall.credentialToken(): String? =
        when (val h = Security.parseAuthorization(request.headers[HttpHeaders.Authorization])) {
            is Security.AuthHeader.Bearer -> h.token
            is Security.AuthHeader.Basic -> h.secret
            null -> null
        }

    suspend fun ApplicationCall.authUser(): UserEntity? =
        s.auth.authenticateGit(Security.parseAuthorization(request.headers[HttpHeaders.Authorization]))

    suspend fun ApplicationCall.requireLfsView(repo: RepoEntity): Boolean {
        credentialToken()?.let { if (s.isValidPairingToken(it)) return true }
        return s.auth.canView(authUser(), repo)
    }

    suspend fun ApplicationCall.requireLfsWrite(repo: RepoEntity): UserEntity? {
        if (s.isReplica()) return null
        val user = authUser() ?: return null
        return if (s.auth.canWrite(user, repo)) user else null
    }

    fun ApplicationCall.challenge() {
        response.header(HttpHeaders.WWWAuthenticate, "Basic realm=\"PocketGit\"")
        response.header("LFS-Authenticate", "Basic realm=\"PocketGit\"")
    }

    suspend fun ApplicationCall.findLfsRepo(): Pair<RepoEntity, String>? {
        val owner = parameters["owner"] ?: return null
        val raw = parameters["repo"] ?: return null
        if (!raw.endsWith(".git")) return null
        return s.findRepo(owner, raw.removeSuffix(".git"))
    }

    suspend fun ApplicationCall.lfsBaseUrl(owner: String, repo: String): String {
        val settings = s.db.settings()
        val scheme = if (settings.httpsEnabled()) "https" else "http"
        // The Host header names the address the client reached us on; only a
        // plain host[:port] is accepted from it.
        val host = request.headers[HttpHeaders.Host]?.trim()?.takeIf { HOST_HEADER.matches(it) }
            ?: "${localIpAddress()}:${settings.httpPort()}"
        return "$scheme://$host/$owner/$repo.git/info/lfs"
    }

    route("/{owner}/{repo}/info/lfs") {
        post("/objects/batch") {
            val found = call.findLfsRepo() ?: return@post call.respond(HttpStatusCode.NotFound, ErrorDto("Repository not found"))
            val (repo, _) = found
            // Git LFS POSTs application/vnd.git-lfs+json, which Ktor's
            // ContentNegotiation (registered for application/json) does not
            // decode. Parse this small body explicitly with the LFS JSON codec.
            val body = runCatching { LfsJson.decodeFromString<LfsBatchRequest>(call.receiveText()) }.getOrNull()
                ?: return@post call.respond(HttpStatusCode.BadRequest, ErrorDto("Invalid Git LFS batch request"))
            if (body.operation != "upload" && body.operation != "download") {
                return@post call.respond(HttpStatusCode.BadRequest, ErrorDto("Unsupported LFS operation"))
            }
            if (body.operation == "upload") {
                val user = call.authUser()
                if (user == null) {
                    call.challenge()
                    return@post call.respond(HttpStatusCode.Unauthorized, ErrorDto("Authentication required"))
                }
                if (s.isReplica() || !s.auth.canWrite(user, repo)) {
                    return@post call.respond(HttpStatusCode.Forbidden, ErrorDto("Write access required"))
                }
            } else if (!call.requireLfsView(repo)) {
                call.challenge()
                return@post call.respond(HttpStatusCode.Unauthorized, ErrorDto("Authentication required"))
            }

            if (body.objects.size > 1000) {
                return@post call.respond(HttpStatusCode.PayloadTooLarge, ErrorDto("Too many LFS objects in one batch"))
            }
            val base = call.lfsBaseUrl(call.parameters["owner"]!!, call.parameters["repo"]!!.removeSuffix(".git"))
            // One read of what this repository stores, instead of one per object (up to 1000 per batch).
            val stored = s.db.lfsObjects().byRepo(repo.id).mapTo(HashSet()) { it.oid }
            val results = body.objects.map { obj ->
                when {
                    !isValidLfsOid(obj.oid) -> LfsResponseObject(obj.oid, obj.size, error = LfsObjectError(422, "Invalid SHA-256 object id"))
                    obj.size < 0 -> LfsResponseObject(obj.oid, obj.size, error = LfsObjectError(422, "Invalid object size"))
                    obj.size > s.lfs.maxObjectBytes -> LfsResponseObject(
                        obj.oid, obj.size,
                        error = LfsObjectError(413, "Object exceeds the ${s.lfs.maxObjectBytes / (1024 * 1024)} MB limit"),
                    )
                    body.operation == "upload" && obj.oid in stored ->
                        LfsResponseObject(obj.oid, obj.size) // already stored: no upload action
                    body.operation == "upload" -> LfsResponseObject(
                        obj.oid, obj.size,
                        actions = LfsActions(upload = LfsAction("$base/objects/${obj.oid}")),
                    )
                    obj.oid in stored -> LfsResponseObject(
                        obj.oid, obj.size,
                        actions = LfsActions(download = LfsAction("$base/objects/${obj.oid}")),
                    )
                    else -> LfsResponseObject(obj.oid, obj.size, error = LfsObjectError(404, "Object does not exist on the server"))
                }
            }
            call.respondText(
                LfsJson.encodeToString(LfsBatchResponse(objects = results)),
                LfsMediaType, HttpStatusCode.OK,
            )
        }

        put("/objects/{oid}") {
            val found = call.findLfsRepo() ?: return@put call.respond(HttpStatusCode.NotFound, ErrorDto("Repository not found"))
            val (repo, _) = found
            val oid = call.parameters["oid"].orEmpty()
            if (!isValidLfsOid(oid)) return@put call.respond(HttpStatusCode.BadRequest, ErrorDto("Invalid LFS object id"))
            val user = call.authUser()
            if (user == null) {
                call.challenge()
                return@put call.respond(HttpStatusCode.Unauthorized, ErrorDto("Authentication required"))
            }
            if (s.isReplica() || !s.auth.canWrite(user, repo)) {
                return@put call.respond(HttpStatusCode.Forbidden, ErrorDto("Write access required"))
            }
            val declared = call.request.headers[HttpHeaders.ContentLength]?.toLongOrNull()
            if (declared != null && declared > s.lfs.maxObjectBytes) {
                return@put call.respond(HttpStatusCode.PayloadTooLarge, ErrorDto("Object exceeds the LFS upload limit"))
            }
            try {
                val size = s.lfs.upload(repo.id, oid, call.receiveStream())
                call.respond(HttpStatusCode.OK, LfsUploadResult(oid, size))
            } catch (e: LfsObjectTooLargeException) {
                call.respond(HttpStatusCode.PayloadTooLarge, ErrorDto(e.message ?: "Object too large"))
            } catch (e: LfsObjectMismatchException) {
                call.respond(HttpStatusCode.UnprocessableEntity, ErrorDto(e.message ?: "Hash mismatch"))
            } catch (e: IllegalArgumentException) {
                call.respond(HttpStatusCode.BadRequest, ErrorDto(e.message ?: "Invalid object"))
            } catch (e: java.io.IOException) {
                // No path or internal detail in the answer.
                call.respond(HttpStatusCode.InternalServerError, ErrorDto("Could not store object"))
            }
        }

        get("/objects/{oid}") {
            val found = call.findLfsRepo() ?: return@get call.respond(HttpStatusCode.NotFound, ErrorDto("Repository not found"))
            val (repo, _) = found
            if (!call.requireLfsView(repo)) {
                call.challenge()
                return@get call.respond(HttpStatusCode.Unauthorized, ErrorDto("Authentication required"))
            }
            val oid = call.parameters["oid"].orEmpty()
            if (!isValidLfsOid(oid)) return@get call.respond(HttpStatusCode.BadRequest, ErrorDto("Invalid LFS object id"))
            val obj = s.db.lfsObjects().find(repo.id, oid)
                ?: return@get call.respond(HttpStatusCode.NotFound, ErrorDto("LFS object not found"))
            val file = s.lfs.objectFile(repo.id, oid)
            if (!file.isFile) return@get call.respond(HttpStatusCode.NotFound, ErrorDto("LFS object file missing"))
            call.response.header(HttpHeaders.ContentLength, obj.size.toString())
            call.response.header(HttpHeaders.ETag, "\"${obj.oid}\"")
            call.response.header(HttpHeaders.ContentType, ContentType.Application.OctetStream.toString())
            call.respondFile(file)
        }
    }
}

/** Repository-level LFS inventory for the web repo LFS tab. */
suspend fun lfsStatusDto(s: ServerServices, repoId: Long): LfsStatusDto {
    val objects = s.db.lfsObjects().byRepo(repoId)
    return LfsStatusDto(
        objects = objects.map { LfsObjectDto(it.oid, it.size, it.createdAt) },
        totalBytes = objects.sumOf { it.size },
        limitBytes = s.lfs.maxObjectBytes,
    )
}
