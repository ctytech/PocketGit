package com.pocketgit.host.data

/** Centralised settings keys and defaults (confirmed decisions). */
object SettingsKeys {
    const val HTTP_PORT = "server.http_port"
    const val HTTPS_ENABLED = "server.https_enabled"
    const val SSH_PORT = "server.ssh_port"
    const val SYNC_INTERVAL_MINUTES = "server.sync_interval_minutes"
    const val SERVER_ROLE = "server.role"
    const val SERVER_NAME = "server.name"
    const val SETUP_COMPLETE = "server.setup_complete"
    // Start the foreground server after a reboot when the user opts in.
    const val AUTO_START = "server.auto_start"

    // Backup, as replica
    const val BACKUP_PRIMARY_URL = "backup.primary_url"
    const val BACKUP_PRIMARY_TOKEN = "backup.primary_token"
    // SHA-256 of the primary's HTTPS certificate, from the pairing code or the first sync.
    const val BACKUP_PRIMARY_CERT = "backup.primary_cert"
    const val BACKUP_LAST_SYNC_AT = "backup.last_sync_at"
    const val BACKUP_LAST_SYNC_OK = "backup.last_sync_ok"

    // Legacy global pairing settings from v1.1. Pairing tokens are now one
    // per backup_peers row; these keys are only read by the v2->v3 migration.
    const val BACKUP_PAIRING_TOKEN_HASH = "backup.pairing_token_hash"
    const val BACKUP_PAIRING_TOKEN = "backup.pairing_token"
    const val BACKUP_PAIRING_EXPIRES_AT = "backup.pairing_expires_at"

    const val DEFAULT_HTTP_PORT = 8080
    const val DEFAULT_HTTPS_ENABLED = false
    const val DEFAULT_SSH_PORT = 2222
    const val DEFAULT_SYNC_INTERVAL_MINUTES = 5
    const val DEFAULT_SERVER_ROLE = "PRIMARY"
    const val DEFAULT_SERVER_NAME = "PocketGit"
}

suspend fun SettingsDao.httpPort(): Int = get(SettingsKeys.HTTP_PORT)?.toIntOrNull() ?: SettingsKeys.DEFAULT_HTTP_PORT
suspend fun SettingsDao.httpsEnabled(): Boolean = get(SettingsKeys.HTTPS_ENABLED)?.toBooleanStrictOrNull() ?: SettingsKeys.DEFAULT_HTTPS_ENABLED
suspend fun SettingsDao.sshPort(): Int = get(SettingsKeys.SSH_PORT)?.toIntOrNull() ?: SettingsKeys.DEFAULT_SSH_PORT
suspend fun SettingsDao.syncIntervalMinutes(): Int =
    (get(SettingsKeys.SYNC_INTERVAL_MINUTES)?.toIntOrNull() ?: SettingsKeys.DEFAULT_SYNC_INTERVAL_MINUTES).coerceAtLeast(1)
suspend fun SettingsDao.serverRole(): ServerRole =
    runCatching { ServerRole.valueOf(get(SettingsKeys.SERVER_ROLE) ?: SettingsKeys.DEFAULT_SERVER_ROLE) }.getOrDefault(ServerRole.PRIMARY)
suspend fun SettingsDao.serverName(): String = get(SettingsKeys.SERVER_NAME) ?: SettingsKeys.DEFAULT_SERVER_NAME
suspend fun SettingsDao.setupComplete(): Boolean = get(SettingsKeys.SETUP_COMPLETE)?.toBooleanStrictOrNull() ?: false
