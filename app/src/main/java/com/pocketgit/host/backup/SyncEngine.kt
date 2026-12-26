package com.pocketgit.host.backup

import androidx.room.withTransaction
import com.pocketgit.host.data.*
import com.pocketgit.host.git.GitService
import com.pocketgit.host.util.safeChild
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext

/** Replica -> primary header carrying the replica's own base URL for push notifications. */
const val REPLICA_URL_HEADER = "X-PocketGit-Replica-Url"
/** Replica -> primary header so the backup-device list can show a friendly name. */
const val REPLICA_NAME_HEADER = "X-PocketGit-Device"

private const val CONNECT_TIMEOUT_MS = 10_000
private const val SNAPSHOT_TIMEOUT_MS = 60_000
private const val DOWNLOAD_TIMEOUT_MS = 120_000

/**
 * Primary <-> replica backup.
 *
 * Pull (on replica): download DB snapshot from primary, git-fetch every repo
 * over HTTP, then import the snapshot (primary wins), then fetch any missing
 * release-asset files. Push notification: primary POSTs /backup/v1/sync-request
 * to each replica after a push; replicas also pull on a timer.
 */
@Serializable data class SnapshotDto(
    val version: Int = 1,
    val exportedAt: Long,
    val users: List<UserEntity> = emptyList(),
    val invites: List<InviteEntity> = emptyList(),
    val tokens: List<PersonalAccessTokenEntity> = emptyList(),
    val sshKeys: List<SshKeyEntity> = emptyList(),
    val repos: List<RepoEntity> = emptyList(),
    val collaborators: List<CollaboratorEntity> = emptyList(),
    val issues: List<IssueEntity> = emptyList(),
    val issueComments: List<IssueCommentEntity> = emptyList(),
    val labels: List<LabelEntity> = emptyList(),
    val issueLabels: List<IssueLabelEntity> = emptyList(),
    val pullRequests: List<PullRequestEntity> = emptyList(),
    val prComments: List<PrCommentEntity> = emptyList(),
    val releases: List<ReleaseEntity> = emptyList(),
    val releaseAssets: List<ReleaseAssetEntity> = emptyList(),
    val lfsObjects: List<LfsObjectEntity> = emptyList(),
    val webhooks: List<WebhookEntity> = emptyList(),
    val orgs: List<OrgEntity> = emptyList(),
    val orgMembers: List<OrgMemberEntity> = emptyList(),
    val teams: List<TeamEntity> = emptyList(),
    val teamMembers: List<TeamMemberEntity> = emptyList(),
    val teamRepos: List<TeamRepoEntity> = emptyList(),
    val stars: List<StarEntity> = emptyList(),
    val watches: List<WatchEntity> = emptyList(),
    val activities: List<ActivityEntity> = emptyList(),
)

val SnapshotJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

class SyncEngine(
    private val db: PocketGitDatabase,
    private val git: GitService,
    private val assetsRoot: File,
    private val lfsRoot: File,
) {

    private val deviceName: String = runCatching { android.os.Build.MODEL }
        .getOrNull()?.trim()?.take(64)?.takeIf { it.isNotEmpty() } ?: "PocketGit replica"

    // The timer, "Sync now" and push notifications can all fire at once.
    // Syncs are serialised; a notification that lands during a sync makes it
    // run once more instead of queueing a full sync behind it.
    private val syncMutex = Mutex()
    private val rerunRequested = AtomicBoolean(false)

    private val mirror = RepoMirror(git, deviceName) { scheme ->
        if (scheme == "https") syncSslContext.socketFactory.createSocket() else java.net.Socket()
    }

    /**
     * HTTPS is optional and uses a self-signed certificate generated on the
     * primary, which no system trust store holds. Instead of trusting
     * anything that answers, the channel accepts only a certificate signed
     * by the key the pairing code named, or the one the first sync saw. The
     * host name is not checked: the primary is reached by whatever address
     * it has, and the key is what authenticates it.
     */
    private val primaryTrust = PinnedTrustManager()

    private val syncSslContext: SSLContext by lazy {
        SSLContext.getInstance("TLS").apply { init(null, arrayOf(primaryTrust), SecureRandom()) }
    }

    private fun openConnection(url: String, timeoutMs: Int): HttpURLConnection {
        val conn = URL(url).openConnection() as HttpURLConnection
        if (conn is HttpsURLConnection) {
            conn.sslSocketFactory = syncSslContext.socketFactory
            conn.hostnameVerifier = HostnameVerifier { _, _ -> true }
        }
        conn.connectTimeout = CONNECT_TIMEOUT_MS
        conn.readTimeout = timeoutMs
        return conn
    }

    /** This replica's own reachable base URL, sent so the primary can notify it after pushes. */
    private suspend fun replicaSelfUrl(): String? {
        val port = db.settings().httpPort()
        val ip = com.pocketgit.host.server.localIpAddress()
        if (ip == "127.0.0.1") return null
        val scheme = if (db.settings().httpsEnabled()) "https" else "http"
        return "$scheme://$ip:$port"
    }

    suspend fun exportSnapshot(): SnapshotDto = SnapshotDto(
        exportedAt = System.currentTimeMillis(),
        users = db.snapshot().usersAll(),
        invites = db.snapshot().invitesAll(),
        tokens = db.snapshot().tokensAll(),
        sshKeys = db.snapshot().sshKeysAll(),
        repos = db.repos().all(),
        collaborators = db.collaborators().byRepoAll(),
        issues = db.snapshot().issuesAll(),
        issueComments = db.snapshot().issueCommentsAll(),
        labels = db.snapshot().labelsAll(),
        issueLabels = db.snapshot().issueLabelsAll(),
        pullRequests = db.snapshot().pullRequestsAll(),
        prComments = db.snapshot().prCommentsAll(),
        releases = db.snapshot().releasesAll(),
        releaseAssets = db.snapshot().releaseAssetsAll(),
        lfsObjects = db.lfsObjects().all(),
        webhooks = db.snapshot().webhooksAll(),
        orgs = db.snapshot().orgsAll(),
        orgMembers = db.snapshot().orgMembersAll(),
        teams = db.snapshot().teamsAll(),
        teamMembers = db.snapshot().teamMembersAll(),
        teamRepos = db.snapshot().teamReposAll(),
        stars = db.snapshot().starsAll(),
        watches = db.snapshot().watchesAll(),
        activities = db.snapshot().activitiesAll(),
    )

    suspend fun exportSnapshotJson(): String = SnapshotJson.encodeToString(exportSnapshot())

    /** Primary wins: replace all synced tables with the snapshot, preserving IDs. */
    suspend fun importSnapshot(json: String) {
        val snap = SnapshotJson.decodeFromString<SnapshotDto>(json)
        db.withTransaction {
            // Wipe all synced tables (no FK constraints, but keep tidy order).
            // Sessions are device-local (not part of the snapshot) and would
            // otherwise still refer to the replica's old user ids after the
            // users table is replaced — clear them so everyone logs in again.
            db.snapshot().sessionsDeleteAll()
            db.snapshot().usersDeleteAll()
            db.snapshot().invitesDeleteAll()
            db.snapshot().tokensDeleteAll()
            db.snapshot().sshKeysDeleteAll()
            db.snapshot().reposDeleteAll()
            db.snapshot().collaboratorsDeleteAll()
            db.snapshot().issuesDeleteAll()
            db.snapshot().issueCommentsDeleteAll()
            db.snapshot().issueLabelsDeleteAll()
            db.snapshot().labelsDeleteAll()
            db.snapshot().pullRequestsDeleteAll()
            db.snapshot().prCommentsDeleteAll()
            db.snapshot().releasesDeleteAll()
            db.snapshot().releaseAssetsDeleteAll()
            db.snapshot().lfsObjectsDeleteAll()
            db.snapshot().webhooksDeleteAll()
            db.snapshot().orgsDeleteAll()
            db.snapshot().orgMembersDeleteAll()
            db.snapshot().teamsDeleteAll()
            db.snapshot().teamMembersDeleteAll()
            db.snapshot().teamReposDeleteAll()
            db.snapshot().starsDeleteAll()
            db.snapshot().watchesDeleteAll()
            db.snapshot().activitiesDeleteAll()

            // Room @Insert respects a non-zero autoGenerate id, so snapshot
            // rows keep their primary keys (primary wins).
            snap.users.forEach { db.users().insert(it) }
            snap.invites.forEach { db.invites().insert(it) }
            snap.tokens.forEach { db.tokens().insert(it) }
            snap.sshKeys.forEach { db.sshKeys().insert(it) }
            snap.repos.forEach { db.repos().insert(it) }
            snap.collaborators.forEach { db.collaborators().upsert(it) }
            snap.issues.forEach { db.issues().insert(it) }
            snap.issueComments.forEach { db.issues().insertComment(it) }
            snap.labels.forEach { db.labels().upsert(it) }
            snap.issueLabels.forEach { db.labels().addToIssue(it) }
            snap.pullRequests.forEach { db.pullRequests().insert(it) }
            snap.prComments.forEach { db.pullRequests().insertComment(it) }
            snap.releases.forEach { db.releases().insert(it) }
            snap.releaseAssets.forEach { db.releases().insertAsset(it) }
            snap.lfsObjects.forEach { db.lfsObjects().insert(it) }
            snap.webhooks.forEach { db.webhooks().insert(it) }
            snap.orgs.forEach { db.orgs().insert(it) }
            snap.orgMembers.forEach { db.orgMembers().upsert(it) }
            snap.teams.forEach { db.teams().insert(it) }
            snap.teamMembers.forEach { db.teamMembers().insert(it) }
            snap.teamRepos.forEach { db.teamRepos().upsert(it) }
            snap.stars.forEach { db.stars().insert(it) }
            snap.watches.forEach { db.watches().insert(it) }
            snap.activities.forEach { db.activities().insert(it) }
        }
    }

    /** Pull, for the timer and "Sync now". Returns the number of repositories in the snapshot. */
    suspend fun pullFromPrimary(primaryUrl: String, token: String): Int = syncMutex.withLock { syncLocked(primaryUrl, token) }

    /**
     * Pull after a push notification. Returns false when a sync was already
     * running; that run repeats once instead of this one queuing behind it.
     */
    suspend fun requestSync(primaryUrl: String, token: String): Boolean {
        if (!syncMutex.tryLock()) {
            rerunRequested.set(true)
            return false
        }
        try {
            syncLocked(primaryUrl, token)
            return true
        } finally {
            syncMutex.unlock()
        }
    }

    private suspend fun syncLocked(primaryUrl: String, token: String): Int {
        var repos = 0
        do {
            rerunRequested.set(false)
            repos = pullNow(primaryUrl, token)
        } while (rerunRequested.getAndSet(false))
        return repos
    }

    private suspend fun pullNow(primaryUrl: String, token: String): Int {
        val base = primaryUrl.trimEnd('/')
        val selfUrl = replicaSelfUrl()
        val settings = db.settings()
        // Only an HTTPS primary presents a key to pin.
        primaryTrust.pinned = settings.get(SettingsKeys.BACKUP_PRIMARY_PIN)?.takeIf { it.isNotBlank() }
        primaryTrust.learned = null
        val snapshotJson = httpGetBytes("$base/backup/v1/snapshot", token, selfUrl).toString(Charsets.UTF_8)
        val snap = SnapshotJson.decodeFromString<SnapshotDto>(snapshotJson)

        // Resolve owners from the snapshot, not the local DB: a fresh
        // replica has no users until importSnapshot() runs below.
        val usernameById = snap.users.associate { it.id to it.username }
        val orgNameById = snap.orgs.associate { it.id to it.name }
        fun ownerOf(repo: RepoEntity): String? =
            if (repo.ownerOrgId != null) orgNameById[repo.ownerOrgId] else usernameById[repo.ownerId]
        for (repo in snap.repos) {
            val owner = ownerOf(repo) ?: continue
            android.util.Log.i("PocketGit", "Sync: fetching $owner/${repo.name}")
            mirror.fetch(base, owner, repo.name, token, git.repoDir(owner, repo.name), repo.defaultBranch, selfUrl)
        }

        importSnapshot(snapshotJson)

        // Release asset files are not in the JSON snapshot; fetch missing ones.
        for (asset in snap.releaseAssets) {
            val dest = safeChild(assetsRoot, asset.storagePath) ?: continue
            if (dest.exists()) continue
            httpDownloadToFile("$base/backup/v1/asset/${asset.id}", token, selfUrl, dest)
        }
        // Git LFS objects: content addressed, fetched only when missing. A
        // failure is fatal because a repo whose pointer commits sync while
        // their large files do not would be a subtly broken mirror.
        for (obj in snap.lfsObjects) {
            val dest = File(lfsRoot, "${obj.repoId}/${obj.oid}")
            if (dest.isFile && dest.length() == obj.size) continue
            check(httpDownloadToFile("$base/backup/v1/lfs/${obj.repoId}/${obj.oid}", token, selfUrl, dest)) {
                "LFS object ${obj.oid} could not be downloaded"
            }
            check(dest.isFile && dest.length() == obj.size) { "LFS object ${obj.oid} has the wrong size" }
        }
        removeStaleData(snap, ::ownerOf)
        // A first sync over HTTPS learned the primary's public key; from now on only it is trusted.
        primaryTrust.learned?.let { settings.put(SettingEntity(SettingsKeys.BACKUP_PRIMARY_PIN, it)) }
        return snap.repos.size
    }

    /**
     * A replica mirrors the primary, so what the primary deleted goes here
     * too: repositories, release assets and LFS objects that are no longer
     * in the snapshot (and the .part files of interrupted downloads).
     */
    private fun removeStaleData(snap: SnapshotDto, ownerOf: (RepoEntity) -> String?) {
        val liveRepos = snap.repos.mapNotNull { ownerOf(it)?.let { owner -> owner to it.name } }.toSet()
        for ((owner, name) in git.allRepoDirs()) {
            if ((owner to name) !in liveRepos) git.delete(owner, name)
        }
        val liveAssets = snap.releaseAssets.map { it.storagePath }.toSet()
        assetsRoot.walkTopDown().filter { it.isFile }.forEach { file ->
            if (file.relativeTo(assetsRoot).invariantSeparatorsPath !in liveAssets) file.delete()
        }
        val liveRepoIds = snap.repos.map { it.id }.toSet()
        val liveObjects = snap.lfsObjects.map { it.repoId to it.oid }.toSet()
        lfsRoot.listFiles()?.forEach { dir ->
            val repoId = dir.name.toLongOrNull() ?: return@forEach
            if (repoId !in liveRepoIds) dir.deleteRecursively()
            else dir.listFiles()?.forEach { if ((repoId to it.name) !in liveObjects) it.delete() }
        }
    }

    fun notifyReplica(replicaUrl: String, token: String) {
        postWithoutBody(replicaUrl.trimEnd('/') + "/backup/v1/sync-request", token)
    }

    fun demoteOldPrimary(oldPrimaryUrl: String, token: String) {
        postWithoutBody(oldPrimaryUrl.trimEnd('/') + "/backup/v1/demote", token)
    }

    private fun postWithoutBody(url: String, token: String) {
        var conn: HttpURLConnection? = null
        try {
            conn = openConnection(url, 5000)
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setFixedLengthStreamingMode(0)
            conn.setRequestProperty("Authorization", "Bearer $token")
            conn.responseCode
        } catch (_: Exception) {
            // Best effort: a replica that is asleep catches up on its timer.
        } finally {
            conn?.disconnect()
        }
    }

    /** GET with the pairing token. Throws on a transport failure or a non-2xx status, naming the status. */
    private fun httpGetBytes(url: String, token: String, replicaUrl: String?): ByteArray {
        var conn: HttpURLConnection? = null
        try {
            conn = openConnection(url, SNAPSHOT_TIMEOUT_MS)
            conn.setRequestProperty("Authorization", "Bearer $token")
            conn.setRequestProperty(REPLICA_NAME_HEADER, deviceName)
            if (replicaUrl != null) conn.setRequestProperty(REPLICA_URL_HEADER, replicaUrl)
            if (conn.responseCode !in 200..299) {
                // This text reaches the replica's log, where the status tells a revoked
                // token (401) from an unreachable or broken primary.
                throw IOException("The primary answered HTTP ${conn.responseCode} to $url")
            }
            return conn.inputStream.use { it.readBytes() }
        } catch (e: IOException) {
            android.util.Log.e("PocketGit", "Replica sync request failed: $url", e)
            throw e
        } catch (t: Throwable) {
            android.util.Log.e("PocketGit", "Replica sync request failed: $url", t)
            throw IOException("${t.javaClass.simpleName}: ${t.message ?: "HTTP request failed"}", t)
        } finally {
            conn?.disconnect()
        }
    }

    /** Stream a backup blob to disk so large assets and LFS objects never sit in RAM. */
    private fun httpDownloadToFile(url: String, token: String, replicaUrl: String?, dest: File): Boolean {
        var conn: HttpURLConnection? = null
        try {
            conn = openConnection(url, DOWNLOAD_TIMEOUT_MS)
            conn.setRequestProperty("Authorization", "Bearer $token")
            conn.setRequestProperty(REPLICA_NAME_HEADER, deviceName)
            if (replicaUrl != null) conn.setRequestProperty(REPLICA_URL_HEADER, replicaUrl)
            if (conn.responseCode !in 200..299) return false
            dest.parentFile?.mkdirs()
            val tmp = File(dest.parentFile, dest.name + ".part")
            try {
                conn.inputStream.use { input -> tmp.outputStream().use { out -> input.copyTo(out, 64 * 1024) } }
                // Rename, so no reader ever sees a half-written object.
                if (!tmp.renameTo(dest)) {
                    tmp.copyTo(dest, overwrite = true)
                    tmp.delete()
                }
                return true
            } finally {
                if (tmp.exists()) tmp.delete()
            }
        } catch (t: Throwable) {
            android.util.Log.e("PocketGit", "Replica blob request failed: $url", t)
            return false
        } finally {
            conn?.disconnect()
        }
    }
}

/**
 * The pieces of the git upload-pack wire protocol the replica speaks over a
 * raw socket. Pure functions, so they are unit-tested without a server.
 */
internal object UploadPackWire {
    internal fun buildUploadPackRequest(wants: List<String>, haves: List<String>): ByteArray = buildString {
        wants.forEachIndexed { i, sha ->
            appendPacket(if (i == 0) "want $sha ofs-delta thin-pack no-progress agent=pocketgit\n" else "want $sha\n")
        }
        append("0000")
        // Tells the primary what this replica already has, so it sends only
        // the difference. "done" follows the haves directly, as git sends it:
        // a flush-pkt in between ends the negotiation round, and JGit then
        // answers that round with an ACK and no packfile at all. No
        // multi-ack: the reply is one ACK/NAK, then the pack.
        haves.forEach { appendPacket("have $it\n") }
        appendPacket("done\n")
    }.toByteArray(Charsets.US_ASCII)

    /** Parse info/refs packet lines into ref name -> SHA, plus HEAD symref target. */
    internal fun parseAdvertisedRefs(body: ByteArray): Pair<Map<String, String>, String?> {
        val refs = LinkedHashMap<String, String>()
        var headTarget: String? = null
        var pos = 0
        while (pos + 4 <= body.size) {
            val len = String(body, pos, 4, Charsets.US_ASCII).toIntOrNull(16) ?: break
            if (len == 0) { pos += 4; continue } // flush packet separates service line from refs
            if (len < 4 || pos + len > body.size) break // truncated
            val payload = String(body, pos + 4, len - 4, Charsets.US_ASCII)
            pos += len
            if (payload.startsWith("# service=")) continue
            val nul = payload.indexOf('\u0000')
            val refPart = if (nul >= 0) payload.substring(0, nul) else payload.trimEnd('\n')
            val space = refPart.indexOf(' ')
            if (space <= 0) continue
            val sha = refPart.substring(0, space)
            val name = refPart.substring(space + 1).trimEnd('\n')
            if (sha.length == 40 && name.startsWith("refs/")) {
                refs[name] = sha
            }
            if (nul >= 0) {
                val caps = payload.substring(nul + 1)
                caps.split(' ').firstOrNull { it.startsWith("symref=HEAD:") }
                    ?.let { headTarget = it.removePrefix("symref=HEAD:") }
            }
        }
        return refs to headTarget
    }

    private fun StringBuilder.appendPacket(payload: String) {
        append("%04x".format(payload.length + 4))
        append(payload)
    }

    /** HTTP/1.1 body framing: chunked, a declared length, or read until the peer closes. */
    internal fun bodyStream(input: InputStream, headers: Map<String, String>): InputStream {
        if (headers["transfer-encoding"]?.contains("chunked", ignoreCase = true) == true) return ChunkedInputStream(input)
        val length = headers["content-length"]?.toLongOrNull()
        return if (length != null) BoundedInputStream(input, length) else input
    }

    /**
     * Drops the ACK/NAK pkt-lines in front of the packfile. Returns the four
     * bytes that start the pack ("PACK"), or null when there is none: the
     * primary has nothing new to send.
     */
    internal fun skipAcknowledgePackets(body: InputStream): ByteArray? {
        while (true) {
            val head = ByteArray(4)
            if (!readFully(body, head)) return null
            val text = String(head, Charsets.US_ASCII)
            // A pkt-line starts with a 4-digit hex length; "PACK" does not.
            val length = text.toIntOrNull(16)
            if (length == null) {
                if (text == "PACK") return head
                throw IOException("Malformed upload-pack response")
            }
            when {
                length == 0 -> Unit // flush-pkt
                length < 4 -> throw IOException("Malformed upload-pack response")
                else -> skipFully(body, length - 4)
            }
        }
    }

    private fun readFully(input: InputStream, target: ByteArray): Boolean {
        var done = 0
        while (done < target.size) {
            val n = input.read(target, done, target.size - done)
            if (n < 0) return false
            done += n
        }
        return true
    }

    private fun skipFully(input: InputStream, count: Int) {
        var remaining = count
        val buffer = ByteArray(minOf(count.coerceAtLeast(1), 8192))
        while (remaining > 0) {
            val n = input.read(buffer, 0, minOf(buffer.size, remaining))
            if (n < 0) throw EOFException("Truncated upload-pack response")
            remaining -= n
        }
    }
}

/** Reads at most [length] bytes, then reports end of stream. */
internal class BoundedInputStream(private val input: InputStream, private var remaining: Long) : InputStream() {
    override fun read(): Int {
        if (remaining <= 0) return -1
        val b = input.read()
        if (b >= 0) remaining--
        return b
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (remaining <= 0) return -1
        val n = input.read(b, off, minOf(len.toLong(), remaining).toInt())
        if (n > 0) remaining -= n
        return n
    }
}

/** Decodes an HTTP/1.1 chunked body. */
internal class ChunkedInputStream(private val input: InputStream) : InputStream() {
    private var remaining = 0L
    private var eof = false
    private var first = true

    private fun startChunk(): Boolean {
        if (!first) {
            // Consume the CRLF that ends the previous chunk's data.
            skipCrlf()
        }
        first = false
        while (true) {
            val line = readHttpLine(input) ?: throw EOFException("Truncated chunked response")
            val size = line.substringBefore(';').trim().toLongOrNull(16)
                ?: throw IOException("Bad chunk size: $line")
            if (size == 0L) {
                // Trailers run until an empty line.
                while (readHttpLine(input)?.isNotEmpty() == true) Unit
                eof = true
                return false
            }
            remaining = size
            return true
        }
    }

    private fun skipCrlf() {
        val a = input.read()
        val b = if (a == '\r'.code) input.read() else a
        if (a < 0 || b < 0 || b != '\n'.code) throw EOFException("Truncated chunked response")
    }

    private fun ensureOpen(): Boolean {
        if (eof) return false
        return remaining > 0 || startChunk()
    }

    override fun read(): Int {
        if (!ensureOpen()) return -1
        val b = input.read()
        if (b < 0) throw EOFException("Truncated chunked response")
        remaining--
        return b
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (!ensureOpen()) return -1
        val n = input.read(b, off, minOf(len.toLong(), remaining).toInt())
        if (n < 0) throw EOFException("Truncated chunked response")
        remaining -= n
        return n
    }
}

/** Reads one CRLF (or LF) line from an HTTP stream; null at end of stream. */
internal fun readHttpLine(input: InputStream): String? {
    val out = java.io.ByteArrayOutputStream(128)
    while (true) {
        val b = input.read()
        if (b < 0) return if (out.size() == 0) null else out.toString("ISO-8859-1")
        if (b == '\n'.code) break
        if (b != '\r'.code) out.write(b)
    }
    return out.toString("ISO-8859-1")
}
