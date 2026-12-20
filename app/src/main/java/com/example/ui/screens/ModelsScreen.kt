package com.example.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.border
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.FileOpen
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.NetworkCheck
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.local.ActiveModelType
import com.example.data.local.CloudProviderEntity
import com.example.data.local.CoreLoopSettings
import com.example.data.local.LocalModelEntity
import com.example.ui.RamTelemetry
import com.example.ui.components.SectionHeaderCard
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelsScreen(
    settings: CoreLoopSettings,
    localModels: List<LocalModelEntity>,
    cloudProviders: List<CloudProviderEntity>,
    ramTelemetry: RamTelemetry,
    testingProviderId: String?,
    onImportGguf: (Uri) -> Unit,
    onActivateLocal: (String) -> Unit,
    onUpdateLocalOverrides: (LocalModelEntity, Int?, Int?, Float?, String) -> Unit,
    onDeleteLocal: (String) -> Unit,
    onActivateCloud: (String) -> Unit,
    onSaveCloud: (String?, String, String, String, String, String?, Boolean, Int) -> Unit,
    onDeleteCloud: (String) -> Unit,
    onTestCloud: (CloudProviderEntity) -> Unit,
    modifier: Modifier = Modifier
) {
    var selectedTab by remember { mutableIntStateOf(0) }
    var editingCloud by remember { mutableStateOf<CloudProviderEntity?>(null) }
    var showAddCloudDialog by remember { mutableStateOf(false) }
    var tuningLocal by remember { mutableStateOf<LocalModelEntity?>(null) }

    val ggufPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) onImportGguf(uri)
    }

    Column(modifier = modifier.fillMaxSize()) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Text("模型中心", style = MaterialTheme.typography.headlineSmall)
            Text(
                text = "可用 RAM ${ramTelemetry.availableMb}MB / 总计 ${ramTelemetry.totalMb}MB · 本地引擎 llama.cpp b9878",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        PrimaryTabRow(selectedTabIndex = selectedTab) {
            Tab(
                selected = selectedTab == 0,
                onClick = { selectedTab = 0 },
                icon = { Icon(Icons.Outlined.Memory, null, modifier = Modifier.size(18.dp)) },
                text = { Text("本地离线 (GGUF)") },
                modifier = Modifier.testTag("tab_local_models")
            )
            Tab(
                selected = selectedTab == 1,
                onClick = { selectedTab = 1 },
                icon = { Icon(Icons.Outlined.Cloud, null, modifier = Modifier.size(18.dp)) },
                text = { Text("云端接口 (API)") },
                modifier = Modifier.testTag("tab_cloud_models")
            )
        }

        if (selectedTab == 0) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.4f), RoundedCornerShape(16.dp))
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            SectionHeaderCard(
                                title = "导入本地 .gguf 模型",
                                subtitle = "支持 gemma-4-E4B-it-Q4_0.gguf 及 Qwen / Llama / DeepSeek 等主流量化权重"
                            )
                            Text(
                                text = "提示：导入时自动读取 GGUF 二进制头，识别 Gemma 4 架构、模板与移动端 RAM 风险；运行需 arm64-v8a 设备（推荐 8GB～12GB 内存）。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Button(
                                onClick = { ggufPicker.launch(arrayOf("*/*")) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("import_gguf_button")
                            ) {
                                Icon(Icons.Outlined.FileOpen, null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("从设备选择 .gguf 文件")
                            }
                        }
                    }
                }

                if (localModels.isEmpty()) {
                    item {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    Icons.Outlined.Memory,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(36.dp)
                                )
                                Text("尚未导入本地模型", style = MaterialTheme.typography.titleMedium)
                                Text(
                                    "导入后即可完全离线运行 AI 对话，所有数据不出设备。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                } else {
                    items(localModels, key = { it.id }) { model ->
                        val isActive = settings.activeModelType == ActiveModelType.LOCAL &&
                            settings.activeModelId == model.id
                        LocalModelCard(
                            model = model,
                            isActive = isActive,
                            onActivate = { onActivateLocal(model.id) },
                            onTune = { tuningLocal = model },
                            onDelete = { onDeleteLocal(model.id) }
                        )
                    }
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("热门厂商与自定义端点", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "API Key 使用 Android Keystore AES-256 加密存储",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        OutlinedButton(
                            onClick = {
                                editingCloud = null
                                showAddCloudDialog = true
                            },
                            modifier = Modifier.testTag("add_cloud_provider_button")
                        ) {
                            Icon(Icons.Outlined.Add, null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("自定义")
                        }
                    }
                }

                items(cloudProviders, key = { it.id }) { provider ->
                    val isActive = settings.activeModelType == ActiveModelType.CLOUD &&
                        settings.activeModelId == provider.id
                    CloudProviderCard(
                        provider = provider,
                        isActive = isActive,
                        isTesting = testingProviderId == provider.id,
                        onActivate = { onActivateCloud(provider.id) },
                        onEdit = {
                            editingCloud = provider
                            showAddCloudDialog = true
                        },
                        onTest = { onTestCloud(provider) },
                        onDelete = if (!provider.isBuiltInPreset) {
                            { onDeleteCloud(provider.id) }
                        } else null
                    )
                }
            }
        }
    }

    if (showAddCloudDialog) {
        CloudProviderEditDialog(
            initial = editingCloud,
            onDismiss = { showAddCloudDialog = false },
            onSave = { name, preset, baseUrl, modelId, plainKey, tools, maxCtx ->
                onSaveCloud(editingCloud?.id, name, preset, baseUrl, modelId, plainKey, tools, maxCtx)
                showAddCloudDialog = false
            }
        )
    }

    tuningLocal?.let { target ->
        LocalModelTuneDialog(
            model = target,
            onDismiss = { tuningLocal = null },
            onSave = { ctx, threads, temp, dialect ->
                onUpdateLocalOverrides(target, ctx, threads, temp, dialect)
                tuningLocal = null
            }
        )
    }
}

@Composable
private fun LocalModelCard(
    model: LocalModelEntity,
    isActive: Boolean,
    onActivate: () -> Unit,
    onTune: () -> Unit,
    onDelete: () -> Unit
) {
    val sizeGb = String.format(Locale.US, "%.2f GB", model.sizeBytes / (1024.0 * 1024.0 * 1024.0))
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = if (isActive) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.28f)
        else MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier
            .fillMaxWidth()
            .border(
                width = if (isActive) 1.5.dp else 1.dp,
                color = if (isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                shape = RoundedCornerShape(16.dp)
            )
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = model.displayName,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = model.fileName,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (isActive) {
                    Icon(
                        imageVector = Icons.Outlined.CheckCircle,
                        contentDescription = "已激活",
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TagPill(if (model.isGemma4) "Gemma 4 原生" else model.architecture.uppercase())
                TagPill(model.quantization)
                TagPill(sizeGb)
                if (model.estimatedRamMb > 0) TagPill("RAM≈${model.estimatedRamMb}M")
            }

            Text(
                text = "模板：${if (model.hasChatTemplate) "内置" else "缺失(将用适配层)"} · 工具方言：${model.dialectHint}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onTune) {
                    Icon(Icons.Outlined.Tune, contentDescription = "专属参数")
                }
                IconButton(onClick = onDelete) {
                    Icon(
                        Icons.Outlined.DeleteOutline,
                        contentDescription = "移除模型",
                        tint = MaterialTheme.colorScheme.error
                    )
                }
                Spacer(modifier = Modifier.width(4.dp))
                Button(onClick = onActivate, enabled = !isActive) {
                    Text(if (isActive) "当前使用" else "激活")
                }
            }
        }
    }
}

@Composable
private fun CloudProviderCard(
    provider: CloudProviderEntity,
    isActive: Boolean,
    isTesting: Boolean,
    onActivate: () -> Unit,
    onEdit: () -> Unit,
    onTest: () -> Unit,
    onDelete: (() -> Unit)?
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = if (isActive) MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.35f)
        else MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier
            .fillMaxWidth()
            .border(
                width = if (isActive) 1.5.dp else 1.dp,
                color = if (isActive) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.outlineVariant,
                shape = RoundedCornerShape(16.dp)
            )
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(provider.name, style = MaterialTheme.typography.titleMedium)
                    Text(
                        text = provider.modelId,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.tertiary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                TagPill(provider.vendorPreset)
            }

            Text(
                text = provider.baseUrl,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "密钥：${provider.keyPreview.ifBlank { "未配置" }} · 工具调用：${if (provider.supportsToolCalling) "支持" else "关闭"}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onTest, enabled = !isTesting) {
                    if (isTesting) {
                        CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                    } else {
                        Icon(Icons.Outlined.NetworkCheck, contentDescription = "测试连接")
                    }
                }
                IconButton(onClick = onEdit) {
                    Icon(Icons.Outlined.Edit, contentDescription = "编辑接口")
                }
                if (onDelete != null) {
                    IconButton(onClick = onDelete) {
                        Icon(Icons.Outlined.DeleteOutline, contentDescription = "删除", tint = MaterialTheme.colorScheme.error)
                    }
                }
                Spacer(modifier = Modifier.width(4.dp))
                Button(onClick = onActivate, enabled = !isActive) {
                    Text(if (isActive) "当前使用" else "使用")
                }
            }
        }
    }
}

@Composable
private fun TagPill(text: String) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CloudProviderEditDialog(
    initial: CloudProviderEntity?,
    onDismiss: () -> Unit,
    onSave: (String, String, String, String, String?, Boolean, Int) -> Unit
) {
    var name by remember { mutableStateOf(initial?.name ?: "") }
    var preset by remember { mutableStateOf(initial?.vendorPreset ?: "Custom") }
    var baseUrl by remember { mutableStateOf(initial?.baseUrl ?: "https://api.openai.com/v1") }
    var modelId by remember { mutableStateOf(initial?.modelId ?: "") }
    var apiKeyInput by remember { mutableStateOf("") }
    var supportsTools by remember { mutableStateOf(initial?.supportsToolCalling ?: true) }
    var maxCtx by remember { mutableStateOf((initial?.maxContextTokens ?: 32768).toString()) }
    var presetMenuExpanded by remember { mutableStateOf(false) }

    val presets = listOf(
        "DeepSeek" to "https://api.deepseek.com/v1",
        "OpenAI" to "https://api.openai.com/v1",
        "Qwen" to "https://dashscope.aliyuncs.com/compatible-mode/v1",
        "OpenRouter" to "https://openrouter.ai/api/v1",
        "SiliconFlow" to "https://api.siliconflow.cn/v1",
        "Ollama" to "http://192.168.1.100:11434/v1",
        "Custom" to baseUrl
    )

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "新增云端 OpenAI 兼容接口" else "配置 ${initial.name}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ExposedDropdownMenuBox(
                    expanded = presetMenuExpanded,
                    onExpandedChange = { presetMenuExpanded = !presetMenuExpanded }
                ) {
                    OutlinedTextField(
                        value = preset,
                        onValueChange = {},
                        readOnly = true,
                        label = { Text("厂商预设") },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = presetMenuExpanded) },
                        modifier = Modifier
                            .menuAnchor()
                            .fillMaxWidth()
                    )
                    ExposedDropdownMenu(
                        expanded = presetMenuExpanded,
                        onDismissRequest = { presetMenuExpanded = false }
                    ) {
                        presets.forEach { (pName, pUrl) ->
                            DropdownMenuItem(
                                text = { Text(pName) },
                                onClick = {
                                    preset = pName
                                    if (pName != "Custom") baseUrl = pUrl
                                    if (name.isBlank()) name = pName
                                    presetMenuExpanded = false
                                }
                            )
                        }
                    }
                }
                OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("显示名称") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = baseUrl, onValueChange = { baseUrl = it }, label = { Text("Base URL") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = modelId, onValueChange = { modelId = it }, label = { Text("Model ID") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(
                    value = apiKeyInput,
                    onValueChange = { apiKeyInput = it },
                    label = { Text(if (initial?.keyPreview?.isNotBlank() == true) "API Key（留空保持不变）" else "API Key") },
                    visualTransformation = PasswordVisualTransformation(),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(value = maxCtx, onValueChange = { maxCtx = it.filter(Char::isDigit) }, label = { Text("最大上下文 Tokens") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("启用原生 Tool Calling", style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = supportsTools, onCheckedChange = { supportsTools = it })
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                onSave(
                    name,
                    preset,
                    baseUrl,
                    modelId,
                    if (apiKeyInput.isBlank() && initial != null) null else apiKeyInput,
                    supportsTools,
                    maxCtx.toIntOrNull() ?: 32768
                )
            }) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}

@Composable
private fun LocalModelTuneDialog(
    model: LocalModelEntity,
    onDismiss: () -> Unit,
    onSave: (Int?, Int?, Float?, String) -> Unit
) {
    var ctxText by remember { mutableStateOf(model.contextSizeOverride?.toString() ?: "") }
    var threadsText by remember { mutableStateOf(model.threadsOverride?.toString() ?: "") }
    var tempText by remember { mutableStateOf(model.temperatureOverride?.toString() ?: "") }
    var dialect by remember { mutableStateOf(model.dialectHint) }
    val dialects = listOf("AUTO", "GEMMA4_NATIVE", "QWEN_XML", "STRICT_JSON")

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("${model.displayName} 专属覆盖", maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("留空表示沿用全局设置", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(value = ctxText, onValueChange = { ctxText = it.filter(Char::isDigit) }, label = { Text("Context Size (如 4096)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = threadsText, onValueChange = { threadsText = it.filter(Char::isDigit) }, label = { Text("CPU Threads (1~8)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = tempText, onValueChange = { tempText = it }, label = { Text("Temperature (0.0~2.0)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Text("工具语法方言", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Medium)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    dialects.take(2).forEach { d ->
                        FilterChip(selected = dialect == d, onClick = { dialect = d }, label = { Text(d, style = MaterialTheme.typography.labelSmall) })
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    dialects.drop(2).forEach { d ->
                        FilterChip(selected = dialect == d, onClick = { dialect = d }, label = { Text(d, style = MaterialTheme.typography.labelSmall) })
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                onSave(
                    ctxText.toIntOrNull(),
                    threadsText.toIntOrNull(),
                    tempText.toFloatOrNull(),
                    dialect
                )
            }) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } }
    )
}
