package com.example.ui.screens

import android.Manifest
import android.os.Build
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Loop
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.example.data.local.CloudProviderEntity
import com.example.data.local.CoreLoopSettings
import com.example.data.local.PersonaEntity
import com.example.data.local.SearchProviderMode
import com.example.data.local.ThemeMode
import com.example.data.local.ToolDialectMode
import com.example.ui.RamTelemetry
import com.example.ui.components.ParameterSliderRow
import java.util.Locale

@Composable
fun SettingsScreen(
    settings: CoreLoopSettings,
    cloudProviders: List<CloudProviderEntity>,
    personas: List<PersonaEntity>,
    ramTelemetry: RamTelemetry,
    onUpdateSettings: ((CoreLoopSettings) -> CoreLoopSettings) -> Unit,
    onSetThemeMode: (ThemeMode) -> Unit,
    onSetToolDialect: (ToolDialectMode) -> Unit,
    onSetSearchProvider: (SearchProviderMode) -> Unit,
    onSaveSearchKey: (Boolean, String) -> Unit,
    onTriggerManualPatrol: () -> Unit,
    onStopAllBackgroundLoops: () -> Unit,
    modifier: Modifier = Modifier
) {
    var tavilyInput by remember { mutableStateOf("") }
    var braveInput by remember { mutableStateOf("") }
    var goalInput by remember(settings.loopGoalPrompt) { mutableStateOf(settings.loopGoalPrompt) }
    var stopSeqInput by remember(settings.stopSequences) { mutableStateOf(settings.stopSequences) }

    val notifLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* best-effort notification permission */ }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Column {
                Text("设置与参数控制台", style = MaterialTheme.typography.headlineSmall)
                Text(
                    text = "参考 PocketPal / ChatterUI · 三层工具引擎 · Loop 双模式切换",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // ---- 1. Dual Loop Mode Controls ----
        item {
            SettingsCard(
                title = "Loop 运行形态（双模式切换）",
                icon = { Icon(Icons.Outlined.Loop, null, tint = MaterialTheme.colorScheme.secondary) }
            ) {
                SwitchRow(
                    title = "模式 A：对话内多步 ReAct 循环",
                    subtitle = "在聊天中自动多轮调用工具、校验重试与汇总汇报",
                    checked = settings.enableChatReactLoop,
                    tag = "toggle_chat_react_loop",
                    onCheckedChange = { enabled -> onUpdateSettings { it.copy(enableChatReactLoop = enabled) } }
                )
                SwitchRow(
                    title = "模式 B：后台定时自主巡检",
                    subtitle = "通过 WorkManager 周期性读取策略、联网汇总并写入报告",
                    checked = settings.enableBackgroundPatrol,
                    tag = "toggle_bg_patrol_loop",
                    onCheckedChange = { enabled ->
                        if (enabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                        onUpdateSettings { it.copy(enableBackgroundPatrol = enabled) }
                    }
                )
                ParameterSliderRow(
                    title = "巡检周期（分钟）",
                    valueText = "${settings.patrolIntervalMinutes}m",
                    value = settings.patrolIntervalMinutes.toFloat(),
                    valueRange = 15f..360f,
                    steps = 22,
                    onValueChange = { v -> onUpdateSettings { it.copy(patrolIntervalMinutes = v.toInt()) } }
                )
                ParameterSliderRow(
                    title = "单次 Loop 最大步数",
                    valueText = "${settings.maxLoopSteps}",
                    value = settings.maxLoopSteps.toFloat(),
                    valueRange = 1f..12f,
                    steps = 10,
                    onValueChange = { v -> onUpdateSettings { it.copy(maxLoopSteps = v.toInt()) } }
                )
                ParameterSliderRow(
                    title = "单次 Loop 最大联网次数",
                    valueText = "${settings.maxLoopWebCalls}",
                    value = settings.maxLoopWebCalls.toFloat(),
                    valueRange = 0f..8f,
                    steps = 7,
                    onValueChange = { v -> onUpdateSettings { it.copy(maxLoopWebCalls = v.toInt()) } }
                )
                OutlinedTextField(
                    value = goalInput,
                    onValueChange = { goalInput = it },
                    label = { Text("自主巡检默认目标提示词") },
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { onUpdateSettings { it.copy(loopGoalPrompt = goalInput) } }) {
                        Text("保存目标")
                    }
                    Button(onClick = onTriggerManualPatrol) {
                        Icon(Icons.Outlined.PlayArrow, null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("立即巡检")
                    }
                    OutlinedButton(onClick = onStopAllBackgroundLoops) {
                        Icon(Icons.Outlined.Stop, null, modifier = Modifier.size(16.dp))
                        Text("急停")
                    }
                }
            }
        }

        // ---- 2. 3-Layer Tool Engine ----
        item {
            SettingsCard(
                title = "三层统一工具引擎",
                icon = { Icon(Icons.Outlined.Tune, null, tint = MaterialTheme.colorScheme.primary) }
            ) {
                SwitchRow(
                    title = "启用工具调用总开关",
                    subtitle = "联网、抓取、SAF 读写、日期与精确计算工具",
                    checked = settings.toolsEnabled,
                    onCheckedChange = { enabled -> onUpdateSettings { it.copy(toolsEnabled = enabled) } }
                )
                Text("语法方言适配器", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(ToolDialectMode.AUTO, ToolDialectMode.GEMMA4_NATIVE).forEach { mode ->
                        FilterChip(
                            selected = settings.toolDialectMode == mode,
                            onClick = { onSetToolDialect(mode) },
                            label = { Text(mode.label, style = MaterialTheme.typography.labelSmall) }
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(ToolDialectMode.QWEN_XML, ToolDialectMode.STRICT_JSON).forEach { mode ->
                        FilterChip(
                            selected = settings.toolDialectMode == mode,
                            onClick = { onSetToolDialect(mode) },
                            label = { Text(mode.label, style = MaterialTheme.typography.labelSmall) }
                        )
                    }
                }
                Text(
                    settings.toolDialectMode.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                ParameterSliderRow(
                    title = "格式校验失败自愈重试上限",
                    valueText = "${settings.maxToolRetries} 次",
                    value = settings.maxToolRetries.toFloat(),
                    valueRange = 0f..4f,
                    steps = 3,
                    onValueChange = { v -> onUpdateSettings { it.copy(maxToolRetries = v.toInt()) } }
                )
                SwitchRow(
                    title = "云端协同兜底 (Hybrid Fallback)",
                    subtitle = "本地小模型连续解析工具失败后切换至已选云端 API",
                    checked = settings.hybridCloudFallback,
                    onCheckedChange = { enabled ->
                        val fallbackId = settings.fallbackCloudProviderId.ifBlank {
                            cloudProviders.firstOrNull { it.encryptedApiKey.isNotBlank() }?.id.orEmpty()
                        }
                        onUpdateSettings { it.copy(hybridCloudFallback = enabled, fallbackCloudProviderId = fallbackId) }
                    }
                )
            }
        }

        // ---- 3. Keyless-first Web Search ----
        item {
            SettingsCard(
                title = "联网搜索与抓取（免 Key 优先）",
                icon = { Icon(Icons.Outlined.Public, null, tint = MaterialTheme.colorScheme.primary) }
            ) {
                SearchProviderMode.entries.chunked(2).forEach { rowModes ->
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        rowModes.forEach { mode ->
                            FilterChip(
                                selected = settings.searchProviderMode == mode,
                                onClick = { onSetSearchProvider(mode) },
                                label = { Text(mode.label, style = MaterialTheme.typography.labelSmall) }
                            )
                        }
                    }
                }
                ParameterSliderRow(
                    title = "单页正文抓取上限（防 E4B 爆上下文）",
                    valueText = "${settings.fetchMaxChars}",
                    value = settings.fetchMaxChars.toFloat(),
                    valueRange = 800f..10000f,
                    steps = 11,
                    onValueChange = { v -> onUpdateSettings { it.copy(fetchMaxChars = v.toInt()) } }
                )
                Text("可选 API Key（Keystore 加密，不使用免 Key 模式时填写）：", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = tavilyInput,
                        onValueChange = { tavilyInput = it },
                        label = { Text("Tavily Key (${settings.tavilyKeyPreview.ifBlank { "未设" }})") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedButton(onClick = { onSaveSearchKey(true, tavilyInput); tavilyInput = "" }) { Text("存") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = braveInput,
                        onValueChange = { braveInput = it },
                        label = { Text("Brave Key (${settings.braveKeyPreview.ifBlank { "未设" }})") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedButton(onClick = { onSaveSearchKey(false, braveInput); braveInput = "" }) { Text("存") }
                }
            }
        }

        // ---- 4. Inference Parameters (PocketPal & ChatterUI) ----
        item {
            SettingsCard(
                title = "推理与采样参数（PocketPal / ChatterUI）",
                icon = { Icon(Icons.Outlined.Tune, null, tint = MaterialTheme.colorScheme.tertiary) }
            ) {
                ParameterSliderRow(
                    title = "Temperature",
                    valueText = String.format(Locale.US, "%.2f", settings.temperature),
                    value = settings.temperature,
                    valueRange = 0f..1.8f,
                    onValueChange = { v -> onUpdateSettings { it.copy(temperature = v) } }
                )
                ParameterSliderRow(
                    title = "Top-P",
                    valueText = String.format(Locale.US, "%.2f", settings.topP),
                    value = settings.topP,
                    valueRange = 0.1f..1.0f,
                    onValueChange = { v -> onUpdateSettings { it.copy(topP = v) } }
                )
                ParameterSliderRow(
                    title = "Top-K",
                    valueText = "${settings.topK}",
                    value = settings.topK.toFloat(),
                    valueRange = 1f..100f,
                    onValueChange = { v -> onUpdateSettings { it.copy(topK = v.toInt()) } }
                )
                ParameterSliderRow(
                    title = "Min-P",
                    valueText = String.format(Locale.US, "%.2f", settings.minP),
                    value = settings.minP,
                    valueRange = 0f..0.5f,
                    onValueChange = { v -> onUpdateSettings { it.copy(minP = v) } }
                )
                ParameterSliderRow(
                    title = "Repeat Penalty",
                    valueText = String.format(Locale.US, "%.2f", settings.repeatPenalty),
                    value = settings.repeatPenalty,
                    valueRange = 1.0f..1.5f,
                    onValueChange = { v -> onUpdateSettings { it.copy(repeatPenalty = v) } }
                )
                ParameterSliderRow(
                    title = "Context Size (n_ctx)",
                    subtitle = "Gemma 4 E4B 手机端建议 2048～4096 防 OOM",
                    valueText = "${settings.contextSize}",
                    value = settings.contextSize.toFloat(),
                    valueRange = 512f..16384f,
                    steps = 15,
                    onValueChange = { v -> onUpdateSettings { it.copy(contextSize = (v / 512).toInt() * 512) } }
                )
                ParameterSliderRow(
                    title = "Max Tokens (n_predict)",
                    valueText = "${settings.maxTokens}",
                    value = settings.maxTokens.toFloat(),
                    valueRange = 128f..4096f,
                    steps = 15,
                    onValueChange = { v -> onUpdateSettings { it.copy(maxTokens = v.toInt()) } }
                )
                ParameterSliderRow(
                    title = "CPU Threads",
                    valueText = "${settings.cpuThreads}",
                    value = settings.cpuThreads.toFloat(),
                    valueRange = 1f..8f,
                    steps = 6,
                    onValueChange = { v -> onUpdateSettings { it.copy(cpuThreads = v.toInt()) } }
                )
                ParameterSliderRow(
                    title = "GPU Layers (n_gpu_layers)",
                    valueText = "${settings.gpuLayers}",
                    value = settings.gpuLayers.toFloat(),
                    valueRange = 0f..40f,
                    onValueChange = { v -> onUpdateSettings { it.copy(gpuLayers = v.toInt()) } }
                )
                ParameterSliderRow(
                    title = "Batch Size",
                    valueText = "${settings.batchSize}",
                    value = settings.batchSize.toFloat(),
                    valueRange = 64f..1024f,
                    steps = 7,
                    onValueChange = { v -> onUpdateSettings { it.copy(batchSize = v.toInt()) } }
                )
                SwitchRow(
                    title = "使用 mmap 内存映射",
                    checked = settings.useMmap,
                    onCheckedChange = { v -> onUpdateSettings { it.copy(useMmap = v) } }
                )
                SwitchRow(
                    title = "显示可折叠思考过程 (<think> / thought)",
                    checked = settings.showThinking,
                    onCheckedChange = { v -> onUpdateSettings { it.copy(showThinking = v) } }
                )
                SwitchRow(
                    title = "显示 TTFT 与生成速度 (tok/s)",
                    checked = settings.showPerfStats,
                    onCheckedChange = { v -> onUpdateSettings { it.copy(showPerfStats = v) } }
                )
                OutlinedTextField(
                    value = stopSeqInput,
                    onValueChange = { stopSeqInput = it },
                    label = { Text("Stop Sequences（逗号分隔）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedButton(onClick = { onUpdateSettings { it.copy(stopSequences = stopSeqInput) } }) {
                    Text("保存 Stop Sequences")
                }
            }
        }

        // ---- 5. Appearance & Device Info ----
        item {
            SettingsCard(
                title = "外观、人设与设备信息",
                icon = { Icon(Icons.Outlined.Palette, null, tint = MaterialTheme.colorScheme.primary) }
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ThemeMode.entries.forEach { mode ->
                        FilterChip(
                            selected = settings.themeMode == mode,
                            onClick = { onSetThemeMode(mode) },
                            label = { Text(mode.label, style = MaterialTheme.typography.labelSmall) }
                        )
                    }
                }
                SwitchRow(
                    title = "Material You 动态取色 (Android 12+)",
                    checked = settings.dynamicColor,
                    onCheckedChange = { v -> onUpdateSettings { it.copy(dynamicColor = v) } }
                )
                Text(
                    "已内置人设 (Pals)：${personas.joinToString(" / ") { it.name }}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    "设备内存：可用 ${ramTelemetry.availableMb}MB / 总计 ${ramTelemetry.totalMb}MB",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    "CoreLoop v1.0 · 开工基线文档见项目 /docs/CORELOOP_DESIGN_PLAN.md",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun SettingsCard(
    title: String,
    icon: @Composable () -> Unit,
    content: @Composable () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(16.dp))
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                icon()
                Text(title, style = MaterialTheme.typography.titleMedium)
            }
            content()
        }
    }
}

@Composable
private fun SwitchRow(
    title: String,
    subtitle: String? = null,
    checked: Boolean,
    tag: String? = null,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            if (!subtitle.isNullOrBlank()) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = if (tag != null) Modifier.testTag(tag) else Modifier
        )
    }
}
