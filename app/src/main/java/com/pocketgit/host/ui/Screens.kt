package com.pocketgit.host.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.navigation.NavHostController
import com.pocketgit.host.BuildConfig
import com.pocketgit.host.backup.QrCode
import com.pocketgit.host.data.BackupPeerEntity
import com.pocketgit.host.data.LogEntryDto
import com.pocketgit.host.data.UserRole
import com.pocketgit.host.server.LICENSES_ASSET
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private fun fmtBytes(bytes: Long): String {
    var value = bytes.toDouble()
    val units = arrayOf("B", "KB", "MB", "GB", "TB")
    var unit = 0
    while (value >= 1024 && unit < units.size - 1) { value /= 1024; unit++ }
    return if (unit == 0) bytes.toString() + " B" else String.format(Locale.US, "%.1f %s", value, units[unit])
}

private fun fmtTime(ts: Long?): String {
    if (ts == null) return "Never"
    return SimpleDateFormat("d MMM yyyy, HH:mm", Locale.getDefault()).format(Date(ts))
}

private fun hostOf(url: String): String =
    runCatching { Uri.parse(url).host }.getOrNull()?.takeIf { it.isNotBlank() } ?: "phone"

@Composable
private fun Intro(kicker: String, title: String, description: String? = null) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Kicker(kicker)
        Kicker("PocketGit")
    }
    Spacer(Modifier.height(18.dp))
    PageTitle(title)
    if (description != null) {
        Spacer(Modifier.height(10.dp))
        Text(description, style = MaterialTheme.typography.bodyLarge, color = MutedInk)
    }
}

@Composable
private fun BackBar(label: String, onBack: () -> Unit) {
    TextButton(onClick = onBack) { Text("←  " + label, style = MaterialTheme.typography.labelLarge) }
}

@Composable
private fun ThinRule(space: Int = 24) {
    Spacer(Modifier.height(space.dp))
    Rule()
    Spacer(Modifier.height(space.dp))
}

@Composable
private fun OpenAddressButton(url: String, label: String = "Open web interface") {
    val context = LocalContext.current
    SwissButton(label, onClick = {
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
    }, modifier = Modifier.fillMaxWidth(), enabled = url.isNotBlank())
}

// ---------------------------------------------------------------------------

@Composable
fun SetupScreen(viewModel: MainViewModel, onDone: () -> Unit) {
    val server by viewModel.server.collectAsState()
    val users by viewModel.users.collectAsState()
    val admin = users.firstOrNull { it.role == UserRole.ADMIN }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var localError by remember { mutableStateOf<String?>(null) }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp),
    ) {
        Spacer(Modifier.height(18.dp))
        Intro(
            "Setup / first run",
            "A git server\nthat fits\nin your pocket.",
            "PocketGit hosts the repositories on this phone. Create the admin account, then start the server and open the web GUI from a browser on the same Wi-Fi or VPN.",
        )
        ThinRule()
        SectionTitle("01", "Admin account", "One admin owns this host. There is no password recovery — store it safely.")
        Spacer(Modifier.height(16.dp))
        if (admin == null) {
            SwissField(username, { username = it }, "Admin username", placeholder = "you", singleLine = true)
            Spacer(Modifier.height(14.dp))
            SwissField(password, { password = it }, "Password · min 8 characters", password = true)
            Spacer(Modifier.height(14.dp))
            SwissField(confirm, { confirm = it }, "Confirm password", password = true)
            if (password.isNotEmpty() && password != confirm) {
                Spacer(Modifier.height(8.dp))
                Text("Passwords do not match", color = Signal, style = MaterialTheme.typography.bodySmall)
            }
            if (localError != null) {
                Spacer(Modifier.height(8.dp))
                Text(localError!!, color = Signal, style = MaterialTheme.typography.bodySmall)
            }
            Spacer(Modifier.height(16.dp))
            SwissButton(
                "Create admin account",
                onClick = {
                    localError = null
                    if (password != confirm) localError = "Passwords do not match"
                    else viewModel.createAdmin(username.trim(), password)
                },
                modifier = Modifier.fillMaxWidth(),
                enabled = username.isNotBlank() && password.length >= 8 && password == confirm,
            )
        } else {
            Notice("Admin account ready: " + admin.username + ". This phone is now yours to host.")
        }
        ThinRule()
        SectionTitle("02", "Start the host", "The server runs in the foreground. Stop it any time from the host console.")
        Spacer(Modifier.height(14.dp))
        Text(
            if (server.running) "The server is running." else "The server is stopped.",
            style = MaterialTheme.typography.titleMedium,
        )
        Spacer(Modifier.height(10.dp))
        SwissButton(
            if (server.running) "Stop server" else "Start server",
            onClick = { if (server.running) viewModel.stopServer() else viewModel.startServer() },
            modifier = Modifier.fillMaxWidth(), enabled = admin != null,
        )
        Spacer(Modifier.height(10.dp))
        SwissButton("Open the host console", onClick = onDone, modifier = Modifier.fillMaxWidth(), kind = SwissButtonKind.Outline)
        Spacer(Modifier.height(22.dp))
        Notice("Your repositories live only in PocketGit's app-private storage. Uninstalling the app erases them — pair a backup phone or download a repository ZIP from the web GUI.", danger = true)
        Spacer(Modifier.height(40.dp))
    }
}

// ---------------------------------------------------------------------------

@Composable
fun ServerScreen(viewModel: MainViewModel, nav: NavHostController) {
    val server by viewModel.server.collectAsState()
    val storage by viewModel.storage.collectAsState()
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var showQr by remember { mutableStateOf(false) }
    val sshAddress = "ssh://git@" + hostOf(server.localUrl) + ":" + server.sshPort

    @Composable
    fun AddressQrDialog() {
        Dialog(onDismissRequest = { showQr = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Column(
                Modifier.fillMaxWidth().padding(24.dp).background(Paper).border(1.dp, Ink).padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Kicker("Web address")
                Spacer(Modifier.height(12.dp))
                Image(
                    QrCode.encode(server.localUrl).asImageBitmap(),
                    contentDescription = "QR code for the web interface",
                    modifier = Modifier.size(236.dp),
                )
                Spacer(Modifier.height(12.dp))
                Text(server.localUrl, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(4.dp))
                Text("Scan on a device that shares your Wi-Fi or VPN.", style = MaterialTheme.typography.bodySmall, color = MutedInk)
                Spacer(Modifier.height(16.dp))
                SwissButton("Close", { showQr = false }, Modifier.fillMaxWidth(), kind = SwissButtonKind.Outline)
            }
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp)) {
        Spacer(Modifier.height(18.dp))
        Intro("01 / Host console", "Server", "This phone is the machine. Everything else connects to it.")
        Spacer(Modifier.height(20.dp))
        Box(Modifier.fillMaxWidth().background(Ink).padding(20.dp)) {
            Column {
                Text(if (server.running) "RUNNING" else "STOPPED", style = MaterialTheme.typography.displayMedium, color = Paper)
                Spacer(Modifier.height(6.dp))
                Text(
                    if (server.running) "Serving on your local network" else "Idle. Start the server when you need it.",
                    color = Paper.copy(alpha = 0.68f), style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(Modifier.height(16.dp))
                Text(
                    "ROLE  " + server.role + "   /   " + (if (server.httpsEnabled) "HTTPS" else "HTTP"),
                    color = Paper, style = MaterialTheme.typography.labelSmall, letterSpacing = 1.2.sp,
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        SwissButton(
            if (server.running) "Stop server" else "Start server",
            onClick = { if (server.running) viewModel.stopServer() else viewModel.startServer() },
            modifier = Modifier.fillMaxWidth(),
        )
        if (server.role == "REPLICA") {
            Spacer(Modifier.height(12.dp))
            Notice("READ-ONLY REPLICA. Content is pulled from the primary. Repositories cannot be changed here.")
        }
        ThinRule()
        SectionTitle("02", "Connection", "Open the web GUI from a computer, or point git at this address.")
        Spacer(Modifier.height(14.dp))
        if (server.running) {
            Kicker("Web interface")
            Spacer(Modifier.height(4.dp))
            SelectionContainer { Text(server.localUrl, style = MaterialTheme.typography.headlineMedium) }
            Spacer(Modifier.height(12.dp))
            OpenAddressButton(server.localUrl)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SwissButton("Copy address", onClick = {
                    clipboard.setText(AnnotatedString(server.localUrl))
                    viewModel.showMessage("Address copied")
                }, modifier = Modifier.weight(1f), kind = SwissButtonKind.Outline)
                SwissButton("Show QR", onClick = { showQr = true }, modifier = Modifier.weight(1f), kind = SwissButtonKind.Outline)
            }
            Spacer(Modifier.height(14.dp))
            Kicker("SSH")
            Spacer(Modifier.height(4.dp))
            SelectionContainer { Text(sshAddress, style = MaterialTheme.typography.bodyLarge) }
            Spacer(Modifier.height(16.dp))
            Text(
                "Private network only: use your Wi-Fi LAN or a VPN such as Tailscale. PocketGit is not hardened for direct internet exposure.",
                style = MaterialTheme.typography.bodySmall, color = MutedInk,
            )
        } else {
            Text("Start the server to get a web address, SSH endpoint and QR code.", color = MutedInk)
        }
        ThinRule()
        SectionTitle("03", "At a glance")
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Metric((storage?.repoCount ?: 0).toString(), "Repositories", Modifier.weight(1f))
            Metric(fmtBytes((storage?.gitBytes ?: 0) + (storage?.lfsBytes ?: 0) + (storage?.assetsBytes ?: 0)), "Stored", Modifier.weight(1f))
        }
        Spacer(Modifier.height(18.dp))
        if (server.role == "REPLICA") {
            Text("Last sync  " + fmtTime(server.lastSyncAt) + (if (server.lastSyncOk == false) "  ·  failed" else ""), style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(16.dp))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SwissButton("Access & invites", { nav.navigate("access") }, Modifier.weight(1f), kind = SwissButtonKind.Outline)
            SwissButton("Logs", { nav.navigate("logs") }, Modifier.weight(1f), kind = SwissButtonKind.Outline)
        }
        Spacer(Modifier.height(18.dp))
        Text("PocketGit ${BuildConfig.VERSION_NAME}  ·  runs in a foreground service", style = MaterialTheme.typography.bodySmall, color = MutedInk)
        Spacer(Modifier.height(24.dp))
    }

    if (showQr) AddressQrDialog()
}

// ---------------------------------------------------------------------------

@Composable
fun StorageScreen(viewModel: MainViewModel, nav: NavHostController) {
    val server by viewModel.server.collectAsState()
    val usage by viewModel.storage.collectAsState()
    val context = LocalContext.current
    val u = usage
    val used = u?.let { it.gitBytes + it.lfsBytes + it.assetsBytes } ?: 0L

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp)) {
        Spacer(Modifier.height(18.dp))
        Intro("02 / Local data", "Storage", "Everything PocketGit hosts is in this app's private storage.")
        Spacer(Modifier.height(22.dp))
        if (u == null) {
            Text("Measuring storage…", color = MutedInk)
        } else {
            Metric(fmtBytes(used), "Used by PocketGit")
            Spacer(Modifier.height(4.dp))
            Text(fmtBytes(u.freeBytes) + " available on this device", style = MaterialTheme.typography.bodyMedium, color = MutedInk)
            Spacer(Modifier.height(20.dp))
            StorageRow("Git repositories", fmtBytes(u.gitBytes), u.repoCount.toString() + " repos")
            Rule()
            StorageRow("Git LFS objects", fmtBytes(u.lfsBytes), u.lfsCount.toString() + " objects")
            Rule()
            StorageRow("Release assets", fmtBytes(u.assetsBytes), "downloads")
            ThinRule()
            SectionTitle("01", "Repositories", "Sorted by local size. Manage contents in the web GUI.")
            Spacer(Modifier.height(12.dp))
            if (u.repos.isEmpty()) {
                Text("No repositories yet. Create one in the web GUI.", color = MutedInk)
            }
            u.repos.forEachIndexed { index, repo ->
                Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalAlignment = Alignment.Top) {
                    Text((index + 1).toString().padStart(2, '0'), style = MaterialTheme.typography.labelSmall, color = MutedInk, modifier = Modifier.width(30.dp))
                    Column(Modifier.weight(1f)) {
                        Text(repo.owner + "/" + repo.name, style = MaterialTheme.typography.titleMedium)
                        Text(fmtBytes(repo.gitBytes) + " git  ·  " + repo.lfsCount + " LFS  ·  " + fmtBytes(repo.lfsBytes), style = MaterialTheme.typography.bodySmall, color = MutedInk)
                    }
                }
                Rule()
            }
            Spacer(Modifier.height(18.dp))
            if (server.running) {
                SwissButton("Open the web interface", onClick = {
                    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(server.localUrl))) }
                }, modifier = Modifier.fillMaxWidth(), kind = SwissButtonKind.Outline)
                Spacer(Modifier.height(18.dp))
            }
            Notice("App-private means other apps cannot read these files, but uninstalling PocketGit or clearing its data erases everything. Pair a backup phone from the Backup tab to keep a second copy.", danger = true)
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun StorageRow(title: String, value: String, detail: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 14.dp), verticalAlignment = Alignment.Bottom) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MutedInk)
        }
        Text(value, style = MaterialTheme.typography.titleLarge)
    }
}

// ---------------------------------------------------------------------------

@Composable
fun BackupScreen(viewModel: MainViewModel, nav: NavHostController) {
    val server by viewModel.server.collectAsState()
    val peers by viewModel.peers.collectAsState()
    val pairing by viewModel.pairing.collectAsState()
    val isPrimary = server.role == "PRIMARY"
    var revokeTarget by remember { mutableStateOf<BackupPeerEntity?>(null) }
    var confirmPromote by remember { mutableStateOf(false) }
    var showReplicaForm by remember(server.role) { mutableStateOf(!isPrimary) }
    var primaryUrl by remember(server.primaryUrl) { mutableStateOf(server.primaryUrl) }
    var token by remember { mutableStateOf("") }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp)) {
        Spacer(Modifier.height(18.dp))
        Intro("03 / Redundancy", "Backup", "A second phone can mirror the repositories and database. The primary always wins.")
        Spacer(Modifier.height(20.dp))
        Box(Modifier.fillMaxWidth().background(Ink).padding(20.dp)) {
            Column {
                Text(server.role, style = MaterialTheme.typography.displayMedium, color = Paper)
                Spacer(Modifier.height(4.dp))
                Text(
                    if (isPrimary) "This phone is the source of truth." else "This phone is a read-only mirror.",
                    style = MaterialTheme.typography.bodyMedium, color = Paper.copy(alpha = 0.68f),
                )
            }
        }

        if (isPrimary) {
            ThinRule()
            SectionTitle("01", "Pair a backup phone", "Each device gets its own token. Generate a code, then scan it on the backup phone.")
            Spacer(Modifier.height(14.dp))
            SwissButton("Generate pairing code", { viewModel.generatePairing() }, Modifier.fillMaxWidth())
            if (pairing != null) {
                Spacer(Modifier.height(14.dp))
                val p = pairing!!
                val payload = pairingPayload(p.url, p.token, p.pin)
                val bitmap = remember(payload) { QrCode.encode(payload) }
                Column(
                    Modifier.fillMaxWidth().background(Color.White).border(1.dp, Ink).padding(18.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Image(bitmap.asImageBitmap(), contentDescription = "Backup pairing QR code", modifier = Modifier.size(230.dp))
                    Spacer(Modifier.height(12.dp))
                    Kicker("URL")
                    SelectionContainer { Text(p.url, style = MaterialTheme.typography.bodyLarge) }
                    Spacer(Modifier.height(10.dp))
                    Kicker("Token")
                    SelectionContainer { Text(p.token, style = MaterialTheme.typography.bodyLarge, fontFamily = FontFamily.Monospace) }
                    Spacer(Modifier.height(12.dp))
                    Text("The token is valid until you revoke this backup device.", style = MaterialTheme.typography.bodySmall, color = MutedInk)
                    Spacer(Modifier.height(8.dp))
                    SwissButton("Hide code", { viewModel.clearPairing() }, kind = SwissButtonKind.Quiet)
                }
            }
            ThinRule()
            SectionTitle("02", "Authorized backup devices", peers.size.toString() + " on this primary")
            Spacer(Modifier.height(12.dp))
            if (peers.isEmpty()) {
                Notice("No backup phone is authorized. Generate a pairing code above when you are ready.")
            }
            peers.forEach { peer ->
                PeerRow(peer = peer, onRevoke = { revokeTarget = peer })
                Rule()
            }
            Spacer(Modifier.height(14.dp))
            Text(
                "Revoking a device erases its token. Its snapshot, Git LFS and read-only git access stop immediately; other backup phones are unaffected.",
                style = MaterialTheme.typography.bodySmall, color = MutedInk,
            )
        } else {
            ThinRule()
            SectionTitle("01", "Replica sync", "Pull the latest snapshot and repositories from the primary.")
            Spacer(Modifier.height(8.dp))
            Text("Primary  " + server.primaryUrl, style = MaterialTheme.typography.bodyMedium)
            Text("Last sync  " + fmtTime(server.lastSyncAt) + (if (server.lastSyncOk == false) "  ·  failed — see Logs" else ""), style = MaterialTheme.typography.bodyMedium, color = MutedInk)
            Spacer(Modifier.height(14.dp))
            SwissButton("Sync now", { viewModel.syncNow() }, Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            SwissButton("Promote to primary", { confirmPromote = true }, Modifier.fillMaxWidth(), kind = SwissButtonKind.Outline)
        }

        ThinRule()
        if (!isPrimary || showReplicaForm) {
            SectionTitle(if (isPrimary) "03" else "02", "Pair with a primary phone",
                "Scan the QR code on the primary, or enter the address and token by hand.")
            Spacer(Modifier.height(14.dp))
            SwissButton("Scan pairing QR code", { nav.navigate("scan") }, Modifier.fillMaxWidth(), kind = SwissButtonKind.Outline)
            Spacer(Modifier.height(16.dp))
            SwissField(primaryUrl, { primaryUrl = it }, "Primary URL", placeholder = "http://192.168.1.20:8080")
            Spacer(Modifier.height(14.dp))
            SwissField(token, { token = it }, "Pairing token", placeholder = "token shown on the primary")
            Spacer(Modifier.height(14.dp))
            SwissButton(
                if (isPrimary) "Switch this phone to replica" else "Re-pair this replica",
                onClick = { viewModel.pairAsReplica(primaryUrl, token) },
                enabled = primaryUrl.isNotBlank() && token.isNotBlank(), modifier = Modifier.fillMaxWidth(),
            )
            if (isPrimary) {
                Spacer(Modifier.height(8.dp))
                Text("This changes the phone's role to replica. Do this only if another primary is serving your data.",
                    style = MaterialTheme.typography.bodySmall, color = MutedInk)
            }
        } else {
            SwissButton("Pair this phone with another primary", { showReplicaForm = true }, Modifier.fillMaxWidth(), kind = SwissButtonKind.Quiet)
        }
        Spacer(Modifier.height(10.dp))
        SwissButton("Refresh", { viewModel.refresh() }, Modifier.fillMaxWidth(), kind = SwissButtonKind.Quiet)
        Spacer(Modifier.height(24.dp))
    }

    revokeTarget?.let { peer ->
        AlertDialog(
            onDismissRequest = { revokeTarget = null }, shape = RoundedCornerShape(0.dp), containerColor = Paper,
            title = { Text("Revoke " + peer.label + "?", style = MaterialTheme.typography.headlineMedium) },
            text = { Text("This device immediately loses access to snapshots, Git LFS objects and read-only git. It can no longer back up this phone. Other devices are unaffected.") },
            confirmButton = { TextButton(onClick = { viewModel.revokePeer(peer); revokeTarget = null }) { Text("Revoke", color = Signal) } },
            dismissButton = { TextButton(onClick = { revokeTarget = null }) { Text("Cancel", color = Ink) } },
        )
    }
    if (confirmPromote) {
        AlertDialog(
            onDismissRequest = { confirmPromote = false }, shape = RoundedCornerShape(0.dp), containerColor = Paper,
            title = { Text("Promote this phone?", style = MaterialTheme.typography.headlineMedium) },
            text = { Text("This replica becomes the primary. PocketGit will try to demote the old primary. You will need to generate new pairing codes for other backups.") },
            confirmButton = { TextButton(onClick = { confirmPromote = false; viewModel.promoteToPrimary() }) { Text("Promote", color = Ink) } },
            dismissButton = { TextButton(onClick = { confirmPromote = false }) { Text("Cancel", color = Ink) } },
        )
    }
}

@Composable
private fun PeerRow(peer: BackupPeerEntity, onRevoke: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f)) {
                Text(peer.label, style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(3.dp))
                Text(peer.url.ifBlank { "Waiting for its first sync" }, style = MaterialTheme.typography.bodySmall, color = MutedInk)
                Spacer(Modifier.height(5.dp))
                Text(
                    when (peer.lastSyncOk) {
                        true -> "Last sync OK  ·  " + fmtTime(peer.lastSyncAt)
                        false -> "Last sync failed  ·  " + fmtTime(peer.lastSyncAt)
                        null -> "Never synced"
                    },
                    style = MaterialTheme.typography.labelSmall, color = if (peer.lastSyncOk == false) Signal else MutedInk,
                )
            }
            SwissButton("Revoke", onRevoke, kind = SwissButtonKind.Danger)
        }
    }
}

// ---------------------------------------------------------------------------

@Composable
fun SettingsScreen(viewModel: MainViewModel, nav: NavHostController) {
    val server by viewModel.server.collectAsState()
    val context = LocalContext.current
    var httpText by remember(server.httpPort) { mutableStateOf(server.httpPort.toString()) }
    var sshText by remember(server.sshPort) { mutableStateOf(server.sshPort.toString()) }
    var httpsEnabled by remember(server.httpsEnabled) { mutableStateOf(server.httpsEnabled) }
    var intervalText by remember(server.syncIntervalMinutes) { mutableStateOf(server.syncIntervalMinutes.toString()) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp)) {
        Spacer(Modifier.height(18.dp))
        Intro("04 / Device", "Settings", "Network, always-on behaviour and maintenance.")
        ThinRule()
        SectionTitle("01", "Always-on", "For an old phone living on a charger: bring the server back automatically after a reboot.")
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Resume after reboot", style = MaterialTheme.typography.titleLarge)
                Text("Starts the foreground server automatically when Android boots.", style = MaterialTheme.typography.bodySmall, color = MutedInk)
            }
            SwissSwitch(server.autoStart, { viewModel.setAutoStart(it) })
        }
        Spacer(Modifier.height(10.dp))
        Text(
            "Android may still pause background networking. For a long-term phone, leave it charging and allow PocketGit in battery settings.",
            style = MaterialTheme.typography.bodySmall, color = MutedInk,
        )
        Spacer(Modifier.height(8.dp))
        SwissButton("Open Android app settings", onClick = {
            runCatching {
                context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
            }
        }, kind = SwissButtonKind.Quiet)
        ThinRule()
        SectionTitle("02", "Network", "Changing a port or HTTPS restarts nothing by itself — stop and start the server afterwards.")
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            SwissField(httpText, { httpText = it }, "HTTP port", Modifier.weight(1f), keyboardType = androidx.compose.ui.text.input.KeyboardType.Number)
            SwissField(sshText, { sshText = it }, "SSH port", Modifier.weight(1f), keyboardType = androidx.compose.ui.text.input.KeyboardType.Number)
        }
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("HTTPS (self-signed)", style = MaterialTheme.typography.titleLarge)
                Text("Encrypts browser and git traffic on the local network.", style = MaterialTheme.typography.bodySmall, color = MutedInk)
            }
            SwissSwitch(httpsEnabled, { httpsEnabled = it })
        }
        Spacer(Modifier.height(12.dp))
        // What SSH asks a client to confirm on first contact; a user compares the two.
        val hostKey = server.sshHostKeyFingerprint
        val clipboard = LocalClipboardManager.current
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("SSH host key", style = MaterialTheme.typography.titleLarge)
                Text(hostKey ?: "Not available yet.", style = MaterialTheme.typography.bodySmall, color = MutedInk)
            }
            if (hostKey != null) SwissButton("Copy", {
                clipboard.setText(AnnotatedString(hostKey))
                viewModel.showMessage("SSH host key copied")
            }, kind = SwissButtonKind.Quiet)
        }
        Text("The fingerprint SSH asks you to confirm the first time you connect.", style = MaterialTheme.typography.bodySmall, color = MutedInk)
        Spacer(Modifier.height(14.dp))
        SwissButton("Save network settings", { viewModel.saveNetworkSettings(httpText, sshText, httpsEnabled) }, Modifier.fillMaxWidth())
        ThinRule()
        SectionTitle("03", "Replica sync", "How often a replica pulls changes from its primary.")
        Spacer(Modifier.height(14.dp))
        SwissField(intervalText, { intervalText = it }, "Sync interval (minutes)", keyboardType = androidx.compose.ui.text.input.KeyboardType.Number)
        Spacer(Modifier.height(14.dp))
        SwissButton("Save interval", { viewModel.updateSyncInterval(intervalText) }, Modifier.fillMaxWidth(), kind = SwissButtonKind.Outline)
        ThinRule()
        SectionTitle("04", "Maintenance")
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SwissButton("Access & invites", { nav.navigate("access") }, Modifier.weight(1f), kind = SwissButtonKind.Outline)
            SwissButton("Server logs", { nav.navigate("logs") }, Modifier.weight(1f), kind = SwissButtonKind.Outline)
        }
        Spacer(Modifier.height(8.dp))
        SwissButton("Open source licenses", { nav.navigate("licenses") }, Modifier.fillMaxWidth(), kind = SwissButtonKind.Quiet)
        Spacer(Modifier.height(16.dp))
        Text("Storage root", style = MaterialTheme.typography.labelSmall, color = MutedInk)
        Text(server.workingRoot, style = MaterialTheme.typography.bodySmall, color = MutedInk)
        Spacer(Modifier.height(14.dp))
        Notice("PocketGit ${BuildConfig.VERSION_NAME} — repositories, LFS objects and release assets are stored in app-private files. Uninstalling or clearing app data deletes them; a paired backup phone is the safe copy.", danger = true)
        Spacer(Modifier.height(24.dp))
    }
}

// ---------------------------------------------------------------------------

@Composable
fun AccessScreen(viewModel: MainViewModel, nav: NavHostController) {
    val users by viewModel.users.collectAsState()
    val invites by viewModel.invites.collectAsState()
    val lastInvite by viewModel.lastInviteCode.collectAsState()
    val server by viewModel.server.collectAsState()
    val clipboard = LocalClipboardManager.current
    val readOnly = server.role == "REPLICA"

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp)) {
        Spacer(Modifier.height(8.dp))
        BackBar("Back") { nav.popBackStack() }
        Spacer(Modifier.height(8.dp))
        Intro("Access / Admin", "People & invites", "Invite-only accounts for the web GUI and git. New users redeem a code on the web.")
        if (readOnly) {
            Spacer(Modifier.height(14.dp))
            Notice("Read-only replica — account changes must be made on the primary.", danger = true)
        }
        ThinRule()
        SectionTitle("01", "Accounts", users.size.toString() + " registered")
        Spacer(Modifier.height(12.dp))
        users.forEach { user ->
            Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(user.username, style = MaterialTheme.typography.titleLarge)
                    Text(user.role.name + "  ·  " + (if (user.enabled) "enabled" else "disabled"), style = MaterialTheme.typography.bodySmall, color = MutedInk)
                }
                if (user.role != UserRole.ADMIN) {
                    SwissButton(if (user.enabled) "Disable" else "Enable", {
                        viewModel.setUserEnabled(user, !user.enabled)
                    }, kind = SwissButtonKind.Outline, enabled = !readOnly)
                }
            }
            Rule()
        }
        ThinRule()
        SectionTitle("02", "Invite codes", "Each code is single-use and expires after 7 days.")
        Spacer(Modifier.height(12.dp))
        SwissButton("Create invite code", { viewModel.createInvite() }, Modifier.fillMaxWidth(), enabled = !readOnly)
        if (lastInvite != null) {
            Spacer(Modifier.height(14.dp))
            Column(Modifier.fillMaxWidth().background(Ink).padding(18.dp)) {
                Text("NEW INVITE CODE", style = MaterialTheme.typography.labelSmall, color = Paper.copy(alpha = 0.65f))
                Spacer(Modifier.height(6.dp))
                SelectionContainer { Text(lastInvite!!, style = MaterialTheme.typography.headlineLarge, color = Paper, fontFamily = FontFamily.Monospace) }
                Spacer(Modifier.height(8.dp))
                SwissButton("Copy code", {
                    clipboard.setText(AnnotatedString(lastInvite!!))
                    viewModel.showMessage("Invite code copied")
                }, kind = SwissButtonKind.Quiet)
            }
        }
        Spacer(Modifier.height(16.dp))
        if (invites.isEmpty()) {
            Text("No invite codes yet.", color = MutedInk, style = MaterialTheme.typography.bodyMedium)
        }
        invites.forEach { inv ->
            Row(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
                Text("#" + inv.id, style = MaterialTheme.typography.labelMedium, modifier = Modifier.width(46.dp))
                Column(Modifier.weight(1f)) {
                    Text(if (inv.usedBy != null) "Used" else "Unused", style = MaterialTheme.typography.bodyMedium)
                    Text("Expires " + fmtTime(inv.expiresAt), style = MaterialTheme.typography.bodySmall, color = MutedInk)
                }
            }
            Rule()
        }
        Spacer(Modifier.height(24.dp))
    }
}

// ---------------------------------------------------------------------------

@Composable
fun LogsScreen(viewModel: MainViewModel, nav: NavHostController) {
    val logs by viewModel.logs.collectAsState()
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 24.dp)) {
        item {
            Spacer(Modifier.height(8.dp))
            BackBar("Back") { nav.popBackStack() }
            Spacer(Modifier.height(8.dp))
            Intro("Diagnostics", "Server logs", "The last " + logs.size + " events from this device, newest first.")
            ThinRule()
        }
        if (logs.isEmpty()) item { Text("Nothing logged yet.", color = MutedInk) }
        // Keyed by id: two entries can share the same text and the same millisecond.
        items(logs, key = { it.id }) { entry -> LogRow(entry) }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

@Composable
private fun LogRow(entry: LogEntryDto) {
    Column(Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(entry.level, style = MaterialTheme.typography.labelSmall, color = if (entry.level == "ERROR") Signal else MutedInk)
            Spacer(Modifier.width(10.dp))
            Text(SimpleDateFormat("d MMM, HH:mm:ss", Locale.getDefault()).format(Date(entry.time)), style = MaterialTheme.typography.labelSmall, color = MutedInk)
        }
        Spacer(Modifier.height(4.dp))
        Text(entry.message, style = MaterialTheme.typography.bodyMedium, color = if (entry.level == "ERROR") Signal else Ink)
    }
    Rule()
}

// ---------------------------------------------------------------------------

@Composable
fun LicensesScreen(nav: NavHostController) {
    val context = LocalContext.current
    var text by remember { mutableStateOf<String?>(null) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        val loaded = withContext(Dispatchers.IO) {
            runCatching { context.assets.open(LICENSES_ASSET).use { it.readBytes() }.toString(Charsets.UTF_8) }.getOrNull()
        }
        if (loaded == null) failed = true else text = loaded
    }

    // Split once per loaded text, not on every recomposition of the list.
    val paragraphs = text?.let { remember(it) { licenseParagraphs(it) } }
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 24.dp)) {
        item {
            Spacer(Modifier.height(8.dp))
            BackBar("Back") { nav.popBackStack() }
            Spacer(Modifier.height(8.dp))
            Intro("About", "Open source licenses", "PocketGit is MIT licensed. It is built with the components below, each under its own license. While the server runs, the same text is at /licenses.md.")
            ThinRule()
        }
        when {
            failed -> item { Notice("The license notices are missing from this build. See THIRD_PARTY_NOTICES.md in the PocketGit repository.", danger = true) }
            paragraphs == null -> item { Text("Loading notices…", color = MutedInk) }
            else -> items(paragraphs) { paragraph ->
                SelectionContainer { Text(paragraph, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace) }
                Spacer(Modifier.height(12.dp))
            }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

/** The generated Markdown as plain text for the console: code fences dropped, blank-line separated blocks. */
private fun licenseParagraphs(text: String): List<String> =
    text.lineSequence().filterNot { it.trim().startsWith("```") }.joinToString("\n")
        .split(Regex("\n\\s*\n")).map { it.trim() }.filter { it.isNotEmpty() }
