package com.pocketgit.host.backup

import com.pocketgit.host.git.GitService
import org.eclipse.jgit.api.Git
import org.eclipse.jgit.lib.Constants
import org.eclipse.jgit.lib.NullProgressMonitor
import org.eclipse.jgit.lib.ObjectId
import org.eclipse.jgit.lib.Repository
import org.eclipse.jgit.storage.file.FileRepositoryBuilder
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.util.Base64

/** "PACK" + version + object count + trailing checksum: a pack with nothing in it. */
private const val EMPTY_PACK_BYTES = 32L
/** Git sends 32 haves per negotiation round; that is plenty to describe a mirror's tip set. */
private const val MAX_HAVES = 32
private const val CONNECT_TIMEOUT_MS = 10_000
private const val READ_TIMEOUT_MS = 60_000

/**
 * Turns one bare repository into a mirror of the same repository on the
 * primary, over smart HTTP spoken on a raw socket.
 *
 * JGit's HttpURLConnection-based transport stalls on Android between the
 * info/refs GET and the POST (observed on the emulator), so the wire
 * protocol is done directly here: GET info/refs, POST want and have lines
 * (no side-band), import the packfile with PackParser, then mirror the refs.
 * No database and no Android classes, so it is unit-tested against a real
 * JGit upload-pack.
 */
internal class RepoMirror(
    private val git: GitService,
    private val deviceName: String,
    // Creates the client socket for a URL scheme (plain, or the sync channel's TLS).
    private val newSocket: (scheme: String) -> Socket,
) {
    fun fetch(
        base: String, owner: String, repoName: String, token: String, dir: File,
        defaultBranch: String, replicaUrl: String?,
    ) {
        val url = "$base/$owner/$repoName.git"
        val refsBody = httpGet("$url/info/refs?service=git-upload-pack", token, replicaUrl)
            ?: error("info/refs request failed for $owner/$repoName")
        val (advertised, headTarget) = UploadPackWire.parseAdvertisedRefs(refsBody)
        // Peeled entries ("v1.0.0^{}") annotate the tag above them; they are not refs.
        val refs = advertised.filterKeys { !it.endsWith("^{}") }

        if (!git.exists(owner, repoName)) {
            dir.parentFile?.mkdirs()
            Git.init().setBare(true).setDirectory(dir).call().use { }
        }
        val headRefName = headTarget ?: "refs/heads/$defaultBranch"
        // An empty repository (created without a README) advertises no refs:
        // mirror that too instead of failing the whole replica sync.
        FileRepositoryBuilder.create(dir).use { repo ->
            val local = mirrorRefs(repo)
            // Nothing moved on the primary: skip the upload-pack round trip.
            // Every sync used to re-download the whole repository and leave
            // another full pack behind in the local object store.
            val unchanged = refs.isNotEmpty() &&
                refs.all { (name, sha) -> local[name] == sha } && local.keys.all { it in refs }
            if (!unchanged && refs.isNotEmpty()) {
                val haves = local.values.distinct().filter { repo.objectDatabase.has(ObjectId.fromString(it)) }
                val request = UploadPackWire.buildUploadPackRequest(refs.values.distinct(), haves.take(MAX_HAVES))
                val pack = postUploadPack("$url/git-upload-pack", owner, repoName, token, request, replicaUrl)
                try {
                    if (pack != null) importPack(repo, pack)
                } finally {
                    pack?.delete()
                }
            }
            // Move no ref onto an object the transfer did not deliver. A reply
            // that ended right after its ACK would otherwise leave the mirror
            // pointing at nothing, and nothing would ever report it.
            val missing = refs.values.distinct().filterNot { repo.objectDatabase.has(ObjectId.fromString(it)) }
            if (missing.isNotEmpty()) {
                throw IOException("Primary sent no pack for $owner/$repoName: ${missing.size} advertised object(s) are missing")
            }
            // Mirror the primary: move every advertised ref to its sha and
            // drop local branches and tags it no longer has.
            for ((name, sha) in refs) {
                val update = repo.updateRef(name)
                update.setNewObjectId(ObjectId.fromString(sha))
                update.setForceUpdate(true)
                update.update()
            }
            for (name in local.keys - refs.keys) {
                val delete = repo.updateRef(name)
                delete.setForceUpdate(true)
                delete.delete()
            }
            repo.updateRef(Constants.HEAD).link(headRefName)
        }
    }

    /** The refs a mirror keeps, by name and sha (branches and tags only). */
    private fun mirrorRefs(repo: Repository): Map<String, String> {
        val database = repo.refDatabase
        return (database.getRefsByPrefix(Constants.R_HEADS) + database.getRefsByPrefix(Constants.R_TAGS))
            .mapNotNull { ref -> ref.objectId?.let { ref.name to it.name() } }
            .toMap()
    }

    /** Adds a packfile to the repository. Thin packs are completed from objects already present. */
    private fun importPack(repo: Repository, pack: File) {
        if (pack.length() <= EMPTY_PACK_BYTES) return // nothing new in it
        val inserter = repo.newObjectInserter()
        try {
            FileInputStream(pack).use { input ->
                // Not chained: the raw PackParser type makes a chained call uninferable.
                val parser = inserter.newPackParser(input)
                parser.setAllowThin(true)
                parser.parse(NullProgressMonitor.INSTANCE)
            }
            inserter.flush()
        } finally {
            inserter.close()
        }
    }

    /** GET with the pairing token; null on a non-2xx status. */
    private fun httpGet(url: String, token: String, replicaUrl: String?): ByteArray? {
        val uri = URI(url)
        val port = uri.port.takeIf { it > 0 } ?: if (uri.scheme == "https") 443 else 80
        val target = "${uri.rawPath}${uri.rawQuery?.let { "?$it" } ?: ""}"
        val socket = newSocket(uri.scheme)
        try {
            socket.connect(InetSocketAddress(uri.host, port), CONNECT_TIMEOUT_MS)
            socket.soTimeout = READ_TIMEOUT_MS
            val head = buildString {
                appendLine("GET $target HTTP/1.1")
                appendLine("Host: ${uri.host}:$port")
                appendLine("Authorization: Bearer $token")
                appendLine(REPLICA_NAME_HEADER + ": " + deviceName)
                if (replicaUrl != null) appendLine(REPLICA_URL_HEADER + ": " + replicaUrl)
                appendLine("Accept: */*")
                appendLine("Connection: close")
                appendLine()
            }
            socket.getOutputStream().let { out ->
                out.write(head.toByteArray(Charsets.US_ASCII))
                out.flush()
            }
            val input = BufferedInputStream(socket.getInputStream(), 64 * 1024)
            val status = readStatusLine(input) ?: throw IOException("Empty response for $target")
            if (status !in 200..299) return null
            return UploadPackWire.bodyStream(input, readHeaders(input)).use { it.readBytes() }
        } finally {
            socket.close()
        }
    }

    /**
     * POST the want/have request over a raw socket (no Expect: 100-continue)
     * and stream the answer to a temporary file, so a large first sync never
     * needs the whole pack in memory. Returns null when the primary had
     * nothing new to send; otherwise the caller deletes the file.
     */
    private fun postUploadPack(
        path: String, owner: String, repoName: String, token: String, request: ByteArray,
        replicaUrl: String?,
    ): File? {
        val uri = URI(path)
        val port = uri.port.takeIf { it > 0 } ?: if (uri.scheme == "https") 443 else 80
        val socket = newSocket(uri.scheme)
        try {
            socket.connect(InetSocketAddress(uri.host, port), CONNECT_TIMEOUT_MS)
            socket.soTimeout = READ_TIMEOUT_MS
            val auth = Base64.getEncoder().encodeToString("backup:$token".toByteArray(Charsets.UTF_8))
            val head = buildString {
                appendLine("POST ${uri.rawPath} HTTP/1.1")
                appendLine("Host: ${uri.host}:$port")
                appendLine("Authorization: Basic $auth")
                appendLine(REPLICA_NAME_HEADER + ": " + deviceName)
                if (replicaUrl != null) appendLine(REPLICA_URL_HEADER + ": " + replicaUrl)
                appendLine("Content-Type: application/x-git-upload-pack-request")
                appendLine("Content-Length: ${request.size}")
                appendLine("Connection: close")
                appendLine()
            }
            socket.getOutputStream().let { out ->
                out.write(head.toByteArray(Charsets.US_ASCII))
                out.write(request)
                out.flush()
            }
            val input = BufferedInputStream(socket.getInputStream(), 64 * 1024)
            val status = readStatusLine(input) ?: throw IOException("Empty upload-pack response")
            if (status !in 200..299) throw IOException("Upload-pack for $owner/$repoName answered HTTP $status")
            val body = UploadPackWire.bodyStream(input, readHeaders(input))
            val packHeader = UploadPackWire.skipAcknowledgePackets(body) ?: return null
            val tmp = File.createTempFile("pocketgit-pack", ".pack")
            try {
                tmp.outputStream().use { out ->
                    out.write(packHeader)
                    body.copyTo(out, 64 * 1024)
                }
                return tmp
            } catch (e: Exception) {
                tmp.delete()
                throw e
            }
        } finally {
            socket.close()
        }
    }

    private val STATUS_LINE = Regex("""^HTTP/\d(?:\.\d)?\s+(\d{3})""")

    private fun readStatusLine(input: InputStream): Int? {
        val line = readHttpLine(input) ?: return null
        return STATUS_LINE.find(line)?.groupValues?.get(1)?.toIntOrNull()
            ?: throw IOException("Malformed HTTP status line")
    }

    private fun readHeaders(input: InputStream): Map<String, String> {
        val headers = mutableMapOf<String, String>()
        while (true) {
            val line = readHttpLine(input) ?: break
            if (line.isEmpty()) break
            val colon = line.indexOf(':')
            if (colon <= 0) continue
            headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
        }
        return headers
    }
}
