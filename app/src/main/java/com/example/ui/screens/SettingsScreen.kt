package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.local.ThemeMode
import com.example.ui.AppLanguage
import com.example.ui.PocketViewModel
import com.example.ui.appStrings
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun SettingsScreen(
    viewModel: PocketViewModel,
    onOpenDrawer: () -> Unit,
    modifier: Modifier = Modifier
) {
    val s = appStrings()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val spec by viewModel.deviceSpec.collectAsStateWithLifecycle()
    val storageUsed by viewModel.storageUsedBytes.collectAsStateWithLifecycle()
    val diagLogs by viewModel.diagLogs.collectAsStateWithLifecycle()
    val logScrollState = rememberScrollState()

    var systemPromptDraft by remember(settings.systemPrompt) { mutableStateOf(settings.systemPrompt) }
    var prefillDraft by remember(settings.assistantPrefill) { mutableStateOf(settings.assistantPrefill) }

    LaunchedEffect(Unit) {
        viewModel.refreshSystemInfo()
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        // Top Bar
        Surface(
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 0.dp,
            shadowElevation = 0.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = onOpenDrawer,
                    modifier = Modifier.testTag("settings_menu_button")
                ) {
                    Icon(Icons.Outlined.Menu, contentDescription = s.openMenu)
                }
                Text(
                    text = s.settingsTitle,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 720.dp)
                .align(Alignment.CenterHorizontally),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Appearance
            item {
                SettingsCard(
                    title = s.themeCard,
                    icon = Icons.Outlined.Palette
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        ThemeMode.entries.forEach { mode ->
                            val label = when (mode) {
                                ThemeMode.LIGHT -> if (s.isEn) "Light" else mode.label
                                ThemeMode.DARK -> if (s.isEn) "Dark" else mode.label
                                ThemeMode.SYSTEM -> if (s.isEn) "System" else mode.label
                            }
                            FilterChip(
                                selected = settings.themeMode == mode,
                                onClick = { viewModel.setThemeMode(mode) },
                                label = { Text(label) },
                                modifier = Modifier.testTag("theme_chip_${mode.name.lowercase()}")
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(s.dynamicColorTitle, style = MaterialTheme.typography.bodyMedium)
                            Text(
                                s.dynamicColorDesc,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = settings.dynamicColor,
                            onCheckedChange = { checked ->
                                viewModel.updateSettings { it.copy(dynamicColor = checked) }
                            },
                            modifier = Modifier.testTag("dynamic_color_switch")
                        )
                    }
                }
            }

            // Global Language Switcher (zero-restart, keeps loaded model in RAM)
            item {
                val activeLang = AppLanguage.fromCode(settings.appLanguage)
                SettingsCard(
                    title = s.languageCard,
                    icon = Icons.Outlined.Language
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        AppLanguage.entries.forEach { lang ->
                            FilterChip(
                                selected = activeLang == lang,
                                onClick = { viewModel.setAppLanguage(lang) },
                                label = { Text(lang.label) },
                                modifier = Modifier.testTag("lang_chip_${lang.code}")
                            )
                        }
                    }
                    Text(
                        text = s.languageDesc,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Default Inference & Load Parameters
            item {
                SettingsCard(
                    title = s.defaultParamsCard,
                    icon = Icons.Outlined.Tune
                ) {
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = s.defaultParamsNote,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(10.dp)
                        )
                    }

                    // Max tokens (unified with per-model Max Tokens) slider up to 60,000
                    SliderRow(
                        label = s.maxTokensLabel,
                        valueText = "${settings.maxTokens}",
                        value = settings.maxTokens.toFloat(),
                        valueRange = 64f..60_000f,
                        onValueChange = { v ->
                            val snapped = ((v / 64f).roundToInt() * 64).coerceIn(64, 60_000)
                            viewModel.updateSettings { it.copy(maxTokens = snapped) }
                        }
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        listOf(
                            384 to "均衡 384",
                            1024 to "1024",
                            4096 to "4096",
                            16384 to "16K",
                            32768 to "32K",
                            60000 to "60K"
                        ).forEach { (value, label) ->
                            FilterChip(
                                selected = settings.maxTokens == value,
                                onClick = { viewModel.updateSettings { it.copy(maxTokens = value) } },
                                label = { Text(label) },
                                modifier = Modifier.testTag("max_tokens_chip_$value")
                            )
                        }
                    }

                    // Context size slider up to 60,000
                    SliderRow(
                        label = s.contextSizeLabel,
                        valueText = "${settings.contextSize}",
                        value = settings.contextSize.toFloat(),
                        valueRange = 512f..60_000f,
                        onValueChange = { v ->
                            val snapped = ((v / 256f).roundToInt() * 256).coerceIn(512, 60_000)
                            viewModel.updateSettings { it.copy(contextSize = snapped) }
                        }
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        listOf(1024, 2048, 4096, 8192, 16384, 32768, 60000).forEach { ctx ->
                            FilterChip(
                                selected = settings.contextSize == ctx,
                                onClick = { viewModel.updateSettings { it.copy(contextSize = ctx) } },
                                label = { Text(if (ctx >= 10000) "${ctx / 1000}K" else "$ctx") },
                                modifier = Modifier.testTag("ctx_chip_$ctx")
                            )
                        }
                    }
                    if (settings.contextSize > 8192) {
                        Text(
                            text = s.contextWarn,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }

                    // CPU Threads
                    SliderRow(
                        label = s.cpuThreadsLabel,
                        valueText = "${settings.cpuThreads}",
                        value = settings.cpuThreads.toFloat(),
                        valueRange = 1f..8f,
                        steps = 6,
                        onValueChange = { v ->
                            viewModel.updateSettings { it.copy(cpuThreads = v.roundToInt().coerceIn(1, 8)) }
                        }
                    )

                    // History turns
                    SliderRow(
                        label = s.historyTurnsLabel,
                        valueText = "${settings.historyTurns}",
                        value = settings.historyTurns.toFloat(),
                        valueRange = 2f..14f,
                        steps = 11,
                        onValueChange = { v ->
                            viewModel.updateSettings { it.copy(historyTurns = v.roundToInt().coerceIn(2, 14)) }
                        }
                    )

                    // Temperature
                    SliderRow(
                        label = "Temperature（创造性）",
                        valueText = String.format(Locale.US, "%.2f", settings.temperature),
                        value = settings.temperature,
                        valueRange = 0f..1.5f,
                        onValueChange = { v ->
                            viewModel.updateSettings { it.copy(temperature = (v * 20).roundToInt() / 20f) }
                        }
                    )

                    // Top-P
                    SliderRow(
                        label = "Top-P",
                        valueText = String.format(Locale.US, "%.2f", settings.topP),
                        value = settings.topP,
                        valueRange = 0.1f..1f,
                        onValueChange = { v ->
                            viewModel.updateSettings { it.copy(topP = (v * 20).roundToInt() / 20f) }
                        }
                    )

                    // Top-K
                    SliderRow(
                        label = "Top-K",
                        valueText = "${settings.topK}",
                        value = settings.topK.toFloat(),
                        valueRange = 1f..100f,
                        onValueChange = { v ->
                            viewModel.updateSettings { it.copy(topK = v.roundToInt().coerceIn(1, 200)) }
                        }
                    )

                    // Min-P (SillyTavern recommended local sampling parameter)
                    SliderRow(
                        label = "Min-P（工具对话生效，推荐 0.05–0.10）",
                        valueText = String.format(Locale.US, "%.2f", settings.minP),
                        value = settings.minP,
                        valueRange = 0f..0.3f,
                        onValueChange = { v ->
                            viewModel.updateSettings { it.copy(minP = (v * 100).roundToInt() / 100f) }
                        }
                    )

                    OutlinedTextField(
                        value = systemPromptDraft,
                        onValueChange = { systemPromptDraft = it },
                        label = { Text(s.systemPromptLabel) },
                        minLines = 2,
                        maxLines = 4,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("settings_system_prompt_input")
                    )
                    OutlinedTextField(
                        value = prefillDraft,
                        onValueChange = { prefillDraft = it },
                        label = { Text(s.prefillLabel) },
                        singleLine = false,
                        maxLines = 3,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("settings_prefill_input")
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)
                    ) {
                        OutlinedButton(
                            onClick = { viewModel.resetDefaultSystemPrompt() },
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.testTag("settings_reset_prompt_button")
                        ) {
                            Text(s.resetDefaultPrompt)
                        }
                        OutlinedButton(
                            onClick = {
                                viewModel.updateSettings {
                                    it.copy(
                                        systemPrompt = systemPromptDraft.trim(),
                                        assistantPrefill = prefillDraft
                                    )
                                }
                            },
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.testTag("settings_save_text_button")
                        ) {
                            Text(s.savePromptAndPrefill)
                        }
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                    SwitchSettingRow(
                        title = s.directModeSwitch,
                        checked = settings.directNeutralMode,
                        onCheckedChange = { c -> viewModel.toggleDirectNeutralMode(c) },
                        tag = "direct_neutral_mode_switch"
                    )
                    SwitchSettingRow(
                        title = s.defaultThinkingSwitch,
                        checked = settings.enableThinking,
                        onCheckedChange = { c -> viewModel.updateSettings { it.copy(enableThinking = c) } },
                        tag = "enable_thinking_switch"
                    )
                    SwitchSettingRow(
                        title = s.showThinkingSwitch,
                        checked = settings.showThinking,
                        onCheckedChange = { c -> viewModel.updateSettings { it.copy(showThinking = c) } },
                        tag = "show_thinking_switch"
                    )
                    SwitchSettingRow(
                        title = s.coreToolsSwitch,
                        checked = settings.enableCoreTools,
                        onCheckedChange = { c -> viewModel.toggleCoreTools(c) },
                        tag = "enable_core_tools_switch"
                    )
                    SwitchSettingRow(
                        title = s.webToolsSwitch,
                        checked = settings.enableWebTools,
                        onCheckedChange = { c -> viewModel.toggleWebTools(c) },
                        tag = "enable_web_tools_switch"
                    )
                    SwitchSettingRow(
                        title = s.workspaceToolsSwitch,
                        checked = settings.enableWorkspaceTools,
                        onCheckedChange = { c -> viewModel.toggleWorkspaceTools(c) },
                        tag = "enable_workspace_tools_switch"
                    )
                    SwitchSettingRow(
                        title = s.showStatsSwitch,
                        checked = settings.showStats,
                        onCheckedChange = { c -> viewModel.updateSettings { it.copy(showStats = c) } },
                        tag = "show_stats_switch"
                    )
                }
            }

            // Storage & Diagnostics
            item {
                SettingsCard(
                    title = s.storageDiagCard,
                    icon = Icons.Outlined.Storage
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Column(Modifier.padding(10.dp)) {
                                Text(s.modelCacheLabel, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(formatSize(storageUsed), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            }
                        }
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Column(Modifier.padding(10.dp)) {
                                Text(s.ramLabel, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text("${spec.availRamMb} / ${spec.totalRamMb} MB", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = { viewModel.refreshSystemInfo() },
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("diag_refresh_button")
                        ) {
                            Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(s.refreshLogs)
                        }
                        OutlinedButton(
                            onClick = { viewModel.clearDiagLogs() },
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("diag_clear_button")
                        ) {
                            Icon(Icons.Outlined.DeleteOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(s.clearLogs)
                        }
                    }

                    Text(
                        text = s.logLimitHint,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 100.dp, max = 240.dp)
                                .verticalScroll(logScrollState)
                                .testTag("diag_logs_scroll_box")
                        ) {
                            Text(
                                text = diagLogs.ifBlank { s.noLogs },
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(10.dp)
                            )
                        }
                    }
                }
            }

            item { Spacer(Modifier.height(16.dp)) }
        }
    }
}

@Composable
private fun SettingsCard(
    title: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    content: @Composable () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
            content()
        }
    }
}

@Composable
private fun SliderRow(
    label: String,
    valueText: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    steps: Int = 0,
    onValueChange: (Float) -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = valueText,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary
            )
        }
        Slider(
            value = value.coerceIn(valueRange.start, valueRange.endInclusive),
            onValueChange = onValueChange,
            valueRange = valueRange,
            steps = steps
        )
    }
}

@Composable
private fun SwitchSettingRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    tag: String
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f)
        )
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(tag)
        )
    }
}
