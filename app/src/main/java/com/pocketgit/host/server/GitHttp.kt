package com.pocketgit.host.server

import com.pocketgit.host.auth.AuthService
import com.pocketgit.host.data.RepoEntity
import com.pocketgit.host.data.UserEntity
import com.pocketgit.host.git.GitException
import com.pocketgit.host.git.GitService
import com.pocketgit.host.util.PayloadTooLargeException
import com.pocketgit.host.util.Security
import com.pocketgit.host.util.readBounded
import com.pocketgit.host.util.spoolToTemp
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import org.eclipse.jgit.lib.Repository
import org.eclipse.jgit.transport.PacketLineOut
import org.eclipse.jgit.transport.PostReceiveHook
import org.eclipse.jgit.transport.ReceiveCommand
import org.eclipse.jgit.transport.ReceivePack
import org.eclipse.jgit.transport.RefAdvertiser
import org.eclipse.jgit.transport.UploadPack
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.FileInputStream
import java.io.IOException
import java.io.OutputStream
import kotlin.coroutines.cancellation.CancellationException

/** Access granted to one request. [actorId] is 0 for the pairing token, which belongs to no user. */
private class GitGrant(val repo: RepoEntity, val owner: String, val actorId: Long)

/** A negotiation (want/have lines) is a few KB. Anything this large is a broken client or an attack. */
const val MAX_UPLOAD_PACK_REQUEST_BYTES = 16L * 1024 * 1024
/** Upper bound for one push; larger history belongs in Git LFS or several pushes. */
const val MAX_PUSH_BYTES = 1024L * 1024 * 1024

/**
 * Git smart HTTP: info/refs + git-upload-pack / git-receive-pack, built
 * directly on JGit pack classes (no servlet container). Public repos allow
 * unauthenticated clone; push requires write permission. Replicas reject
 * pushes while they are replicas.
 *
 * Both ends stream: a clone's pack is written to the response as JGit
 * produces it, and a push is spooled to a file before JGit reads it, so
 * neither is ever held in the heap as a whole.
 */
fun Route.gitHttpRoutes(
    git: GitService,
    auth: AuthService,
    /** The repository and its owner's canonical name; the URL may spell either in any case. */
    findRepo: suspend (owner: String, repoName: String) -> Pair<RepoEntity, String>?,
    isValidBackupToken: suspend (String) -> Boolean,
    isReplica: suspend () -> Boolean,
    log: (level: String, message: String) -> Unit,
    /** Runs after a push has landed and the client has been told. Slow follow-ups belong in the background. */
    onPush: suspend (actorId: Long, repoId: Long, owner: String, repo: String, summary: String) -> Unit,
) {
    suspend fun ApplicationCall.signedIn(): UserEntity? =
        auth.authenticateGit(Security.parseAuthorization(request.headers[HttpHeaders.Authorization]))

    fun ApplicationCall.credentialToken(): String? =
        when (val h = Security.parseAuthorization(request.headers[HttpHeaders.Authorization])) {
            is Security.AuthHeader.Bearer -> h.token
            is Security.AuthHeader.Basic -> h.secret
            null -> null
        }

    fun ApplicationCall.challenge() {
        response.header(HttpHeaders.WWWAuthenticate, "Basic realm=\"PocketGit\"")
    }

    suspend fun ApplicationCall.notFound() = respond(HttpStatusCode.NotFound, mapOf("error" to "Repository not found"))

    /** Checks access, answering the request itself (404/401/403) when it is denied. */
    suspend fun ApplicationCall.granted(owner: String, repoName: String, write: Boolean): GitGrant? {
        val found = findRepo(owner, repoName) ?: run { notFound(); return null }
        val (repo, canonicalOwner) = found
        if (write) {
            if (isReplica()) {
                respond(HttpStatusCode.Forbidden, mapOf("error" to "This device is a replica and accepts no pushes"))
                return null
            }
            val user = signedIn()
            if (user == null || !auth.canWrite(user, repo)) {
                challenge()
                respond(HttpStatusCode.Unauthorized, mapOf("error" to "Authentication required"))
                return null
            }
            return GitGrant(repo, canonicalOwner, user.id)
        }
        // A paired replica fetches every repo, including private and
        // org-owned ones, using the pairing token from the QR code. This
        // grant is read-only: the write path above demands a real user with
        // write access (and the pairing token can never authenticate as one).
        credentialToken()?.let { token -> if (isValidBackupToken(token)) return GitGrant(repo, canonicalOwner, 0L) }
        // canView lets a public repository through without a user.
        val user = signedIn()
        if (!auth.canView(user, repo)) {
            challenge()
            respond(HttpStatusCode.Unauthorized, mapOf("error" to "Authentication required"))
            return null
        }
        return GitGrant(repo, canonicalOwner, user?.id ?: 0L)
    }

    /** Opens the repository, or answers 404 when the working copy is missing from disk. */
    suspend fun ApplicationCall.openRepository(granted: GitGrant): Repository? =
        try { git.open(granted.owner, granted.repo.name) } catch (_: GitException) { notFound(); null }


    // Match only the exact git endpoints. A tailcard (/{...}) here would
    // swallow every >=2-segment request — including SPA assets such as
    // /assets/index-*.js — and answer 404 before spaRoutes ever runs,
    // leaving the browser with only the static <title> from index.html.
    get("/{owner}/{repo}/info/refs") {
        val owner = call.parameters["owner"]
        val rawRepo = call.parameters["repo"]
        if (owner.isNullOrBlank() || rawRepo.isNullOrBlank()) return@get call.respond(HttpStatusCode.BadRequest)
        if (!rawRepo.endsWith(".git")) return@get call.respond(HttpStatusCode.NotFound)
        val service = call.request.queryParameters["service"]
            ?: return@get call.respond(HttpStatusCode.BadRequest, mapOf("error" to "Missing service parameter"))
        val isUpload = service == "git-upload-pack"
        if (!isUpload && service != "git-receive-pack") {
            return@get call.respond(HttpStatusCode.BadRequest, mapOf("error" to "Unknown service: $service"))
        }
        val granted = call.granted(owner, rawRepo.removeSuffix(".git"), write = !isUpload) ?: return@get
        val advertisement = call.openRepository(granted)?.use { repoObj ->
            val out = ByteArrayOutputStream()
            val packets = PacketLineOut(out)
            packets.writeString("# service=$service\n")
            // Flush packet ("0000") separating the service announcement.
            out.write("0000".toByteArray(Charsets.US_ASCII))
            if (isUpload) UploadPack(repoObj).sendAdvertisedRefs(RefAdvertiser.PacketLineOutRefAdvertiser(packets))
            else ReceivePack(repoObj).sendAdvertisedRefs(RefAdvertiser.PacketLineOutRefAdvertiser(packets))
            out.toByteArray()
        } ?: return@get
        call.gitResponseHeaders()
        call.respondBytes(advertisement, contentType = ContentType.parse("application/x-$service-advertisement"))
    }

    // Exact endpoints only, for the same reason as the GET above: a
    // tailcard would shadow other 3+-segment POSTs.
    post("/{owner}/{repo}/{action}") {
        val owner = call.parameters["owner"]
        val rawRepo = call.parameters["repo"]
        if (owner.isNullOrBlank() || rawRepo.isNullOrBlank()) return@post call.respond(HttpStatusCode.BadRequest)
        if (!rawRepo.endsWith(".git")) return@post call.respond(HttpStatusCode.NotFound)
        val action = call.parameters["action"]
        val isUpload = action == "git-upload-pack"
        val isReceive = action == "git-receive-pack"
        if (!isUpload && !isReceive) return@post call.respond(HttpStatusCode.NotFound)
        val granted = call.granted(owner, rawRepo.removeSuffix(".git"), write = isReceive) ?: return@post
        call.openRepository(granted)?.use { repoObj ->
            if (isUpload) call.uploadPack(repoObj, log)
            else call.receivePack(git, repoObj, granted, log, onPush)
        }
    }
}

private suspend fun ApplicationCall.tooLarge(limit: Long) = respond(
    HttpStatusCode.PayloadTooLarge, mapOf("error" to "Request body exceeds the $limit-byte limit"),
)

private fun ApplicationCall.gitResponseHeaders() {
    // Git clients and proxies must never reuse an advertisement or a pack.
    response.header(HttpHeaders.CacheControl, "no-cache")
    // Close after every response: Android's HttpURLConnection can
    // hang reusing a keep-alive connection for the following POST
    // (observed in replica sync; desktop JVM clients are fine).
    response.header(HttpHeaders.Connection, "close")
}

/**
 * Serves a fetch. The request (want/have lines) is small and read whole;
 * the pack is streamed to the response as JGit writes it.
 */
private suspend fun ApplicationCall.uploadPack(repoObj: Repository, log: (level: String, message: String) -> Unit) {
    val request = try {
        readBounded(decodedBody(), MAX_UPLOAD_PACK_REQUEST_BYTES)
    } catch (_: PayloadTooLargeException) {
        return tooLarge(MAX_UPLOAD_PACK_REQUEST_BYTES)
    } catch (e: IOException) {
        // The client hung up while sending its request.
        return respond(HttpStatusCode.BadRequest, mapOf("error" to "Incomplete upload-pack request"))
    }
    gitResponseHeaders()
    val uploadPack = UploadPack(repoObj)
    uploadPack.setBiDirectionalPipe(false)
    val write: suspend (OutputStream) -> Unit = { out ->
        // HTTP smart protocol: wants come first, then NAK/packfile.
        // (Bi-directional pipe mode is for SSH and re-advertises refs.)
        uploadPack.upload(ByteArrayInputStream(request), out, ByteArrayOutputStream())
        out.flush()
    }
    try {
        respondOutputStream(contentType = ContentType.parse("application/x-git-upload-pack-result"), producer = write)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // Either the client disconnected mid-pack or its request was malformed.
        if (!response.isCommitted) respond(HttpStatusCode.BadRequest, mapOf("error" to "Malformed upload-pack request"))
        else log("WARN", "Upload-pack aborted: ${e.message ?: e::class.java.simpleName}")
    }
}

private fun pushSummary(commands: Collection<ReceiveCommand>): String =
    commands.joinToString(", ") { "${it.refName}: ${it.oldId?.name() ?: "0000"}..${it.newId?.name() ?: "0000"}" }

/**
 * Serves a push. The body is spooled to a temporary file (JGit indexes the
 * pack from there), and the status report goes back once the refs are
 * updated. [onPush] runs last, after the client has its answer.
 */
private suspend fun ApplicationCall.receivePack(
    git: GitService, repoObj: Repository, granted: GitGrant,
    log: (level: String, message: String) -> Unit,
    onPush: suspend (actorId: Long, repoId: Long, owner: String, repo: String, summary: String) -> Unit,
) {
    if ((declaredBodyBytes() ?: 0) > MAX_PUSH_BYTES) return tooLarge(MAX_PUSH_BYTES)
    val spooled = try {
        spoolToTemp(decodedBody(), "pocketgit-push", ".pack", MAX_PUSH_BYTES)
    } catch (_: PayloadTooLargeException) {
        return tooLarge(MAX_PUSH_BYTES)
    } catch (e: IOException) {
        return respond(HttpStatusCode.BadRequest, mapOf("error" to "Incomplete push"))
    }
    try {
        val report = ByteArrayOutputStream()
        val landed = ArrayList<ReceiveCommand>()
        val pack = ReceivePack(repoObj).apply {
            setBiDirectionalPipe(false)
            // A deleted default branch would leave HEAD dangling and the repo un-clonable.
            preReceiveHook = git.protectDefaultBranch(repoObj)
            // JGit calls this on the receiving thread before writing the report.
            postReceiveHook = PostReceiveHook { _, commands -> landed.addAll(commands) }
        }
        try {
            FileInputStream(spooled).use { pack.receive(it, report, ByteArrayOutputStream()) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            // A truncated or corrupt pack, or a client that gave up.
            if (!response.isCommitted) respond(HttpStatusCode.BadRequest, mapOf("error" to "Malformed push"))
            else log("WARN", "Push to ${granted.owner}/${granted.repo.name} aborted: ${e.message ?: e::class.java.simpleName}")
            return
        }
        gitResponseHeaders()
        respondBytes(report.toByteArray(), contentType = ContentType.parse("application/x-git-receive-pack-result"))
        if (landed.isNotEmpty()) onPush(granted.actorId, granted.repo.id, granted.owner, granted.repo.name, pushSummary(landed))
    } finally {
        spooled.delete()
    }
}
