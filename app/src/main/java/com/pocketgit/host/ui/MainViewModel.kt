package com.pocketgit.host.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pocketgit.host.PocketGitApp
import com.pocketgit.host.data.*
import com.pocketgit.host.service.PocketGitService
import com.pocketgit.host.storage.StorageManager
import com.pocketgit.host.util.Security
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class ServerUiState(
    val running: Boolean = false,
    val httpPort: Int = SettingsKeys.DEFAULT_HTTP_PORT,
    val httpsEnabled: Boolean = false,
    val sshPort: Int = SettingsKeys.DEFAULT_SSH_PORT,
    val role: String = "PRIMARY",
    val syncIntervalMinutes: Int = 5,
    val safLabel: String? = null,
    val workingRoot: String = "",
    val lastSyncAt: Long? = null,
    val lastSyncOk: Boolean? = null,
)

data class PairingUiState(val url: String, val token: String, val expiresAt: Long)

class MainViewModel(private val context: Context) : ViewModel() {
    private val container = (context.applicationContext as PocketGitApp).container

    private val _setupComplete = MutableStateFlow<Boolean?>(null)
    val setupComplete: StateFlow<Boolean?> = _setupComplete.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    private val _server = MutableStateFlow(ServerUiState(workingRoot = container.storage.workingRoot.absolutePath))
    val server: StateFlow<ServerUiState> = _server.asStateFlow()

    private val _repos = MutableStateFlow<List<RepoEntity>>(emptyList())
    val repos: StateFlow<List<RepoEntity>> = _repos.asStateFlow()

    private val _users = MutableStateFlow<List<UserEntity>>(emptyList())
    val users: StateFlow<List<UserEntity>> = _users.asStateFlow()

    private val _invites = MutableStateFlow<List<InviteEntity>>(emptyList())
    val invites: StateFlow<List<InviteEntity>> = _invites.asStateFlow()

    private val _peers = MutableStateFlow<List<BackupPeerEntity>>(emptyList())
    val peers: StateFlow<List<BackupPeerEntity>> = _peers.asStateFlow()

    private val _logs = MutableStateFlow<List<LogEntryDto>>(emptyList())
    val logs: StateFlow<List<LogEntryDto>> = _logs.asStateFlow()

    private val _pairing = MutableStateFlow<PairingUiState?>(null)
    val pairing: StateFlow<PairingUiState?> = _pairing.asStateFlow()

    private val _lastInviteCode = MutableStateFlow<String?>(null)
    val lastInviteCode: StateFlow<String?> = _lastInviteCode.asStateFlow()

    init {
        viewModelScope.launch {
            container.server.running.collect {
                viewModelScope.launch { refreshServerState() }
            }
        }
        refreshAll()
    }

    fun showMessage(text: String) { _message.value = text }
    fun clearMessage() { _message.value = null }

    private fun refreshAll() {
        viewModelScope.launch {
            _setupComplete.value = container.db.settings().setupComplete() || container.auth.hasAnyUser()
            refreshServerState()
            refreshLists()
        }
    }

    suspend fun refreshServerState() {
        val settings = container.db.settings()
        _server.value = ServerUiState(
            running = container.server.running.value,
            httpPort = settings.httpPort(),
            httpsEnabled = settings.httpsEnabled(),
            sshPort = settings.sshPort(),
            role = settings.serverRole().name,
            syncIntervalMinutes = settings.syncIntervalMinutes(),
            safLabel = settings.get(StorageManager.KEY_SAF_LABEL),
            workingRoot = container.storage.workingRoot.absolutePath,
            lastSyncAt = settings.get(SettingsKeys.BACKUP_LAST_SYNC_AT)?.toLongOrNull(),
            lastSyncOk = settings.get(SettingsKeys.BACKUP_LAST_SYNC_OK)?.toBooleanStrictOrNull(),
        )
        _logs.value = container.logBuffer.recent()
    }

    private fun refreshLists() {
        viewModelScope.launch {
            _repos.value = container.db.repos().all()
            _users.value = container.db.users().all()
            _invites.value = container.db.invites().all()
            _peers.value = container.db.backupPeers().all()
        }
    }

    fun createAdmin(username: String, password: String) {
        viewModelScope.launch {
            try {
                container.auth.createAdmin(username, password)
                container.db.settings().put(SettingEntity(SettingsKeys.SETUP_COMPLETE, "true"))
                _setupComplete.value = true
                showMessage("Admin account created. Pick a storage folder, then start the server.")
            } catch (e: Exception) {
                showMessage(e.message ?: "Could not create admin account")
            }
        }
    }

    fun setSafFolder(uri: Uri) {
        viewModelScope.launch {
            val label = uri.path?.substringAfterLast('/') ?: uri.toString()
            container.storage.setSafFolder(uri, label)
            refreshServerState()
            showMessage("Storage folder set to $label")
        }
    }

    fun clearSafFolder() {
        viewModelScope.launch {
            container.storage.clearSafFolder()
            refreshServerState()
            showMessage("SAF folder cleared; using app-private storage only")
        }
    }

    fun startServer() {
        val intent = Intent(context, PocketGitService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent)
        else context.startService(intent)
        viewModelScope.launch { kotlinx.coroutines.delay(500); refreshServerState() }
    }

    fun stopServer() {
        context.stopService(Intent(context, PocketGitService::class.java))
        viewModelScope.launch { kotlinx.coroutines.delay(500); refreshServerState() }
    }

    fun createRepo(name: String, description: String, visibility: String, initializeReadme: Boolean) {
        viewModelScope.launch {
            val admin = container.db.users().all().firstOrNull { it.role == UserRole.ADMIN } ?: return@launch
            try {
                container.git.createBare(admin.username, name, initializeReadme, admin.username, "${admin.username}@pocketgit.local")
                val id = container.db.repos().insert(
                    RepoEntity(ownerId = admin.id, name = name, description = description, visibility = runCatching { Visibility.valueOf(visibility.uppercase()) }.getOrDefault(Visibility.PUBLIC))
                )
                container.storage.mirrorRepo(admin.username, name)
                refreshLists()
                showMessage("Repository $name created (id $id)")
            } catch (e: Exception) {
                showMessage(e.message ?: "Could not create repository")
            }
        }
    }

    fun deleteRepo(repo: RepoEntity) {
        viewModelScope.launch {
            val owner = container.db.users().byId(repo.ownerId)?.username ?: return@launch
            runCatching { container.git.delete(owner, repo.name) }
            container.db.repos().delete(repo.id)
            refreshLists()
            showMessage("Repository ${repo.name} deleted")
        }
    }

    fun createInvite() {
        viewModelScope.launch {
            val admin = container.db.users().all().firstOrNull { it.role == UserRole.ADMIN } ?: return@launch
            val (_, code) = container.auth.createInvite(admin.id)
            _lastInviteCode.value = code
            refreshLists()
            showMessage("Invite code created: $code")
        }
    }

    fun setUserEnabled(user: UserEntity, enabled: Boolean) {
        viewModelScope.launch {
            container.db.users().update(user.copy(enabled = enabled))
            refreshLists()
        }
    }

    fun generatePairing() {
        viewModelScope.launch {
            val token = Security.randomToken(24)
            val expiresAt = System.currentTimeMillis() + 30L * 24 * 60 * 60 * 1000
            container.db.settings().put(SettingEntity(SettingsKeys.BACKUP_PAIRING_TOKEN, token))
            container.db.settings().put(SettingEntity(SettingsKeys.BACKUP_PAIRING_TOKEN_HASH, Security.hashSecret(token)))
            container.db.settings().put(SettingEntity(SettingsKeys.BACKUP_PAIRING_EXPIRES_AT, expiresAt.toString()))
            container.db.backupPeers().insert(BackupPeerEntity(label = "Replica", url = "", tokenHash = Security.hashSecret(token)))
            _pairing.value = PairingUiState(
                url = "${if (container.db.settings().httpsEnabled()) "https" else "http"}://${com.pocketgit.host.server.localIpAddress()}:${container.db.settings().httpPort()}",
                token = token,
                expiresAt = expiresAt,
            )
            refreshLists()
            showMessage("Pairing code generated")
        }
    }

    fun pairAsReplica(url: String, token: String) {
        viewModelScope.launch {
            val cleanedUrl = url.trim().trimEnd('/')
            val parsed = runCatching { java.net.URI(cleanedUrl) }.getOrNull()
            if (parsed == null || parsed.scheme !in listOf("http", "https") || parsed.host.isNullOrBlank() || token.isBlank()) {
                showMessage("Invalid pairing details. Expected http(s)://host:port plus a token.")
                return@launch
            }
            container.db.settings().put(SettingEntity(SettingsKeys.BACKUP_PRIMARY_URL, cleanedUrl))
            container.db.settings().put(SettingEntity(SettingsKeys.BACKUP_PRIMARY_TOKEN, token.trim()))
            container.db.settings().put(SettingEntity(SettingsKeys.SERVER_ROLE, ServerRole.REPLICA.name))
            _pairing.value = null
            refreshServerState()
            showMessage("Paired as replica of $url. Syncing now…")
            syncNow()
        }
    }

    fun syncNow() {
        // Blocking network/git I/O must not run on the Main dispatcher.
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val url = container.db.settings().get(SettingsKeys.BACKUP_PRIMARY_URL)
            val token = container.db.settings().get(SettingsKeys.BACKUP_PRIMARY_TOKEN)
            if (url.isNullOrBlank() || token.isNullOrBlank()) {
                showMessage("Not paired as a replica yet")
                return@launch
            }
            val result = runCatching { container.sync.pullFromPrimary(url, token) }
            if (result.isFailure) {
                android.util.Log.e("PocketGit", "Replica sync failed", result.exceptionOrNull())
            }
            val ok = result.isSuccess
            if (ok) {
                container.logBuffer.log("INFO", "Replica sync succeeded (${result.getOrNull() ?: 0} repos)")
            } else {
                val error = result.exceptionOrNull()
                container.logBuffer.log("ERROR", "Replica sync failed: ${error?.message ?: error?.javaClass?.simpleName ?: "unknown error"}")
            }
            container.db.settings().put(SettingEntity(SettingsKeys.BACKUP_LAST_SYNC_AT, System.currentTimeMillis().toString()))
            container.db.settings().put(SettingEntity(SettingsKeys.BACKUP_LAST_SYNC_OK, ok.toString()))
            refreshServerState()
            refreshLists()
            showMessage(if (ok) "Sync succeeded" else "Sync failed: ${result.exceptionOrNull()?.message ?: "see Logs"}")
        }
    }

    fun promoteToPrimary() {
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val oldUrl = container.db.settings().get(SettingsKeys.BACKUP_PRIMARY_URL)
            val token = container.db.settings().get(SettingsKeys.BACKUP_PRIMARY_TOKEN)
            if (!oldUrl.isNullOrBlank() && !token.isNullOrBlank()) {
                container.sync.demoteOldPrimary(oldUrl, token)
            }
            container.db.settings().put(SettingEntity(SettingsKeys.SERVER_ROLE, ServerRole.PRIMARY.name))
            container.db.settings().put(SettingEntity(SettingsKeys.BACKUP_PRIMARY_URL, ""))
            container.db.settings().put(SettingEntity(SettingsKeys.BACKUP_PRIMARY_TOKEN, ""))
            refreshServerState()
            showMessage("This device is now the primary. Generate a new pairing code for other replicas.")
        }
    }

    fun updateSetting(key: String, value: String) {
        viewModelScope.launch {
            when (key) {
                SettingsKeys.HTTP_PORT, SettingsKeys.SSH_PORT -> {
                    val port = value.toIntOrNull()
                    if (port == null || port !in 1..65535) {
                        showMessage("Port must be a number between 1 and 65535")
                        return@launch
                    }
                    val other = if (key == SettingsKeys.HTTP_PORT)
                        container.db.settings().sshPort() else container.db.settings().httpPort()
                    if (port == other) {
                        showMessage("HTTP and SSH ports must differ")
                        return@launch
                    }
                }
                SettingsKeys.SYNC_INTERVAL_MINUTES -> {
                    val minutes = value.toIntOrNull()
                    if (minutes == null || minutes !in 1..1440) {
                        showMessage("Sync interval must be 1-1440 minutes")
                        return@launch
                    }
                }
            }
            container.db.settings().put(SettingEntity(key, value))
            refreshServerState()
        }
    }

    fun refresh() = refreshAll()
}
