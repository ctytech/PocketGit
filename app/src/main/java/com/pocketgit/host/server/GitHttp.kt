package com.pocketgit.host.server

import com.pocketgit.host.auth.AuthService
import com.pocketgit.host.data.RepoDao
import com.pocketgit.host.data.RepoEntity
import com.pocketgit.host.data.SettingsDao
import com.pocketgit.host.data.UserDao
import com.pocketgit.host.data.serverRole
import com.pocketgit.host.data.Visibility
import com.pocketgit.host.git.GitException
import com.pocketgit.host.git.GitService
import com.pocketgit.host.util.Security
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import org.eclipse.jgit.transport.PacketLineOut
import org.eclipse.jgit.transport.ReceiveCommand
import org.eclipse.jgit.transport.ReceivePack
import org.eclipse.jgit.transport.RefAdvertiser
import org.eclipse.jgit.transport.UploadPack
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/**
 * Git smart HTTP: info/refs + git-upload-pack / git-receive-pack, built
 * directly on JGit pack classes (no servlet container). Public repos allow
 * unauthenticated clone; push requires write permission. Replicas reject
 * pushes while they are replicas.
 */
fun Route.gitHttpRoutes(
    git: GitService,
    auth: AuthService,
    findRepo: suspend (owner: String, repoName: String) -> RepoEntity?,
    isValidBackupToken: suspend (String) -> Boolean,
    settings: SettingsDao,
    onPush: suspend (repoId: Long, owner: String, repo: String, summary: String) -> Unit,
) {
    suspend fun ApplicationCall.currentUser(): com.pocketgit.host.data.UserEntity? =
        auth.authenticateGit(Security.parseAuthorization(request.headers[HttpHeaders.Authorization]))

    fun ApplicationCall.credentialToken(): String? =
        when (val h = Security.parseAuthorization(request.headers[HttpHeaders.Authorization])) {
            is Security.AuthHeader.Bearer -> h.token
            is Security.AuthHeader.Basic -> h.secret
            null -> null
        }

    suspend fun ApplicationCall.requireView(repo: RepoEntity): Boolean {
        // A paired replica fetches every repo, including private and
        // org-owned ones, using the pairing token from the QR code. This
        // grant is read-only: requireWrite below still demands a real user
        // with write access (and the pairing token can never authenticate
        // as a user).
        credentialToken()?.let { token -> if (isValidBackupToken(token)) return true }
        val user = currentUser()
        return auth.canView(user, repo)
    }

    suspend fun ApplicationCall.requireWrite(repo: RepoEntity): Boolean {
        if (settings.serverRole() == com.pocketgit.host.data.ServerRole.REPLICA) return false
        val user = currentUser() ?: return false
        return auth.canWrite(user, repo)
    }

    // Match only the exact git endpoints. A tailcard (/{...}) here would
    // swallow every >=2-segment request — including SPA assets such as
    // /assets/index-*.js — and answer 404 before spaRoutes ever runs,
    // leaving the browser with only the static <title> from index.html.
    get("/{owner}/{repo}/info/refs") {
        val owner = call.parameters["owner"] ?: return@get call.respond(HttpStatusCode.BadRequest)
        val rawRepo = call.parameters["repo"] ?: return@get call.respond(HttpStatusCode.BadRequest)
        if (!rawRepo.endsWith(".git")) return@get call.respond(HttpStatusCode.NotFound)
        val repoName = rawRepo.removeSuffix(".git")
        val repo = findRepo(owner, repoName) ?: return@get call.respond(HttpStatusCode.NotFound, mapOf("error" to "Repository not found"))
        val service = call.request.queryParameters["service"]
            ?: return@get call.respond(HttpStatusCode.BadRequest, mapOf("error" to "Missing service parameter"))
        if (service != "git-upload-pack" && service != "git-receive-pack") {
            return@get call.respond(HttpStatusCode.BadRequest, mapOf("error" to "Unknown service: $service"))
        }
        val allowed = if (service == "git-upload-pack") call.requireView(repo) else call.requireWrite(repo)
        if (!allowed) {
            call.response.header(HttpHeaders.WWWAuthenticate, "Basic realm=\"PocketGit\"")
            return@get call.respond(HttpStatusCode.Unauthorized, mapOf("error" to "Authentication required"))
        }
        val repository = try { git.open(owner, repoName) } catch (_: GitException) {
            return@get call.respond(HttpStatusCode.NotFound)
        }
        repository.use { repoObj ->
            val out = ByteArrayOutputStream()
            val pLineOut = PacketLineOut(out)
            pLineOut.writeString("# service=$service\n")
            // Flush packet ("0000") separating the service announcement.
            out.write("0000".toByteArray(Charsets.US_ASCII))
            if (service == "git-upload-pack") {
                UploadPack(repoObj).sendAdvertisedRefs(RefAdvertiser.PacketLineOutRefAdvertiser(pLineOut))
            } else {
                ReceivePack(repoObj).sendAdvertisedRefs(RefAdvertiser.PacketLineOutRefAdvertiser(pLineOut))
            }
            pLineOut.flush()
            out.flush()
            // Close after every response: Android's HttpURLConnection can
            // hang reusing a keep-alive connection for the following POST
            // (observed in replica sync; desktop JVM clients are fine).
            call.response.header(HttpHeaders.Connection, "close")
            call.respondBytes(
                out.toByteArray(),
                contentType = ContentType.parse("application/x-$service-advertisement"),
                status = HttpStatusCode.OK,
            )
        }
    }

    // Exact endpoints only, for the same reason as the GET above: a
    // tailcard would shadow other 3+-segment POSTs.
    post("/{owner}/{repo}/{action}") {
        val owner = call.parameters["owner"] ?: return@post call.respond(HttpStatusCode.BadRequest)
        val rawRepo = call.parameters["repo"] ?: return@post call.respond(HttpStatusCode.BadRequest)
        if (!rawRepo.endsWith(".git")) return@post call.respond(HttpStatusCode.NotFound)
        val repoName = rawRepo.removeSuffix(".git")
        val repo = findRepo(owner, repoName) ?: return@post call.respond(HttpStatusCode.NotFound, mapOf("error" to "Repository not found"))
        val action = call.parameters["action"] ?: return@post call.respond(HttpStatusCode.NotFound)
        val isUpload = action == "git-upload-pack"
        val isReceive = action == "git-receive-pack"
        if (!isUpload && !isReceive) return@post call.respond(HttpStatusCode.NotFound)
        val allowed = if (isUpload) call.requireView(repo) else call.requireWrite(repo)
        if (!allowed) {
            call.response.header(HttpHeaders.WWWAuthenticate, "Basic realm=\"PocketGit\"")
            return@post call.respond(HttpStatusCode.Unauthorized, mapOf("error" to "Authentication required"))
        }
        val repository = try { git.open(owner, repoName) } catch (_: GitException) {
            return@post call.respond(HttpStatusCode.NotFound)
        }
        repository.use { repoObj ->
            // Buffered pack exchange: Ktor's raw outputStream streaming is not
            // exposed in 3.0.3, and phone repos are small enough for v1.
            // Read the whole request body first: feeding receiveStream()
            // directly to UploadPack corrupts packet-line parsing for
            // JGit clients (observed "Invalid packet line header").
            // JGit clients gzip POST bodies (Content-Encoding: gzip); Ktor
            // does not decompress request bodies, so undo it here.
                val raw = call.receiveStream().readAllBytes()
            val bodyBytes = if (
                call.request.headers[HttpHeaders.ContentEncoding]?.lowercase() == "gzip"
            ) {
                java.util.zip.GZIPInputStream(ByteArrayInputStream(raw)).readAllBytes()
            } else {
                raw
            }
            val input = ByteArrayInputStream(bodyBytes)
            val out = ByteArrayOutputStream()
            if (isUpload) {
                // HTTP smart protocol: wants come first, then NAK/packfile.
                // (Bi-directional pipe mode is for SSH and re-advertises refs.)
                UploadPack(repoObj).apply { setBiDirectionalPipe(false) }
                    .upload(input, out, ByteArrayOutputStream())
            } else {
                val pack = ReceivePack(repoObj)
                pack.setBiDirectionalPipe(false)
                pack.postReceiveHook = object : org.eclipse.jgit.transport.PostReceiveHook {
                    override fun onPostReceive(rp: ReceivePack, commands: Collection<ReceiveCommand>) {
                        val summary = commands.joinToString(", ") {
                            "${it.refName}: ${it.oldId?.name() ?: "0000"}..${it.newId?.name() ?: "0000"}"
                        }
                        kotlinx.coroutines.runBlocking { onPush(repo.id, owner, repoName, summary) }
                    }
                }
                pack.receive(input, out, ByteArrayOutputStream())
            }
            call.response.header(HttpHeaders.Connection, "close")
            call.respondBytes(
                out.toByteArray(),
                contentType = ContentType.parse(
                    if (isUpload) "application/x-git-upload-pack-result" else "application/x-git-receive-pack-result"
                ),
                status = HttpStatusCode.OK,
            )
        }
    }
}
