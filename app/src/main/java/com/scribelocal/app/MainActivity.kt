package com.scribelocal.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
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

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            ScribeLocalTheme {
                ScribeLocalRoot()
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
private fun ScribeLocalRoot() {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route
    val showBottomBar = TopTab.entries.any { it.route == currentRoute }

    Scaffold(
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
            modifier = Modifier.padding(innerPadding)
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
                    }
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
