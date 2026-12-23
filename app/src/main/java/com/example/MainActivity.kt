package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AllInclusive
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.Workspaces
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.NavigationDrawerItemDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.data.local.ChatSessionEntity
import com.example.data.local.ThemeMode
import com.example.data.workspace.SafWorkspaceManager
import com.example.engine.ModelRuntimeState
import com.example.ui.AppLanguage
import com.example.ui.AppStrings
import com.example.ui.LocalAppStrings
import com.example.ui.PocketViewModel
import com.example.ui.appStrings
import com.example.ui.screens.BenchmarkScreen
import com.example.ui.screens.ChatScreen
import com.example.ui.screens.ModelsScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.WorkspaceScreen
import com.example.ui.theme.CoreLoopTheme
import kotlinx.coroutines.launch
import java.util.Calendar

private const val ROUTE_CHAT = "chat"
private const val ROUTE_WORKSPACE = "workspace"
private const val ROUTE_MODELS = "models"
private const val ROUTE_BENCHMARK = "benchmark"
private const val ROUTE_SETTINGS = "settings"

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val vm: PocketViewModel = viewModel()
            val settings by vm.settings.collectAsStateWithLifecycle()
            val darkTheme = when (settings.themeMode) {
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
            }
            val appStrings = remember(settings.appLanguage) {
                AppStrings.forLanguage(AppLanguage.fromCode(settings.appLanguage))
            }
            CoreLoopTheme(darkTheme = darkTheme, dynamicColor = settings.dynamicColor) {
                CompositionLocalProvider(LocalAppStrings provides appStrings) {
                    PocketShell(viewModel = vm)
                }
            }
        }
    }
}

@Composable
private fun PocketShell(viewModel: PocketViewModel) {
    val navController = rememberNavController()
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    val s = appStrings()
    val backStack by navController.currentBackStackEntryAsState()
    val currentRoute = backStack?.destination?.route ?: ROUTE_CHAT

    val sessions by viewModel.sessions.collectAsStateWithLifecycle()
    val activeSessionId by viewModel.activeSessionId.collectAsStateWithLifecycle()
    val runtime by viewModel.runtimeState.collectAsStateWithLifecycle()
    val pendingDelete by viewModel.pendingDeleteConfirm.collectAsStateWithLifecycle()
    val backupAlert by viewModel.backupQuotaAlert.collectAsStateWithLifecycle()

    var renamingSession by remember { mutableStateOf<ChatSessionEntity?>(null) }
    var deletingSession by remember { mutableStateOf<ChatSessionEntity?>(null) }

    LaunchedEffect(Unit) {
        viewModel.toast.collect { msg ->
            snackbarHostState.showSnackbar(msg)
        }
    }

    fun navigateTo(route: String) {
        scope.launch { drawerState.close() }
        if (currentRoute == route) return
        navController.navigate(route) {
            popUpTo(ROUTE_CHAT) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    fun openDrawer() {
        scope.launch { drawerState.open() }
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            PocketDrawerSheet(
                currentRoute = currentRoute,
                sessions = sessions,
                activeSessionId = activeSessionId,
                runtimeState = runtime,
                onSelectRoute = ::navigateTo,
                onNewSession = {
                    viewModel.newSession()
                    navigateTo(ROUTE_CHAT)
                },
                onSelectSession = { id ->
                    viewModel.selectSession(id)
                    navigateTo(ROUTE_CHAT)
                },
                onRenameSession = { renamingSession = it },
                onDeleteSession = { deletingSession = it }
            )
        }
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            Scaffold(
                containerColor = MaterialTheme.colorScheme.background,
                // Exclude IME so ChatScreen's imePadding handles keyboard inset without double padding.
                contentWindowInsets = WindowInsets.safeDrawing.exclude(WindowInsets.ime)
            ) { innerPadding ->
                NavHost(
                    navController = navController,
                    startDestination = ROUTE_CHAT,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                ) {
                    composable(ROUTE_CHAT) {
                        ChatScreen(
                            viewModel = viewModel,
                            onOpenDrawer = ::openDrawer,
                            onOpenModels = { navigateTo(ROUTE_MODELS) }
                        )
                    }
                    composable(ROUTE_WORKSPACE) {
                        BackHandler { navigateTo(ROUTE_CHAT) }
                        WorkspaceScreen(
                            viewModel = viewModel,
                            onOpenDrawer = ::openDrawer,
                            onOpenModels = { navigateTo(ROUTE_MODELS) }
                        )
                    }
                    composable(ROUTE_MODELS) {
                        BackHandler { navigateTo(ROUTE_CHAT) }
                        ModelsScreen(
                            viewModel = viewModel,
                            onOpenDrawer = ::openDrawer,
                            onJumpToChat = { navigateTo(ROUTE_CHAT) }
                        )
                    }
                    composable(ROUTE_BENCHMARK) {
                        BackHandler { navigateTo(ROUTE_CHAT) }
                        BenchmarkScreen(
                            viewModel = viewModel,
                            onOpenDrawer = ::openDrawer,
                            onOpenModels = { navigateTo(ROUTE_MODELS) }
                        )
                    }
                    composable(ROUTE_SETTINGS) {
                        BackHandler { navigateTo(ROUTE_CHAT) }
                        SettingsScreen(
                            viewModel = viewModel,
                            onOpenDrawer = ::openDrawer
                        )
                    }
                }
            }

            // Compact top-centered floating pill toast so it never covers the bottom chat input bar.
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = 60.dp, start = 16.dp, end = 16.dp)
            ) { data ->
                Surface(
                    onClick = { data.dismiss() },
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.inverseSurface.copy(alpha = 0.94f),
                    shadowElevation = 4.dp,
                    modifier = Modifier
                        .widthIn(max = 360.dp)
                        .testTag("top_toast_pill")
                ) {
                    Text(
                        text = data.visuals.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.inverseOnSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                    )
                }
            }
        }
    }

    renamingSession?.let { target ->
        var titleDraft by remember(target.id) { mutableStateOf(target.title) }
        AlertDialog(
            onDismissRequest = { renamingSession = null },
            title = { Text(s.renameChatTitle) },
            text = {
                OutlinedTextField(
                    value = titleDraft,
                    onValueChange = { titleDraft = it },
                    label = { Text(s.chatTitleLabel) },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("rename_session_input")
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.renameSession(target.id, titleDraft)
                        renamingSession = null
                    },
                    modifier = Modifier.testTag("rename_session_confirm")
                ) { Text(s.save) }
            },
            dismissButton = {
                TextButton(onClick = { renamingSession = null }) { Text(s.cancel) }
            }
        )
    }

    deletingSession?.let { target ->
        AlertDialog(
            onDismissRequest = { deletingSession = null },
            title = { Text(s.deleteChatTitle) },
            text = {
                Text(
                    s.deleteChatDesc(target.title),
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.deleteSession(target.id)
                        deletingSession = null
                    },
                    modifier = Modifier.testTag("delete_session_confirm")
                ) { Text(s.confirmDelete) }
            },
            dismissButton = {
                TextButton(
                    onClick = { deletingSession = null },
                    modifier = Modifier.testTag("delete_session_cancel")
                ) { Text(s.cancel) }
            }
        )
    }

    pendingDelete?.let { req ->
        AlertDialog(
            onDismissRequest = { viewModel.resolveDeleteConfirm(false) },
            title = { Text(if (req.isBRoot) "确认删除整个项目文件夹？" else "确认删除文件？") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = req.reason,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = req.path,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = { viewModel.resolveDeleteConfirm(true) },
                    modifier = Modifier.testTag("confirm_web_delete_approve")
                ) { Text("确认删除") }
            },
            dismissButton = {
                TextButton(
                    onClick = { viewModel.resolveDeleteConfirm(false) },
                    modifier = Modifier.testTag("confirm_web_delete_cancel")
                ) { Text("取消（保留）") }
            }
        )
    }

    backupAlert?.let { alert ->
        val usedText = SafWorkspaceManager.formatBytesExact(alert.usedBytes)
        val quotaText = if (alert.quotaGb % 1f == 0f) "${alert.quotaGb.toInt()} GB" else String.format("%.1f GB", alert.quotaGb)
        AlertDialog(
            onDismissRequest = viewModel::dismissBackupQuotaAlert,
            title = { Text(if (s.isEn) "Backup Folder Over Limit" else "备份文件夹超出规定大小") },
            text = {
                Text(
                    if (s.isEn) {
                        "Backup folder \"${alert.folderName}\" is using $usedText, exceeding your $quotaText limit.\n\nClean up old backups or raise the limit in Workspace."
                    } else {
                        "备份目录「${alert.folderName}」当前占用 $usedText，已超过你设定的上限 $quotaText。\n\n请前往手机文件管理器手动清理旧备份，或在「工作区」提高备份上限后继续自动备份。"
                    },
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = {
                Button(onClick = {
                    viewModel.dismissBackupQuotaAlert()
                    navigateTo(ROUTE_WORKSPACE)
                }) { Text(if (s.isEn) "Open Workspace" else "前往工作区调整") }
            },
            dismissButton = {
                TextButton(onClick = viewModel::dismissBackupQuotaAlert) { Text(if (s.isEn) "Got it" else "我知道了") }
            }
        )
    }
}

@Composable
private fun PocketDrawerSheet(
    currentRoute: String,
    sessions: List<ChatSessionEntity>,
    activeSessionId: String,
    runtimeState: ModelRuntimeState,
    onSelectRoute: (String) -> Unit,
    onNewSession: () -> Unit,
    onSelectSession: (String) -> Unit,
    onRenameSession: (ChatSessionEntity) -> Unit,
    onDeleteSession: (ChatSessionEntity) -> Unit
) {
    val s = appStrings()
    val grouped = remember(sessions, s.language) { groupSessionsByDate(sessions, s.today, s.yesterday, s.earlier) }

    ModalDrawerSheet(
        drawerContainerColor = MaterialTheme.colorScheme.surface,
        modifier = Modifier
            .width(304.dp)
            .fillMaxHeight()
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 12.dp, vertical = 12.dp)
        ) {
            // Brand Header
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp, vertical = 6.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.primary),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Outlined.AllInclusive,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.size(22.dp)
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.app_name),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    val statusText = when (runtimeState) {
                        is ModelRuntimeState.Ready -> "${s.loadedPrefix}${runtimeState.displayName}"
                        is ModelRuntimeState.Loading -> "${s.loadingPrefix}${runtimeState.displayName}"
                        is ModelRuntimeState.Copying -> s.importingCache
                        is ModelRuntimeState.Error -> s.loadError
                        ModelRuntimeState.Idle -> s.noLocalModelLoaded
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(
                                    when (runtimeState) {
                                        is ModelRuntimeState.Ready -> MaterialTheme.colorScheme.primary
                                        is ModelRuntimeState.Error -> MaterialTheme.colorScheme.error
                                        else -> MaterialTheme.colorScheme.outline
                                    }
                                )
                        )
                        Spacer(Modifier.width(5.dp))
                        Text(
                            text = statusText,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            Spacer(Modifier.height(10.dp))

            // New Chat Button
            Button(
                onClick = onNewSession,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("drawer_new_chat_button")
            ) {
                Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(s.newChat)
            }

            Spacer(Modifier.height(10.dp))

            // Primary navigation destinations
            DrawerNavItem(
                label = s.navWorkspace,
                icon = Icons.Outlined.Workspaces,
                selected = currentRoute == ROUTE_WORKSPACE,
                tag = "drawer_nav_workspace",
                onClick = { onSelectRoute(ROUTE_WORKSPACE) }
            )
            DrawerNavItem(
                label = s.navModels,
                icon = Icons.Outlined.Memory,
                selected = currentRoute == ROUTE_MODELS,
                tag = "drawer_nav_models",
                onClick = { onSelectRoute(ROUTE_MODELS) }
            )
            DrawerNavItem(
                label = s.navBenchmark,
                icon = Icons.Outlined.Speed,
                selected = currentRoute == ROUTE_BENCHMARK,
                tag = "drawer_nav_benchmark",
                onClick = { onSelectRoute(ROUTE_BENCHMARK) }
            )
            DrawerNavItem(
                label = s.navSettings,
                icon = Icons.Outlined.Settings,
                selected = currentRoute == ROUTE_SETTINGS,
                tag = "drawer_nav_settings",
                onClick = { onSelectRoute(ROUTE_SETTINGS) }
            )

            Spacer(Modifier.height(8.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Spacer(Modifier.height(8.dp))

            Text(
                text = s.historyChats,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
            )

            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                grouped.forEach { (label, list) ->
                    if (list.isNotEmpty()) {
                        item(key = "hdr_$label") {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.padding(start = 10.dp, top = 8.dp, bottom = 2.dp)
                            )
                        }
                        items(list, key = { it.id }) { session ->
                            val selected = session.id == activeSessionId && currentRoute == ROUTE_CHAT
                            DrawerSessionRow(
                                session = session,
                                selected = selected,
                                onSelect = { onSelectSession(session.id) },
                                onRename = { onRenameSession(session) },
                                onDelete = { onDeleteSession(session) }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DrawerNavItem(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    tag: String,
    onClick: () -> Unit
) {
    NavigationDrawerItem(
        label = { Text(label, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal) },
        icon = { Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp)) },
        selected = selected,
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        colors = NavigationDrawerItemDefaults.colors(
            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
            selectedIconColor = MaterialTheme.colorScheme.primary,
            selectedTextColor = MaterialTheme.colorScheme.onPrimaryContainer,
            unselectedContainerColor = MaterialTheme.colorScheme.surface
        ),
        modifier = Modifier
            .height(48.dp)
            .testTag(tag)
    )
}

@Composable
private fun DrawerSessionRow(
    session: ChatSessionEntity,
    selected: Boolean,
    onSelect: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit
) {
    Surface(
        color = if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f)
        else MaterialTheme.colorScheme.surface,
        border = if (selected) BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)) else null,
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onSelect)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 10.dp, end = 2.dp, top = 2.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = session.title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer
                else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            IconButton(onClick = onRename) {
                Icon(
                    Icons.Outlined.Edit,
                    contentDescription = "重命名对话",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp)
                )
            }
            IconButton(onClick = onDelete) {
                Icon(
                    Icons.Outlined.DeleteOutline,
                    contentDescription = "删除对话",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

private fun groupSessionsByDate(
    sessions: List<ChatSessionEntity>,
    todayLabel: String,
    yesterdayLabel: String,
    earlierLabel: String
): List<Pair<String, List<ChatSessionEntity>>> {
    val cal = Calendar.getInstance()
    cal.set(Calendar.HOUR_OF_DAY, 0)
    cal.set(Calendar.MINUTE, 0)
    cal.set(Calendar.SECOND, 0)
    cal.set(Calendar.MILLISECOND, 0)
    val startOfToday = cal.timeInMillis
    val startOfYesterday = startOfToday - 24L * 60L * 60L * 1000L

    val today = mutableListOf<ChatSessionEntity>()
    val yesterday = mutableListOf<ChatSessionEntity>()
    val earlier = mutableListOf<ChatSessionEntity>()

    for (s in sessions) {
        when {
            s.updatedAt >= startOfToday -> today.add(s)
            s.updatedAt >= startOfYesterday -> yesterday.add(s)
            else -> earlier.add(s)
        }
    }
    return listOf(todayLabel to today, yesterdayLabel to yesterday, earlierLabel to earlier)
}
