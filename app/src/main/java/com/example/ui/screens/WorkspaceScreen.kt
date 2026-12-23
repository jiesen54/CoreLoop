package com.example.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Backup
import androidx.compose.material.icons.outlined.Calculate
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Eject
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.LinkOff
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.Workspaces
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.local.WorkspaceProjectEntity
import com.example.data.workspace.SafWorkspaceManager
import com.example.data.workspace.WorkspacePathGuard
import com.example.engine.ModelRuntimeState
import com.example.ui.PocketViewModel
import com.example.ui.appStrings
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun WorkspaceScreen(
    viewModel: PocketViewModel,
    onOpenDrawer: () -> Unit,
    onOpenModels: () -> Unit,
    modifier: Modifier = Modifier
) {
    val s = appStrings()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val models by viewModel.models.collectAsStateWithLifecycle()
    val runtime by viewModel.runtimeState.collectAsStateWithLifecycle()
    val projects by viewModel.workspaceProjects.collectAsStateWithLifecycle()
    val files by viewModel.workspaceFiles.collectAsStateWithLifecycle()
    val accessible by viewModel.workspaceAccessible.collectAsStateWithLifecycle()
    val busy by viewModel.workspaceBusy.collectAsStateWithLifecycle()
    val backupUsageBytes by viewModel.backupUsageBytes.collectAsStateWithLifecycle()
    val backupSnapshotCount by viewModel.backupSnapshotCount.collectAsStateWithLifecycle()

    val scope = rememberCoroutineScope()
    var previewTitle by remember { mutableStateOf<String?>(null) }
    var previewPath by remember { mutableStateOf<String?>(null) }
    var previewText by remember { mutableStateOf("") }
    var showUnbindConfirm by remember { mutableStateOf(false) }
    var showUnbindBackupConfirm by remember { mutableStateOf(false) }
    var showCreateBDialog by remember { mutableStateOf(false) }
    var editingProject by remember { mutableStateOf<WorkspaceProjectEntity?>(null) }

    val treePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) viewModel.bindWorkspaceFolder(uri)
    }
    val backupPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) viewModel.bindBackupFolder(uri)
    }
    val mmprojPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val readyId = (runtime as? ModelRuntimeState.Ready)?.modelId
        val target = models.firstOrNull { it.id == readyId }
        if (uri != null && target != null) {
            viewModel.attachMmproj(target, uri, reloadIfRunning = true)
        }
    }

    val isBound = settings.workspaceTreeUri.isNotBlank()
    val isBackupBound = settings.backupTreeUri.isNotBlank()
    val ready = runtime as? ModelRuntimeState.Ready

    fun openFilePreview(title: String, relPath: String) {
        if (relPath.isBlank()) return
        scope.launch {
            previewTitle = title
            previewPath = relPath
            previewText = "正在读取…"
            viewModel.readWorkspaceFileText(relPath)
                .onSuccess { previewText = it.ifBlank { "（空文件）" } }
                .onFailure { previewText = "读取失败：${it.message}" }
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        Surface(
            color = MaterialTheme.colorScheme.surface,
            shadowElevation = 1.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp, vertical = 6.dp)
            ) {
                IconButton(
                    onClick = onOpenDrawer,
                    modifier = Modifier.testTag("workspace_open_drawer")
                ) {
                    Icon(Icons.Outlined.Menu, contentDescription = s.openMenu)
                }
                Column(Modifier.weight(1f)) {
                    Text(s.workspaceTitle, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text(
                        if (isBound) "${s.masterFolderPrefix}${settings.workspaceDisplayName}" else s.masterFolderUnbound,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        if (busy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 720.dp)
                .align(Alignment.CenterHorizontally),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // 1. Model Quick Switcher + Post-load Multimodal Import Card
            item {
                WsCard(title = s.modelAndVisionCard, icon = Icons.Outlined.Memory) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = when (runtime) {
                                    is ModelRuntimeState.Ready -> "${s.loadedPrefix}${(runtime as ModelRuntimeState.Ready).displayName}"
                                    is ModelRuntimeState.Loading -> "${s.loadingPrefix}${(runtime as ModelRuntimeState.Loading).displayName}"
                                    is ModelRuntimeState.Copying -> s.importingCache
                                    is ModelRuntimeState.Error -> s.loadError
                                    ModelRuntimeState.Idle -> s.noLocalModelLoaded
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (ready != null) {
                                val flags = buildList {
                                    add("ctx ${ready.contextSize}")
                                    if (ready.supportsThinking) add(if (s.isEn) "Thinking" else "支持思考")
                                    if (ready.supportsVision) add(if (s.isEn) "Vision" else "原生识图已挂")
                                }.joinToString(" · ")
                                Text(flags, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                            }
                        }
                        if (ready != null) {
                            OutlinedButton(
                                onClick = viewModel::unloadModel,
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Icon(Icons.Outlined.Eject, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(s.unload)
                            }
                        } else {
                            OutlinedButton(
                                onClick = onOpenModels,
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) { Text(s.manageModels) }
                        }
                    }

                    if (ready != null) {
                        OutlinedButton(
                            onClick = { mmprojPicker.launch(arrayOf("*/*")) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("ws_import_mmproj_btn")
                        ) {
                            Icon(Icons.Outlined.Visibility, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(if (ready.supportsVision) "更换视觉/多模态组件 (mmproj)" else "导入配套视觉/多模态组件 (mmproj)")
                        }
                    }

                    if (models.isNotEmpty()) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                        ) {
                            models.forEach { m ->
                                val isActive = ready?.modelId == m.id
                                FilterChip(
                                    selected = isActive,
                                    onClick = { if (!isActive) viewModel.loadModel(m) },
                                    label = { Text(m.displayName, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                    leadingIcon = {
                                        Icon(
                                            if (isActive) Icons.Outlined.Memory else Icons.Outlined.PlayArrow,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    },
                                    modifier = Modifier.testTag("ws_model_chip_${m.id}")
                                )
                            }
                        }
                    }
                }
            }

            // 2. Pure Master Workspace Folder Card (a0 -> b0, b1...)
            item {
                WsCard(title = s.masterWorkspaceCard, icon = Icons.Outlined.FolderOpen) {
                    Surface(
                        color = if (isBound && accessible) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)
                        else MaterialTheme.colorScheme.surfaceContainerLow,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(12.dp)) {
                            Text(
                                text = when {
                                    isBound && accessible -> "已连接：${settings.workspaceDisplayName}"
                                    isBound -> "授权待恢复：${settings.workspaceDisplayName}（请重新选择文件夹）"
                                    else -> "请指定一个专用总文件夹（a 层），其下仅存放各自独立的项目文件夹（b 层）。"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "模型在总文件夹内具备全权直接读写/删除能力（无需二次确认），但无法越出此目录。",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            if (isBound) {
                                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    StatPill("b 层项目", "${projects.size}")
                                    StatPill("已索引文件", "${files.size}")
                                }
                            }
                        }
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Button(
                            onClick = { treePicker.launch(null) },
                            enabled = !busy,
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("ws_pick_folder_btn")
                        ) {
                            Icon(Icons.Outlined.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(if (isBound) s.changeMasterFolder else s.pickMasterFolder)
                        }
                        if (isBound) {
                            OutlinedButton(
                                onClick = viewModel::rebuildWorkspaceIndex,
                                enabled = !busy,
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("ws_reindex_btn")
                            ) {
                                Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(s.reindex)
                            }
                        }
                    }

                    if (isBound) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Button(
                                onClick = { showCreateBDialog = true },
                                enabled = !busy,
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("ws_create_b_project_btn")
                            ) {
                                Icon(Icons.Outlined.CreateNewFolder, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(s.createBProject)
                            }
                            OutlinedButton(
                                onClick = { showUnbindConfirm = true },
                                enabled = !busy,
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Icon(Icons.Outlined.LinkOff, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(s.unbind)
                            }
                        }
                    }
                }
            }

            // 3. Designated Backup Folder Card (Auto-keeps latest 2 revisions per b project)
            item {
                WsCard(title = s.autoBackupCard, icon = Icons.Outlined.Backup) {
                    Surface(
                        color = if (isBackupBound) MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.5f)
                        else MaterialTheme.colorScheme.surfaceContainerLow,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(12.dp)) {
                            Text(
                                text = if (isBackupBound) "${s.backupTargetPrefix}${settings.backupDisplayName}"
                                else s.backupTargetUnbound,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = if (s.isEn) {
                                    "Background backup keeps the latest ${WorkspacePathGuard.MAX_BACKUP_REVISIONS} snapshots whenever a Tier-B project changes."
                                } else {
                                    "每次 b 层项目或其 ${WorkspacePathGuard.MEMORY_FILE_NAME} 发生改动后，自动在后台同步备份并保留最近 ${WorkspacePathGuard.MAX_BACKUP_REVISIONS} 次记录。"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            if (isBackupBound) {
                                val usedLabel = SafWorkspaceManager.formatBytesExact(backupUsageBytes)
                                val quotaLabel = if (settings.backupQuotaGb % 1f == 0f) "${settings.backupQuotaGb.toInt()} GB"
                                else String.format(Locale.US, "%.1f GB", settings.backupQuotaGb)
                                val isOver = backupUsageBytes > (settings.backupQuotaGb.toDouble() * 1024.0 * 1024.0 * 1024.0).toLong()
                                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                                    Text(
                                        text = s.backupUsageLine(usedLabel, quotaLabel, backupSnapshotCount),
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (isOver) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("ws_backup_usage_text")
                                    )
                                    IconButton(
                                        onClick = viewModel::refreshBackupUsage,
                                        modifier = Modifier.testTag("ws_refresh_backup_usage")
                                    ) {
                                        Icon(Icons.Outlined.Refresh, contentDescription = s.refresh, modifier = Modifier.size(18.dp))
                                    }
                                }
                            }
                        }
                    }
                    if (isBackupBound) {
                        var quotaDraft by remember(settings.backupQuotaGb) {
                            mutableStateOf(
                                if (settings.backupQuotaGb % 1f == 0f) settings.backupQuotaGb.toInt().toString()
                                else String.format(Locale.US, "%.1f", settings.backupQuotaGb)
                            )
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            OutlinedTextField(
                                value = quotaDraft,
                                onValueChange = { str -> quotaDraft = str.filter { it.isDigit() || it == '.' } },
                                label = { Text(s.backupQuotaLabel) },
                                singleLine = true,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("ws_backup_quota_input")
                            )
                            OutlinedButton(
                                onClick = { viewModel.updateBackupQuotaGb(quotaDraft) },
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("ws_backup_quota_save")
                            ) { Text(s.save) }
                        }
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Button(
                            onClick = { backupPicker.launch(null) },
                            enabled = !busy,
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("ws_pick_backup_btn")
                        ) {
                            Icon(Icons.Outlined.Backup, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(if (isBackupBound) s.changeBackupFolder else s.pickBackupFolder)
                        }
                        if (isBackupBound && isBound) {
                            OutlinedButton(
                                onClick = viewModel::backupAllNow,
                                enabled = !busy,
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("ws_backup_now_btn")
                            ) {
                                Text(s.backupNow)
                            }
                        }
                    }
                    if (isBackupBound) {
                        TextButton(
                            onClick = { showUnbindBackupConfirm = true },
                            enabled = !busy,
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Outlined.LinkOff, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(s.unbindBackup)
                        }
                    }
                }
            }

            // 4. Tool Hub Card (Always-on vs Chat Composer Chip Switch)
            item {
                WsCard(title = s.toolHubCard, icon = Icons.Outlined.Workspaces) {
                    Text(
                        if (s.isEn) "Math/Time and Web tools run automatically on demand. Workspace tools also keep a quick chat toggle."
                        else "计算/时间与联网开启后由模型自行判断是否调用（不在聊天输入框放按钮）；工作区读写工具保留输入框快速开关。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    ToolGroupRow(
                        icon = Icons.Outlined.Calculate,
                        title = s.coreToolsTitle,
                        desc = s.coreToolsDesc,
                        enabled = settings.enableCoreTools,
                        showChipToggle = false,
                        showChip = false,
                        onToggleEnabled = viewModel::toggleCoreTools,
                        onToggleChip = {},
                        testTagPrefix = "ws_core_tools"
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    ToolGroupRow(
                        icon = Icons.Outlined.Public,
                        title = s.wsWebToolsTitle,
                        desc = s.wsWebToolsDesc,
                        enabled = settings.enableWebTools,
                        showChipToggle = false,
                        showChip = false,
                        onToggleEnabled = viewModel::toggleWebTools,
                        onToggleChip = {},
                        testTagPrefix = "ws_web_tools"
                    )
                    if (settings.enableWebTools) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 30.dp, end = 4.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = s.searchLimitLabel,
                                    style = MaterialTheme.typography.labelMedium,
                                    modifier = Modifier.weight(1f)
                                )
                                Text(
                                    text = s.searchLimitUnit(settings.webSearchMaxResults),
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            Slider(
                                value = settings.webSearchMaxResults.toFloat(),
                                onValueChange = { v ->
                                    val count = v.roundToInt().coerceIn(1, 50)
                                    viewModel.updateSettings { it.copy(webSearchMaxResults = count) }
                                },
                                valueRange = 1f..50f,
                                modifier = Modifier.testTag("ws_web_search_limit_slider")
                            )
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    ToolGroupRow(
                        icon = Icons.Outlined.Folder,
                        title = s.wsFileToolsTitle,
                        desc = s.wsFileToolsDesc,
                        enabled = settings.enableWorkspaceTools,
                        showChipToggle = true,
                        showChip = settings.showWorkspaceChipInChat,
                        onToggleEnabled = viewModel::toggleWorkspaceTools,
                        onToggleChip = { c -> viewModel.updateSettings { it.copy(showWorkspaceChipInChat = c) } },
                        testTagPrefix = "ws_file_tools"
                    )
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(10.dp)
                        ) {
                            Icon(Icons.Outlined.Schedule, contentDescription = null, tint = MaterialTheme.colorScheme.secondary, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(
                                if (s.isEn) "When all tools are off, chat switches back to pure streaming output."
                                else "提示：所有工具都关闭时将自动切回纯 Token 流式输出模式。",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                        }
                    }
                }
            }

            // 5. b-Level Projects List (raw model JSON index is kept internal and NOT shown here)
            item {
                Text(
                    s.projectsListTitle(projects.size),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
            if (projects.isEmpty()) {
                item {
                    Surface(
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = if (isBound) s.emptyProjectsBound else s.emptyProjectsUnbound,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(16.dp)
                        )
                    }
                }
            } else {
                items(projects, key = { it.id }) { p ->
                    BProjectCard(
                        project = p,
                        onOpenMemory = {
                            val memPath = p.memoryFile
                                .ifBlank { p.entryFile }
                                .ifBlank { "${p.folderName}/${WorkspacePathGuard.MEMORY_FILE_NAME}" }
                            openFilePreview("${p.folderName} · 项目记忆", memPath)
                        },
                        onEditDesc = { editingProject = p }
                    )
                }
            }

            item { Spacer(Modifier.height(16.dp)) }
        }
    }

    if (showCreateBDialog) {
        var nameDraft by remember { mutableStateOf("") }
        var descDraft by remember { mutableStateOf("") }
        val nameCheck = WorkspacePathGuard.validateBFolderName(nameDraft)
        val canCreate = nameCheck.isSuccess && descDraft.trim().isNotEmpty()
        AlertDialog(
            onDismissRequest = { showCreateBDialog = false },
            title = { Text("新建项目文件夹（b 层）") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "仅在总文件夹（${settings.workspaceDisplayName}）下直接创建一层子文件夹，并自动生成 ${WorkspacePathGuard.MEMORY_FILE_NAME}。名称与介绍均必填，介绍将实时同步给模型。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = nameDraft,
                        onValueChange = { nameDraft = it },
                        label = { Text("项目文件夹名称（必填）") },
                        placeholder = { Text("例如：b0_读书笔记") },
                        singleLine = true,
                        isError = nameDraft.isNotBlank() && nameCheck.isFailure,
                        supportingText = if (nameDraft.isNotBlank() && nameCheck.isFailure) {
                            { Text(nameCheck.exceptionOrNull()?.message.orEmpty()) }
                        } else null,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("ws_b_name_input")
                    )
                    OutlinedTextField(
                        value = descDraft,
                        onValueChange = { descDraft = it },
                        label = { Text("项目介绍（必填，供模型阅读）") },
                        placeholder = { Text("简要描述这个项目的用途、目标或文件约定…") },
                        minLines = 3,
                        maxLines = 5,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("ws_b_desc_input")
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = canCreate,
                    onClick = {
                        viewModel.createBProject(nameDraft, descDraft)
                        showCreateBDialog = false
                    },
                    modifier = Modifier.testTag("ws_b_create_confirm")
                ) { Text("创建") }
            },
            dismissButton = {
                TextButton(onClick = { showCreateBDialog = false }) { Text("取消") }
            }
        )
    }

    editingProject?.let { proj ->
        var descDraft by remember(proj.id) { mutableStateOf(proj.summary) }
        AlertDialog(
            onDismissRequest = { editingProject = null },
            title = { Text("编辑项目介绍 · ${proj.folderName}") },
            text = {
                OutlinedTextField(
                    value = descDraft,
                    onValueChange = { descDraft = it },
                    label = { Text("项目介绍（必填）") },
                    minLines = 3,
                    maxLines = 6,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    enabled = descDraft.trim().isNotEmpty(),
                    onClick = {
                        viewModel.updateProjectDescription(proj, descDraft)
                        editingProject = null
                    }
                ) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { editingProject = null }) { Text("取消") }
            }
        )
    }

    if (previewTitle != null) {
        AlertDialog(
            onDismissRequest = { previewTitle = null; previewPath = null },
            title = { Text(previewTitle.orEmpty(), maxLines = 1, overflow = TextOverflow.Ellipsis) },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    previewPath?.let {
                        Text(it, style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace), color = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.height(8.dp))
                    }
                    Text(previewText, style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                TextButton(onClick = { previewTitle = null; previewPath = null }) { Text(s.close) }
            },
            dismissButton = {
                previewPath?.let { path ->
                    TextButton(onClick = {
                        viewModel.deleteWorkspaceFile(path)
                        previewTitle = null
                        previewPath = null
                    }) {
                        Icon(Icons.Outlined.DeleteOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(s.deleteFile, color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        )
    }

    if (showUnbindConfirm) {
        AlertDialog(
            onDismissRequest = { showUnbindConfirm = false },
            title = { Text("解除总工作区绑定") },
            text = { Text("只会解除应用与总文件夹的绑定并清空本地索引缓存，不会删除手机文件夹里的任何项目或文件。") },
            confirmButton = {
                Button(onClick = {
                    viewModel.unbindWorkspaceFolder()
                    showUnbindConfirm = false
                }) { Text("确认解绑") }
            },
            dismissButton = {
                TextButton(onClick = { showUnbindConfirm = false }) { Text("取消") }
            }
        )
    }

    if (showUnbindBackupConfirm) {
        AlertDialog(
            onDismissRequest = { showUnbindBackupConfirm = false },
            title = { Text("解除备份目录绑定") },
            text = { Text("只会停止自动备份，不会删除手机备份文件夹中已保存的历史备份。") },
            confirmButton = {
                Button(onClick = {
                    viewModel.unbindBackupFolder()
                    showUnbindBackupConfirm = false
                }) { Text("确认解除") }
            },
            dismissButton = {
                TextButton(onClick = { showUnbindBackupConfirm = false }) { Text("取消") }
            }
        )
    }
}

@Composable
private fun WsCard(title: String, icon: ImageVector, content: @Composable () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            }
            content()
        }
    }
}

@Composable
private fun StatPill(label: String, value: String) {
    Surface(shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.surface) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        ) {
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
private fun ToolGroupRow(
    icon: ImageVector,
    title: String,
    desc: String,
    enabled: Boolean,
    showChipToggle: Boolean,
    showChip: Boolean,
    onToggleEnabled: (Boolean) -> Unit,
    onToggleChip: (Boolean) -> Unit,
    testTagPrefix: String
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Icon(
                icon,
                contentDescription = null,
                tint = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp)
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                Text(desc, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(
                checked = enabled,
                onCheckedChange = onToggleEnabled,
                modifier = Modifier.testTag("${testTagPrefix}_switch")
            )
        }
        if (showChipToggle) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Spacer(Modifier.width(30.dp))
                FilterChip(
                    selected = showChip,
                    onClick = { onToggleChip(!showChip) },
                    label = { Text(if (showChip) "已在聊天输入框显示开关" else "隐藏输入框开关") },
                    modifier = Modifier.testTag("${testTagPrefix}_chip_toggle")
                )
            }
        }
    }
}

@Composable
private fun BProjectCard(
    project: WorkspaceProjectEntity,
    onOpenMemory: () -> Unit,
    onEditDesc: () -> Unit
) {
    val backupHint = remember(project.lastBackupAt) {
        if (project.lastBackupAt > 0L) {
            "最近备份 " + SimpleDateFormat("MM-dd HH:mm", Locale.US).format(Date(project.lastBackupAt))
        } else ""
    }
    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpenMemory)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(start = 14.dp, end = 4.dp, top = 12.dp, bottom = 12.dp)
        ) {
            Icon(Icons.Outlined.Folder, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(26.dp))
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(project.folderName, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (backupHint.isNotBlank()) {
                        Surface(shape = RoundedCornerShape(6.dp), color = MaterialTheme.colorScheme.secondaryContainer) {
                            Text(
                                backupHint,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
                if (project.summary.isNotBlank()) {
                    Text(
                        project.summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Text(
                    appStrings().tapViewMemory,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            IconButton(onClick = onEditDesc) {
                Icon(Icons.Outlined.Edit, contentDescription = "编辑项目介绍", tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
