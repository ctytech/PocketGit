package com.pocketgit.host.server

import android.content.Context
import com.pocketgit.host.auth.AuthService
import com.pocketgit.host.backup.SyncEngine
import com.pocketgit.host.data.*
import com.pocketgit.host.git.GitService
import com.pocketgit.host.lfs.LfsStore
import com.pocketgit.host.storage.StorageManager
import com.pocketgit.host.util.Security
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.*
import io.ktor.server.engine.*
import io.ktor.server.netty.Netty
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.response.respond
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.cancellation.CancellationException

class ApiException(val status: HttpStatusCode, message: String) : Exception(message)

/** The loopback port Ktor binds when the TLS proxy owns the public one. */
const val LOOPBACK_PORT = 18080

/**
 * Runs a side effect that must not break its caller (a push has already
 * landed by the time its webhook fires). Returns null when it failed.
 * Cancellation still propagates: a cancelled coroutine must not go on
 * writing as if nothing happened.
 */
inline fun <T> bestEffort(block: () -> T): T? = try {
    block()
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    null
}

class LogBuffer {
    // 200 entries: a long enough tail to diagnose a problem, small enough to show whole.
    private val capacity = 200
    private val entries = ArrayDeque<LogEntryDto>()
    private var nextId = 0L

    @Synchronized fun log(level: String, message: String) {
        entries.addLast(LogEntryDto(System.currentTimeMillis(), level, message, nextId++))
        while (entries.size > capacity) entries.removeFirst()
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
    /**
     * Work that must outlive the request that triggered it: webhook
     * deliveries and replica notifications, which talk to other hosts and
     * can be slow or unreachable.
     */
    val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Post-push bookkeeping, shared by the HTTP and SSH transports. */
    val pushHandler = PushHandler(this)

    /** SHA-256 of the HTTPS public key in use, offered to replicas in the pairing QR code. */
    var pairingPin: suspend () -> String? = { null }

    /** Fingerprint of the SSH host key, for a client to check on first connect. */
    var sshHostKeyFingerprint: suspend () -> String? = { null }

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

    /** Everything repository listings need, read once for a whole list instead of per repository. */
    class RepoLookups(
        val users: Map<Long, UserEntity>,
        val orgs: Map<Long, OrgEntity>,
        val reposById: Map<Long, RepoEntity>,
        val starCounts: Map<Long, Int>,
        val starred: Set<Long>,
        val watched: Set<Long>,
    )

    suspend fun repoLookups(user: UserEntity?): RepoLookups = RepoLookups(
        users = db.users().all().associateBy { it.id },
        orgs = db.orgs().all().associateBy { it.id },
        reposById = db.repos().all().associateBy { it.id },
        starCounts = db.stars().countsByRepo().associate { it.repoId to it.count },
        starred = user?.let { u -> db.stars().byUser(u.id).mapTo(HashSet()) { it.repoId } } ?: emptySet(),
        watched = user?.let { u -> db.watches().byUser(u.id).mapTo(HashSet()) { it.repoId } } ?: emptySet(),
    )

    fun repoDto(repo: RepoEntity, ownerUsername: String, lookups: RepoLookups): RepoDto = RepoDto(
        id = repo.id, ownerId = repo.ownerId, ownerUsername = ownerUsername, name = repo.name,
        description = repo.description, visibility = repo.visibility.name,
        ownerOrgId = repo.ownerOrgId, forkOfId = repo.forkOfId, forkNetworkId = repo.forkNetworkId,
        forkParent = repo.forkOfId?.let { lookups.reposById[it] }?.let { p -> "${ownerNameFor(p, lookups.users, lookups.orgs) ?: ""}/${p.name}" },
        starCount = lookups.starCounts[repo.id] ?: 0,
        starred = repo.id in lookups.starred,
        watching = repo.id in lookups.watched,
        defaultBranch = repo.defaultBranch, createdAt = repo.createdAt, updatedAt = repo.updatedAt,
    )

    suspend fun repoDto(repo: RepoEntity, ownerUsername: String, user: UserEntity? = null): RepoDto =
        repoDtos(listOf(repo), user).single()

    /** Six queries for the whole list, where the per-repository path cost six each. */
    suspend fun repoDtos(repos: List<RepoEntity>, user: UserEntity?): List<RepoDto> {
        val lookups = repoLookups(user)
        return repos.map { repoDto(it, ownerNameFor(it, lookups.users, lookups.orgs) ?: "", lookups) }
    }

    /** Best-effort activity recording: never break the caller's main flow. */
    suspend fun recordActivity(repoId: Long, actorId: Long, kind: String, summary: String) {
        bestEffort {
            db.activities().insert(ActivityEntity(repoId = repoId, actorId = actorId, kind = kind, summary = summary))
        }
    }

    /** [ownerNameFor] against maps the caller loaded once (users by id, orgs by id). */
    fun ownerNameFor(repo: RepoEntity, users: Map<Long, UserEntity>, orgs: Map<Long, OrgEntity>): String? =
        if (repo.ownerOrgId != null) orgs[repo.ownerOrgId]?.name else users[repo.ownerId]?.username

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
    /**
     * Bookkeeping after a push. The database writes finish before this
     * returns; deliveries and replica notifications leave with
     * [ServerServices.backgroundScope], so a slow or unreachable receiver
     * never holds the push response (or an SSH channel) open.
     */
    suspend fun handle(actorId: Long, repoId: Long, owner: String, repo: String, summary: String) {
        services.logBuffer.log("INFO", "Push to $owner/$repo: $summary")
        services.recordActivity(repoId, actorId, "PUSH", "Push to $owner/$repo: $summary")
        bestEffort {
            services.db.repos().byId(repoId)?.let { services.db.repos().update(it.copy(updatedAt = System.currentTimeMillis())) }
        }
        val payload = """{"event":"push","repo":"$owner/$repo","summary":${Json.encodeToString<String>(summary)},"at":${System.currentTimeMillis()}}"""
        services.backgroundScope.launch {
            bestEffort { services.webhooks.deliverPush(repoId, payload) }
            if (services.serverRole() == ServerRole.PRIMARY) {
                val peers = bestEffort { services.db.backupPeers().all() }.orEmpty()
                    .filter { it.url.isNotBlank() && it.token.isNotBlank() }
                for (peer in peers) bestEffort { services.sync.notifyReplica(peer.url, peer.token) }
            }
        }
    }
}

// Enumerating interfaces costs a few ms and the phone console asks on
// every refresh; a few seconds stale is plenty for a pairing URL.
private const val ADDRESS_CACHE_MS = 5_000L
private val addressCache = AtomicReference(0L to "127.0.0.1")

fun localIpAddress(): String {
    val (at, cached) = addressCache.get()
    val now = System.nanoTime() / 1_000_000
    if (now - at < ADDRESS_CACHE_MS) return cached
    val found = findLocalIpAddress()
    addressCache.set(now to found)
    return found
}

private fun findLocalIpAddress(): String {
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
 * The IPv4 addresses clients can reach this phone on: Wi-Fi, Ethernet and
 * VPN interfaces. Cellular and peer-to-peer links are left out: their
 * addresses change often and nobody reaches the server through them.
 */
internal fun servingAddresses(): List<InetAddress> = try {
    val out = mutableListOf<InetAddress>()
    for (iface in NetworkInterface.getNetworkInterfaces()) {
        if (!iface.isUp || iface.isLoopback) continue
        val name = iface.name
        if (name.startsWith("rmnet") || name.startsWith("ccmni") || name.startsWith("radio") ||
            name.startsWith("p2p") || name.startsWith("dummy")
        ) continue
        for (addr in iface.inetAddresses) {
            if (addr is Inet4Address && !addr.isLinkLocalAddress) out += addr
        }
    }
    out
} catch (_: Exception) {
    emptyList()
}

// How soon after start a paired replica syncs; gives Wi-Fi a moment to come up.
private const val FIRST_SYNC_DELAY_MS = 5_000L
// The sync loop wakes this often, so a changed interval applies within one tick.
private const val SYNC_TICK_MS = 30_000L
// Without an address change the certificate is checked this often, for expiry.
private const val CERTIFICATE_RECHECK_MS = 24L * 60 * 60 * 1000
// SQLite binds each id in an IN clause separately; stay well under its limit.
private const val QUERY_CHUNK = 400
private const val ACTIVITY_LIMIT = 100

/**
 * Embedded Ktor + sshd server, owned by PocketGitService.
 * Start/stop are idempotent and serialised; the sync timer runs only while
 * started.
 */
class PocketGitServer(
    private val context: Context,
    private val services: ServerServices,
    private val sshServer: PocketGitSshServer,
    private val certFile: File,
    private val certPassword: CharArray = "pocketgit".toCharArray(),
) {
    private var engine: EmbeddedServer<*, *>? = null
    @Volatile private var tlsProxy: TlsProxy? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _running = MutableStateFlow(false)
    val running = _running.asStateFlow()
    private var syncJob: Job? = null
    // One start or stop at a time: a stop that lands during a start waits
    // for it and then really shuts the engine down.
    private val lifecycle = Mutex()
    // Start and the sync loop both may rewrite the keystore; one at a time.
    private val certificateLock = Mutex()
    private var lastAddresses: List<InetAddress>? = null
    private var lastCertificateCheck = 0L

    private suspend fun onPush(actorId: Long, repoId: Long, owner: String, repo: String, summary: String) =
        services.pushHandler.handle(actorId, repoId, owner, repo, summary)

    /**
     * Starts the HTTP server (and SSH). Returns false, with nothing left
     * running and the reason in the log, when a port or the certificate
     * fails; true when it is up, including if it already was.
     */
    suspend fun start(): Boolean = lifecycle.withLock {
        if (_running.value) return true
        val settings = services.db.settings()
        val port = settings.httpPort()
        val useHttps = settings.httpsEnabled()
        var started: EmbeddedServer<*, *>? = null
        var proxy: TlsProxy? = null
        try {
            if (useHttps) certificateLock.withLock {
                CertGenerator.ensureValidKeystore(certFile, certPassword, settings.serverName(), servingAddresses())
            }
            // HTTPS: Ktor binds loopback only and a JDK TLS proxy terminates
            // TLS on the public port (see TlsProxy).
            val loopbackPort = LOOPBACK_PORT
            val instance = if (useHttps) {
                embeddedServer(Netty, port = loopbackPort, host = "127.0.0.1") { module() }
            } else {
                embeddedServer(Netty, port = port, host = "0.0.0.0") { module() }
            }
            started = instance
            instance.start(wait = false)
            if (useHttps) {
                val created = TlsProxy(listenPort = port, certFile = certFile, certPassword = certPassword, targetPort = loopbackPort)
                proxy = created
                created.start()
            }
        } catch (e: CancellationException) {
            shutDown(created = started, createdProxy = proxy)
            throw e
        } catch (e: Exception) {
            // A port already taken, or an unreadable certificate.
            android.util.Log.e("PocketGit", "Server start failed", e)
            val reason = e.message ?: e::class.java.simpleName
            services.logBuffer.log("ERROR", "Server start failed on port $port: $reason")
            // Whatever did come up must not linger on its port.
            shutDown(created = started, createdProxy = proxy)
            return false
        }
        engine = started
        tlsProxy = proxy
        try {
            sshServer.start()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.e("PocketGit", "SSH start failed", e)
            services.logBuffer.log("ERROR", "SSH start failed: ${e.message ?: e::class.java.simpleName}")
        }
        _running.value = true
        services.logBuffer.log("INFO", "PocketGit server started on ${if (useHttps) "https" else "http"}://$port (ssh ${settings.sshPort()})")
        startSyncLoop()
        true
    }

    /** Blocks until the engine is down; waits for a start that is in progress. */
    fun stop() = runBlocking {
        lifecycle.withLock {
            _running.value = false
            syncJob?.cancel()
            syncJob = null
            shutDown(engine, tlsProxy)
            engine = null
            tlsProxy = null
            runCatching { sshServer.stop() }
        }
    }

    /** Stops the parts given, best effort each, and never throws. */
    private fun shutDown(created: EmbeddedServer<*, *>?, createdProxy: TlsProxy?) {
        runCatching { createdProxy?.stop() }
        runCatching { created?.stop(2000, 2000) }
    }

    private fun startSyncLoop() {
        syncJob?.cancel()
        syncJob = scope.launch {
            delay(FIRST_SYNC_DELAY_MS)
            // Counted from the last sync this device made, so a restart does
            // not pull every repository again.
            var lastAttempt = services.db.settings().get(SettingsKeys.BACKUP_LAST_SYNC_AT)?.toLongOrNull() ?: 0L
            while (isActive) {
                val settings = services.db.settings()
                refreshCertificate(settings)
                val interval = settings.syncIntervalMinutes() * 60_000L
                val now = System.currentTimeMillis()
                if (now - lastAttempt >= interval) {
                    lastAttempt = now
                    if (services.isReplica()) syncOnce(settings)
                }
                delay(SYNC_TICK_MS)
            }
        }
    }

    /**
     * Reissues the HTTPS certificate, keeping its key, when the phone gained
     * an address it does not name. After a reboot the server regularly starts
     * before Wi-Fi has an address, and a moved phone has a new one; either
     * way a client connecting by address could not otherwise verify. The
     * proxy serves the new certificate from its next connection.
     */
    private suspend fun refreshCertificate(settings: SettingsDao) {
        if (!settings.httpsEnabled() || tlsProxy == null) return
        val now = System.currentTimeMillis()
        val addresses = servingAddresses()
        if (addresses == lastAddresses && now - lastCertificateCheck < CERTIFICATE_RECHECK_MS) return
        lastAddresses = addresses
        lastCertificateCheck = now
        // A failed write (full disk) must not take the sync loop down with it;
        // the old certificate keeps serving and the next check retries.
        val replaced = certificateLock.withLock {
            bestEffort { CertGenerator.ensureValidKeystore(certFile, certPassword, settings.serverName(), addresses) }
        }
        if (replaced == null) {
            services.logBuffer.log("ERROR", "Could not reissue the HTTPS certificate; the existing one stays in use")
        } else if (replaced) {
            tlsProxy?.certificateReplaced()
            val named = addresses.joinToString { it.hostAddress ?: "" }
            services.logBuffer.log("INFO", "HTTPS certificate issued for this phone's addresses: $named")
        }
    }

    private suspend fun syncOnce(settings: SettingsDao) {
        val url = settings.get(SettingsKeys.BACKUP_PRIMARY_URL)
        val token = settings.get(SettingsKeys.BACKUP_PRIMARY_TOKEN)
        if (url.isNullOrBlank() || token.isNullOrBlank()) return
        val result = try {
            Result.success(services.sync.pullFromPrimary(url, token))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
        val ok = result.isSuccess
        val now = System.currentTimeMillis()
        bestEffort { settings.put(SettingEntity(SettingsKeys.BACKUP_LAST_SYNC_AT, now.toString())) }
        bestEffort { settings.put(SettingEntity(SettingsKeys.BACKUP_LAST_SYNC_OK, ok.toString())) }
        services.logBuffer.log(
            if (ok) "INFO" else "ERROR",
            if (ok) "Replica sync succeeded (${result.getOrNull() ?: 0} repos)"
            else "Replica sync failed: ${result.exceptionOrNull()?.message ?: "unknown error"}",
        )
    }

    private fun Application.module() {
        // Netty runs the call pipeline on its event loop. Every handler here
        // reads SQLite or the object database, so move the pipeline to the
        // IO pool and keep the loop free to accept and pump other connections.
        intercept(ApplicationCallPipeline.Setup) {
            withContext(Dispatchers.IO) { proceed() }
        }
        install(ContentNegotiation) {
            json(Json { ignoreUnknownKeys = true; encodeDefaults = true })
            // Git LFS clients send Accept: application/vnd.git-lfs+json. Register
            // that media type too, otherwise even a 401 ErrorDto becomes 406.
            json(Json { ignoreUnknownKeys = true; encodeDefaults = true }, contentType = ContentType.parse("application/vnd.git-lfs+json"))
        }
        install(StatusPages) {
            exception<ApiException> { call, e ->
                if (!call.response.isCommitted) call.respond(e.status, ErrorDto(e.message ?: "Error"))
            }
            exception<BadRequestException> { call, e ->
                // Malformed JSON, a missing parameter, an unreadable multipart part.
                if (!call.response.isCommitted) call.respond(HttpStatusCode.BadRequest, ErrorDto("Malformed request: ${e.message ?: "bad request"}"))
            }
            exception<Throwable> { call, e ->
                if (e is CancellationException) throw e
                if (call.response.isCommitted) {
                    // The client hung up mid-response: an aborted clone, a closed tab.
                    android.util.Log.i("PocketGit", "Response aborted", e)
                    return@exception
                }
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
                // One permission read and one pass over three small tables,
                // however many repositories or events there are.
                val access = services.auth.accessIndex(user)
                val watched = if (followingOnly) {
                    services.db.watches().byUser(user.id).mapTo(HashSet()) { it.repoId }
                } else {
                    null
                }
                val repos = services.db.repos().all()
                    .filter { access.canView(it) && (watched == null || it.id in watched) }
                    .associateBy { it.id }
                val events = if (repos.isEmpty()) emptyList()
                else repos.keys.chunked(QUERY_CHUNK)
                    .flatMap { services.db.activities().forRepos(it, ACTIVITY_LIMIT) }
                    .sortedWith(compareByDescending<ActivityEntity> { it.createdAt }.thenByDescending { it.id })
                    .take(ACTIVITY_LIMIT)
                val users = services.db.users().all().associateBy { it.id }
                val orgs = services.db.orgs().all().associateBy { it.id }
                call.respond(
                    events.map { a ->
                        val repo = repos[a.repoId]
                        ActivityDto(
                            id = a.id, repoId = a.repoId,
                            repo = repo?.let { "${services.ownerNameFor(it, users, orgs) ?: ""}/${it.name}" } ?: "",
                            actorUsername = users[a.actorId]?.username ?: "",
                            kind = a.kind, summary = a.summary, createdAt = a.createdAt,
                        )
                    },
                )
            }
            gitHttpRoutes(
                git = services.git, auth = services.auth,
                findRepo = { owner, name -> services.findRepo(owner, name) },
                isValidBackupToken = { services.isValidPairingToken(it) },
                isReplica = { services.isReplica() },
                log = services.logBuffer::log,
                onPush = { actorId, repoId, owner, repo, summary -> onPush(actorId, repoId, owner, repo, summary) },
            )
            licensesRoute(services.context)
            spaRoutes(services.context)
        }
    }
}
