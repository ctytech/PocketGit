package com.pocketgit.host

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.NavGraph.Companion.findStartDestination
import com.pocketgit.host.ui.AccessScreen
import com.pocketgit.host.ui.BackupScreen
import com.pocketgit.host.ui.Ink
import com.pocketgit.host.ui.LicensesScreen
import com.pocketgit.host.ui.LogsScreen
import com.pocketgit.host.ui.MainViewModel
import com.pocketgit.host.ui.MutedInk
import com.pocketgit.host.ui.Paper
import com.pocketgit.host.ui.PocketGitTheme
import com.pocketgit.host.ui.QrScanScreen
import com.pocketgit.host.ui.ServerScreen
import com.pocketgit.host.ui.SettingsScreen
import com.pocketgit.host.ui.SetupScreen
import com.pocketgit.host.ui.StorageScreen

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            PocketGitTheme {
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

private data class SwissTab(val route: String, val index: String, val label: String)

private val tabs = listOf(
    SwissTab("server", "01", "Server"),
    SwissTab("storage", "02", "Storage"),
    SwissTab("backup", "03", "Backup"),
    SwissTab("settings", "04", "Settings"),
)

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

    // Refresh device-local lists and storage after switching tabs or returning
    // from a subpage. This keeps the console in step with the web/admin API.
    LaunchedEffect(currentRoute) {
        if (currentRoute != null && tabs.any { it.route == currentRoute }) viewModel.refresh()
    }

    Scaffold(
        containerColor = Paper,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            if (currentRoute in tabs.map { it.route }) {
                Column(Modifier.fillMaxWidth().background(Paper).navigationBarsPadding()) {
                    HorizontalDivider(thickness = 1.dp, color = Ink)
                    Row(Modifier.fillMaxWidth()) {
                        tabs.forEach { tab ->
                            val selected = currentRoute == tab.route
                            Column(
                                Modifier.weight(1f).clickable {
                                    nav.navigate(tab.route) {
                                        popUpTo(nav.graph.findStartDestination().id) { saveState = true }
                                        launchSingleTop = true
                                        restoreState = true
                                    }
                                }.padding(top = 10.dp, bottom = 8.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Text(tab.index, color = MutedInk, fontSize = 10.sp, letterSpacing = 1.sp)
                                Spacer(Modifier.height(1.dp))
                                Text(
                                    tab.label.uppercase(), fontSize = 11.sp, letterSpacing = 1.sp,
                                    fontWeight = if (selected) FontWeight.Black else FontWeight.Medium,
                                    color = if (selected) Ink else MutedInk,
                                )
                                Spacer(Modifier.height(5.dp))
                                Box(
                                    Modifier.width(20.dp).height(2.dp)
                                        .background(if (selected) Ink else Color.Transparent)
                                )
                            }
                        }
                    }
                }
            }
        },
    ) { padding ->
        if (setupComplete == null) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                Text("POCKETGIT", style = MaterialTheme.typography.labelMedium, color = MutedInk)
            }
        } else {
            NavHost(nav, startDestination, Modifier.padding(padding)) {
                composable("setup") { SetupScreen(viewModel) { nav.navigate("server") { popUpTo("setup") { inclusive = true } } } }
                composable("server") { ServerScreen(viewModel, nav) }
                composable("storage") { StorageScreen(viewModel, nav) }
                composable("backup") { BackupScreen(viewModel, nav) }
                composable("settings") { SettingsScreen(viewModel, nav) }
                composable("logs") { LogsScreen(viewModel, nav) }
                composable("licenses") { LicensesScreen(nav) }
                composable("access") { AccessScreen(viewModel, nav) }
                composable("scan") {
                    QrScanScreen(
                        onScanned = { url, token, cert ->
                            viewModel.pairAsReplica(url, token, cert)
                            nav.popBackStack()
                        },
                        onCancel = { nav.popBackStack() },
                    )
                }
            }
        }
    }
}
