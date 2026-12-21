package com.pocketgit.host.ui

import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pocketgit.host.PocketGitApp
import com.pocketgit.host.data.*
import com.pocketgit.host.server.localIpAddress
import com.pocketgit.host.service.PocketGitService
import com.pocketgit.host.storage.StorageUsage
import com.pocketgit.host.storage.measureStorage
import com.pocketgit.host.util.Security
import kotlinx.coroutines.Dispatchers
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
    val workingRoot: String = "",
    val lastSyncAt: Long? = null,
    val lastSyncOk: Boolean? = null,
    val autoStart: Boolean = false,
    val localUrl: String = "",
    val primaryUrl: String = "",
)

data class PairingUiState(val url: String, val token: String)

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

    private val _storage = MutableStateFlow<StorageUsage?>(null)
    val storage: StateFlow<StorageUsage?> = _storage.asStateFlow()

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
    fun clearPairing() { _pairing.value = null }

    private fun refreshAll() {
        viewModelScope.launch {
            _setupComplete.value = container.db.settings().setupComplete() || container.auth.hasAnyUser()
            refreshServerState()
            refreshLists()
        }
    }

    suspend fun refreshServerState() {
        val settings = container.db.settings()
        val https = settings.httpsEnabled()
        val httpPort = settings.httpPort()
        _server.value = ServerUiState(
            running = container.server.running.value,
            httpPort = httpPort,
            httpsEnabled = https,
            sshPort = settings.sshPort(),
            role = settings.serverRole().name,
            syncIntervalMinutes = settings.syncIntervalMinutes(),
            workingRoot = container.storage.workingRoot.absolutePath,
            lastSyncAt = settings.get(SettingsKeys.BACKUP_LAST_SYNC_AT)?.toLongOrNull(),
            lastSyncOk = settings.get(SettingsKeys.BACKUP_LAST_SYNC_OK)?.toBooleanStrictOrNull(),
            autoStart = settings.get(SettingsKeys.AUTO_START)?.toBooleanStrictOrNull() ?: false,
            localUrl = "${if (https) "https" else "http"}://${localIpAddress()}:$httpPort",
            primaryUrl = settings.get(SettingsKeys.BACKUP_PRIMARY_URL).orEmpty(),
        )
        _logs.value = container.logBuffer.recent()
    }

    private fun refreshLists() {
        viewModelScope.launch {
            _repos.value = container.db.repos().all()
            _users.value = container.db.users().all()
            _invites.value = container.db.invites().all()
            _peers.value = container.db.backupPeers().all()
            refreshStorage()
        }
    }

    private fun refreshStorage() {
        viewModelScope.launch(Dispatchers.IO) {
            _storage.value = runCatching { measureStorage(container.storage, container.db) }.getOrNull()
        }
    }

    private suspend fun ensurePrimary(): Boolean {
        if (container.db.settings().serverRole() == ServerRole.REPLICA) {
            showMessage("This device is a read-only replica. Make changes on the primary.")
            return false
        }
        return true
    }

    fun createAdmin(username: String, password: String) {
        viewModelScope.launch {
            try {
                container.auth.createAdmin(username, password)
                container.db.settings().put(SettingEntity(SettingsKeys.SETUP_COMPLETE, "true"))
                _setupComplete.value = true
                refreshLists()
                showMessage("Admin account created. Start the server when you are ready.")
            } catch (e: Exception) {
                showMessage(e.message ?: "Could not create admin account")
            }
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

    fun createInvite() {
        viewModelScope.launch {
            if (!ensurePrimary()) return@launch
            val admin = container.db.users().all().firstOrNull { it.role == UserRole.ADMIN } ?: return@launch
            val (_, code) = container.auth.createInvite(admin.id)
            _lastInviteCode.value = code
            refreshLists()
            showMessage("Invite code created: $code")
        }
    }

    fun setUserEnabled(user: UserEntity, enabled: Boolean) {
        viewModelScope.launch {
            if (!ensurePrimary()) return@launch
            container.db.users().update(user.copy(enabled = enabled))
            refreshLists()
        }
    }

    fun generatePairing() {
        viewModelScope.launch {
            if (!ensurePrimary()) return@launch
            val token = Security.randomToken(24)
            val sequence = container.db.backupPeers().all().size + 1
            container.db.backupPeers().insert(
                BackupPeerEntity(
                    label = "Backup device $sequence", url = "",
                    tokenHash = Security.hashSecret(token), token = token,
                )
            )
            val settings = container.db.settings()
            _pairing.value = PairingUiState(
                url = "${if (settings.httpsEnabled()) "https" else "http"}://${localIpAddress()}:${settings.httpPort()}",
                token = token,
            )
            refreshLists()
            showMessage("Pairing code generated. Scan it on the backup phone.")
        }
    }

    /** Revoke one backup device. Its token stops working for snapshot, LFS and read-only git. */
    fun revokePeer(peer: BackupPeerEntity) {
        viewModelScope.launch {
            if (!ensurePrimary()) return@launch
            container.db.backupPeers().delete(peer.id)
            if (_pairing.value?.token == peer.token) _pairing.value = null
            refreshLists()
            showMessage("Revoked ${peer.label}. That device can no longer sync.")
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
            showMessage("Paired as replica of $cleanedUrl. Syncing now…")
            syncNow()
        }
    }

    fun syncNow() {
        // Blocking network/git I/O must not run on the Main dispatcher.
        viewModelScope.launch(Dispatchers.IO) {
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
        viewModelScope.launch(Dispatchers.IO) {
            if (container.db.settings().serverRole() == ServerRole.PRIMARY) return@launch
            val oldUrl = container.db.settings().get(SettingsKeys.BACKUP_PRIMARY_URL)
            val token = container.db.settings().get(SettingsKeys.BACKUP_PRIMARY_TOKEN)
            if (!oldUrl.isNullOrBlank() && !token.isNullOrBlank()) {
                container.sync.demoteOldPrimary(oldUrl, token)
            }
            container.db.settings().put(SettingEntity(SettingsKeys.SERVER_ROLE, ServerRole.PRIMARY.name))
            container.db.settings().put(SettingEntity(SettingsKeys.BACKUP_PRIMARY_URL, ""))
            container.db.settings().put(SettingEntity(SettingsKeys.BACKUP_PRIMARY_TOKEN, ""))
            refreshServerState()
            showMessage("This device is now the primary. Generate a pairing code for its backups.")
        }
    }

    fun saveNetworkSettings(httpPortText: String, sshPortText: String, httpsEnabled: Boolean) {
        viewModelScope.launch {
            val httpPort = httpPortText.toIntOrNull()
            val sshPort = sshPortText.toIntOrNull()
            if (httpPort == null || httpPort !in 1..65535 || sshPort == null || sshPort !in 1..65535) {
                showMessage("Ports must be numbers between 1 and 65535")
                return@launch
            }
            if (httpPort == sshPort) {
                showMessage("HTTP and SSH ports must differ")
                return@launch
            }
            val settings = container.db.settings()
            settings.put(SettingEntity(SettingsKeys.HTTP_PORT, httpPort.toString()))
            settings.put(SettingEntity(SettingsKeys.SSH_PORT, sshPort.toString()))
            settings.put(SettingEntity(SettingsKeys.HTTPS_ENABLED, httpsEnabled.toString()))
            refreshServerState()
            showMessage("Network settings saved. Restart the server to apply them.")
        }
    }

    fun updateSyncInterval(text: String) {
        viewModelScope.launch {
            val minutes = text.toIntOrNull()
            if (minutes == null || minutes !in 1..1440) {
                showMessage("Sync interval must be 1-1440 minutes")
                return@launch
            }
            container.db.settings().put(SettingEntity(SettingsKeys.SYNC_INTERVAL_MINUTES, minutes.toString()))
            refreshServerState()
            showMessage("Sync interval saved")
        }
    }

    fun setAutoStart(enabled: Boolean) {
        viewModelScope.launch {
            container.db.settings().put(SettingEntity(SettingsKeys.AUTO_START, enabled.toString()))
            refreshServerState()
        }
    }

    fun refresh() = refreshAll()
}
