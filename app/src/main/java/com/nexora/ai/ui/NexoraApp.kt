package com.nexora.ai.ui

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChatBubble
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Dashboard
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.nexora.ai.ui.screens.ChatScreen
import com.nexora.ai.ui.screens.DashboardScreen
import com.nexora.ai.ui.screens.DocumentsScreen
import com.nexora.ai.ui.screens.ModelsScreen
import com.nexora.ai.ui.screens.PerformanceScreen
import com.nexora.ai.ui.screens.ServerScreen
import com.nexora.ai.ui.screens.SettingsScreen

enum class NexoraDestination(
    val route: String,
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector
) {
    Dashboard("dashboard", "Dashboard", Icons.Filled.Dashboard, Icons.Outlined.Dashboard),
    Models("models", "Models", Icons.Filled.Memory, Icons.Outlined.Memory),
    Chat("chat", "Chat", Icons.Filled.ChatBubble, Icons.Outlined.ChatBubbleOutline),
    Documents("documents", "Docs", Icons.Filled.Description, Icons.Outlined.Description),
    Server("server", "Server", Icons.Filled.Dns, Icons.Outlined.Dns),
    Performance("performance", "Perf", Icons.Filled.Speed, Icons.Outlined.Speed),
    Settings("settings", "Settings", Icons.Filled.Settings, Icons.Outlined.Settings)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NexoraApp(viewModel: NexoraViewModel) {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route ?: NexoraDestination.Dashboard.route
    val currentDest = NexoraDestination.entries.firstOrNull { it.route == currentRoute } ?: NexoraDestination.Dashboard

    val statusMessage by viewModel.statusMessage.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(statusMessage) {
        statusMessage?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            viewModel.clearStatusMessage()
        }
    }

    fun navigateTo(dest: NexoraDestination) {
        navController.navigate(dest.route) {
            popUpTo(navController.graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    val primaryBottomDestinations = listOf(
        NexoraDestination.Dashboard,
        NexoraDestination.Models,
        NexoraDestination.Chat,
        NexoraDestination.Documents,
        NexoraDestination.Server
    )

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 600.dp
        val isImeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
        val hideBottomBar = currentDest == NexoraDestination.Chat && isImeVisible

        Scaffold(
            modifier = Modifier.fillMaxSize(),
            contentWindowInsets = WindowInsets.safeDrawing,
            snackbarHost = { SnackbarHost(snackbarHostState) },
            topBar = {
                TopAppBar(
                    title = {
                        Text(
                            text = if (currentDest == NexoraDestination.Dashboard) "Nexora AI" else currentDest.label,
                            style = MaterialTheme.typography.titleLarge
                        )
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surface,
                        titleContentColor = MaterialTheme.colorScheme.onSurface
                    ),
                    actions = {
                        if (!useRail) {
                            val perfSelected = currentDest == NexoraDestination.Performance
                            IconButton(
                                onClick = { navigateTo(NexoraDestination.Performance) },
                                modifier = Modifier.testTag("nav_performance")
                            ) {
                                Icon(
                                    imageVector = if (perfSelected) Icons.Filled.Speed else Icons.Outlined.Speed,
                                    contentDescription = "Performance",
                                    tint = if (perfSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            val settingsSelected = currentDest == NexoraDestination.Settings
                            IconButton(
                                onClick = { navigateTo(NexoraDestination.Settings) },
                                modifier = Modifier.testTag("nav_settings")
                            ) {
                                Icon(
                                    imageVector = if (settingsSelected) Icons.Filled.Settings else Icons.Outlined.Settings,
                                    contentDescription = "Settings",
                                    tint = if (settingsSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                )
            },
            bottomBar = {
                if (!useRail && !hideBottomBar) {
                    NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                        primaryBottomDestinations.forEach { dest ->
                            val selected = currentDest == dest
                            NavigationBarItem(
                                selected = selected,
                                onClick = { navigateTo(dest) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                                        contentDescription = dest.label
                                    )
                                },
                                label = {
                                    Text(
                                        text = dest.label,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis,
                                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp)
                                    )
                                },
                                modifier = Modifier.testTag("nav_${dest.route}")
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (useRail) {
                    NavigationRail(
                        modifier = Modifier.fillMaxHeight(),
                        containerColor = MaterialTheme.colorScheme.surface
                    ) {
                        NexoraDestination.entries.forEach { dest ->
                            val selected = currentDest == dest
                            NavigationRailItem(
                                selected = selected,
                                onClick = { navigateTo(dest) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                                        contentDescription = dest.label
                                    )
                                },
                                label = {
                                    Text(
                                        text = dest.label,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                modifier = Modifier.testTag("rail_${dest.route}")
                            )
                        }
                    }
                }

                NavHost(
                    navController = navController,
                    startDestination = NexoraDestination.Dashboard.route,
                    modifier = Modifier
                        .weight(1f)
                        .consumeWindowInsets(innerPadding)
                        .imePadding()
                ) {
                    composable(NexoraDestination.Dashboard.route) {
                        DashboardScreen(
                            viewModel = viewModel,
                            onNavigateToModels = { navigateTo(NexoraDestination.Models) },
                            onNavigateToServer = { navigateTo(NexoraDestination.Server) },
                            onNavigateToChat = { navigateTo(NexoraDestination.Chat) }
                        )
                    }
                    composable(NexoraDestination.Models.route) {
                        ModelsScreen(viewModel = viewModel)
                    }
                    composable(NexoraDestination.Chat.route) {
                        ChatScreen(
                            viewModel = viewModel,
                            onNavigateToModels = { navigateTo(NexoraDestination.Models) }
                        )
                    }
                    composable(NexoraDestination.Documents.route) {
                        DocumentsScreen(viewModel = viewModel)
                    }
                    composable(NexoraDestination.Server.route) {
                        ServerScreen(viewModel = viewModel)
                    }
                    composable(NexoraDestination.Performance.route) {
                        PerformanceScreen(viewModel = viewModel)
                    }
                    composable(NexoraDestination.Settings.route) {
                        SettingsScreen(viewModel = viewModel)
                    }
                }
            }
        }
    }
}
