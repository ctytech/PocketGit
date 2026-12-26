package com.pocketgit.host.server

import android.content.Context
import com.pocketgit.host.BuildConfig
import com.pocketgit.host.auth.AuthService
import com.pocketgit.host.backup.REPLICA_URL_HEADER
import com.pocketgit.host.backup.REPLICA_NAME_HEADER
import com.pocketgit.host.data.*
import com.pocketgit.host.util.Security
import com.pocketgit.host.util.rootMessage
import com.pocketgit.host.util.safeChild
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException

suspend fun ApplicationCall.resolveUser(s: ServerServices): UserEntity? {
    val cookie = request.cookies[AuthService.SESSION_COOKIE]
    if (!cookie.isNullOrBlank()) {
        val user = s.auth.userForSessionToken(cookie)
        if (user != null) return user
    }
    val bearer = Security.parseAuthorization(request.headers[HttpHeaders.Authorization])
    if (bearer is Security.AuthHeader.Bearer) return s.auth.authenticateGit(bearer)
    return null
}

suspend fun ApplicationCall.requireUser(s: ServerServices): UserEntity =
    resolveUser(s) ?: throw ApiException(HttpStatusCode.Unauthorized, "Authentication required")

suspend fun ApplicationCall.requireAdmin(s: ServerServices): UserEntity {
    val user = requireUser(s)
    if (user.role != UserRole.ADMIN) throw ApiException(HttpStatusCode.Forbidden, "Admin required")
    return user
}

suspend fun ApplicationCall.requirePrimary(s: ServerServices) {
    if (s.isReplica()) throw ApiException(HttpStatusCode.Forbidden, "This device is a replica (read-only)")
}

suspend fun ApplicationCall.requireViewRepo(s: ServerServices, repo: RepoEntity): UserEntity? {
    val user = resolveUser(s)
    if (!s.auth.canView(user, repo)) throw ApiException(HttpStatusCode.Forbidden, "Access denied")
    return user
}

suspend fun ApplicationCall.requireWriteRepo(s: ServerServices, repo: RepoEntity): UserEntity {
    requirePrimary(s)
    val user = requireUser(s)
    if (!s.auth.canWrite(user, repo)) throw ApiException(HttpStatusCode.Forbidden, "Write access required")
    return user
}

suspend fun ApplicationCall.requireManageRepo(s: ServerServices, repo: RepoEntity): UserEntity {
    requirePrimary(s)
    val user = requireUser(s)
    if (!s.auth.canManageRepo(user, repo)) throw ApiException(HttpStatusCode.Forbidden, "Repository management requires owner or admin role")
    return user
}

suspend fun ApplicationCall.requireAnyView(s: ServerServices, repo: RepoEntity): UserEntity =
    requireUser(s).also { if (!s.auth.canView(it, repo)) throw ApiException(HttpStatusCode.Forbidden, "Access denied") }

fun Route.apiRoutes(s: ServerServices) {
    route("/api/v1") {
        get("/health") {
            val settings = s.db.settings()
            call.respond(HealthDto(
                ok = true, version = BuildConfig.VERSION_NAME, serverName = settings.serverName(),
                role = s.serverRole().name, httpPort = settings.httpPort(),
                sshPort = settings.sshPort(), httpsEnabled = settings.httpsEnabled(),
                sshHostKeyFingerprint = s.sshHostKeyFingerprint(),
            ))
        }

        route("/auth") {
            post("/login") {
                val body = call.receive<LoginRequest>()
                val user = s.auth.authenticate(body.username, body.password)
                    ?: return@post call.respond(HttpStatusCode.Unauthorized, ErrorDto("Invalid username or password"))
                // Every login adds a session; drop the ones that ran out.
                bestEffort { s.auth.pruneSessions() }
                val token = s.auth.createSession(user.id)
                // The session cookie only travels over TLS when the server has it.
                val secure = s.db.settings().httpsEnabled()
                call.response.cookies.append(
                    Cookie(
                        name = AuthService.SESSION_COOKIE, value = token, path = "/",
                        maxAge = (AuthService.SESSION_TTL_MS / 1000).toInt(), httpOnly = true, secure = secure,
                        extensions = mapOf("SameSite" to "Lax"),
                    )
                )
                call.respond(s.userDto(user))
            }
            post("/logout") {
                s.auth.destroySession(call.request.cookies[AuthService.SESSION_COOKIE])
                call.response.cookies.append(
                    Cookie(name = AuthService.SESSION_COOKIE, value = "", path = "/", maxAge = 0, httpOnly = true)
                )
                call.respond(HttpStatusCode.NoContent)
            }
            post("/register") {
                call.requirePrimary(s) // a replica's users are the primary's to manage
                try {
                    val body = call.receive<RegisterRequest>()
                    if (s.db.orgs().byName(body.username) != null) {
                        return@post call.respond(HttpStatusCode.Conflict, ErrorDto("Username already taken"))
                    }
                    val user = s.auth.registerWithInvite(body.inviteCode, body.username, body.password)
                    call.respond(HttpStatusCode.Created, s.userDto(user))
                } catch (e: IllegalArgumentException) {
                    call.respond(HttpStatusCode.BadRequest, ErrorDto(e.message ?: "Registration failed"))
                } catch (e: IllegalStateException) {
                    call.respond(HttpStatusCode.Conflict, ErrorDto(e.message ?: "Registration failed"))
                }
            }
            get("/me") { call.respond(s.userDto(call.requireUser(s))) }
        }

        route("/account") {
            get("/tokens") {
                val user = call.requireUser(s)
                call.respond(s.db.tokens().byUser(user.id).map { TokenDto(it.id, it.name, it.prefix, it.createdAt, it.lastUsedAt) })
            }
            post("/tokens") {
                val user = call.requireUser(s)
                call.requirePrimary(s)
                val body = call.receive<CreateTokenRequest>()
                val (id, raw) = s.auth.createPersonalAccessToken(user.id, body.name)
                call.respond(HttpStatusCode.Created, CreatedTokenDto(id, raw))
            }
            delete("/tokens/{id}") {
                val user = call.requireUser(s)
                call.requirePrimary(s)
                s.db.tokens().delete(call.parameters["id"]?.toLongOrNull() ?: throw ApiException(HttpStatusCode.BadRequest, "Invalid id"), user.id)
                call.respond(HttpStatusCode.NoContent)
            }
            get("/ssh-keys") {
                val user = call.requireUser(s)
                call.respond(s.db.sshKeys().byUser(user.id).map { SshKeyDto(it.id, it.title, it.publicKey, it.fingerprint, it.createdAt) })
            }
            post("/ssh-keys") {
                val user = call.requireUser(s)
                call.requirePrimary(s)
                val body = call.receive<CreateSshKeyRequest>()
                try {
                    val key = s.auth.addSshKey(user.id, body.title, body.publicKey)
                    call.respond(HttpStatusCode.Created, SshKeyDto(key.id, key.title, key.publicKey, key.fingerprint, key.createdAt))
                } catch (e: IllegalArgumentException) {
                    call.respond(HttpStatusCode.BadRequest, ErrorDto(e.message ?: "Invalid SSH key"))
                }
            }
            delete("/ssh-keys/{id}") {
                val user = call.requireUser(s)
                call.requirePrimary(s)
                s.db.sshKeys().delete(call.parameters["id"]?.toLongOrNull() ?: throw ApiException(HttpStatusCode.BadRequest, "Invalid id"), user.id)
                call.respond(HttpStatusCode.NoContent)
            }
        }

        route("/admin") {
            get("/users") {
                call.requireAdmin(s)
                call.respond(s.db.users().all().map { s.userDto(it) })
            }
            post("/users/{id}/disable") {
                val admin = call.requireAdmin(s); call.requirePrimary(s)
                val user = s.db.users().byId(call.parameters["id"]?.toLongOrNull() ?: throw ApiException(HttpStatusCode.BadRequest, "Invalid id"))
                    ?: throw ApiException(HttpStatusCode.NotFound, "User not found")
                if (user.id == admin.id) throw ApiException(HttpStatusCode.BadRequest, "Cannot disable yourself")
                s.db.users().update(user.copy(enabled = false))
                call.respond(HttpStatusCode.NoContent)
            }
            post("/users/{id}/enable") {
                call.requireAdmin(s); call.requirePrimary(s)
                val user = s.db.users().byId(call.parameters["id"]?.toLongOrNull() ?: throw ApiException(HttpStatusCode.BadRequest, "Invalid id"))
                    ?: throw ApiException(HttpStatusCode.NotFound, "User not found")
                s.db.users().update(user.copy(enabled = true))
                call.respond(HttpStatusCode.NoContent)
            }
            get("/invites") {
                call.requireAdmin(s)
                call.respond(s.db.invites().all().map { InviteDto(it.id, it.createdBy, it.createdAt, it.expiresAt, it.usedBy) })
            }
            post("/invites") {
                val admin = call.requireAdmin(s); call.requirePrimary(s)
                val (id, code) = s.auth.createInvite(admin.id)
                val invite = s.db.invites().byHash(Security.hashSecret(code))
                call.respond(HttpStatusCode.Created, CreatedInviteDto(id, code, invite?.expiresAt ?: System.currentTimeMillis() + AuthService.INVITE_TTL_MS))
            }
            delete("/invites/{id}") {
                call.requireAdmin(s); call.requirePrimary(s)
                s.db.invites().delete(call.parameters["id"]?.toLongOrNull() ?: throw ApiException(HttpStatusCode.BadRequest, "Invalid id"))
                call.respond(HttpStatusCode.NoContent)
            }
            get("/server") {
                call.requireAdmin(s)
                val settings = s.db.settings()
                val usage = s.storage.measure(s.db)
                call.respond(
                    ServerStatusDto(
                        running = true,
                        httpPort = settings.httpPort(),
                        httpsEnabled = settings.httpsEnabled(),
                        sshPort = settings.sshPort(),
                        serverRole = s.serverRole().name,
                        syncIntervalMinutes = settings.syncIntervalMinutes(),
                        storagePath = s.storage.workingRoot.absolutePath,
                        version = BuildConfig.VERSION_NAME,
                        localUrl = "${if (settings.httpsEnabled()) "https" else "http"}://${localIpAddress()}:${settings.httpPort()}",
                        storage = StorageStatsDto(
                            repoCount = usage.repoCount, gitBytes = usage.gitBytes,
                            lfsCount = usage.lfsCount, lfsBytes = usage.lfsBytes,
                            assetsBytes = usage.assetsBytes, freeBytes = usage.freeBytes,
                        ),
                        sshHostKeyFingerprint = s.sshHostKeyFingerprint(),
                    )
                )
            }
            patch("/server") {
                call.requireAdmin(s); call.requirePrimary(s)
                val body = call.receive<UpdateServerRequest>()
                val settings = s.db.settings()
                if (body.httpPort != null && body.httpPort !in 1..65535) {
                    throw ApiException(HttpStatusCode.BadRequest, "HTTP port must be 1-65535")
                }
                if (body.sshPort != null && body.sshPort !in 1..65535) {
                    throw ApiException(HttpStatusCode.BadRequest, "SSH port must be 1-65535")
                }
                if (body.syncIntervalMinutes != null && body.syncIntervalMinutes !in 1..1440) {
                    throw ApiException(HttpStatusCode.BadRequest, "Sync interval must be 1-1440 minutes")
                }
                if ((body.httpPort ?: settings.httpPort()) == (body.sshPort ?: settings.sshPort())) {
                    throw ApiException(HttpStatusCode.BadRequest, "HTTP and SSH ports must differ")
                }
                // Behind HTTPS the engine itself listens there, on loopback.
                if (body.httpPort == LOOPBACK_PORT) {
                    throw ApiException(HttpStatusCode.BadRequest, "HTTP port $LOOPBACK_PORT is reserved")
                }
                body.httpPort?.let { settings.put(SettingEntity(SettingsKeys.HTTP_PORT, it.toString())) }
                body.httpsEnabled?.let { settings.put(SettingEntity(SettingsKeys.HTTPS_ENABLED, it.toString())) }
                body.sshPort?.let { settings.put(SettingEntity(SettingsKeys.SSH_PORT, it.toString())) }
                body.syncIntervalMinutes?.let { settings.put(SettingEntity(SettingsKeys.SYNC_INTERVAL_MINUTES, it.toString())) }
                call.respond(HttpStatusCode.NoContent)
            }
            get("/backup") {
                call.requireAdmin(s)
                call.respond(s.db.backupPeers().all().map { PeerDto(it.id, it.label, it.url, it.pairedAt, it.lastSyncAt, it.lastSyncOk) })
            }
            post("/backup/pairing") {
                call.requireAdmin(s); call.requirePrimary(s)
                val token = Security.randomToken(24)
                val sequence = s.db.backupPeers().all().size + 1
                s.db.backupPeers().insert(
                    BackupPeerEntity(
                        label = "Backup device $sequence", url = "",
                        tokenHash = Security.hashSecret(token), token = token,
                    )
                )
                call.respond(
                    HttpStatusCode.Created,
                    PairingDto(
                        url = "${if (s.db.settings().httpsEnabled()) "https" else "http"}://${localIpAddress()}:${s.db.settings().httpPort()}",
                        token = token,
                        pin = s.pairingPin(),
                    ),
                )
            }
            delete("/backup/peers/{id}") {
                call.requireAdmin(s); call.requirePrimary(s)
                val id = call.parameters["id"]?.toLongOrNull()
                    ?: throw ApiException(HttpStatusCode.BadRequest, "Invalid backup device id")
                val peer = s.db.backupPeers().all().firstOrNull { it.id == id }
                    ?: return@delete call.respond(HttpStatusCode.NotFound, ErrorDto("Backup device not found"))
                s.db.backupPeers().delete(id)
                s.logBuffer.log("INFO", "Revoked backup access for ${peer.label}")
                call.respond(HttpStatusCode.NoContent)
            }
            get("/logs") {
                call.requireAdmin(s)
                call.respond(s.logBuffer.recent())
            }
        }
    }

    route("/backup/v1") {
        suspend fun ApplicationCall.bearer(): String? =
            (Security.parseAuthorization(request.headers[HttpHeaders.Authorization]) as? Security.AuthHeader.Bearer)?.token

        suspend fun ApplicationCall.requirePairingToken(): Boolean {
            val token = bearer() ?: return false
            return s.isValidPairingToken(token)
        }

        suspend fun ApplicationCall.requireReplicaToken(): Boolean {
            val token = bearer() ?: return false
            return s.isValidReplicaToken(token)
        }

        /**
         * Record the replica's own LAN URL (sent as a header on sync
         * requests) on the matching backup peer, so the primary can push
         * "sync now" notifications after subsequent pushes.
         */
        suspend fun ApplicationCall.recordReplicaContact(token: String) {
            val hash = Security.hashSecret(token)
            val reported = request.headers[REPLICA_URL_HEADER]?.trim()?.trimEnd('/')
            val safeUrl = reported?.takeIf {
                (it.startsWith("http://") || it.startsWith("https://")) &&
                    runCatching { java.net.URI(it).host }.getOrNull() != null
            }
            val now = System.currentTimeMillis()
            val deviceName = request.headers[REPLICA_NAME_HEADER]?.trim()?.take(64)?.takeIf { it.isNotBlank() }
            s.db.backupPeers().all().filter { it.tokenHash == hash }.forEach { peer ->
                s.db.backupPeers().update(peer.copy(
                    label = deviceName ?: peer.label,
                    url = safeUrl ?: peer.url,
                    lastSyncAt = now,
                    lastSyncOk = true,
                ))
            }
        }

        post("/sync-request") {
            if (!call.requireReplicaToken()) return@post call.respond(HttpStatusCode.Unauthorized, ErrorDto("Invalid backup token"))
            val url = s.db.settings().get(SettingsKeys.BACKUP_PRIMARY_URL) ?: return@post call.respond(HttpStatusCode.InternalServerError)
            val token = s.db.settings().get(SettingsKeys.BACKUP_PRIMARY_TOKEN) ?: return@post call.respond(HttpStatusCode.InternalServerError)
            s.backgroundScope.launch {
                // requestSync joins a running sync instead of queueing behind it.
                val outcome = try {
                    Result.success(s.sync.requestSync(url, token))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Result.failure(e)
                }
                val ok = outcome.isSuccess
                bestEffort { s.db.settings().put(SettingEntity(SettingsKeys.BACKUP_LAST_SYNC_AT, System.currentTimeMillis().toString())) }
                bestEffort { s.db.settings().put(SettingEntity(SettingsKeys.BACKUP_LAST_SYNC_OK, ok.toString())) }
                s.logBuffer.log(
                    if (ok) "INFO" else "ERROR",
                    if (ok) "Replica sync succeeded" else "Replica sync failed: ${outcome.exceptionOrNull()?.rootMessage ?: "unknown error"}",
                )
            }
            call.respond(HttpStatusCode.Accepted)
        }
        get("/snapshot") {
            if (!call.requirePairingToken()) return@get call.respond(HttpStatusCode.Unauthorized, ErrorDto("Invalid backup token"))
            call.recordReplicaContact(call.bearer() ?: "")
            call.respondText(s.sync.exportSnapshotJson(), ContentType.Application.Json)
        }
        get("/asset/{id}") {
            if (!call.requirePairingToken()) return@get call.respond(HttpStatusCode.Unauthorized, ErrorDto("Invalid backup token"))
            val asset = s.db.releases().assetById(call.parameters["id"]?.toLongOrNull() ?: return@get call.respond(HttpStatusCode.BadRequest))
                ?: return@get call.respond(HttpStatusCode.NotFound)
            // storagePath comes from a snapshot; it must stay inside the assets root.
            val file = safeChild(s.storage.assetsRoot, asset.storagePath)?.takeIf { it.isFile }
                ?: return@get call.respond(HttpStatusCode.NotFound)
            call.respondFile(file)
        }
        get("/lfs/{repoId}/{oid}") {
            if (!call.requirePairingToken()) return@get call.respond(HttpStatusCode.Unauthorized, ErrorDto("Invalid backup token"))
            val repoId = call.parameters["repoId"]?.toLongOrNull()
                ?: return@get call.respond(HttpStatusCode.BadRequest, ErrorDto("Invalid repository id"))
            val oid = call.parameters["oid"].orEmpty()
            if (!com.pocketgit.host.lfs.isValidLfsOid(oid)) {
                return@get call.respond(HttpStatusCode.BadRequest, ErrorDto("Invalid LFS object id"))
            }
            val obj = s.db.lfsObjects().find(repoId, oid) ?: return@get call.respond(HttpStatusCode.NotFound)
            val file = s.lfs.objectFile(repoId, oid)
            if (!file.isFile) return@get call.respond(HttpStatusCode.NotFound)
            call.response.header(HttpHeaders.ContentLength, obj.size.toString())
            call.respondFile(file)
        }
        post("/demote") {
            if (!call.requirePairingToken()) return@post call.respond(HttpStatusCode.Unauthorized, ErrorDto("Invalid backup token"))
            s.db.settings().put(SettingEntity(SettingsKeys.SERVER_ROLE, ServerRole.REPLICA.name))
            s.db.settings().put(SettingEntity(SettingsKeys.BACKUP_PAIRING_TOKEN, ""))
            s.db.settings().put(SettingEntity(SettingsKeys.BACKUP_PAIRING_TOKEN_HASH, ""))
            call.respond(HttpStatusCode.NoContent)
        }
        get("/status") {
            val ok = call.requirePairingToken() || call.requireReplicaToken()
            if (!ok) return@get call.respond(HttpStatusCode.Unauthorized, ErrorDto("Invalid backup token"))
            call.respond(mapOf("role" to s.serverRole().name))
        }
    }
}

/** APK asset holding THIRD_PARTY_NOTICES.md (copied by the syncNoticesAsset Gradle task). */
const val LICENSES_ASSET = "licenses.md"

/** Plain-text third-party notices, public like the other static assets. */
fun Route.licensesRoute(context: Context) {
    // Part of the APK, so it never changes while the process runs.
    val cache = AssetCache<String>(2 shl 20)
    get("/licenses.md") {
        val bytes = cache.get(LICENSES_ASSET) { runCatching { context.assets.open(LICENSES_ASSET).use { it.readBytes() } }.getOrNull() }
            ?: return@get call.respond(HttpStatusCode.NotFound, ErrorDto("Notices missing from this build"))
        call.response.header(HttpHeaders.CacheControl, "no-cache")
        call.respondBytes(bytes, ContentType.Text.Plain.withCharset(Charsets.UTF_8))
    }
}

fun Route.spaRoutes(context: Context) {
    // The bundle is asked for on every page load; it is read from the APK once.
    val cache = AssetCache<String>(8 shl 20)
    fun open(path: String): ByteArray? = cache.get(path) {
        runCatching { context.assets.open(path).use { it.readBytes() } }.getOrNull()
    }

    get("/{...}") {
        // Use the raw request path, not the tailcard parameter: Ktor 3's
        // "{...}" selector does not reliably expose its value via
        // call.parameters["..."], which left `path` empty and served
        // index.html for every URL (assets included).
        val path = call.request.path().trim('/')
        if (path.startsWith("api/") || path.startsWith("backup/") || path.contains(".git/") || path.endsWith(".git")) {
            return@get call.respond(HttpStatusCode.NotFound, ErrorDto("Not found"))
        }
        if (path.split('/').any { it == ".." || it.isEmpty() && path.isNotEmpty() }) return@get call.respond(HttpStatusCode.BadRequest)
        val assetPath = if (path.isEmpty()) "web/index.html" else "web/$path"
        if (path.startsWith("precompressed/")) return@get call.respond(HttpStatusCode.NotFound)
        val gzPath = if (path.isEmpty()) "web/precompressed/index.html.gzbin" else "web/precompressed/$path.gzbin"
        val gzBytes = if (acceptsGzip(call.request.headers[HttpHeaders.AcceptEncoding])) open(gzPath) else null
        val bytes = gzBytes ?: open(assetPath)
        if (bytes == null) {
            // Only extensionless paths are SPA routes; a missing .js/.css/…
            // asset must be a real 404, not index.html — serving HTML with
            // 200 for a <script type="module"> request makes the browser
            // refuse to execute it and render a blank page (title only).
            val isFileLike = path.substringAfterLast('.', "")
                .lowercase() in setOf("js", "css", "json", "svg", "png", "ico", "woff", "woff2", "map", "html", "txt", "xml")
            if (isFileLike || path.startsWith("assets/")) {
                android.util.Log.w("PocketGit", "SPA asset not found: $assetPath")
                return@get call.respond(HttpStatusCode.NotFound, ErrorDto("Asset not found: $path"))
            }
            val indexBytes = open("web/index.html")
                ?: return@get call.respond(HttpStatusCode.ServiceUnavailable, ErrorDto("Web UI not built yet. Run: cd web && npm run build"))
            call.response.header(HttpHeaders.CacheControl, "no-cache")
            return@get call.respondBytes(indexBytes, ContentType.Text.Html.withCharset(Charsets.UTF_8))
        }
        val contentType = when (assetPath.substringAfterLast('.', "")) {
            "html" -> ContentType.Text.Html.withCharset(Charsets.UTF_8)
            "js" -> ContentType.Application.JavaScript.withCharset(Charsets.UTF_8)
            "css" -> ContentType.parse("text/css").withCharset(Charsets.UTF_8)
            "json" -> ContentType.Application.Json
            "svg" -> ContentType.Image.SVG
            "png" -> ContentType.Image.PNG
            "ico" -> ContentType.Image.XIcon
            "woff2" -> ContentType.parse("font/woff2")
            "map" -> ContentType.Application.Json
            else -> ContentType.Application.OctetStream
        }
        call.response.header(HttpHeaders.Vary, "Accept-Encoding")
        if (gzBytes != null) call.response.header(HttpHeaders.ContentEncoding, "gzip")
        call.response.header(
            HttpHeaders.CacheControl,
            if (path.startsWith("assets/")) "public, max-age=31536000, immutable" else "no-cache",
        )
        call.respondBytes(bytes, contentType)
    }
}
