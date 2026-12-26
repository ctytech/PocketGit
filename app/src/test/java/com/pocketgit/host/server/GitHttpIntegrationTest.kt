package com.pocketgit.host.server

import com.pocketgit.host.auth.FakeAuth
import com.pocketgit.host.backup.RepoMirror
import com.pocketgit.host.data.RepoEntity
import com.pocketgit.host.data.Visibility
import com.pocketgit.host.git.GitService
import io.ktor.http.ContentType
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.*
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.application.install
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.response.respondFile
import io.ktor.server.response.respondOutputStream
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.eclipse.jgit.api.Git
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/**
 * The git smart HTTP routes on the real Netty engine, with the real
 * AuthService behind them: what a git client, and the replica's fetcher,
 * actually meet.
 */
class GitHttpIntegrationTest {
    // JUnit rules are not live yet when field initializers run; make our own.
    private val tempDirs = CopyOnWriteArrayList<File>()
    private fun tempDir(name: String): File =
        java.nio.file.Files.createTempDirectory("pocketgit-$name").toFile().also { tempDirs += it }

    private val primary = GitService(tempDir("primary"))
    private val replica = GitService(tempDir("replica"))
    private val auth = FakeAuth()
    private val pairingToken = "pairing-token-123"
    private val password = "alice-password-1"
    private lateinit var alice: com.pocketgit.host.data.UserEntity

    /** Repos by lower-case "owner/name"; names on disk keep their case. */
    private val repos = ConcurrentHashMap<String, RepoEntity>()
    private val pushes = CopyOnWriteArrayList<String>()
    private val warnings = CopyOnWriteArrayList<String>()
    @Volatile private var replicaMode = false

    private var server: EmbeddedServer<*, *>? = null
    private var port = 0
    private lateinit var probeFile: File

    // A wedged request must fail the test, not hang the whole run.
    @get:Rule val timeout: Timeout = Timeout.seconds(120)

    @Before fun startServer() {
        runBlocking { alice = auth.service.createAdmin("alice", password) }
        // Started outside runBlocking on purpose: Ktor parents the application
        // to the caller's job, so runBlocking would wait for it forever.
        // EmbeddedServer exposes no resolved port in 3.0.3, so pick one first and keep it.
        port = freePort()
        probeFile = tempDir("probe").resolve("probe.txt").apply { writeText("plain bytes\n") }
        server = embeddedServer(Netty, port = port, host = "127.0.0.1") {
            // The same pipeline setup PocketGitServer installs.
            intercept(ApplicationCallPipeline.Setup) {
                withContext(Dispatchers.IO) { proceed() }
            }
            install(ContentNegotiation) { json(Json { encodeDefaults = true }) }
            routing {
                // Ordinary responses, to see them through the same pipeline.
                get("/probe") { call.respondText(Thread.currentThread().name) }
                get("/probe-file") { call.respondFile(probeFile) }
                get("/probe-stream") {
                    val write: suspend (OutputStream) -> Unit = { out -> repeat(50_000) { out.write(it % 251) }; out.flush() }
                    call.respondOutputStream(contentType = ContentType.Application.OctetStream, producer = write)
                }
                gitHttpRoutes(
                    git = primary,
                    auth = auth.service,
                    // Lookups ignore case, as the Room queries do; the canonical names come back.
                    findRepo = { owner, name -> repos["${owner.lowercase()}/${name.lowercase()}"]?.let { it to "alice" } },
                    isValidBackupToken = { it == pairingToken },
                    isReplica = { replicaMode },
                    log = { level, message -> if (level != "INFO") warnings += message },
                    onPush = { actorId, _, owner, repo, summary -> pushes += "$actorId|$owner/$repo|$summary" },
                )
            }
        }.also { it.start(wait = false) }
    }

    @After fun stopServer() {
        server?.stop(1000, 1000)
        server = null
        for (dir in tempDirs) dir.deleteRecursively()
    }

    private fun freePort(): Int = ServerSocket(0).use { it.localPort }

    private fun addRepo(name: String, visibility: Visibility, readme: Boolean = true): RepoEntity {
        primary.createBare("alice", name, readme)
        return RepoEntity(ownerId = alice.id, name = name, visibility = visibility).also { repos["alice/$name"] = it }
    }

    private fun bearer(token: String) = "Bearer $token"
    private fun basic(user: String, secret: String) = "Basic " + Base64.getEncoder().encodeToString("$user:$secret".toByteArray())

    private class Reply(val status: Int, val headers: Map<String, String>, val body: ByteArray) {
        val text get() = String(body, Charsets.ISO_8859_1)
    }

    private fun http(method: String, path: String, authorization: String? = null, body: ByteArray? = null): Reply {
        val connection = URL("http://127.0.0.1:$port$path").openConnection() as HttpURLConnection
        try {
            connection.requestMethod = method
            connection.connectTimeout = 10_000
            connection.readTimeout = 60_000
            if (authorization != null) connection.setRequestProperty("Authorization", authorization)
            if (body != null) {
                connection.doOutput = true
                connection.setFixedLengthStreamingMode(body.size)
                connection.setRequestProperty("Content-Type", "application/x-git-upload-pack-request")
                connection.outputStream.use { it.write(body) }
            }
            val status = connection.responseCode
            val headers = connection.headerFields.entries.filter { it.key != null }
                .associate { it.key.lowercase() to it.value.joinToString(",") }
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            return Reply(status, headers, stream?.use { it.readBytes() } ?: ByteArray(0))
        } finally {
            connection.disconnect()
        }
    }

    /** Sends only the head of a request, to see how the server answers before the body arrives. */
    private fun headOnly(path: String, authorization: String, contentLength: Long): Int {
        Socket("127.0.0.1", port).use { socket ->
            socket.soTimeout = 10_000
            val request = "POST $path HTTP/1.1\r\nHost: 127.0.0.1\r\nAuthorization: $authorization\r\n" +
                "Content-Type: application/x-git-receive-pack-request\r\nContent-Length: $contentLength\r\n\r\n"
            socket.getOutputStream().apply { write(request.toByteArray(Charsets.US_ASCII)); flush() }
            val line = socket.getInputStream().bufferedReader(Charsets.ISO_8859_1).readLine() ?: return -1
            return line.split(' ').getOrNull(1)?.toIntOrNull() ?: -1
        }
    }

    @Test fun `public repositories clone anonymously, private ones ask for credentials`() {
        addRepo("public", Visibility.PUBLIC)
        addRepo("secret", Visibility.PRIVATE)

        val open = http("GET", "/alice/public.git/info/refs?service=git-upload-pack")
        assertEquals(200, open.status)
        assertTrue(open.text.startsWith("001e# service=git-upload-pack\n0000"))
        assertEquals("no-cache", open.headers["cache-control"])
        assertEquals("close", open.headers["connection"])

        val denied = http("GET", "/alice/secret.git/info/refs?service=git-upload-pack")
        assertEquals(401, denied.status)
        assertEquals("Basic realm=\"PocketGit\"", denied.headers["www-authenticate"])
        assertEquals(401, http("GET", "/alice/secret.git/info/refs?service=git-upload-pack", basic("alice", "wrong")).status)

        // The pairing token reads anything, including private repositories.
        assertEquals(200, http("GET", "/alice/secret.git/info/refs?service=git-upload-pack", bearer(pairingToken)).status)
        // ...but never grants a push.
        assertEquals(401, http("GET", "/alice/secret.git/info/refs?service=git-receive-pack", bearer(pairingToken)).status)
        // A password works as git clients send it.
        assertEquals(200, http("GET", "/alice/secret.git/info/refs?service=git-receive-pack", basic("alice", password)).status)

        // Owners and names typed in another case still find the repository on disk.
        assertEquals(200, http("GET", "/Alice/Secret.git/info/refs?service=git-upload-pack", basic("alice", password)).status)
        assertEquals(404, http("GET", "/alice/missing.git/info/refs?service=git-upload-pack", bearer(pairingToken)).status)
        assertEquals(400, http("GET", "/alice/public.git/info/refs?service=git-archive").status)
        assertEquals(400, http("GET", "/alice/public.git/info/refs").status)
    }

    @Test fun `handlers run on the IO pool and ordinary responses still work`() {
        // Netty runs its event loop on "eventLoopGroupProxy" threads; blocking
        // handlers must not. Every other test above runs through this pipeline too.
        val thread = http("GET", "/probe").text
        assertFalse("handler ran on $thread", thread.contains("eventLoop", ignoreCase = true))

        val file = http("GET", "/probe-file")
        assertEquals(200, file.status)
        assertEquals("plain bytes\n", file.text)
        assertEquals("12", file.headers["content-length"])

        val streamed = http("GET", "/probe-stream")
        assertEquals(200, streamed.status)
        assertArrayEquals(ByteArray(50_000) { (it % 251).toByte() }, streamed.body)
    }

    @Test fun `a replica refuses every push with 403`() {
        addRepo("demo", Visibility.PUBLIC)
        replicaMode = true
        val refused = http("GET", "/alice/demo.git/info/refs?service=git-receive-pack", basic("alice", password))
        assertEquals(403, refused.status)
        assertTrue(refused.text.contains("replica"))
    }

    @Test fun `a push larger than the limit is refused before its body is read`() {
        addRepo("demo", Visibility.PRIVATE)
        val status = headOnly("/alice/demo.git/git-receive-pack", basic("alice", password), MAX_PUSH_BYTES + 1)
        assertEquals(413, status)
    }

    @Test fun `the replica mirror fetches through the real git endpoints`() = runBlocking {
        // A few hundred KB of incompressible content tells a full pack from a delta.
        val random = Random(42)
        val seed = (1..6).associate { i -> "bin$i.dat" to ByteArray(80_000).also(random::nextBytes) }
        addRepo("demo", Visibility.PRIVATE)
        primary.commitFiles("alice", "demo", seed, "bulk", "alice", "alice@test.local")
        primary.createTag("alice", "demo", "v1.0", "main")
        addBranch("demo", "feature", "feature.txt", "from feature")

        val mirror = RepoMirror(replica, "replica-test") { Socket() }
        val base = "http://127.0.0.1:$port"
        fun sync() = mirror.fetch(base, "alice", "demo", pairingToken, replica.repoDir("alice", "demo"), "main", "http://10.0.0.5:8080")
        // Pack files by name: directory order says nothing about which came last.
        fun packs(): Map<String, Long> = File(replica.repoDir("alice", "demo"), "objects/pack").listFiles()
            ?.filter { it.extension == "pack" }!!.associate { it.name to it.length() }

        sync()
        assertEquals(primary.listBranches("alice", "demo"), replica.listBranches("alice", "demo"))
        assertEquals(primary.listTags("alice", "demo"), replica.listTags("alice", "demo"))
        assertEquals("main", replica.defaultBranch("alice", "demo"))
        for ((name, bytes) in seed) assertArrayEquals(bytes, replica.readBlob("alice", "demo", "main", name))
        assertEquals("from feature", String(replica.readBlob("alice", "demo", "feature", "feature.txt")!!))
        val fullPack = packs()

        repeat(3) { sync() }
        assertEquals(fullPack, packs()) // nothing changed on the primary: no new pack

        primary.commitFiles("alice", "demo", mapOf("late.txt" to "late".toByteArray()), "late", "alice", "alice@test.local")
        sync()
        assertEquals("late", String(replica.readBlob("alice", "demo", "main", "late.txt")!!))
        val delta = packs().filterKeys { it !in fullPack.keys }.values.single()
        assertTrue("delta pack $delta should be far smaller than ${fullPack.values.single()}", delta < fullPack.values.single() / 20)

        primary.deleteBranch("alice", "demo", "feature")
        sync()
        assertEquals(listOf("main"), replica.listBranches("alice", "demo").map { it.name })
        assertEquals("late", String(replica.readBlob("alice", "demo", "main", "late.txt")!!))
        assertTrue("server warnings: $warnings", warnings.isEmpty())
    }

    @Test fun `an empty repository mirrors as empty`() = runBlocking {
        addRepo("empty", Visibility.PRIVATE, readme = false)
        val mirror = RepoMirror(replica, "replica-test") { Socket() }
        mirror.fetch("http://127.0.0.1:$port", "alice", "empty", pairingToken, replica.repoDir("alice", "empty"), "main", null)
        assertTrue(replica.exists("alice", "empty"))
        assertEquals("main", replica.defaultBranch("alice", "empty"))
        assertTrue(replica.listBranches("alice", "empty").isEmpty())
    }

    @Test fun `a wrong pairing token fails the mirror instead of leaving a half copy`() = runBlocking {
        addRepo("demo", Visibility.PRIVATE)
        val mirror = RepoMirror(replica, "replica-test") { Socket() }
        val dir = replica.repoDir("alice", "demo")
        assertThrows(IllegalStateException::class.java) {
            mirror.fetch("http://127.0.0.1:$port", "alice", "demo", "not-the-token", dir, "main", null)
        }
        assertFalse(replica.exists("alice", "demo"))
    }

    @Test fun `git clones and pushes over the server`() {
        assumeTrue("git is not installed", gitAvailable())
        val big = ByteArray(3_000_000).also(Random(7)::nextBytes)
        addRepo("cli", Visibility.PRIVATE)
        primary.commitFiles("alice", "cli", mapOf("big.bin" to big, "README.md" to "hello\n".toByteArray()), "seed", "alice", "alice@test.local")
        val url = "http://alice:$password@127.0.0.1:$port/alice/cli.git"

        val clone = tempDir("clone")
        // A streamed clone hands over megabytes the old buffered path held in the heap.
        assertEquals("", git(clone, "clone", "--quiet", url, "."))
        assertArrayEquals(big, File(clone, "big.bin").readBytes())

        File(clone, "docs").mkdirs()
        File(clone, "docs/new.md").writeText("# new\n")
        // Past git's 1 MiB post buffer, so the push arrives chunked.
        File(clone, "docs/large.bin").writeBytes(ByteArray(1_500_000).also(Random(9)::nextBytes))
        git(clone, "add", ".")
        git(clone, "-c", "user.name=Alice", "-c", "user.email=alice@test.local", "commit", "--quiet", "-m", "add docs")
        git(clone, "push", "--quiet", "origin", "HEAD:refs/heads/docs")
        await("push hook") { pushes.isNotEmpty() }

        val push = pushes.single()
        // The acting user is recorded, with the ref and the two tips.
        assertTrue(push, push.startsWith("${alice.id}|alice/cli|refs/heads/docs: ") && ".." in push.removePrefix("refs/heads/docs: "))
        assertNotNull(primary.readBlob("alice", "cli", "docs", "docs/new.md"))
        assertArrayEquals(ByteArray(1_500_000).also(Random(9)::nextBytes), primary.readBlob("alice", "cli", "docs", "docs/large.bin"))

        // Deleting the default branch is refused; the other branch is not protected.
        val refused = gitRefused(clone, "push", "origin", "--delete", "main")
        assertTrue(refused, refused.contains("deletion of the current branch is prohibited"))
        assertEquals("main", primary.defaultBranch("alice", "cli"))
        assertNotNull(primary.readBlob("alice", "cli", "main", "README.md"))
        git(clone, "push", "--quiet", "origin", "--delete", "docs")
        assertNull(primary.readBlob("alice", "cli", "docs", "docs/new.md"))
        assertTrue("server warnings: $warnings", warnings.isEmpty())
    }

    // ---- helpers -------------------------------------------------------------

    private fun addBranch(repo: String, branch: String, file: String, content: String) {
        val work = tempDir("work-$branch")
        Git.cloneRepository().setURI(primary.repoDir("alice", repo).absolutePath).setDirectory(work).call().use { g ->
            g.checkout().setCreateBranch(true).setName(branch).call()
            File(work, file).writeText(content)
            g.add().addFilepattern(".").call()
            g.commit().setMessage("branch work").setAuthor("alice", "alice@test.local").setCommitter("alice", "alice@test.local").call()
            g.push().call()
        }
    }

    private fun gitAvailable(): Boolean = runCatching {
        ProcessBuilder("git", "--version").start().waitFor(10, TimeUnit.SECONDS)
    }.getOrDefault(false)

    /** Runs git in [directory]; fails the test with git's output unless it exits 0. */
    private fun git(directory: File, vararg args: String): String {
        val (code, output) = runGit(directory, *args)
        assertEquals("git ${args.joinToString(" ")} failed:\n$output", 0, code)
        return output
    }

    /** Runs git expecting failure; returns what it printed. */
    private fun gitRefused(directory: File, vararg args: String): String {
        val (code, output) = runGit(directory, *args)
        assertTrue("git ${args.joinToString(" ")} should have failed but printed:\n$output", code != 0)
        return output
    }

    private fun runGit(directory: File, vararg args: String): Pair<Int, String> {
        val process = ProcessBuilder("git", *args).directory(directory).redirectErrorStream(true).start()
        val output = ByteArrayOutputStream()
        process.inputStream.use { it.copyTo(output) }
        assertTrue("git ${args.joinToString(" ")} timed out", process.waitFor(120, TimeUnit.SECONDS))
        return process.exitValue() to String(output.toByteArray(), Charsets.UTF_8)
    }

    /** Fails unless [condition] holds within a few seconds: post-push work is asynchronous. */
    private fun await(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (!condition()) {
            if (System.currentTimeMillis() > deadline) fail("Timed out waiting for $what")
            Thread.sleep(50)
        }
    }
}
