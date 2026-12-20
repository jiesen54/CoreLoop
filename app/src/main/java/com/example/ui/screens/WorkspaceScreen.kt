package com.example.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.LinkOff
import androidx.compose.material.icons.outlined.Loop
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.local.CoreLoopSettings
import com.example.data.local.LoopRunEntity
import com.example.data.local.ToolLogEntity
import com.example.data.local.WorkspacePermissionMode
import com.example.data.workspace.SnapshotItem
import com.example.data.workspace.WorkspaceEntry
import com.example.ui.WorkspaceUiState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun WorkspaceScreen(
    settings: CoreLoopSettings,
    workspaceUi: WorkspaceUiState,
    toolLogs: List<ToolLogEntity>,
    loopRuns: List<LoopRunEntity>,
    onSelectWorkspaceUri: (Uri) -> Unit,
    onDismissRejection: () -> Unit,
    onDisconnectWorkspace: () -> Unit,
    onRefreshWorkspace: (String) -> Unit,
    onOpenEntry: (WorkspaceEntry) -> Unit,
    onClosePreview: () -> Unit,
    onRestoreSnapshot: (SnapshotItem) -> Unit,
    onChangePermissionMode: (WorkspacePermissionMode) -> Unit,
    onTriggerManualPatrol: () -> Unit,
    onClearToolLogs: () -> Unit,
    modifier: Modifier = Modifier
) {
    var selectedTab by remember { mutableIntStateOf(0) }

    val folderPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        if (uri != null) onSelectWorkspaceUri(uri)
    }

    LaunchedEffect(settings.workspaceTreeUri) {
        if (settings.workspaceTreeUri.isNotBlank() && workspaceUi.entries.isEmpty()) {
            onRefreshWorkspace("")
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Text("SAF 工作区数据库", style = MaterialTheme.typography.headlineSmall)
            Text(
                text = if (settings.workspaceDisplayPath.isNotBlank()) "已挂载：${settings.workspaceDisplayPath}"
                else "未挂载 · 自动拒绝根目录/系统/媒体危险文件夹",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        // Dangerous directory rejection banner
        AnimatedVisibility(visible = !workspaceUi.rejectionBanner.isNullOrBlank()) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.errorContainer,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp)
                    .testTag("workspace_rejection_banner")
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.WarningAmber,
                        contentDescription = "已拒绝危险目录",
                        tint = MaterialTheme.colorScheme.error
                    )
                    Text(
                        text = workspaceUi.rejectionBanner.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = onDismissRejection) {
                        Icon(Icons.Outlined.Close, contentDescription = "关闭提示")
                    }
                }
            }
        }

        PrimaryTabRow(selectedTabIndex = selectedTab) {
            Tab(selected = selectedTab == 0, onClick = { selectedTab = 0 }, text = { Text("目录文件") })
            Tab(selected = selectedTab == 1, onClick = { selectedTab = 1 }, text = { Text("快照回滚") })
            Tab(selected = selectedTab == 2, onClick = { selectedTab = 2 }, text = { Text("工具日志") })
            Tab(selected = selectedTab == 3, onClick = { selectedTab = 3 }, text = { Text("巡检记录") })
        }

        when (selectedTab) {
            0 -> FilesTabContent(
                settings = settings,
                workspaceUi = workspaceUi,
                onPickFolder = { folderPicker.launch(null) },
                onDisconnect = onDisconnectWorkspace,
                onRefresh = onRefreshWorkspace,
                onOpenEntry = onOpenEntry,
                onChangePermissionMode = onChangePermissionMode
            )

            1 -> SnapshotsTabContent(
                snapshots = workspaceUi.snapshots,
                onRestore = onRestoreSnapshot
            )

            2 -> ToolLogsTabContent(
                logs = toolLogs,
                onClear = onClearToolLogs
            )

            3 -> LoopRunsTabContent(
                runs = loopRuns,
                onTriggerManual = onTriggerManualPatrol
            )
        }
    }

    if (workspaceUi.previewTitle != null) {
        AlertDialog(
            onDismissRequest = onClosePreview,
            title = { Text(workspaceUi.previewTitle, style = MaterialTheme.typography.titleMedium) },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    Text(
                        text = workspaceUi.previewContent.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = onClosePreview) { Text("关闭") }
            }
        )
    }
}

@Composable
private fun FilesTabContent(
    settings: CoreLoopSettings,
    workspaceUi: WorkspaceUiState,
    onPickFolder: () -> Unit,
    onDisconnect: () -> Unit,
    onRefresh: (String) -> Unit,
    onOpenEntry: (WorkspaceEntry) -> Unit,
    onChangePermissionMode: (WorkspacePermissionMode) -> Unit
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(16.dp))
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Outlined.Shield, null, tint = MaterialTheme.colorScheme.primary)
                        Text("安全沙盒与权限档位", style = MaterialTheme.typography.titleMedium)
                    }
                    Text(
                        "推荐选择如 Documents/CoreLoop 或 Download/CoreLoop。系统根目录、Android/、DCIM/、Pictures/ 等危险目录会被主动拒绝。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        WorkspacePermissionMode.entries.forEach { mode ->
                            FilterChip(
                                selected = settings.workspacePermissionMode == mode,
                                onClick = { onChangePermissionMode(mode) },
                                label = { Text(mode.label, style = MaterialTheme.typography.labelSmall) }
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = onPickFolder,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("select_workspace_button")
                        ) {
                            Icon(Icons.Outlined.FolderOpen, null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(if (settings.workspaceTreeUri.isBlank()) "选择项目文件夹" else "更换文件夹")
                        }
                        if (settings.workspaceTreeUri.isNotBlank()) {
                            IconButton(onClick = { onRefresh(workspaceUi.currentPath) }) {
                                Icon(Icons.Outlined.Refresh, contentDescription = "刷新目录")
                            }
                            IconButton(onClick = onDisconnect) {
                                Icon(Icons.Outlined.LinkOff, contentDescription = "断开挂载", tint = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
            }
        }

        if (settings.workspaceTreeUri.isNotBlank()) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (workspaceUi.currentPath.isNotBlank()) {
                        IconButton(onClick = {
                            val parent = workspaceUi.currentPath.substringBeforeLast('/', "")
                            onRefresh(parent)
                        }) {
                            Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回上级")
                        }
                    }
                    Text(
                        text = "/${workspaceUi.currentPath}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }

            if (workspaceUi.entries.isEmpty()) {
                item {
                    Text(
                        "当前目录为空，授权后将自动创建 memory/ knowledge/ strategies/ reports/ logs/",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 16.dp)
                    )
                }
            } else {
                items(workspaceUi.entries, key = { it.relativePath }) { entry ->
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpenEntry(entry) }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = if (entry.isDirectory) Icons.Outlined.Folder else Icons.Outlined.Description,
                                contentDescription = null,
                                tint = if (entry.isDirectory) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.primary
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(entry.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                                Text(
                                    if (entry.isDirectory) "文件夹" else "${entry.sizeBytes} B",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SnapshotsTabContent(
    snapshots: List<SnapshotItem>,
    onRestore: (SnapshotItem) -> Unit
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (snapshots.isEmpty()) {
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Outlined.History, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(34.dp))
                    Text("暂无历史快照", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "模型在覆写或删除策略文件前，会自动备份至 .coreloop_history/",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        } else {
            items(snapshots, key = { it.snapshotFileName }) { snap ->
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(snap.originalPathHint, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                            Text(
                                "${formatTime(snap.lastModified)} · ${snap.sizeBytes} B",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        OutlinedButton(onClick = { onRestore(snap) }) {
                            Icon(Icons.Outlined.Restore, null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("回滚")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ToolLogsTabContent(
    logs: List<ToolLogEntity>,
    onClear: () -> Unit
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (logs.isNotEmpty()) {
            item {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onClear) { Text("清空日志") }
                }
            }
        }
        if (logs.isEmpty()) {
            item {
                Text(
                    "尚无工具调用记录。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 24.dp)
                )
            }
        } else {
            items(logs, key = { it.id }) { log ->
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                log.toolName,
                                style = MaterialTheme.typography.labelMedium,
                                color = if (log.isSuccess) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                "${log.dialectUsed} · ${log.durationMs}ms",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (log.argumentsJson.isNotBlank()) {
                            Text(log.argumentsJson, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        Text(log.resultPreview, style = MaterialTheme.typography.bodySmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

@Composable
private fun LoopRunsTabContent(
    runs: List<LoopRunEntity>,
    onTriggerManual: () -> Unit
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Button(
                onClick = onTriggerManual,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("trigger_manual_patrol_button")
            ) {
                Icon(Icons.Outlined.PlayArrow, null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("立即执行一次后台巡检循环")
            }
        }

        if (runs.isEmpty()) {
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(Icons.Outlined.Loop, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(32.dp))
                    Text("暂无巡检执行记录", style = MaterialTheme.typography.titleMedium)
                }
            }
        } else {
            items(runs, key = { it.id }) { run ->
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "${run.triggerType} · ${run.status}",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.secondary,
                                modifier = Modifier.weight(1f)
                            )
                            Text(formatTime(run.startedAt), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Text(run.goal, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(
                            "工具步数 ${run.stepsExecuted} · 联网 ${run.webCallsExecuted} · 改动文件 ${run.filesModified}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                        if (run.summary.isNotBlank()) {
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(run.summary, style = MaterialTheme.typography.bodySmall, maxLines = 4, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}

private fun formatTime(ts: Long): String {
    if (ts <= 0L) return ""
    return SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date(ts))
}
