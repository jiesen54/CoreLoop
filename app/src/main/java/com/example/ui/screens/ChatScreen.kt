package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.outlined.AddComment
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Loop
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.local.ActiveModelType
import com.example.data.local.ChatMessageEntity
import com.example.data.local.ChatSessionEntity
import com.example.data.local.CloudProviderEntity
import com.example.data.local.CoreLoopSettings
import com.example.data.local.LocalModelEntity
import com.example.loop.ToolTraceStep
import com.example.ui.LiveGenerationState
import com.example.ui.components.ActiveModelPill
import com.example.ui.components.CollapsibleThinkingCard
import com.example.ui.components.CollapsibleToolTraceCard
import java.util.Locale

@Composable
fun ChatScreen(
    settings: CoreLoopSettings,
    sessions: List<ChatSessionEntity>,
    currentSessionId: String?,
    messages: List<ChatMessageEntity>,
    liveGen: LiveGenerationState,
    localModels: List<LocalModelEntity>,
    cloudProviders: List<CloudProviderEntity>,
    onSend: (String) -> Unit,
    onStop: () -> Unit,
    onNewSession: () -> Unit,
    onSelectSession: (String) -> Unit,
    onDeleteSession: (String) -> Unit,
    onClearSession: () -> Unit,
    onOpenModels: () -> Unit,
    onOpenWorkspace: () -> Unit,
    modifier: Modifier = Modifier
) {
    var inputText by remember { mutableStateOf("") }
    var showSessionDialog by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()

    val activeLocal = localModels.firstOrNull {
        settings.activeModelType == ActiveModelType.LOCAL && it.id == settings.activeModelId
    }
    val activeCloud = cloudProviders.firstOrNull {
        settings.activeModelType == ActiveModelType.CLOUD && it.id == settings.activeModelId
    }
    val modelLabel = when {
        activeLocal != null -> activeLocal.displayName.take(18)
        activeCloud != null -> activeCloud.modelId.take(18)
        else -> "未选模型"
    }
    val isLocalActive = settings.activeModelType == ActiveModelType.LOCAL
    val isConfigured = activeLocal != null || activeCloud != null

    LaunchedEffect(messages.size, liveGen.streamingText.length, liveGen.liveTrace.size) {
        val total = messages.size + if (liveGen.isGenerating) 1 else 0
        if (total > 0) {
            listState.animateScrollToItem((total - 1).coerceAtLeast(0))
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(
                        MaterialTheme.colorScheme.background,
                        MaterialTheme.colorScheme.surfaceContainerLowest
                    )
                )
            )
            .imePadding()
    ) {
        // PocketPal-inspired Top Bar
        Surface(
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
            tonalElevation = 2.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = { showSessionDialog = true },
                    modifier = Modifier.testTag("chat_sessions_button")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.History,
                        contentDescription = "会话列表"
                    )
                }

                ActiveModelPill(
                    label = modelLabel,
                    isLocal = isLocalActive,
                    isConfigured = isConfigured,
                    onClick = onOpenModels,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("active_model_pill")
                )

                IconButton(
                    onClick = onNewSession,
                    modifier = Modifier.testTag("new_chat_button")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.AddComment,
                        contentDescription = "新建对话"
                    )
                }

                if (messages.isNotEmpty()) {
                    IconButton(
                        onClick = onClearSession,
                        modifier = Modifier.testTag("clear_chat_button")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.DeleteOutline,
                            contentDescription = "清空对话",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        // Subtle status indicator strip (Loop + Workspace + Search mode)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            StatusChip(
                text = if (settings.enableChatReactLoop) "ReAct Loop" else "单轮模式",
                accent = settings.enableChatReactLoop
            )
            StatusChip(
                text = if (settings.workspaceTreeUri.isNotBlank()) "SAF 已挂载" else "未挂载工作区",
                accent = settings.workspaceTreeUri.isNotBlank(),
                onClick = onOpenWorkspace
            )
            StatusChip(
                text = if (settings.searchProviderMode.requiresKey) "搜索:Key" else "免Key搜索",
                accent = settings.toolsEnabled
            )
        }

        // Message List
        Box(modifier = Modifier.weight(1f)) {
            if (messages.isEmpty() && !liveGen.isGenerating) {
                EmptyChatWelcome(
                    isConfigured = isConfigured,
                    onQuickPrompt = { prompt ->
                        inputText = prompt
                        onSend(prompt)
                    },
                    onOpenModels = onOpenModels,
                    onOpenWorkspace = onOpenWorkspace
                )
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("chat_message_list"),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    items(messages, key = { it.id }) { msg ->
                        ChatMessageBubble(
                            message = msg,
                            showThinking = settings.showThinking,
                            showPerfStats = settings.showPerfStats
                        )
                    }

                    if (liveGen.isGenerating) {
                        item(key = "live_stream_item") {
                            LiveGeneratingBubble(liveGen = liveGen, showThinking = settings.showThinking)
                        }
                    }
                }
            }
        }

        // Input Composer
        Surface(
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 4.dp,
            modifier = Modifier
                .fillMaxWidth()
                .border(
                    width = 0.5.dp,
                    color = MaterialTheme.colorScheme.outlineVariant,
                    shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)
                )
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = inputText,
                    onValueChange = { inputText = it },
                    placeholder = {
                        Text(
                            text = if (isConfigured) "输入指令，支持自动调用搜索与工作区..." else "请先选择本地 GGUF 或云端模型...",
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    shape = RoundedCornerShape(22.dp),
                    maxLines = 5,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = MaterialTheme.colorScheme.primary,
                        unfocusedBorderColor = MaterialTheme.colorScheme.outline,
                        focusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainer
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("chat_input_field")
                )

                val buttonColor = if (liveGen.isGenerating) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.primary
                }
                Surface(
                    onClick = {
                        if (liveGen.isGenerating) {
                            onStop()
                        } else if (inputText.isNotBlank()) {
                            val toSend = inputText
                            inputText = ""
                            onSend(toSend)
                        }
                    },
                    shape = CircleShape,
                    color = buttonColor,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag(if (liveGen.isGenerating) "stop_button" else "send_button")
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = if (liveGen.isGenerating) Icons.Outlined.Stop else Icons.AutoMirrored.Filled.Send,
                            contentDescription = if (liveGen.isGenerating) "停止生成" else "发送",
                            tint = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.size(21.dp)
                        )
                    }
                }
            }
        }
    }

    if (showSessionDialog) {
        AlertDialog(
            onDismissRequest = { showSessionDialog = false },
            title = { Text("历史会话 (${sessions.size})") },
            text = {
                if (sessions.isEmpty()) {
                    Text("暂无历史对话，点击新建开始。", color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        sessions.take(12).forEach { s ->
                            val selected = s.id == currentSessionId
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(
                                        if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f)
                                        else MaterialTheme.colorScheme.surfaceContainer
                                    )
                                    .clickable {
                                        onSelectSession(s.id)
                                        showSessionDialog = false
                                    }
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = s.title,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                IconButton(
                                    onClick = { onDeleteSession(s.id) }
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.DeleteOutline,
                                        contentDescription = "删除会话",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    onNewSession()
                    showSessionDialog = false
                }) {
                    Text("新建对话")
                }
            },
            dismissButton = {
                TextButton(onClick = { showSessionDialog = false }) {
                    Text("关闭")
                }
            }
        )
    }
}

@Composable
private fun StatusChip(
    text: String,
    accent: Boolean,
    onClick: (() -> Unit)? = null
) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = if (accent) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
        else MaterialTheme.colorScheme.surfaceContainer,
        modifier = if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = if (accent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        )
    }
}

@Composable
private fun ChatMessageBubble(
    message: ChatMessageEntity,
    showThinking: Boolean,
    showPerfStats: Boolean
) {
    val isUser = message.role == "user"
    val traces = remember(message.toolTraceJson) { ToolTraceStep.listFromJson(message.toolTraceJson) }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = if (isUser) Alignment.End else Alignment.Start
    ) {
        if (!isUser) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.padding(start = 4.dp, bottom = 4.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(
                            if (message.isError) MaterialTheme.colorScheme.error
                            else MaterialTheme.colorScheme.primary
                        )
                )
                Text(
                    text = message.modelLabel.ifBlank { "CoreLoop" },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        Column(
            modifier = Modifier.widthIn(max = 330.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (!isUser && showThinking && message.thinking.isNotBlank()) {
                CollapsibleThinkingCard(thinkingText = message.thinking)
            }

            if (!isUser && traces.isNotEmpty()) {
                traces.forEach { trace ->
                    CollapsibleToolTraceCard(trace = trace)
                }
            }

            Surface(
                shape = RoundedCornerShape(
                    topStart = if (isUser) 18.dp else 6.dp,
                    topEnd = if (isUser) 6.dp else 18.dp,
                    bottomStart = 18.dp,
                    bottomEnd = 18.dp
                ),
                color = when {
                    isUser -> MaterialTheme.colorScheme.primaryContainer
                    message.isError -> MaterialTheme.colorScheme.errorContainer
                    else -> MaterialTheme.colorScheme.surfaceContainerHigh
                }
            ) {
                Text(
                    text = message.content,
                    style = MaterialTheme.typography.bodyLarge,
                    color = when {
                        isUser -> MaterialTheme.colorScheme.onPrimaryContainer
                        message.isError -> MaterialTheme.colorScheme.onErrorContainer
                        else -> MaterialTheme.colorScheme.onSurface
                    },
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                )
            }

            if (!isUser && showPerfStats && (message.tokensPerSecond > 0f || message.ttftMs > 0L)) {
                Text(
                    text = String.format(
                        Locale.US,
                        "%.1f tok/s · 首字 %dms · %d tokens",
                        message.tokensPerSecond,
                        message.ttftMs,
                        message.tokenCount
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 6.dp)
                )
            }
        }
    }
}

@Composable
private fun LiveGeneratingBubble(
    liveGen: LiveGenerationState,
    showThinking: Boolean
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            CircularProgressIndicator(
                strokeWidth = 2.dp,
                color = MaterialTheme.colorScheme.secondary,
                modifier = Modifier.size(14.dp)
            )
            Text(
                text = liveGen.statusBadge.ifBlank { "推理中..." },
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.secondary
            )
        }

        if (showThinking && liveGen.streamingThinking.isNotBlank()) {
            CollapsibleThinkingCard(thinkingText = liveGen.streamingThinking)
        }

        liveGen.liveTrace.forEach { trace ->
            CollapsibleToolTraceCard(trace = trace)
        }

        AnimatedVisibility(visible = liveGen.streamingText.isNotBlank()) {
            Surface(
                shape = RoundedCornerShape(topStart = 6.dp, topEnd = 18.dp, bottomStart = 18.dp, bottomEnd = 18.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh
            ) {
                Text(
                    text = liveGen.streamingText,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                )
            }
        }
    }
}

@Composable
private fun EmptyChatWelcome(
    isConfigured: Boolean,
    onQuickPrompt: (String) -> Unit,
    onOpenModels: () -> Unit,
    onOpenWorkspace: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .size(64.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(
                    Brush.linearGradient(
                        listOf(
                            MaterialTheme.colorScheme.primaryContainer,
                            MaterialTheme.colorScheme.secondaryContainer
                        )
                    )
                )
                .border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.5f), RoundedCornerShape(18.dp)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Outlined.Loop,
                contentDescription = "CoreLoop",
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(34.dp)
            )
        }
        Spacer(modifier = Modifier.height(16.dp))
        Text(
            text = "CoreLoop",
            style = MaterialTheme.typography.displaySmall,
            color = MaterialTheme.colorScheme.onSurface
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = "离线 GGUF 推理 · 三层工具适配 · SAF 外部工作区闭环",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(24.dp))

        if (!isConfigured) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, MaterialTheme.colorScheme.secondary.copy(alpha = 0.45f), RoundedCornerShape(16.dp))
                    .clickable(onClick = onOpenModels)
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Tune,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.secondary
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text("第一步：选择模型引擎", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "导入本地 gemma-4-E4B-it-Q4_0.gguf，或配置云端 API 密钥",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(10.dp))
        }

        Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            AssistChip(
                onClick = { onQuickPrompt("使用免Key联网搜索查一下 Gemma 4 E4B 的最新特性，整理成 5 条摘要。") },
                leadingIcon = { Icon(Icons.Outlined.Public, null, modifier = Modifier.size(16.dp)) },
                label = { Text("免 Key 联网检索并总结要点") },
                colors = AssistChipDefaults.assistChipColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                modifier = Modifier.fillMaxWidth()
            )
            AssistChip(
                onClick = { onQuickPrompt("列出工作区目录并读取 strategies/main.md，给出 3 条优化建议。") },
                leadingIcon = { Icon(Icons.Outlined.FolderOpen, null, modifier = Modifier.size(16.dp)) },
                label = { Text("读取 SAF 工作区策略并提出迭代建议") },
                colors = AssistChipDefaults.assistChipColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                modifier = Modifier.fillMaxWidth()
            )
            AssistChip(
                onClick = onOpenWorkspace,
                leadingIcon = { Icon(Icons.Outlined.Loop, null, modifier = Modifier.size(16.dp)) },
                label = { Text("去挂载专用 SAF 工作区（自动拦截危险目录）") },
                colors = AssistChipDefaults.assistChipColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}
