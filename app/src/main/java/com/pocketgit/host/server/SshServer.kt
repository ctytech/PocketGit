package com.pocketgit.host.server

import com.pocketgit.host.git.GitService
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

    val isRunning: Boolean get() = server?.isStarted == true

    suspend fun start() {
        if (isRunning) return
        // Android has no javax.management; sshd's default provider discovery
        // reflectively loads provider classes that reference it and fails.
        // Restrict sshd to the BouncyCastle registrar only, and register the
        // BC provider directly before any sshd class initialization.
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
        // sshd's default authorized-keys authenticator resolves a user home
        // folder at class-init; Android's user.home is not usable here.
        System.setProperty("user.home", hostKeyFile.parentFile?.absolutePath ?: "/data/local/tmp")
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
        sshd.keyPairProvider = SimpleGeneratorHostKeyProvider(hostKeyFile.toPath())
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
