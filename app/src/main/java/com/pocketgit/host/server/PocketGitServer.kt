package com.pocketgit.host.server

import android.content.Context
import com.pocketgit.host.auth.AuthService
import com.pocketgit.host.backup.SyncEngine
import com.pocketgit.host.data.*
import com.pocketgit.host.git.GitService
import com.pocketgit.host.lfs.LfsStore
import com.pocketgit.host.storage.StorageManager
import com.pocketgit.host.util.Security
import io.ktor.http.HttpStatusCode
import io.ktor.http.ContentType
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.*
import io.ktor.server.engine.*
import io.ktor.server.netty.Netty
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.response.respond
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface

class ApiException(val status: HttpStatusCode, message: String) : Exception(message)

class LogBuffer {
    private val entries = ArrayDeque<LogEntryDto>()
    @Synchronized fun log(level: String, message: String) {
        entries.addLast(LogEntryDto(System.currentTimeMillis(), level, message))
        while (entries.size > 200) entries.removeFirst()
    }
    @Synchronized fun recent(): List<LogEntryDto> = entries.toList().reversed()
}

class ServerServices(
    val context: Context,
    val db: PocketGitDatabase,
    val git: GitService,
    val auth: AuthService,
    val storage: StorageManager,
    val lfs: LfsStore,
    val sync: SyncEngine,
    val webhooks: WebhookService,
    val logBuffer: LogBuffer,
) {
    suspend fun settings(): SettingsDao = db.settings()
    suspend fun serverRole(): ServerRole = db.settings().serverRole()
    suspend fun isReplica(): Boolean = serverRole() == ServerRole.REPLICA

    /**
     * True when [token] matches the token of any authorized backup peer on
     * this primary (one token per device, valid until that device is revoked).
     * Used by the backup API, git upload-pack and LFS download batches so a
     * replica can fetch private repos (read-only) as well as public ones.
     */
    suspend fun isValidPairingToken(token: String): Boolean {
        if (token.isBlank() || serverRole() != ServerRole.PRIMARY) return false
        val hash = Security.hashSecret(token)
        // Each authorized backup device has its own token. Deleting its
        // backup_peers row revokes snapshot, LFS and read-only git access
        // immediately, without affecting other replicas.
        return db.backupPeers().all().any { peer ->
            peer.tokenHash.isNotBlank() && Security.constantTimeEquals(hash, peer.tokenHash)
        }
    }

    /** True when [token] is the primary token this replica stored when paired. */
    suspend fun isValidReplicaToken(token: String): Boolean {
        val stored = db.settings().get(SettingsKeys.BACKUP_PRIMARY_TOKEN)?.takeIf { it.isNotBlank() } ?: return false
        return Security.constantTimeEquals(token, stored)
    }

    /** Display/git-directory name of a repo's owner: username or org name. */
    suspend fun ownerNameFor(repo: RepoEntity): String? =
        if (repo.ownerOrgId != null) db.orgs().byId(repo.ownerOrgId)?.name
        else db.users().byId(repo.ownerId)?.username

    suspend fun findRepo(owner: String, name: String): Pair<RepoEntity, String>? {
        val org = db.orgs().byName(owner)
        if (org != null) {
            val repo = db.repos().byOwnerOrgAndName(org.id, name) ?: return null
            return repo to org.name
        }
        val ownerUser = db.users().byUsername(owner) ?: return null
        val repo = db.repos().byOwnerAndName(ownerUser.id, name) ?: return null
        return repo to ownerUser.username
    }

    suspend fun requireRepo(owner: String, name: String): Pair<RepoEntity, String> =
        findRepo(owner, name) ?: throw ApiException(HttpStatusCode.NotFound, "Repository not found")

    suspend fun repoDto(repo: RepoEntity, ownerUsername: String, user: UserEntity? = null) = RepoDto(
        id = repo.id, ownerId = repo.ownerId, ownerUsername = ownerUsername, name = repo.name,
        description = repo.description, visibility = repo.visibility.name,
        ownerOrgId = repo.ownerOrgId, forkOfId = repo.forkOfId, forkNetworkId = repo.forkNetworkId,
        forkParent = repo.forkOfId?.let { parent -> db.repos().byId(parent)?.let { p -> "${ownerNameFor(p) ?: ""}/${p.name}" } },
        starCount = db.stars().countForRepo(repo.id),
        starred = user != null && db.stars().isStarred(user.id, repo.id),
        watching = user != null && db.watches().isWatching(user.id, repo.id),
        defaultBranch = repo.defaultBranch, createdAt = repo.createdAt, updatedAt = repo.updatedAt,
    )

    /** Best-effort activity recording: never break the caller's main flow. */
    suspend fun recordActivity(repoId: Long, actorId: Long, kind: String, summary: String) {
        runCatching {
            db.activities().insert(ActivityEntity(repoId = repoId, actorId = actorId, kind = kind, summary = summary))
        }
    }

    fun userDto(user: UserEntity) = UserDto(user.id, user.username, user.role.name, user.enabled, user.createdAt)
    fun issueDto(issue: IssueEntity, authorUsername: String) = IssueDto(
        id = issue.id, repoId = issue.repoId, number = issue.number, authorId = issue.authorId,
        authorUsername = authorUsername, title = issue.title, body = issue.body,
        state = issue.state.name, createdAt = issue.createdAt, updatedAt = issue.updatedAt,
    )
    suspend fun prDto(pr: PullRequestEntity, authorUsername: String) = PullRequestDto(
        id = pr.id, repoId = pr.repoId, number = pr.number, authorId = pr.authorId,
        authorUsername = authorUsername, title = pr.title, body = pr.body,
        headBranch = pr.headBranch, baseBranch = pr.baseBranch,
        headRepoId = pr.headRepoId,
        headOwner = pr.headRepoId?.let { db.repos().byId(it)?.let { head -> ownerNameFor(head) } },
        headRepo = pr.headRepoId?.let { db.repos().byId(it)?.name },
        state = pr.state.name,
        mergedSha = pr.mergedSha, createdAt = pr.createdAt, updatedAt = pr.updatedAt,
    )
    fun releaseDto(r: ReleaseEntity) = ReleaseDto(r.id, r.repoId, r.tag, r.name, r.body, r.createdAt)
}

/** Shared post-push handling: timestamp, webhooks, per-device replica notify. */
class PushHandler(private val services: ServerServices) {
    suspend fun handle(repoId: Long, owner: String, repo: String, summary: String) {
        services.logBuffer.log("INFO", "Push to $owner/$repo: $summary")
        // Git push handlers don't carry a resolved user id; record actor 0.
        runCatching { services.recordActivity(repoId, 0L, "PUSH", "Push to $owner/$repo: $summary") }
        runCatching {
            services.db.repos().byId(repoId)?.let { services.db.repos().update(it.copy(updatedAt = System.currentTimeMillis())) }
        }
        runCatching {
            val payload = """{"event":"push","repo":"$owner/$repo","summary":${Json.encodeToString<String>(summary)},"at":${System.currentTimeMillis()}}"""
            services.webhooks.deliverPush(repoId, payload)
        }
        if (services.serverRole() == ServerRole.PRIMARY) {
            services.db.backupPeers().all()
                .filter { it.url.isNotBlank() && it.token.isNotBlank() }
                .forEach { peer ->
                    services.sync.notifyReplica(peer.url, peer.token)
                }
        }
    }
}

fun localIpAddress(): String {
    // Prefer Wi-Fi/Ethernet addresses over cellular interfaces: the QR
    // pairing URL must be reachable from the other phone, and carrier
    // rmnet/ccmni addresses are not reachable from the LAN. Tailscale
    // (tun/utun) is the documented VPN fallback.
    fun score(name: String): Int = when {
        name.startsWith("wlan") -> 0
        name.startsWith("swlan") -> 1
        name.startsWith("eth") || name.startsWith("en") -> 2
        name.contains("tailscale") -> 3
        name.startsWith("tun") || name.startsWith("utun") -> 4
        name.startsWith("rmnet") || name.startsWith("ccmni") || name.startsWith("radio") -> 90
        name.startsWith("p2p") || name.startsWith("dummy") -> 99
        else -> 10
    }
    try {
        val candidates = mutableListOf<Pair<Int, String>>()
        for (iface in NetworkInterface.getNetworkInterfaces()) {
            if (!iface.isUp || iface.isLoopback) continue
            for (addr in iface.inetAddresses) {
                if (addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress) {
                    candidates += score(iface.name) to (addr.hostAddress ?: continue)
                }
            }
        }
        candidates.minWithOrNull(compareBy<Pair<Int, String>> { it.first }.thenBy { it.second })
            ?.let { return it.second }
    } catch (_: Exception) {
    }
    return "127.0.0.1"
}

/**
 * Embedded Ktor + sshd server, owned by PocketGitService.
 * Start/stop are idempotent; the sync timer runs only while started.
 */
class PocketGitServer(
    private val context: Context,
    private val services: ServerServices,
    private val sshServer: PocketGitSshServer,
    private val certFile: File,
    private val certPassword: CharArray = "pocketgit".toCharArray(),
) {
    private var engine: EmbeddedServer<*, *>? = null
    private var tlsProxy: TlsProxy? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _running = kotlinx.coroutines.flow.MutableStateFlow(false)
    val running = _running.asStateFlow()
    private var syncJob: Job? = null
    private val starting = java.util.concurrent.atomic.AtomicBoolean(false)

    private val pushHandler = PushHandler(services)
    private suspend fun onPush(repoId: Long, owner: String, repo: String, summary: String) =
        pushHandler.handle(repoId, owner, repo, summary)

    suspend fun start() {
        if (_running.value || !starting.compareAndSet(false, true)) return
        try {
            android.util.Log.i("PocketGit", "PocketGitServer.start() entered")
            val settings = services.db.settings()
            val port = settings.httpPort()
            val useHttps = settings.httpsEnabled()
            if (useHttps && !certFile.exists()) {
                CertGenerator.generate(certFile, certPassword, settings.serverName())
            }
            // HTTPS: Ktor binds loopback only and a JDK TLS proxy terminates
            // TLS on the public port (see TlsProxy).
            val loopbackPort = 18080
            val engineInstance = if (useHttps) {
                embeddedServer(Netty, port = loopbackPort, host = "127.0.0.1") { module() }
            } else {
                embeddedServer(Netty, port = port, host = "0.0.0.0") { module() }
            }
            android.util.Log.i("PocketGit", "Starting Ktor engine on port $port (https=$useHttps)")
            engineInstance.start(wait = false)
            android.util.Log.i("PocketGit", "Ktor engine started")
            engine = engineInstance
            if (useHttps) {
                val proxy = TlsProxy(listenPort = port, certFile = certFile, certPassword = certPassword, targetPort = loopbackPort)
                proxy.start()
                tlsProxy = proxy
            }
            runCatching { sshServer.start() }
                .onFailure {
                    android.util.Log.e("PocketGit", "SSH start failed", it)
                    services.logBuffer.log("ERROR", "SSH start failed: ${it.message}")
                }
            _running.value = true
            services.logBuffer.log("INFO", "PocketGit server started on ${if (useHttps) "https" else "http"}://$port (ssh ${settings.sshPort()})")
            syncJob?.cancel()
            syncJob = scope.launch {
                while (_running.value) {
                    val interval = services.db.settings().syncIntervalMinutes()
                    delay(interval * 60_000L)
                    if (!services.isReplica()) continue
                    val url = services.db.settings().get(SettingsKeys.BACKUP_PRIMARY_URL)
                    val token = services.db.settings().get(SettingsKeys.BACKUP_PRIMARY_TOKEN)
                    if (url.isNullOrBlank() || token.isNullOrBlank()) continue
                    val result = runCatching { services.sync.pullFromPrimary(url, token) }
                    val ok = result.isSuccess
                    services.db.settings().put(SettingEntity(SettingsKeys.BACKUP_LAST_SYNC_AT, System.currentTimeMillis().toString()))
                    services.db.settings().put(SettingEntity(SettingsKeys.BACKUP_LAST_SYNC_OK, ok.toString()))
                    services.logBuffer.log(
                        if (ok) "INFO" else "ERROR",
                        if (ok) "Replica sync succeeded (${result.getOrNull() ?: 0} repos)"
                        else "Replica sync failed: ${result.exceptionOrNull()?.message ?: "unknown error"}",
                    )
                }
            }
        } finally {
            starting.set(false)
        }
    }

    fun stop() {
        _running.value = false
        syncJob?.cancel()
        syncJob = null
        runCatching { tlsProxy?.stop() }
        tlsProxy = null
        runCatching { engine?.stop(2000, 2000) }
        engine = null
        sshServer.stop()
    }

    private fun Application.module() {
        install(ContentNegotiation) {
            json(Json { ignoreUnknownKeys = true; encodeDefaults = true })
            // Git LFS clients send Accept: application/vnd.git-lfs+json. Register
            // that media type too, otherwise even a 401 ErrorDto becomes 406.
            json(Json { ignoreUnknownKeys = true; encodeDefaults = true }, contentType = ContentType.parse("application/vnd.git-lfs+json"))
        }
        install(StatusPages) {
            exception<ApiException> { call, e ->
                call.respond(e.status, ErrorDto(e.message ?: "Error"))
            }
            exception<Throwable> { call, e ->
                android.util.Log.e("PocketGit", "Unhandled exception", e)
                services.logBuffer.log("ERROR", "${e::class.simpleName}: ${e.message}")
                call.respond(HttpStatusCode.InternalServerError, ErrorDto("Internal server error"))
            }
        }
        routing {
            apiRoutes(services)
            repoRoutes(services)
            orgRoutes(services)
            lfsRoutes(services)
            get("/api/v1/activity") {
                val user = call.requireUser(services)
                val followingOnly = call.request.queryParameters["scope"] == "following"
                val visibleIds = services.db.repos().all()
                    .filter {
                        services.auth.canView(user, it) &&
                            (!followingOnly || services.db.watches().isWatching(user.id, it.id))
                    }
                    .map { it.id }
                val events = if (visibleIds.isEmpty()) emptyList()
                    else services.db.activities().forRepos(visibleIds, 100)
                call.respond(
                    events.map { a ->
                        val repo = services.db.repos().byId(a.repoId)
                        ActivityDto(
                            id = a.id, repoId = a.repoId,
                            repo = repo?.let { "${services.ownerNameFor(it) ?: ""}/${it.name}" } ?: "",
                            actorUsername = if (a.actorId > 0) services.db.users().byId(a.actorId)?.username ?: "" else "",
                            kind = a.kind, summary = a.summary, createdAt = a.createdAt,
                        )
                    },
                )
            }
            gitHttpRoutes(
                git = services.git, auth = services.auth,
                findRepo = { owner, name -> services.findRepo(owner, name)?.first },
                isValidBackupToken = { services.isValidPairingToken(it) },
                settings = services.db.settings(),
                onPush = { repoId, owner, repo, summary -> onPush(repoId, owner, repo, summary) },
            )
            licensesRoute(services.context)
            spaRoutes(services.context)
        }
    }
}
