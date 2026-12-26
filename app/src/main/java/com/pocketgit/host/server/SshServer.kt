package com.pocketgit.host.server

import com.pocketgit.host.git.GitService
import com.pocketgit.host.util.SshFingerprints
import kotlinx.coroutines.runBlocking
import org.apache.sshd.server.ExitCallback
import org.apache.sshd.server.SshServer
import org.apache.sshd.server.auth.password.PasswordAuthenticator
import org.apache.sshd.server.auth.pubkey.PublickeyAuthenticator
import org.apache.sshd.server.channel.ChannelSession
import org.apache.sshd.server.command.Command
import org.apache.sshd.server.command.CommandFactory
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider
import org.eclipse.jgit.transport.PostReceiveHook
import org.eclipse.jgit.transport.ReceiveCommand
import org.eclipse.jgit.transport.ReceivePack
import org.eclipse.jgit.transport.UploadPack
import java.io.ByteArrayOutputStream
import kotlin.coroutines.cancellation.CancellationException
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.KeyPair

/**
 * What one SSH session may do with one repository. [owner] and [repo] are
 * the canonical names the repository is stored under; the command line may
 * spell them in any case.
 */
data class SshRepoAccess(
    val userId: Long,
    val repoId: Long,
    val owner: String,
    val repo: String,
    val canView: Boolean,
    val canWrite: Boolean,
)

/**
 * Registers what sshd needs to read, write and generate keys. Android has no
 * javax.management, so sshd's reflective provider discovery is not used, and
 * its built-in "BC" provider lacks the curves sshd wants.
 */
private fun registerSshdProviders() {
    // Android ships a limited "BC" provider (com.android.org.bouncycastle)
    // that lacks X25519/SHA-256 services sshd needs. Replace it with the
    // real BouncyCastle provider bundled with this app (also shared with
    // HTTPS certificate generation so provider order does not matter).
    CertGenerator.ensureProviderRegistered()
    org.apache.sshd.common.util.security.SecurityUtils.registerSecurityProvider(
        org.apache.sshd.common.util.security.bouncycastle.BouncyCastleSecurityProviderRegistrar()
    )
    org.apache.sshd.common.util.security.SecurityUtils.registerSecurityProvider(
        org.apache.sshd.common.util.security.eddsa.EdDSASecurityProviderRegistrar()
    )
    // The EdDSA registrar does not wire its key decoder on Android;
    // register the Ed25519 decoder directly so ssh-ed25519 keys parse.
    org.apache.sshd.common.config.keys.KeyUtils.registerPublicKeyEntryDecoderForKeyType(
        "ssh-ed25519",
        org.apache.sshd.common.util.security.eddsa.Ed25519PublicKeyDecoder.INSTANCE,
    )
    org.apache.sshd.common.util.security.SecurityUtils.setDefaultProviderChoice(
        org.apache.sshd.common.util.security.SecurityProviderChoice.toSecurityProviderChoice("BC")
    )
}

/**
 * The SSH host key: one key pair per install, kept in [file]. sshd creates
 * it the first time it is asked for, so a first connection can be checked
 * before the server ever ran. The server and the Settings screen both read
 * the key through this class, which holds one lock over the file: two
 * generators racing over a missing file could leave the running server on
 * one key and the disk on another.
 */
internal class SshHostKey(private val file: File) {
    // (lastModified, length) identifies the file a cached key was read from.
    private var cached: Pair<Long, KeyPair>? = null

    /** The key pair, created when missing. Null when the file can neither be read nor written. */
    @Synchronized fun load(): KeyPair? {
        cached?.takeIf { it.first == stamp() }?.let { return it.second }
        val key = runCatching {
            registerSshdProviders()
            file.parentFile?.mkdirs()
            SimpleGeneratorHostKeyProvider(file.toPath()).loadKeys(null).firstOrNull()
        }.getOrNull() ?: return null
        // Taken after loading: the file may have just been created.
        cached = stamp() to key
        return key
    }

    /** In the form ssh clients print: SHA256:<base64>. */
    @Synchronized fun fingerprint(): String? {
        val key = load() ?: return null
        return runCatching { SshFingerprints.fromJavaPublicKey(key.public) }.getOrNull()
    }

    private fun stamp() = file.lastModified() * 31 + file.length()
}

/**
 * Apache MINA sshd exposing only git-upload-pack / git-receive-pack.
 * Password + public-key auth delegate to AuthService; push handling mirrors
 * the HTTP path (post-receive hook -> webhooks, mirror, replica notify).
 * Authenticator/Command callbacks are synchronous in sshd, so they run the
 * suspend services inside runBlocking (login/push only, low frequency).
 */
class PocketGitSshServer(
    private val git: GitService,
    private val hostKeyFile: File,
    private val portProvider: suspend () -> Int,
    private val authenticatePassword: suspend (username: String, password: String) -> Boolean,
    private val authenticatePublicKey: suspend (username: String, key: java.security.PublicKey) -> Boolean,
    private val resolveAccess: suspend (username: String, owner: String, repo: String) -> SshRepoAccess?,
    private val onPush: suspend (actorId: Long, repoId: Long, owner: String, repo: String, summary: String) -> Unit,
) {
    @Volatile private var server: SshServer? = null
    private val hostKey = SshHostKey(hostKeyFile)

    val isRunning: Boolean get() = server?.isStarted == true

    /** SHA-256 fingerprint of the SSH host key, for a client to check on first connect. */
    fun hostKeyFingerprint(): String? = hostKey.fingerprint()

    suspend fun start() {
        if (isRunning) return
        registerSshdProviders()
        // sshd's default authorized-keys authenticator resolves a user home
        // folder at class-init; Android's user.home is not usable here.
        // Android has no javax.management, so sshd's default provider discovery
        // fails; only the BouncyCastle and EdDSA registrars are registered.
        System.setProperty("user.home", hostKeyFile.parentFile?.absolutePath ?: "/data/local/tmp")
        // Creates the key when missing, so sshd has one to start with.
        hostKey.load()
        // Build via ServerBuilder so factory sets are wired into the
        // auth factories during build. The registrar restriction makes the
        // default factory setup filter out unsupported factories, so
        // declare the needed sets explicitly.
        hostKeyFile.parentFile?.mkdirs()
        val sshd = org.apache.sshd.server.ServerBuilder.builder()
            .keyExchangeFactories(
                org.apache.sshd.server.ServerBuilder.setUpDefaultKeyExchanges(false).toMutableList()
            )
            .signatureFactories(
                mutableListOf<org.apache.sshd.common.NamedFactory<org.apache.sshd.common.signature.Signature>>(
                    org.apache.sshd.common.signature.BuiltinSignatures.rsaSHA256,
                    org.apache.sshd.common.signature.BuiltinSignatures.nistp256,
                    org.apache.sshd.common.signature.BuiltinSignatures.nistp384,
                    org.apache.sshd.common.signature.BuiltinSignatures.nistp521,
                    org.apache.sshd.common.signature.BuiltinSignatures.ed25519,
                )
            )
            .compressionFactories(
                org.apache.sshd.server.ServerBuilder.setUpDefaultCompressionFactories(false).toMutableList()
            )
            .publickeyAuthenticator(PublickeyAuthenticator { username, key, _ ->
                    runBlocking { authenticatePublicKey(username, key) }
            })
            .build()
        sshd.port = portProvider()
        sshd.keyPairProvider = org.apache.sshd.common.keyprovider.KeyPairProvider { listOfNotNull(hostKey.load()) }
        sshd.passwordAuthenticator = PasswordAuthenticator { username, password, _ ->
            runBlocking { authenticatePassword(username, password) }
        }
        sshd.commandFactory = CommandFactory { _, command -> GitCommand(command) }
        // No shell / SFTP configured: exec-only git commands.
        sshd.start()
        server = sshd
    }

    fun stop() {
        runCatching { server?.stop(true) }
        server = null
    }

    companion object {
        private val GIT_COMMAND = Regex("""^(git-upload-pack|git-receive-pack)\s+'?([^'\s]+)'?\s*$""")
    }

    private inner class GitCommand(private val commandLine: String) : Command {
        private var input: InputStream? = null
        private var output: OutputStream? = null
        private var error: OutputStream? = null
        private var callback: ExitCallback? = null
        private var exitStatus: Int = 0

        override fun setOutputStream(out: OutputStream) { output = out }
        override fun setInputStream(inp: InputStream) { input = inp }
        override fun setErrorStream(err: OutputStream) { error = err }
        override fun setExitCallback(cb: ExitCallback) { callback = cb }

        override fun start(session: ChannelSession, environment: org.apache.sshd.server.Environment) {
            // Blocking pack I/O must not run on sshd's channel thread (its
            // async streams would never be pumped). Hand off to a thread.
            Thread({
                try {
                    run(session)
                    finish(0)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    runCatching { error?.write(("PocketGit SSH error: " + e.message + "\n").toByteArray()) }
                    finish(1)
                }
            }, "PocketGit-GitCommand").start()
        }

        /** Writes [message] to the client's stderr; the channel may be gone already. */
        private fun complain(message: String) {
            runCatching {
                error?.write((message + "\n").toByteArray())
                error?.flush()
            }
        }

        private fun run(session: ChannelSession) {
            val match = GIT_COMMAND.matchEntire(commandLine.trim())
            if (match == null) {
                complain("PocketGit SSH: only git-upload-pack and git-receive-pack are allowed")
                finish(1)
                return
            }
            val operation = match.groupValues[1]
            val path = match.groupValues[2].trimStart('/')
            val parts = path.removeSuffix(".git").split('/')
            if (parts.size != 2 || parts.any { it.isEmpty() || it == "." || it == ".." }) {
                complain("Invalid repository path: $path")
                finish(1)
                return
            }
            val (owner, repo) = parts
            val access = runBlocking { resolveAccess(session.session.username, owner, repo) }
            if (access == null) {
                complain("Repository not found")
                finish(1)
                return
            }
            if (operation == "git-upload-pack" && !access.canView) {
                complain("Permission denied")
                finish(1)
                return
            }
            if (operation == "git-receive-pack" && !access.canWrite) {
                complain("Permission denied: write access required")
                finish(1)
                return
            }
            val out = output
            if (out == null) {
                finish(1)
                return
            }
            val landed = ArrayList<ReceiveCommand>()
            try {
                git.open(access.owner, access.repo).use { repository ->
                    when (operation) {
                        "git-upload-pack" -> UploadPack(repository).upload(input, out, ByteArrayOutputStream())
                        else -> {
                            val pack = ReceivePack(repository).apply {
                                // A deleted default branch would leave HEAD dangling and the repo un-clonable.
                                preReceiveHook = git.protectDefaultBranch(repository)
                                postReceiveHook = PostReceiveHook { _, commands -> landed.addAll(commands) }
                            }
                            pack.receive(input, out, ByteArrayOutputStream())
                        }
                    }
                }
            } finally {
                // sshd closes the streams right after the exit callback, so
                // anything JGit buffered has to be pushed out now.
                runCatching { out.flush() }
            }
            if (landed.isNotEmpty()) {
                val summary = landed.joinToString(", ") {
                    "${it.refName}: ${it.oldId?.name() ?: "0000"}..${it.newId?.name() ?: "0000"}"
                }
                runBlocking { onPush(access.userId, access.repoId, access.owner, access.repo, summary) }
            }
        }

        override fun destroy(session: ChannelSession) {
            // Streams are closed by sshd.
        }

        private fun finish(status: Int) {
            exitStatus = status
            runCatching { callback?.onExit(status, null, false) }
        }
    }
}
