package com.pocketgit.host.backup

import androidx.room.withTransaction
import com.pocketgit.host.data.*
import com.pocketgit.host.git.GitService
import com.pocketgit.host.util.Security
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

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
) {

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

    suspend fun pullFromPrimary(primaryUrl: String, token: String): Int {
        val base = primaryUrl.trimEnd('/')
        val snapshotJson = httpGet("$base/backup/v1/snapshot", token) ?: error("Snapshot request failed")
        val snap = SnapshotJson.decodeFromString<SnapshotDto>(snapshotJson)

        // Resolve owners from the snapshot, not the local DB: a fresh
        // replica has no users until importSnapshot() runs below.
        val usernameById = snap.users.associate { it.id to it.username }
        val orgNameById = snap.orgs.associate { it.id to it.name }
        for (repo in snap.repos) {
            val owner = (if (repo.ownerOrgId != null) orgNameById[repo.ownerOrgId] else usernameById[repo.ownerId])
                ?: continue
            val dir = git.repoDir(owner, repo.name)
            android.util.Log.i("PocketGit", "Sync: fetching $owner/${repo.name} -> $dir")
            fetchRepoRaw(base, owner, repo.name, token, dir)
            android.util.Log.i("PocketGit", "Sync: fetched $owner/${repo.name}")
        }

        importSnapshot(snapshotJson)

        // Release asset files are not in the JSON snapshot; fetch missing ones.
        for (asset in snap.releaseAssets) {
            val dest = File(assetsRoot, asset.storagePath)
            if (dest.exists()) continue
            val bytes = httpGetBytes("$base/backup/v1/asset/${asset.id}", token) ?: continue
            dest.parentFile?.mkdirs()
            dest.writeBytes(bytes)
        }
        return snap.repos.size
    }

    /**
     * Fetch a bare repo from the primary using a raw-socket smart-HTTP
     * upload-pack exchange. JGit's HttpURLConnection-based Transport stalls
     * on Android between the info/refs GET and the POST (observed on the
     * emulator), so the wire protocol is done directly here: GET
     * info/refs, POST want lines (no side-band), import the packfile with
     * PackParser, then force-update refs.
     */
    private fun fetchRepoRaw(base: String, owner: String, repoName: String, token: String, dir: File) {
        val refsBody = httpGet("$base/$owner/$repoName.git/info/refs?service=git-upload-pack", token)
            ?: error("info/refs request failed for $owner/$repoName")
        val (refs, headTarget) = parseAdvertisedRefs(refsBody.toByteArray(Charsets.UTF_8))
        require(refs.isNotEmpty()) { "No refs advertised for $owner/$repoName" }

        // Want every advertised tip (deduped); no `have` lines, so the
        // server sends a complete pack. No side-band capability, so the
        // response is a NAK packet followed by the raw packfile.
        val wants = refs.values.distinct()
        val request = buildString {
            wants.forEachIndexed { i, sha ->
                appendPacket(if (i == 0) "want $sha multi_ack_detailed ofs-delta thin-pack no-progress\n"
                    else "want $sha\n")
            }
            append("0000")
            appendPacket("done\n")
        }.toByteArray(Charsets.US_ASCII)

        val packBytes = postUploadPack(base, owner, repoName, token, request)
        require(packBytes.size >= 4 && String(packBytes.copyOfRange(0, 4), Charsets.US_ASCII) == "PACK") {
            "Upload-pack response is not a packfile"
        }

        if (!git.exists(owner, repoName)) {
            dir.parentFile?.mkdirs()
            org.eclipse.jgit.api.Git.init().setBare(true).setDirectory(dir).call().use { }
        }
        val repository = org.eclipse.jgit.storage.file.FileRepositoryBuilder.create(dir)
        repository.use { repo ->
            val inserter = repo.newObjectInserter()
            try {
                inserter.newPackParser(java.io.ByteArrayInputStream(packBytes))
                    .parse(org.eclipse.jgit.lib.NullProgressMonitor.INSTANCE)
                inserter.flush()
            } finally {
                inserter.close()
            }
            for ((name, sha) in refs) {
                if (name.endsWith("^{}")) continue
                val update = repo.updateRef(name)
                update.setNewObjectId(org.eclipse.jgit.lib.ObjectId.fromString(sha))
                update.setForceUpdate(true)
                update.forceUpdate()
            }
            if (headTarget != null) {
                repo.updateRef(org.eclipse.jgit.lib.Constants.HEAD).link(headTarget)
            }
        }
    }

    /** Parse info/refs packet lines into ref name -> SHA, plus HEAD symref target. */
    private fun parseAdvertisedRefs(body: ByteArray): Pair<Map<String, String>, String?> {
        val refs = LinkedHashMap<String, String>()
        var headTarget: String? = null
        var pos = 0
        while (pos + 4 <= body.size) {
            val len = body.copyOfRange(pos, pos + 4).toString(Charsets.US_ASCII).toIntOrNull(16) ?: break
            if (len == 0) { pos += 4; continue } // flush packet separates service line from refs
            val payload = String(body.copyOfRange(pos + 4, pos + len), Charsets.US_ASCII)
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
        val total = payload.length + 4
        append("%04x".format(total))
        append(payload)
    }

    /** POST the want request over a raw socket (no Expect: 100-continue) and return the packfile bytes. */
    private fun postUploadPack(base: String, owner: String, repoName: String, token: String, request: ByteArray): ByteArray {
        val uri = URI("$base/$owner/$repoName.git/git-upload-pack")
        val port = uri.port.takeIf { it > 0 } ?: if (uri.scheme == "https") 443 else 80
        val socket: java.net.Socket = if (uri.scheme == "https") {
            javax.net.ssl.SSLSocketFactory.getDefault().createSocket()
        } else {
            java.net.Socket()
        }
        socket.connect(java.net.InetSocketAddress(uri.host, port), 10000)
        socket.soTimeout = 60000
        socket.use { s ->
            val auth = java.util.Base64.getEncoder().encodeToString("backup:$token".toByteArray(Charsets.UTF_8))
            val head = buildString {
                appendLine("POST ${uri.path} HTTP/1.1")
                appendLine("Host: ${uri.host}:${port}")
                appendLine("Authorization: Basic $auth")
                appendLine("Content-Type: application/x-git-upload-pack-request")
                appendLine("Content-Length: ${request.size}")
                appendLine("Connection: close")
                appendLine()
            }
            val out = s.getOutputStream()
            out.write(head.toByteArray(Charsets.US_ASCII))
            out.write(request)
            out.flush()
            val raw = s.getInputStream().readAllBytes()
                val headerEnd = indexOfCRLFCRLF(raw)
            require(headerEnd >= 0) { "Malformed upload-pack response" }
            val headers = String(raw.copyOfRange(0, headerEnd), Charsets.US_ASCII)
            val contentLength = headers.lineSequence()
                .firstOrNull { it.lowercase().startsWith("content-length:") }
                ?.substringAfter(':')?.trim()?.toIntOrNull()
            val bodyStart = headerEnd + 4
            val body = if (contentLength != null) {
                raw.copyOfRange(bodyStart, minOf(bodyStart + contentLength, raw.size))
            } else {
                raw.copyOfRange(bodyStart, raw.size)
            }
            // First packet line is the NAK; the packfile follows it.
            if (body.size > 4 && body.copyOfRange(0, 4).toString(Charsets.US_ASCII).toIntOrNull(16)?.let { it > 4 } == true) {
                val nakLen = body.copyOfRange(0, 4).toString(Charsets.US_ASCII).toInt(16)
                return body.copyOfRange(nakLen, body.size)
            }
            return body
        }
    }

    private fun indexOfCRLFCRLF(bytes: ByteArray): Int {
        for (i in 0 until bytes.size - 3) {
            if (bytes[i] == '\r'.code.toByte() && bytes[i + 1] == '\n'.code.toByte()
                && bytes[i + 2] == '\r'.code.toByte() && bytes[i + 3] == '\n'.code.toByte()
            ) return i
        }
        return -1
    }

    fun notifyReplica(replicaUrl: String, token: String) {
        runCatching {
            val conn = URL(replicaUrl.trimEnd('/') + "/backup/v1/sync-request").openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.connectTimeout = 5000
            conn.readTimeout = 5000
            conn.doOutput = true
            conn.setRequestProperty("Authorization", "Bearer $token")
            conn.setRequestProperty("Content-Length", "0")
            conn.outputStream.use { }
            conn.responseCode
        }
    }

    fun demoteOldPrimary(oldPrimaryUrl: String, token: String) {
        runCatching {
            val conn = URL(oldPrimaryUrl.trimEnd('/') + "/backup/v1/demote").openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.connectTimeout = 5000
            conn.readTimeout = 5000
            conn.doOutput = true
            conn.setRequestProperty("Authorization", "Bearer $token")
            conn.setRequestProperty("Content-Length", "0")
            conn.outputStream.use { }
            conn.responseCode
        }
    }

    private fun httpGet(url: String, token: String): String? = runCatching {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = "GET"
        conn.connectTimeout = 10000
        conn.readTimeout = 30000
        conn.setRequestProperty("Authorization", "Bearer $token")
        if (conn.responseCode !in 200..299) return@runCatching null
        conn.inputStream.readAllBytes().toString(Charsets.UTF_8)
    }.getOrNull()

    private fun httpGetBytes(url: String, token: String): ByteArray? = runCatching {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = "GET"
        conn.connectTimeout = 10000
        conn.readTimeout = 30000
        conn.setRequestProperty("Authorization", "Bearer $token")
        if (conn.responseCode !in 200..299) return@runCatching null
        conn.inputStream.readAllBytes()
    }.getOrNull()
}


