package com.pocketgit.host

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.pocketgit.host.ui.*

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                val vm: MainViewModel = viewModel(
                    factory = object : ViewModelProvider.Factory {
                        @Suppress("UNCHECKED_CAST")
                        override fun <T : ViewModel> create(modelClass: Class<T>): T =
                            MainViewModel(this@MainActivity) as T
                    }
                )
                PocketGitNavHost(vm)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PocketGitNavHost(viewModel: MainViewModel) {
    val setupComplete by viewModel.setupComplete.collectAsState()
    val message by viewModel.message.collectAsState()
    val nav = rememberNavController()
    val backStack by nav.currentBackStackEntryAsState()
    val currentRoute = backStack?.destination?.route
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(message) {
        if (message != null) {
            snackbarHostState.showSnackbar(message!!)
            viewModel.clearMessage()
        }
    }

    val startDestination = if (setupComplete == false) "setup" else "server"
    val tabRoutes = listOf("server", "repos", "users", "backup", "settings")

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            if (currentRoute in tabRoutes) {
                NavigationBar {
                    NavigationBarItem(
                        selected = currentRoute == "server", onClick = { nav.navigate("server") },
                        icon = { Icon(Icons.Default.PlayArrow, contentDescription = "Server") },
                        label = { Text("Server") },
                    )
                    NavigationBarItem(
                        selected = currentRoute == "repos", onClick = { nav.navigate("repos") },
                        icon = { Icon(Icons.Default.Folder, contentDescription = "Repositories") },
                        label = { Text("Repos") },
                    )
                    NavigationBarItem(
                        selected = currentRoute == "users", onClick = { nav.navigate("users") },
                        icon = { Icon(Icons.Default.People, contentDescription = "Users") },
                        label = { Text("Users") },
                    )
                    NavigationBarItem(
                        selected = currentRoute == "backup", onClick = { nav.navigate("backup") },
                        icon = { Icon(Icons.Default.Backup, contentDescription = "Backup") },
                        label = { Text("Backup") },
                    )
                    NavigationBarItem(
                        selected = currentRoute == "settings", onClick = { nav.navigate("settings") },
                        icon = { Icon(Icons.Default.Settings, contentDescription = "Settings") },
                        label = { Text("Settings") },
                    )
                }
            }
        },
    ) { padding ->
        if (setupComplete == null) {
            CircularProgressIndicator(modifier = Modifier.padding(padding))
        } else {
            NavHost(nav, startDestination, Modifier.padding(padding)) {
                composable("setup") { SetupScreen(viewModel) { nav.navigate("server") { popUpTo("setup") { inclusive = true } } } }
                composable("server") { ServerScreen(viewModel, nav) }
                composable("repos") { ReposScreen(viewModel) }
                composable("users") { UsersScreen(viewModel) }
                composable("backup") { BackupScreen(viewModel, nav) }
                composable("settings") { SettingsScreen(viewModel) }
                composable("logs") { LogsScreen(viewModel, nav) }
                composable("scan") {
                    QrScanScreen(
                        onScanned = { url, token ->
                            viewModel.pairAsReplica(url, token)
                            nav.popBackStack()
                        },
                        onCancel = { nav.popBackStack() },
                    )
                }
            }
        }
    }
}
