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
import java.io.File

/** Composition root: builds the DB, git engine, auth, backup, SSH, and HTTP server once. */
class AppContainer(val context: Context) {
    val db: PocketGitDatabase = PocketGitDatabase.get(context)
    val git: GitService = GitService(File(context.filesDir, "repos"))
    val storage: StorageManager = StorageManager(context)
    val lfs: LfsStore = LfsStore(storage.lfsRoot, db.lfsObjects())
    val auth: AuthService = AuthService(
        db.users(), db.invites(), db.sessions(), db.tokens(), db.sshKeys(), db.repos(), db.collaborators(),
        db.orgMembers(), db.teamMembers(), db.teamRepos(),
    )
    val webhooks: WebhookService = WebhookService(db.webhooks())
    val sync: SyncEngine = SyncEngine(db, git, storage.assetsRoot, storage.lfsRoot)
    val logBuffer: LogBuffer = LogBuffer()

    val services: ServerServices = ServerServices(context, db, git, auth, storage, lfs, sync, webhooks, logBuffer)
    private val pushHandler = PushHandler(services)

    val sshServer: PocketGitSshServer = PocketGitSshServer(
        git = git,
        hostKeyFile = File(context.filesDir, "ssh/host_key"),
        portProvider = { db.settings().sshPort() },
        authenticatePassword = { username, password ->
            val user = db.users().byUsername(username)
            user != null && user.enabled && auth.verifyPassword(user, password)
        },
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
                val (repoEntity, _) = found
                SshRepoAccess(
                    repoId = repoEntity.id,
                    canView = auth.canView(user, repoEntity),
                    canWrite = services.serverRole() == ServerRole.PRIMARY && auth.canWrite(user, repoEntity),
                )
            }
        },
        onPush = { repoId, summary ->
            // SSH pack handlers know owner/repo via the access check above; the
            // summary is logged and the repo mirrored by repo id lookup.
            val repo = db.repos().byId(repoId)
            if (repo != null) {
                val ownerName = services.ownerNameFor(repo) ?: return@PocketGitSshServer
                pushHandler.handle(repoId, ownerName, repo.name, summary)
            }
        },
    )

    val server: PocketGitServer = PocketGitServer(
        context = context,
        services = services,
        sshServer = sshServer,
        certFile = File(context.filesDir, "server.p12"),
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
