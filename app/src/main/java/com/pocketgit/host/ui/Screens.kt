package com.pocketgit.host.ui

import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import com.pocketgit.host.backup.QrCode
import com.pocketgit.host.data.SettingsKeys
import com.pocketgit.host.data.Visibility

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SetupScreen(viewModel: MainViewModel, onDone: () -> Unit) {
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val server by viewModel.server.collectAsState()

    val safLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) viewModel.setSafFolder(uri)
    }

    Scaffold(topBar = { TopAppBar(title = { Text("PocketGit setup") }) }) { padding ->
        Column(
            modifier = Modifier.padding(padding).padding(16.dp).fillMaxSize().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("1. Create the admin account", fontWeight = FontWeight.Bold)
            OutlinedTextField(username, { username = it }, label = { Text("Admin username") }, singleLine = true)
            OutlinedTextField(password, { password = it }, label = { Text("Password (min 8 characters)") }, singleLine = true)
            OutlinedTextField(confirm, { confirm = it }, label = { Text("Confirm password") }, singleLine = true)
            if (password != confirm) error = "Passwords do not match"
            if (error != null) Text(error!!, color = MaterialTheme.colorScheme.error)
            Button(
                onClick = { if (password == confirm) viewModel.createAdmin(username.trim(), password) },
                enabled = username.isNotBlank() && password.length >= 8 && password == confirm,
            ) { Text("Create admin account") }

            HorizontalDivider()
            Text("2. Pick a shared storage folder (SAF)", fontWeight = FontWeight.Bold)
            Text("Repos are mirrored here and visible to other apps. Git operations use an app-private working store — see ARCHITECTURE.md.")
            Text("Current folder: ${server.safLabel ?: "none (app-private only)"}")
            OutlinedButton(onClick = { safLauncher.launch(null) }) { Text("Pick storage folder") }
            if (server.safLabel != null) OutlinedButton(onClick = viewModel::clearSafFolder) { Text("Clear folder") }

            HorizontalDivider()
            Text("3. Start the server", fontWeight = FontWeight.Bold)
            Button(onClick = viewModel::startServer) { Text("Start server") }
            Button(onClick = onDone) { Text("Continue to host GUI") }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ServerScreen(viewModel: MainViewModel, nav: NavHostController) {
    val server by viewModel.server.collectAsState()
    var httpPortText by remember(server.httpPort) { mutableStateOf(server.httpPort.toString()) }
    var sshPortText by remember(server.sshPort) { mutableStateOf(server.sshPort.toString()) }

    Scaffold(topBar = { TopAppBar(title = { Text("Server") }) }) { padding ->
        Column(
            modifier = Modifier.padding(padding).padding(16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                if (server.running) "● Running" else "○ Stopped",
                fontWeight = FontWeight.Bold,
                color = if (server.running) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
            )
            Text("Role: ${server.role}  •  HTTP port: ${server.httpPort}  •  HTTPS: ${server.httpsEnabled}  •  SSH port: ${server.sshPort}")
            Text("Working store: ${server.workingRoot}")
            Text("SAF folder: ${server.safLabel ?: "none"}")
            Text("Last sync: ${server.lastSyncAt?.let { java.util.Date(it).toString() } ?: "never"} ${server.lastSyncOk?.let { "(ok: $it)" } ?: ""}")
            if (server.running) Button(onClick = viewModel::stopServer) { Text("Stop server") }
            else Button(onClick = viewModel::startServer) { Text("Start server") }

            OutlinedTextField(httpPortText, { httpPortText = it }, label = { Text("HTTP port (restart required)") }, singleLine = true)
            Button(onClick = { httpPortText.toIntOrNull()?.let { viewModel.updateSetting(SettingsKeys.HTTP_PORT, it.toString()) } }) { Text("Save HTTP port") }
            OutlinedTextField(sshPortText, { sshPortText = it }, label = { Text("SSH port (restart required)") }, singleLine = true)
            Button(onClick = { sshPortText.toIntOrNull()?.let { viewModel.updateSetting(SettingsKeys.SSH_PORT, it.toString()) } }) { Text("Save SSH port") }
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Text("HTTPS (self-signed)")
                Switch(checked = server.httpsEnabled, onCheckedChange = { viewModel.updateSetting(SettingsKeys.HTTPS_ENABLED, it.toString()) })
            }
            OutlinedButton(onClick = { nav.navigate("logs") }) { Text("View logs") }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReposScreen(viewModel: MainViewModel) {
    val repos by viewModel.repos.collectAsState()
    val users by viewModel.users.collectAsState()
    var name by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    var isPublic by remember { mutableStateOf(true) }
    Scaffold(topBar = { TopAppBar(title = { Text("Repositories") }) }) { padding ->
        LazyColumn(modifier = Modifier.padding(padding).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                OutlinedTextField(name, { name = it }, label = { Text("New repository name") }, singleLine = true)
                OutlinedTextField(description, { description = it }, label = { Text("Description") }, singleLine = true)
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Text("Public")
                    Switch(checked = isPublic, onCheckedChange = { isPublic = it })
                }
                Button(
                    onClick = {
                        viewModel.createRepo(name.trim(), description, if (isPublic) "public" else "private", true)
                        name = ""; description = ""
                    },
                    enabled = name.isNotBlank(),
                ) { Text("Create repository") }
                Text("Manage repos remotely in the web admin. Issues and PRs are web-only in v1.", style = MaterialTheme.typography.bodySmall)
            }
            items(repos) { repo ->
                val owner = users.firstOrNull { it.id == repo.ownerId }?.username ?: "?"
                Card {
                    Row(
                        modifier = Modifier.padding(12.dp).fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column {
                            Text("${owner}/${repo.name}", fontWeight = FontWeight.Bold)
                            Text("${repo.visibility} • ${repo.description}", style = MaterialTheme.typography.bodySmall)
                        }
                        TextButton(onClick = { viewModel.deleteRepo(repo) }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UsersScreen(viewModel: MainViewModel) {
    val users by viewModel.users.collectAsState()
    val invites by viewModel.invites.collectAsState()
    val lastInvite by viewModel.lastInviteCode.collectAsState()
    Scaffold(topBar = { TopAppBar(title = { Text("Users & invites") }) }) { padding ->
        LazyColumn(modifier = Modifier.padding(padding).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                Text("Invite-only registration. New users redeem a code on the web GUI; no email is sent.", style = MaterialTheme.typography.bodySmall)
                Button(onClick = viewModel::createInvite) { Text("Create invite code") }
                if (lastInvite != null) Text("New invite code: $lastInvite", fontWeight = FontWeight.Bold)
            }
            items(users) { user ->
                Card {
                    Row(
                        modifier = Modifier.padding(12.dp).fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column {
                            Text(user.username, fontWeight = FontWeight.Bold)
                            Text("${user.role} • ${if (user.enabled) "enabled" else "disabled"}", style = MaterialTheme.typography.bodySmall)
                        }
                        TextButton(onClick = { viewModel.setUserEnabled(user, !user.enabled) }) {
                            Text(if (user.enabled) "Disable" else "Enable")
                        }
                    }
                }
            }
            item { Text("Pending / used invites: ${invites.size}", fontWeight = FontWeight.Bold) }
            items(invites) { invite ->
                Text("Invite #${invite.id} • ${if (invite.usedBy != null) "used" else "unused"} • expires ${java.util.Date(invite.expiresAt)}", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackupScreen(viewModel: MainViewModel, nav: NavHostController) {
    val server by viewModel.server.collectAsState()
    val peers by viewModel.peers.collectAsState()
    val pairing by viewModel.pairing.collectAsState()
    var primaryUrl by remember { mutableStateOf("") }
    var token by remember { mutableStateOf("") }
    val isPrimary = server.role == "PRIMARY"

    Scaffold(topBar = { TopAppBar(title = { Text("Backup & redundancy") }) }) { padding ->
        Column(
            modifier = Modifier.padding(padding).padding(16.dp).fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Role: ${server.role}", fontWeight = FontWeight.Bold)
            Text("Replicas sync bare repos + the app database after every push and every ${server.syncIntervalMinutes} minutes. Primary wins conflicts. Promotion is manual.")
            Text("Act as primary", fontWeight = FontWeight.Bold)
            Button(onClick = viewModel::generatePairing) { Text("Generate pairing QR code") }
            pairing?.let { p ->
                val payload = """{"type":"pocketgit-pair","url":"${p.url}","token":"${p.token}"}"""
                val bitmap = remember(payload) { QrCode.encode(payload) }
                Image(bitmap.asImageBitmap(), contentDescription = "Backup pairing QR code")
                Text("URL: ${p.url}")
                Text("Token: ${p.token}")
                Text("Expires: ${java.util.Date(p.expiresAt)}")
            }
            Text("Known replicas: ${peers.size}", fontWeight = FontWeight.Bold)
            peers.forEach { peer ->
                Text("• ${peer.label} — ${peer.url.ifBlank { "(not yet contacted)" }} • last sync ${peer.lastSyncAt?.let { java.util.Date(it).toString() } ?: "never"}", style = MaterialTheme.typography.bodySmall)
            }
            HorizontalDivider()
            Text("Act as replica", fontWeight = FontWeight.Bold)
            OutlinedButton(onClick = { nav.navigate("scan") }) { Text("Scan pairing QR code") }
            OutlinedTextField(primaryUrl, { primaryUrl = it }, label = { Text("Primary URL, e.g. http://192.168.1.10:8080") }, singleLine = true)
            OutlinedTextField(token, { token = it }, label = { Text("Pairing token") }, singleLine = true)
            Button(onClick = { viewModel.pairAsReplica(primaryUrl, token) }, enabled = primaryUrl.isNotBlank() && token.isNotBlank()) {
                Text("Pair as replica")
            }
            if (!isPrimary) {
                Button(onClick = viewModel::syncNow) { Text("Sync now") }
                Button(onClick = viewModel::promoteToPrimary) { Text("Promote this device to primary") }
            }
            OutlinedButton(onClick = viewModel::refresh) { Text("Refresh") }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(viewModel: MainViewModel) {
    val server by viewModel.server.collectAsState()
    var intervalText by remember(server.syncIntervalMinutes) { mutableStateOf(server.syncIntervalMinutes.toString()) }
    val safLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) viewModel.setSafFolder(uri)
    }
    Scaffold(topBar = { TopAppBar(title = { Text("Settings") }) }) { padding ->
        Column(
            modifier = Modifier.padding(padding).padding(16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Sync interval (minutes, replicas)", fontWeight = FontWeight.Bold)
            OutlinedTextField(intervalText, { intervalText = it }, label = { Text("Minutes") }, singleLine = true)
            Button(onClick = { intervalText.toIntOrNull()?.let { viewModel.updateSetting(SettingsKeys.SYNC_INTERVAL_MINUTES, it.toString()) } }) {
                Text("Save sync interval")
            }
            Text("Storage", fontWeight = FontWeight.Bold)
            Text("Working store (git): ${server.workingRoot}")
            Text("SAF folder: ${server.safLabel ?: "none"}")
            OutlinedButton(onClick = { safLauncher.launch(null) }) { Text("Pick storage folder") }
            if (server.safLabel != null) OutlinedButton(onClick = viewModel::clearSafFolder) { Text("Clear SAF folder") }
            Text("The SAF folder is a mirror of the app-private working store (JGit requires File paths). See ARCHITECTURE.md.", style = MaterialTheme.typography.bodySmall)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LogsScreen(viewModel: MainViewModel, nav: NavHostController) {
    val logs by viewModel.logs.collectAsState()
    Scaffold(topBar = { TopAppBar(title = { Text("Server logs") }, navigationIcon = { IconButton(onClick = { nav.popBackStack() }) { Text("←") } }) }) { padding ->
        LazyColumn(modifier = Modifier.padding(padding).padding(16.dp)) {
            items(logs) { entry ->
                Text("${java.util.Date(entry.time)} [${entry.level}] ${entry.message}", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
