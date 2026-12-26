package com.pocketgit.host

import android.app.Application
import android.content.Context
import com.pocketgit.host.auth.AuthService
import com.pocketgit.host.backup.SyncEngine
import com.pocketgit.host.data.*
import com.pocketgit.host.git.GitService
import com.pocketgit.host.lfs.LfsStore
import com.pocketgit.host.server.*
import com.pocketgit.host.storage.StorageManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Composition root: builds the DB, git engine, auth, backup, SSH, and HTTP server once. */
class AppContainer(val context: Context) {
    val db: PocketGitDatabase = PocketGitDatabase.get(context)
    val git: GitService = GitService(File(context.filesDir, "repos"))
    val storage: StorageManager = StorageManager(context)
    val lfs: LfsStore = LfsStore(storage.lfsRoot, db.lfsObjects())
    val auth: AuthService = AuthService(
        db.users(), db.invites(), db.sessions(), db.tokens(), db.sshKeys(), db.collaborators(),
        db.orgMembers(), db.teamMembers(), db.teamRepos(),
    )
    val webhooks: WebhookService = WebhookService(db.webhooks())
    val sync: SyncEngine = SyncEngine(db, git, storage.assetsRoot, storage.lfsRoot)
    val logBuffer: LogBuffer = LogBuffer()

    private val certFile = File(context.filesDir, "server.p12")
    private val certPassword = "pocketgit".toCharArray()

    val services: ServerServices = ServerServices(context, db, git, auth, storage, lfs, sync, webhooks, logBuffer).apply {
        pairingPin = {
            // Only an HTTPS primary has a key a replica can pin.
            if (db.settings().httpsEnabled()) CertGenerator.publicKeyFingerprint(certFile, certPassword) else null
        }
    }

    val sshServer: PocketGitSshServer = PocketGitSshServer(
        git = git,
        hostKeyFile = File(context.filesDir, "ssh/host_key"),
        portProvider = { db.settings().sshPort() },
        authenticatePassword = { username, password -> auth.authenticate(username, password) != null },
        authenticatePublicKey = { username, key ->
            val user = db.users().byUsername(username) ?: return@PocketGitSshServer false
            if (!user.enabled) return@PocketGitSshServer false
            val fingerprint = runCatching {
                com.pocketgit.host.util.SshFingerprints.fromJavaPublicKey(key)
            }.getOrElse {
                android.util.Log.w("PocketGit", "SSH fingerprint conversion failed for ${key.javaClass.name}", it)
                return@PocketGitSshServer false
            }
            db.sshKeys().byUser(user.id).any { it.fingerprint == fingerprint }
        },
        resolveAccess = { username, owner, repo ->
            val user = db.users().byUsername(username)
            val found = services.findRepo(owner, repo)
            if (user == null || found == null) null
            else {
                val (repoEntity, ownerName) = found
                SshRepoAccess(
                    userId = user.id,
                    repoId = repoEntity.id,
                    owner = ownerName,
                    repo = repoEntity.name,
                    canView = auth.canView(user, repoEntity),
                    canWrite = services.serverRole() == ServerRole.PRIMARY && auth.canWrite(user, repoEntity),
                )
            }
        },
        onPush = { actorId, repoId, owner, repo, summary -> services.pushHandler.handle(actorId, repoId, owner, repo, summary) },
    )

    init {
        // Reading the key parses a file, so it stays off the caller's dispatcher.
        services.sshHostKeyFingerprint = { withContext(Dispatchers.IO) { sshServer.hostKeyFingerprint() } }
    }

    val server: PocketGitServer = PocketGitServer(
        context = context,
        services = services,
        sshServer = sshServer,
        certFile = certFile,
        certPassword = certPassword,
    )
}

class PocketGitApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}
