package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChatBubble
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.data.local.ThemeMode
import com.example.ui.CoreLoopViewModel
import com.example.ui.screens.ChatScreen
import com.example.ui.screens.ModelsScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.WorkspaceScreen
import com.example.ui.theme.CoreLoopTheme

private enum class CoreLoopDest(
    val route: String,
    val label: String,
    val tag: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector
) {
    CHAT("route_chat", "对话", "tab_chat", Icons.Filled.ChatBubble, Icons.Outlined.ChatBubbleOutline),
    MODELS("route_models", "模型", "tab_models", Icons.Filled.Memory, Icons.Outlined.Memory),
    WORKSPACE("route_workspace", "工作区", "tab_workspace", Icons.Filled.FolderOpen, Icons.Outlined.FolderOpen),
    SETTINGS("route_settings", "设置", "tab_settings", Icons.Filled.Settings, Icons.Outlined.Settings)
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            CoreLoopRoot()
        }
    }
}

@Composable
private fun CoreLoopRoot(
    viewModel: CoreLoopViewModel = viewModel()
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val sessions by viewModel.sessions.collectAsStateWithLifecycle()
    val currentSessionId by viewModel.currentSessionId.collectAsStateWithLifecycle()
    val messages by viewModel.currentMessages.collectAsStateWithLifecycle()
    val liveGen by viewModel.liveGen.collectAsStateWithLifecycle()
    val localModels by viewModel.localModels.collectAsStateWithLifecycle()
    val cloudProviders by viewModel.cloudProviders.collectAsStateWithLifecycle()
    val personas by viewModel.personas.collectAsStateWithLifecycle()
    val toolLogs by viewModel.toolLogs.collectAsStateWithLifecycle()
    val loopRuns by viewModel.loopRuns.collectAsStateWithLifecycle()
    val workspaceUi by viewModel.workspaceUi.collectAsStateWithLifecycle()
    val ramTelemetry by viewModel.ramTelemetry.collectAsStateWithLifecycle()
    val testingProviderId by viewModel.isTestingProviderId.collectAsStateWithLifecycle()
    val toastMessage by viewModel.toastMessage.collectAsStateWithLifecycle()

    val darkTheme = when (settings.themeMode) {
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
    }

    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(toastMessage) {
        toastMessage?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.consumeToast()
        }
    }

    CoreLoopTheme(darkTheme = darkTheme, dynamicColor = settings.dynamicColor) {
        val navController = rememberNavController()
        val navBackStackEntry by navController.currentBackStackEntryAsState()
        val currentRoute = navBackStackEntry?.destination?.route ?: CoreLoopDest.CHAT.route

        val navigateTo: (CoreLoopDest) -> Unit = { dest ->
            navController.navigate(dest.route) {
                popUpTo(CoreLoopDest.CHAT.route) { saveState = true }
                launchSingleTop = true
                restoreState = true
            }
        }

        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val useRail = maxWidth >= 600.dp

            Scaffold(
                contentWindowInsets = WindowInsets.safeDrawing,
                snackbarHost = { SnackbarHost(snackbarHostState) },
                bottomBar = {
                    if (!useRail) {
                        NavigationBar(windowInsets = WindowInsets.navigationBars) {
                            CoreLoopDest.entries.forEach { dest ->
                                val selected = currentRoute == dest.route
                                NavigationBarItem(
                                    selected = selected,
                                    onClick = { navigateTo(dest) },
                                    icon = {
                                        Icon(
                                            imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                                            contentDescription = dest.label
                                        )
                                    },
                                    label = { Text(dest.label) },
                                    modifier = Modifier.testTag(dest.tag)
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
                        NavigationRail(modifier = Modifier.windowInsetsPadding(WindowInsets.navigationBars)) {
                            CoreLoopDest.entries.forEach { dest ->
                                val selected = currentRoute == dest.route
                                NavigationRailItem(
                                    selected = selected,
                                    onClick = { navigateTo(dest) },
                                    icon = {
                                        Icon(
                                            imageVector = if (selected) dest.selectedIcon else dest.unselectedIcon,
                                            contentDescription = dest.label
                                        )
                                    },
                                    label = { Text(dest.label) },
                                    modifier = Modifier.testTag(dest.tag)
                                )
                            }
                        }
                    }

                    Box(modifier = Modifier.weight(1f)) {
                        NavHost(
                            navController = navController,
                            startDestination = CoreLoopDest.CHAT.route
                        ) {
                            composable(CoreLoopDest.CHAT.route) {
                                ChatScreen(
                                    settings = settings,
                                    sessions = sessions,
                                    currentSessionId = currentSessionId,
                                    messages = messages,
                                    liveGen = liveGen,
                                    localModels = localModels,
                                    cloudProviders = cloudProviders,
                                    onSend = viewModel::sendMessage,
                                    onStop = viewModel::stopGeneration,
                                    onNewSession = viewModel::startNewSession,
                                    onSelectSession = viewModel::selectSession,
                                    onDeleteSession = viewModel::deleteSession,
                                    onClearSession = viewModel::clearCurrentSession,
                                    onOpenModels = { navigateTo(CoreLoopDest.MODELS) },
                                    onOpenWorkspace = { navigateTo(CoreLoopDest.WORKSPACE) }
                                )
                            }
                            composable(CoreLoopDest.MODELS.route) {
                                ModelsScreen(
                                    settings = settings,
                                    localModels = localModels,
                                    cloudProviders = cloudProviders,
                                    ramTelemetry = ramTelemetry,
                                    testingProviderId = testingProviderId,
                                    onImportGguf = viewModel::importLocalGgufUri,
                                    onActivateLocal = viewModel::activateLocalModel,
                                    onUpdateLocalOverrides = viewModel::updateLocalModelOverrides,
                                    onDeleteLocal = viewModel::deleteLocalModel,
                                    onActivateCloud = viewModel::activateCloudProvider,
                                    onSaveCloud = viewModel::saveCloudProvider,
                                    onDeleteCloud = viewModel::deleteCloudProvider,
                                    onTestCloud = viewModel::testCloudConnection
                                )
                            }
                            composable(CoreLoopDest.WORKSPACE.route) {
                                WorkspaceScreen(
                                    settings = settings,
                                    workspaceUi = workspaceUi,
                                    toolLogs = toolLogs,
                                    loopRuns = loopRuns,
                                    onSelectWorkspaceUri = viewModel::onWorkspaceTreeSelected,
                                    onDismissRejection = viewModel::dismissRejectionBanner,
                                    onDisconnectWorkspace = viewModel::disconnectWorkspace,
                                    onRefreshWorkspace = viewModel::refreshWorkspace,
                                    onOpenEntry = viewModel::openWorkspaceFilePreview,
                                    onClosePreview = viewModel::closeFilePreview,
                                    onRestoreSnapshot = viewModel::restoreSnapshot,
                                    onChangePermissionMode = viewModel::setWorkspacePermissionMode,
                                    onTriggerManualPatrol = viewModel::triggerManualLoopPatrol,
                                    onClearToolLogs = viewModel::clearToolLogs
                                )
                            }
                            composable(CoreLoopDest.SETTINGS.route) {
                                SettingsScreen(
                                    settings = settings,
                                    cloudProviders = cloudProviders,
                                    personas = personas,
                                    ramTelemetry = ramTelemetry,
                                    onUpdateSettings = viewModel::updateSettings,
                                    onSetThemeMode = viewModel::setThemeMode,
                                    onSetToolDialect = viewModel::setToolDialectMode,
                                    onSetSearchProvider = viewModel::setSearchProviderMode,
                                    onSaveSearchKey = viewModel::saveSearchApiKey,
                                    onTriggerManualPatrol = viewModel::triggerManualLoopPatrol,
                                    onStopAllBackgroundLoops = viewModel::stopAllBackgroundLoops
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
