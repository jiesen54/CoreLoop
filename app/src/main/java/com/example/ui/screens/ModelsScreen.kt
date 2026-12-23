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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Eject
import androidx.compose.material.icons.outlined.FileOpen
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.hf.HuggingFaceClient
import com.example.data.local.LocalModelEntity
import com.example.engine.ModelRuntimeState
import com.example.ui.PocketViewModel
import com.example.ui.appStrings
import kotlin.math.roundToInt

@Composable
fun ModelsScreen(
    viewModel: PocketViewModel,
    onOpenDrawer: () -> Unit,
    onJumpToChat: () -> Unit,
    modifier: Modifier = Modifier
) {
    val s = appStrings()
    val models by viewModel.models.collectAsStateWithLifecycle()
    val runtime by viewModel.runtimeState.collectAsStateWithLifecycle()
    val spec by viewModel.deviceSpec.collectAsStateWithLifecycle()
    val hfResults by viewModel.hfResults.collectAsStateWithLifecycle()
    val hfSearching by viewModel.hfSearching.collectAsStateWithLifecycle()
    val hfSelectedRepo by viewModel.hfSelectedRepo.collectAsStateWithLifecycle()
    val hfRepoFiles by viewModel.hfRepoFiles.collectAsStateWithLifecycle()
    val dlProgress by viewModel.downloadProgress.collectAsStateWithLifecycle()

    var tab by remember { mutableIntStateOf(0) }
    var searchQuery by remember { mutableStateOf("") }
    var tuningModel by remember { mutableStateOf<LocalModelEntity?>(null) }
    var deletingModel by remember { mutableStateOf<LocalModelEntity?>(null) }
    var mmprojTarget by remember { mutableStateOf<LocalModelEntity?>(null) }
    var reloadAfterMmproj by remember { mutableStateOf(false) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.importGguf(uri)
    }
    val mmprojPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val target = mmprojTarget ?: tuningModel
        if (uri != null && target != null) {
            viewModel.attachMmproj(target, uri, reloadIfRunning = reloadAfterMmproj)
            if (tuningModel?.id == target.id) {
                tuningModel = target.copy(mmprojUri = uri.toString(), mmprojPath = "", supportsVision = true)
            }
        }
        mmprojTarget = null
        reloadAfterMmproj = false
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
                IconButton(onClick = onOpenDrawer) {
                    Icon(Icons.Outlined.Menu, contentDescription = s.openMenu)
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(s.modelsTitle, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text(
                        "${s.availRam} ${spec.availRamMb} / ${spec.totalRamMb} MB",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        TabRow(selectedTabIndex = tab) {
            Tab(
                selected = tab == 0,
                onClick = { tab = 0 },
                text = { Text(s.tabLocalModels(models.size)) },
                icon = { Icon(Icons.Outlined.Memory, contentDescription = null) },
                modifier = Modifier.testTag("models_tab_local")
            )
            Tab(
                selected = tab == 1,
                onClick = { tab = 1 },
                text = { Text(s.tabRecommendedHf) },
                icon = { Icon(Icons.Outlined.CloudDownload, contentDescription = null) },
                modifier = Modifier.testTag("models_tab_hf")
            )
            Tab(
                selected = tab == 2,
                onClick = { tab = 2 },
                text = { Text(s.tabCloudModels) },
                icon = { Icon(Icons.Outlined.Cloud, contentDescription = null) },
                modifier = Modifier.testTag("models_tab_cloud")
            )
        }

        // Global active download banner
        dlProgress?.let { p ->
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                "正在下载：${p.fileName}",
                                style = MaterialTheme.typography.labelLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                if (p.percent >= 0) "${p.downloadedMb} / ${p.totalMb} MB (${p.percent}%)"
                                else "已下载 ${p.downloadedMb} MB",
                                style = MaterialTheme.typography.labelSmall
                            )
                        }
                        TextButton(onClick = viewModel::cancelDownload) { Text("取消") }
                    }
                    Spacer(Modifier.height(6.dp))
                    if (p.percent >= 0) LinearProgressIndicator(progress = { p.percent / 100f }, modifier = Modifier.fillMaxWidth())
                    else LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
        }

        if (tab == 0) {
            LazyColumn(
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(
                            onClick = { picker.launch(arrayOf("*/*")) },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("import_gguf_btn")
                        ) {
                            Icon(Icons.Outlined.FileOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(s.importLocalGguf)
                        }
                        if (runtime is ModelRuntimeState.Ready) {
                            OutlinedButton(
                                onClick = viewModel::unloadModel,
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Icon(Icons.Outlined.Eject, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(s.unload)
                            }
                        }
                    }
                }

                if (models.isEmpty()) {
                    item {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.surface,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.padding(28.dp)
                            ) {
                                Icon(Icons.Outlined.Memory, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(40.dp))
                                Text(s.noLocalModels, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                                Text(
                                    s.noLocalModelsHint,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                } else {
                    items(models, key = { it.id }) { m ->
                        val isRunning = runtime is ModelRuntimeState.Ready && (runtime as ModelRuntimeState.Ready).modelId == m.id
                        val isCopying = runtime is ModelRuntimeState.Copying && (runtime as ModelRuntimeState.Copying).modelId == m.id
                        val isLoading = runtime is ModelRuntimeState.Loading && (runtime as ModelRuntimeState.Loading).modelId == m.id
                        val errMsg = (runtime as? ModelRuntimeState.Error)?.takeIf { it.modelId == m.id }?.message
                        val otherBusy = (runtime is ModelRuntimeState.Copying && !isCopying) || (runtime is ModelRuntimeState.Loading && !isLoading)

                        Card(
                            shape = RoundedCornerShape(16.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                            border = BorderStroke(
                                if (isRunning) 1.5.dp else 1.dp,
                                if (isRunning) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
                            ),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(14.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(m.displayName, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(
                                            "${m.fileName} · ${formatSize(m.sizeBytes)}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Surface(
                                        shape = RoundedCornerShape(999.dp),
                                        color = if (isRunning) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer
                                    ) {
                                        Text(
                                            text = when {
                                                isRunning -> s.running
                                                isCopying -> s.copying
                                                isLoading -> s.loading
                                                errMsg != null -> s.failed
                                                else -> s.notLoaded
                                            },
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (isRunning) MaterialTheme.colorScheme.primary else if (errMsg != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                        )
                                    }
                                }

                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
                                    ChipTag(m.architecture)
                                    ChipTag(m.quantization)
                                    if (m.estimatedRamMb > 0) ChipTag("约 ${m.estimatedRamMb}MB RAM")
                                    if (m.supportsThinking || m.isGemma4) ChipTag("支持思考")
                                    if (m.supportsVision || m.mmprojUri.isNotBlank() || m.mmprojPath.isNotBlank()) ChipTag("支持识图")
                                    if (m.localFilePath.isNotBlank()) ChipTag("已就绪")
                                }

                                if (m.supportsThinking || m.isGemma4) {
                                    val thinkingOn = m.enableThinking ?: true
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                        ) {
                                            Icon(
                                                Icons.Outlined.Psychology,
                                                contentDescription = null,
                                                tint = if (thinkingOn) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.size(18.dp)
                                            )
                                            Spacer(Modifier.width(6.dp))
                                            Text(
                                                text = if (thinkingOn) "思考过程：开启" else "思考过程：已关闭（直出）",
                                                style = MaterialTheme.typography.labelMedium,
                                                color = MaterialTheme.colorScheme.onSurface,
                                                modifier = Modifier.weight(1f)
                                            )
                                            Switch(
                                                checked = thinkingOn,
                                                onCheckedChange = { viewModel.toggleModelThinking(m, it) },
                                                modifier = Modifier.testTag("model_thinking_switch_${m.id}")
                                            )
                                        }
                                    }
                                }

                                if (isCopying) {
                                    val c = runtime as ModelRuntimeState.Copying
                                    if (c.percent >= 0) LinearProgressIndicator(progress = { c.percent / 100f }, modifier = Modifier.fillMaxWidth())
                                    else LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                    Text(if (c.percent >= 0) "复制 ${c.copiedMb}/${c.totalMb} MB (${c.percent}%)" else "已复制 ${c.copiedMb} MB", style = MaterialTheme.typography.labelSmall)
                                } else if (isLoading) {
                                    val l = runtime as ModelRuntimeState.Loading
                                    if (l.percent >= 0) {
                                        LinearProgressIndicator(progress = { l.percent / 100f }, modifier = Modifier.fillMaxWidth())
                                        Text("正在载入内存… ${l.percent}%", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                                    } else {
                                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                        Text("正在载入内存…", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                                    }
                                }
                                if (errMsg != null) {
                                    Text(errMsg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                                }

                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    if (isRunning) {
                                        OutlinedButton(onClick = viewModel::unloadModel, modifier = Modifier.heightIn(min = 48.dp)) {
                                            Icon(Icons.Outlined.Eject, contentDescription = null, modifier = Modifier.size(18.dp))
                                            Spacer(Modifier.width(4.dp))
                                            Text(s.unload)
                                        }
                                        Button(onClick = onJumpToChat, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                                            Text(s.goChat)
                                        }
                                    } else {
                                        Button(
                                            onClick = { viewModel.loadModel(m) },
                                            enabled = !isCopying && !isLoading && !otherBusy,
                                            modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                                        ) {
                                            Icon(Icons.Outlined.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                            Spacer(Modifier.width(4.dp))
                                            Text(s.loadToMemory)
                                        }
                                    }
                                    IconButton(onClick = { tuningModel = m }) {
                                        Icon(Icons.Outlined.Tune, contentDescription = "单模型参数")
                                    }
                                    IconButton(onClick = { deletingModel = m }) {
                                        Icon(Icons.Outlined.DeleteOutline, contentDescription = "删除记录", tint = MaterialTheme.colorScheme.error)
                                    }
                                }
                                if (isRunning) {
                                    val hasVision = (runtime as? ModelRuntimeState.Ready)?.supportsVision == true ||
                                        m.mmprojUri.isNotBlank() || m.mmprojPath.isNotBlank()
                                    OutlinedButton(
                                        onClick = {
                                            mmprojTarget = m
                                            reloadAfterMmproj = true
                                            mmprojPicker.launch(arrayOf("*/*"))
                                        },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = 48.dp)
                                            .testTag("import_mmproj_running_${m.id}")
                                    ) {
                                        Icon(Icons.Outlined.Visibility, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text(if (hasVision) "更换视觉/多模态组件 (mmproj)" else "导入配套视觉/多模态组件 (mmproj)")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        } else if (tab == 2) {
            CloudModelsTab(
                viewModel = viewModel,
                onJumpToChat = onJumpToChat,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            // Recommended Presets + Live HuggingFace GGUF Search
            LazyColumn(
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                item {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            placeholder = { Text(s.searchHfPlaceholder) },
                            singleLine = true,
                            leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.weight(1f)
                        )
                        Button(
                            onClick = { viewModel.searchHuggingFace(searchQuery) },
                            enabled = searchQuery.isNotBlank() && !hfSearching,
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) { Text(s.search) }
                    }
                }

                if (hfSearching) {
                    item {
                        Row(
                            horizontalArrangement = Arrangement.Center,
                            modifier = Modifier.fillMaxWidth().padding(16.dp)
                        ) { CircularProgressIndicator(modifier = Modifier.size(28.dp)) }
                    }
                }

                if (hfSelectedRepo != null) {
                    item {
                        TextButton(onClick = viewModel::closeHfRepo) {
                            Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("返回搜索 · $hfSelectedRepo")
                        }
                    }
                    items(hfRepoFiles, key = { it.fileName }) { file ->
                        Card(
                            shape = RoundedCornerShape(14.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(12.dp)) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(file.fileName, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                                    Text(formatSize(file.sizeBytes), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Button(
                                    onClick = { viewModel.downloadHfFile(file) },
                                    enabled = dlProgress == null,
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Icon(Icons.Outlined.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(s.download)
                                }
                            }
                        }
                    }
                } else if (hfResults.isNotEmpty()) {
                    item {
                        Text(if (s.isEn) "Search Results" else "搜索结果（点击查看 GGUF 文件）", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    }
                    items(hfResults, key = { it.repoId }) { repo ->
                        Card(
                            shape = RoundedCornerShape(14.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            modifier = Modifier.fillMaxWidth().clickable { viewModel.openHfRepo(repo.repoId) }
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(14.dp)) {
                                Icon(Icons.Outlined.Folder, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                Spacer(Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(repo.repoId, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                                    Text("${s.download} ${repo.downloads} · ★ ${repo.likes}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }

                item {
                    Text(s.curatedPresets, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 6.dp))
                }
                items(HuggingFaceClient.CURATED_PRESETS, key = { it.id }) { preset ->
                    Card(
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(14.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(preset.displayName, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                                    Text("${preset.sizeLabel} · ${preset.ramHint} · ${preset.quantization}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                                }
                                Button(
                                    onClick = { viewModel.downloadPreset(preset) },
                                    enabled = dlProgress == null,
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Icon(Icons.Outlined.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(s.download)
                                }
                            }
                            Text(preset.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }

    tuningModel?.let { m ->
        ModelTuneDialog(
            model = m,
            onDismiss = { tuningModel = null },
            onPickMmproj = {
                mmprojTarget = m
                reloadAfterMmproj = (runtime as? ModelRuntimeState.Ready)?.modelId == m.id
                mmprojPicker.launch(arrayOf("*/*"))
            },
            onClearMmproj = {
                viewModel.clearMmproj(m)
                tuningModel = m.copy(mmprojUri = "", mmprojPath = "", supportsVision = false)
            },
            onSave = { updated ->
                viewModel.updateModelConfig(updated)
                tuningModel = null
            }
        )
    }

    deletingModel?.let { m ->
        var removeFile by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { deletingModel = null },
            title = { Text("移除模型") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("确定移除「${m.displayName}」？如只想释放内存请用「卸载」按钮。")
                    if (m.localFilePath.isNotBlank()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = removeFile, onCheckedChange = { removeFile = it })
                            Text("同时删除应用内模型文件", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.deleteModel(m, removeFile)
                        deletingModel = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) { Text("确认移除") }
            },
            dismissButton = {
                TextButton(onClick = { deletingModel = null }) { Text("取消") }
            }
        )
    }
}

@Composable
private fun ChipTag(text: String) {
    Surface(shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        )
    }
}

@Composable
private fun ModelTuneDialog(
    model: LocalModelEntity,
    onDismiss: () -> Unit,
    onPickMmproj: () -> Unit,
    onClearMmproj: () -> Unit,
    onSave: (LocalModelEntity) -> Unit
) {
    val supportsThinking = model.supportsThinking || model.isGemma4
    var useCustomCtx by remember { mutableStateOf(model.contextSize != null) }
    var ctxVal by remember { mutableIntStateOf((model.contextSize ?: 2048).coerceIn(512, 60_000)) }
    var useCustomMaxTok by remember { mutableStateOf(model.maxTokens != null) }
    var maxTokVal by remember { mutableIntStateOf((model.maxTokens ?: 1024).coerceIn(64, 60_000)) }
    var thr by remember { mutableStateOf(model.threads?.toString().orEmpty()) }
    var temp by remember { mutableStateOf(model.temperature?.toString().orEmpty()) }
    var enableThink by remember { mutableStateOf(model.enableThinking ?: true) }
    var sys by remember { mutableStateOf(model.systemPrompt.orEmpty()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("模型参数 · ${model.displayName}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text("未勾选自定义的项目将自动跟随全局设置", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

                // Context Size slider up to 60,000
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = useCustomCtx, onCheckedChange = { useCustomCtx = it })
                    Text("自定义上下文窗口：${if (useCustomCtx) ctxVal else "跟随全局"}", style = MaterialTheme.typography.labelMedium)
                }
                if (useCustomCtx) {
                    Slider(
                        value = ctxVal.toFloat(),
                        onValueChange = { ctxVal = ((it / 256f).roundToInt() * 256).coerceIn(512, 60_000) },
                        valueRange = 512f..60_000f
                    )
                    if (ctxVal > 8192) {
                        Text(
                            "提示：超过 8192 会显著增加手机内存占用，若加载失败请调小。",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }

                // Max Tokens slider up to 60,000
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = useCustomMaxTok, onCheckedChange = { useCustomMaxTok = it })
                    Text("自定义单次最大 Tokens：${if (useCustomMaxTok) maxTokVal else "跟随全局"}", style = MaterialTheme.typography.labelMedium)
                }
                if (useCustomMaxTok) {
                    Slider(
                        value = maxTokVal.toFloat(),
                        onValueChange = { maxTokVal = ((it / 64f).roundToInt() * 64).coerceIn(64, 60_000) },
                        valueRange = 64f..60_000f
                    )
                }

                // Conditional Thinking Toggle (only when model supports thinking)
                if (supportsThinking) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("思考过程（Thinking）", style = MaterialTheme.typography.bodyMedium)
                            Text("关闭后将通知引擎直接禁用思考输出", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(
                            checked = enableThink,
                            onCheckedChange = { enableThink = it },
                            modifier = Modifier.testTag("tune_thinking_switch")
                        )
                    }
                }

                OutlinedTextField(value = thr, onValueChange = { thr = it.filter(Char::isDigit) }, label = { Text("CPU Threads (1~8)") }, singleLine = true)
                OutlinedTextField(value = temp, onValueChange = { temp = it }, label = { Text("Temperature (0.0~2.0)") }, singleLine = true)
                OutlinedTextField(value = sys, onValueChange = { sys = it }, label = { Text("专属系统提示词 (可选)") }, minLines = 2, maxLines = 4)

                // Optional multimodal vision projector (mmproj GGUF)
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(10.dp)) {
                        val hasMmproj = model.mmprojUri.isNotBlank() || model.mmprojPath.isNotBlank()
                        Text(
                            if (hasMmproj) "视觉投影文件：已绑定 mmproj" else "视觉投影文件（mmproj，可选）",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            "仅多模态模型（如 Gemma 3/4、Qwen2.5-VL）需要，绑定后重新加载即可直接识图。",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = onPickMmproj, modifier = Modifier.heightIn(min = 48.dp)) {
                                Text(if (hasMmproj) "更换 mmproj" else "选择 mmproj")
                            }
                            if (hasMmproj) {
                                TextButton(onClick = onClearMmproj, modifier = Modifier.heightIn(min = 48.dp)) {
                                    Text("移除", color = MaterialTheme.colorScheme.error)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                onSave(
                    model.copy(
                        contextSize = if (useCustomCtx) ctxVal.coerceIn(512, 60_000) else null,
                        threads = thr.toIntOrNull()?.coerceIn(1, 8),
                        maxTokens = if (useCustomMaxTok) maxTokVal.coerceIn(64, 60_000) else null,
                        temperature = temp.toFloatOrNull()?.coerceIn(0f, 2f),
                        enableThinking = if (supportsThinking) enableThink else model.enableThinking,
                        systemPrompt = sys.trim().ifBlank { null }
                    )
                )
            }) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}

fun formatSize(bytes: Long): String {
    if (bytes <= 0L) return "未知大小"
    val mb = bytes / (1024.0 * 1024.0)
    return if (mb >= 1024.0) String.format("%.2f GB", mb / 1024.0) else "${mb.roundToInt()} MB"
}
