package com.scribelocal.app

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.scribelocal.app.ui.screens.MeetingDetailScreen
import com.scribelocal.app.ui.screens.MeetingsScreen
import com.scribelocal.app.ui.screens.ModelsScreen
import com.scribelocal.app.ui.screens.SettingsScreen
import com.scribelocal.app.ui.theme.ScribeLocalTheme
import kotlinx.coroutines.flow.MutableStateFlow

class MainActivity : ComponentActivity() {

    private val incomingSharedAudioUri = MutableStateFlow<Uri?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleIncomingIntent(intent)
        enableEdgeToEdge()
        setContent {
            ScribeLocalTheme {
                val sharedUri by incomingSharedAudioUri.collectAsState()
                ScribeLocalRoot(
                    sharedAudioUri = sharedUri,
                    onConsumeSharedAudio = { incomingSharedAudioUri.value = null }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_SEND && intent.type?.startsWith("audio/") == true) {
            val uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(Intent.EXTRA_STREAM)
            }
            if (uri != null) {
                incomingSharedAudioUri.value = uri
            }
        }
    }
}

private enum class TopTab(val route: String, val label: String, val icon: ImageVector) {
    MEETINGS("meetings", "Meetings", Icons.Default.Mic),
    MODELS("models", "Models", Icons.Default.CloudDownload),
    SETTINGS("settings", "Settings", Icons.Default.Settings)
}

@Composable
private fun ScribeLocalRoot(
    sharedAudioUri: Uri?,
    onConsumeSharedAudio: () -> Unit
) {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route
    val showBottomBar = TopTab.entries.any { it.route == currentRoute }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        bottomBar = {
            if (showBottomBar) {
                NavigationBar {
                    TopTab.entries.forEach { tab ->
                        NavigationBarItem(
                            selected = currentRoute == tab.route,
                            onClick = {
                                navController.navigate(tab.route) {
                                    popUpTo(navController.graph.findStartDestination().id) {
                                        saveState = true
                                    }
                                    launchSingleTop = true
                                    restoreState = true
                                }
                            },
                            icon = { Icon(tab.icon, contentDescription = tab.label) },
                            label = { Text(tab.label) }
                        )
                    }
                }
            }
        }
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = TopTab.MEETINGS.route,
            modifier = Modifier
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding)
        ) {
            composable(TopTab.MEETINGS.route) {
                MeetingsScreen(
                    onOpenMeeting = { id -> navController.navigate("meeting/$id") },
                    onOpenModelsTab = {
                        navController.navigate(TopTab.MODELS.route) {
                            popUpTo(navController.graph.findStartDestination().id) {
                                saveState = true
                            }
                            launchSingleTop = true
                            restoreState = true
                        }
                    },
                    sharedAudioUri = sharedAudioUri,
                    onConsumeSharedAudio = onConsumeSharedAudio
                )
            }
            composable(TopTab.MODELS.route) {
                ModelsScreen()
            }
            composable(TopTab.SETTINGS.route) {
                SettingsScreen()
            }
            composable(
                route = "meeting/{meetingId}",
                arguments = listOf(navArgument("meetingId") { type = NavType.StringType })
            ) { entry ->
                val meetingId = entry.arguments?.getString("meetingId") ?: return@composable
                MeetingDetailScreen(
                    meetingId = meetingId,
                    onBack = { navController.popBackStack() }
                )
            }
        }
    }
}
