package com.example.ui.screens

import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.InsertDriveFile
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AddComment
import androidx.compose.material.icons.outlined.AllInclusive
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.attachments.AttachmentKind
import com.example.data.attachments.ChatAttachmentBadge
import com.example.data.attachments.PendingAttachment
import com.example.data.cloud.CloudModelCatalog
import com.example.data.local.ChatMessageEntity
import com.example.engine.ModelRuntimeState
import com.example.ui.PocketViewModel
import com.example.ui.appStrings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    viewModel: PocketViewModel,
    onOpenDrawer: () -> Unit,
    onOpenModels: () -> Unit,
    modifier: Modifier = Modifier
) {
    val s = appStrings()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val models by viewModel.models.collectAsStateWithLifecycle()
    val messages by viewModel.messages.collectAsStateWithLifecycle()
    val runtime by viewModel.runtimeState.collectAsStateWithLifecycle()
    val genState by viewModel.generatingState.collectAsStateWithLifecycle()
    val crashBanner by viewModel.crashBanner.collectAsStateWithLifecycle()
    val pendingAttachments by viewModel.pendingAttachments.collectAsStateWithLifecycle()
    val attachmentBusy by viewModel.attachmentBusy.collectAsStateWithLifecycle()

    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var input by remember { mutableStateOf("") }
    var showParamsSheet by remember { mutableStateOf(false) }
    var showAttachSheet by remember { mutableStateOf(false) }
    var autoScrollEnabled by remember { mutableStateOf(true) }

    val imagePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) viewModel.attachImage(uri)
    }
    val filePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) viewModel.attachFile(uri)
    }
    val mmprojPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        val model = models.firstOrNull { it.id == (runtime as? ModelRuntimeState.Ready)?.modelId }
        if (uri != null && model != null) {
            viewModel.attachMmproj(model, uri, reloadIfRunning = true)
        }
    }

    val readyState = runtime as? ModelRuntimeState.Ready
    val activeCloudSpec = remember(settings.activeCloudModelId) {
        if (settings.activeCloudModelId.isNotBlank()) CloudModelCatalog.findById(settings.activeCloudModelId) else null
    }
    val activeModel = models.firstOrNull { it.id == (readyState?.modelId ?: settings.activeModelId) }
    val isLocalReady = readyState != null && activeModel != null && readyState.modelId == activeModel.id
    val isReady = isLocalReady || activeCloudSpec != null
    val readyVision = activeCloudSpec == null && readyState?.supportsVision == true

    // Proper bottom-detection prevents long streaming items from locking viewport to the item's top edge.
    val isAtBottom by remember {
        derivedStateOf {
            val info = listState.layoutInfo
            if (info.totalItemsCount <= 1) return@derivedStateOf true
            val lastVisible = info.visibleItemsInfo.lastOrNull() ?: return@derivedStateOf true
            val nearEndIndex = lastVisible.index >= info.totalItemsCount - 2
            val bottomGap = (lastVisible.offset + lastVisible.size) - info.viewportEndOffset
            nearEndIndex && bottomGap <= 160
        }
    }

    LaunchedEffect(listState) {
        snapshotFlow { listState.isScrollInProgress to isAtBottom }
            .collect { (scrolling, atBottom) ->
                if (scrolling && !atBottom) {
                    autoScrollEnabled = false
                } else if (atBottom) {
                    autoScrollEnabled = true
                }
            }
    }

    LaunchedEffect(
        messages.size,
        genState.isGenerating,
        genState.streamingText.length / 32,
        genState.streamingThinking.length / 32,
        genState.toolStatus
    ) {
        if (!autoScrollEnabled) return@LaunchedEffect
        val anchorIndex = (listState.layoutInfo.totalItemsCount - 1).coerceAtLeast(0)
        if (anchorIndex > 0) {
            runCatching { listState.scrollToItem(anchorIndex) }
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .imePadding()
    ) {
        // Crisp White Top Bar (PocketPal style)
        Surface(
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 1.dp,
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
                    modifier = Modifier.testTag("chat_open_drawer")
                ) {
                    Icon(Icons.Outlined.Menu, contentDescription = s.openMenu)
                }

                // Active model selector pill
                Surface(
                    onClick = onOpenModels,
                    shape = RoundedCornerShape(999.dp),
                    color = if (isReady) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
                    else MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(
                        1.dp,
                        if (isReady) MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
                        else MaterialTheme.colorScheme.outline
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("chat_model_pill")
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(
                                    when {
                                        isReady -> MaterialTheme.colorScheme.primary
                                        runtime is ModelRuntimeState.Loading || runtime is ModelRuntimeState.Copying ->
                                            MaterialTheme.colorScheme.secondary
                                        else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                                    }
                                )
                        )
                        Icon(
                            if (activeCloudSpec != null) Icons.Outlined.Cloud else Icons.Outlined.Memory,
                            contentDescription = null,
                            tint = if (isReady) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = when {
                                activeCloudSpec != null -> "${activeCloudSpec.displayName} ${s.cloudSuffix}"
                                isLocalReady -> readyState!!.displayName
                                runtime is ModelRuntimeState.Loading -> {
                                    val pct = (runtime as ModelRuntimeState.Loading).percent
                                    if (pct >= 0) "${s.loading} $pct%…" else "${s.loading}…"
                                }
                                runtime is ModelRuntimeState.Copying -> s.importingCache
                                activeModel != null -> "${activeModel.displayName} ${s.notLoadedSuffix}"
                                else -> s.selectOrDownloadModel
                            },
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                IconButton(
                    onClick = { showParamsSheet = true },
                    modifier = Modifier.testTag("chat_params_button")
                ) {
                    Icon(Icons.Outlined.Tune, contentDescription = s.paramsTitle)
                }
                IconButton(
                    onClick = viewModel::newSession,
                    modifier = Modifier.testTag("chat_new_session")
                ) {
                    Icon(Icons.Outlined.AddComment, contentDescription = s.newChat)
                }
            }
        }

        // Crash warning banner if previous launch crashed
        if (!crashBanner.isNullOrBlank()) {
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(12.dp)
                ) {
                    Icon(Icons.Outlined.WarningAmber, contentDescription = null, tint = MaterialTheme.colorScheme.onErrorContainer)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = crashBanner.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = viewModel::dismissCrashBanner) {
                        Icon(Icons.Outlined.Close, contentDescription = "关闭", tint = MaterialTheme.colorScheme.onErrorContainer)
                    }
                }
            }
        }

        // Helpful inline banner if no model loaded yet
        if (!isReady) {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = when (val st = runtime) {
                                is ModelRuntimeState.Copying -> if (st.percent >= 0) "${s.copying} ${st.percent}% (${st.copiedMb}/${st.totalMb} MB)" else "${s.copying} ${st.copiedMb} MB"
                                is ModelRuntimeState.Loading -> if (st.percent >= 0) "${s.loadingPrefix}${st.displayName} ${st.percent}%…" else "${s.loadingPrefix}${st.displayName}…"
                                is ModelRuntimeState.Error -> "${s.failed}: ${st.message}"
                                else -> if (activeModel != null) s.modelNotLoadedBanner(activeModel.displayName)
                                else s.pickModelFirstBanner
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (runtime is ModelRuntimeState.Copying) {
                            val c = runtime as ModelRuntimeState.Copying
                            Spacer(Modifier.height(6.dp))
                            if (c.percent >= 0) LinearProgressIndicator(progress = { c.percent / 100f }, modifier = Modifier.fillMaxWidth())
                            else LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        } else if (runtime is ModelRuntimeState.Loading) {
                            val l = runtime as ModelRuntimeState.Loading
                            Spacer(Modifier.height(6.dp))
                            if (l.percent >= 0) LinearProgressIndicator(progress = { l.percent / 100f }, modifier = Modifier.fillMaxWidth())
                            else LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                    }
                    if (activeModel != null && runtime !is ModelRuntimeState.Copying && runtime !is ModelRuntimeState.Loading) {
                        TextButton(onClick = { viewModel.loadModel(activeModel) }) { Text(s.load) }
                    } else if (activeModel == null) {
                        TextButton(onClick = onOpenModels) { Text(s.goSelect) }
                    }
                }
            }
        }

        // Messages container with floating "scroll to bottom" pill
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxSize()
        ) {
            if (messages.isEmpty() && !genState.isGenerating) {
                item {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 80.dp)
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.primaryContainer,
                            modifier = Modifier.size(68.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    Icons.Outlined.AllInclusive,
                                    contentDescription = "CoreLoop",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(34.dp)
                                )
                            }
                        }
                        Text(s.chatReadyTitle, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        Text(
                            text = s.chatReadySubtitle,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            items(messages, key = { it.id }) { msg ->
                val isLastAssistant = msg.role == "assistant" && messages.lastOrNull()?.id == msg.id
                MessageBubble(
                    message = msg,
                    showThinking = settings.showThinking,
                    showStats = settings.showStats,
                    isLastAssistant = isLastAssistant,
                    onRegenerate = viewModel::regenerateLast,
                    onDelete = { viewModel.deleteMessage(msg.id) }
                )
            }

            if (genState.isGenerating) {
                item(key = "generating_indicator") {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)
                        ) {
                            if (genState.planStatusLine.isNotBlank()) {
                                Surface(
                                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f),
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        text = genState.planStatusLine,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                    )
                                }
                            }
                            if (genState.toolStatus.isNotBlank()) {
                                Surface(
                                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f),
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                    ) {
                                        Icon(Icons.Outlined.Public, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text(
                                            text = genState.toolStatus,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                            val allowThinkVisible = settings.showThinking && (activeModel?.enableThinking ?: settings.enableThinking)
                            if (allowThinkVisible && genState.streamingThinking.isNotBlank()) {
                                Surface(
                                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        text = "思考中：${genState.streamingThinking.takeLast(240)}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(8.dp)
                                    )
                                }
                            }
                            if (genState.streamingText.isNotBlank()) {
                                Text(
                                    text = genState.streamingText,
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                LinearProgressIndicator(modifier = Modifier.width(56.dp))
                                val idleNote = if (genState.idleSeconds >= 10) " · 空闲${genState.idleSeconds}s" else ""
                                val errNote = if (genState.watchErrorCount > 0) " · 报错${genState.watchErrorCount}" else ""
                                Text(
                                    text = when {
                                        genState.watchPhase.isNotBlank() && genState.tokensSoFar == 0 -> "${genState.watchPhase} · ${genState.elapsedSeconds}s$idleNote$errNote"
                                        genState.toolStatus.isNotBlank() && genState.tokensSoFar == 0 -> "${genState.toolStatus} · ${genState.elapsedSeconds}s$idleNote$errNote"
                                        genState.silentThinking -> "正在整理最终回答… ${genState.elapsedSeconds}s"
                                        genState.tokensSoFar > 0 -> {
                                            val action = genState.watchPhase.ifBlank { "正在生成回答" }
                                            "$action · ${String.format("%.1f", genState.decodeTps)} tok/s · ${genState.tokensSoFar} tok · ${genState.elapsedSeconds}s$idleNote$errNote"
                                        }
                                        else -> "正在理解指令… ${genState.elapsedSeconds}s"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (genState.watchErrorCount > 0 && genState.idleSeconds >= 15) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }
                }
            }

            // Tiny invisible bottom anchor ensures scrollToItem always lands at the true bottom of tall messages.
            item(key = "bottom_anchor") {
                Spacer(modifier = Modifier.height(1.dp))
            }
        }

            androidx.compose.animation.AnimatedVisibility(
                visible = !isAtBottom && (messages.isNotEmpty() || genState.isGenerating),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 16.dp, bottom = 12.dp)
            ) {
                SmallFloatingActionButton(
                    onClick = {
                        autoScrollEnabled = true
                        val anchor = (listState.layoutInfo.totalItemsCount - 1).coerceAtLeast(0)
                        scope.launch {
                            runCatching { listState.animateScrollToItem(anchor) }
                        }
                    },
                    containerColor = MaterialTheme.colorScheme.surface,
                    contentColor = MaterialTheme.colorScheme.primary,
                    shape = CircleShape,
                    modifier = Modifier.testTag("chat_scroll_to_bottom")
                ) {
                    Icon(Icons.Outlined.KeyboardArrowDown, contentDescription = "回到底部")
                }
            }
        }

        // Composer
        Surface(
            color = MaterialTheme.colorScheme.surface,
            shadowElevation = 4.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                val supportsThinkTop = activeModel?.let { it.supportsThinking || it.isGemma4 } == true ||
                    readyState?.supportsThinking == true
                val showAnyChip = settings.showWorkspaceChipInChat || supportsThinkTop || (isReady && activeModel != null)
                if (showAnyChip) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(start = 12.dp, end = 12.dp, top = 6.dp)
                    ) {
                        if (settings.showWorkspaceChipInChat) {
                            val wsBound = settings.workspaceTreeUri.isNotBlank()
                            FilterChip(
                                selected = settings.enableWorkspaceTools && wsBound,
                                onClick = { viewModel.toggleWorkspaceTools(!settings.enableWorkspaceTools) },
                                label = { Text(if (!wsBound) s.workspaceChipUnbound else if (settings.enableWorkspaceTools) s.workspaceChipBoundOn else s.workspaceChipBoundOff) },
                                leadingIcon = { Icon(Icons.Outlined.Folder, contentDescription = null, modifier = Modifier.size(16.dp)) },
                                modifier = Modifier.testTag("chat_workspace_tools_chip")
                            )
                        }
                        if (supportsThinkTop && activeModel != null) {
                            val thinkOn = activeModel.enableThinking ?: settings.enableThinking
                            FilterChip(
                                selected = thinkOn,
                                onClick = { viewModel.toggleModelThinking(activeModel, !thinkOn) },
                                label = { Text(if (thinkOn) s.thinkingOn else s.thinkingOff) },
                                leadingIcon = { Icon(Icons.Outlined.Psychology, contentDescription = null, modifier = Modifier.size(16.dp)) },
                                modifier = Modifier.testTag("chat_thinking_chip")
                            )
                        }
                        if (isReady && activeModel != null) {
                            FilterChip(
                                selected = readyVision,
                                onClick = { mmprojPicker.launch(arrayOf("*/*")) },
                                label = { Text(if (readyVision) s.visionAttached else s.importVision) },
                                leadingIcon = { Icon(Icons.Outlined.Visibility, contentDescription = null, modifier = Modifier.size(16.dp)) },
                                modifier = Modifier.testTag("chat_import_mmproj_chip")
                            )
                        }
                    }
                }

                // Pending Attachments Preview Strip
                if (attachmentBusy) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp))
                }
                if (pendingAttachments.isNotEmpty()) {
                    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                        ) {
                            pendingAttachments.forEach { att ->
                                PendingAttachmentChip(
                                    attachment = att,
                                    onRemove = { viewModel.removeAttachment(att.id) }
                                )
                            }
                        }
                        val imageAtts = pendingAttachments.filter { it.kind == AttachmentKind.IMAGE }
                        if (imageAtts.isNotEmpty()) {
                            val totalOcrChars = imageAtts.sumOf { it.extractedText.length }
                            val hintText = when {
                                totalOcrChars > 0 && readyVision -> "已内置离线识别文字 ${totalOcrChars} 字，并将在发送时同时传入原生视觉画面。"
                                totalOcrChars > 0 -> "已内置离线识别文字 ${totalOcrChars} 字，发送后模型可直接读取图片文字。"
                                readyVision -> "原生视觉组件已加载，发送后将直接分析图片画面。"
                                else -> "未检测到文字。如需识别非文字画面，可点击上方「导入视觉组件」挂载配套 mmproj 文件。"
                            }
                            Text(
                                hintText,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (totalOcrChars > 0 || readyVision) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 4.dp)
                            )
                        }
                    }
                }

                Row(
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 8.dp)
                ) {
                    IconButton(
                        onClick = { showAttachSheet = true },
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("chat_attach_button")
                    ) {
                        Icon(
                            Icons.Outlined.AttachFile,
                            contentDescription = "上传图片或文件",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                    OutlinedTextField(
                        value = input,
                        onValueChange = { input = it },
                        placeholder = { Text(s.inputPlaceholder) },
                        maxLines = 4,
                        shape = RoundedCornerShape(22.dp),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("chat_input")
                    )
                    val canSend = input.isNotBlank() || pendingAttachments.isNotEmpty()
                    if (genState.isGenerating) {
                        Surface(
                            onClick = viewModel::stopGeneration,
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.errorContainer,
                            modifier = Modifier.size(48.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(Icons.Outlined.Stop, contentDescription = s.stop, tint = MaterialTheme.colorScheme.onErrorContainer)
                            }
                        }
                    } else {
                        Surface(
                            onClick = {
                                if (canSend) {
                                    autoScrollEnabled = true
                                    viewModel.sendMessage(input)
                                    input = ""
                                }
                            },
                            shape = CircleShape,
                            color = if (canSend) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.surfaceContainerHigh,
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("chat_send")
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    Icons.AutoMirrored.Outlined.Send,
                                    contentDescription = s.send,
                                    tint = if (canSend) MaterialTheme.colorScheme.onPrimary
                                    else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showAttachSheet) {
        ModalBottomSheet(onDismissRequest = { showAttachSheet = false }) {
            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp)
            ) {
                Text(s.attachTitle, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text(
                    s.attachDesc,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                    Surface(
                        onClick = {
                            showAttachSheet = false
                            imagePicker.launch(arrayOf("image/*"))
                        },
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 76.dp)
                            .testTag("attach_pick_image")
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                            modifier = Modifier.padding(14.dp)
                        ) {
                            Icon(Icons.Outlined.Image, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(26.dp))
                            Spacer(Modifier.height(4.dp))
                            Text(s.pickImage, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onPrimaryContainer)
                        }
                    }
                    Surface(
                        onClick = {
                            showAttachSheet = false
                            filePicker.launch(arrayOf("*/*"))
                        },
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 76.dp)
                            .testTag("attach_pick_file")
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                            modifier = Modifier.padding(14.dp)
                        ) {
                            Icon(Icons.AutoMirrored.Outlined.InsertDriveFile, contentDescription = null, tint = MaterialTheme.colorScheme.secondary, modifier = Modifier.size(26.dp))
                            Spacer(Modifier.height(4.dp))
                            Text(s.pickFile, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSecondaryContainer)
                        }
                    }
                }
            }
        }
    }

    if (showParamsSheet) {
        ModalBottomSheet(onDismissRequest = { showParamsSheet = false }) {
            var sysDraft by remember(settings.systemPrompt) { mutableStateOf(settings.systemPrompt) }
            val supportsThink = activeModel?.let { it.supportsThinking || it.isGemma4 } == true ||
                readyState?.supportsThinking == true
            Column(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp)
            ) {
                Text(s.paramsTitle, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text(
                    s.defaultParamsNote,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (supportsThink && activeModel != null) {
                    val thinkOn = activeModel.enableThinking ?: settings.enableThinking
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.weight(1f)) {
                            Text(s.thinkingProcess, style = MaterialTheme.typography.bodyMedium)
                            Text(s.defaultThinkingSwitch, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(
                            checked = thinkOn,
                            onCheckedChange = { viewModel.toggleModelThinking(activeModel, it) }
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.weight(1f)) {
                        Text(s.webToolsTitle, style = MaterialTheme.typography.bodyMedium)
                        Text(s.webToolsSubtitle, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(
                        checked = settings.enableWebTools,
                        onCheckedChange = { viewModel.toggleWebTools(it) }
                    )
                }
                SliderRow(s.maxTokensLabel, "${settings.maxTokens}", settings.maxTokens.toFloat(), 64f..60_000f) {
                    viewModel.updateSettings { st -> st.copy(maxTokens = ((it / 64f).roundToInt() * 64).coerceIn(64, 60_000)) }
                }
                SliderRow(s.historyTurnsLabel, "${settings.historyTurns}", settings.historyTurns.toFloat(), 2f..14f) {
                    viewModel.updateSettings { st -> st.copy(historyTurns = it.roundToInt()) }
                }
                SliderRow("Temperature", String.format("%.2f", settings.temperature), settings.temperature, 0f..1.5f) {
                    viewModel.updateSettings { st -> st.copy(temperature = it) }
                }
                SliderRow("Top-P", String.format("%.2f", settings.topP), settings.topP, 0.1f..1f) {
                    viewModel.updateSettings { st -> st.copy(topP = it) }
                }
                SliderRow("Top-K", "${settings.topK}", settings.topK.toFloat(), 1f..100f) {
                    viewModel.updateSettings { st -> st.copy(topK = it.roundToInt()) }
                }
                OutlinedTextField(
                    value = sysDraft,
                    onValueChange = { sysDraft = it },
                    label = { Text(s.systemPromptLabel) },
                    minLines = 2,
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth()
                )
                Button(
                    onClick = {
                        viewModel.updateSettings { it.copy(systemPrompt = sysDraft.trim()) }
                        showParamsSheet = false
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                ) { Text(s.saveAndClose) }
            }
        }
    }
}

@Composable
private fun MessageBubble(
    message: ChatMessageEntity,
    showThinking: Boolean,
    showStats: Boolean,
    isLastAssistant: Boolean,
    onRegenerate: () -> Unit,
    onDelete: () -> Unit
) {
    val s = appStrings()
    val isUser = message.role == "user"
    val clipboard = LocalClipboardManager.current
    var expandThink by remember { mutableStateOf(false) }

    Column(
        horizontalAlignment = if (isUser) Alignment.End else Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        if (!isUser && showThinking && message.thinking.isNotBlank()) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f),
                modifier = Modifier.widthIn(max = 560.dp)
            ) {
                Column {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clickable { expandThink = !expandThink }
                            .padding(horizontal = 12.dp)
                    ) {
                        Icon(Icons.Outlined.Psychology, contentDescription = null, tint = MaterialTheme.colorScheme.secondary, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(s.thinkingProcess, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSecondaryContainer, modifier = Modifier.weight(1f))
                        Icon(if (expandThink) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, contentDescription = null)
                    }
                    AnimatedVisibility(visible = expandThink) {
                        Text(
                            message.thinking,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp)
                        )
                    }
                }
            }
        }

        val badges = remember(message.attachmentsJson) { ChatAttachmentBadge.decodeList(message.attachmentsJson) }
        if (badges.isNotEmpty()) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .widthIn(max = 560.dp)
                    .horizontalScroll(rememberScrollState())
            ) {
                badges.forEach { b ->
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.25f))
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp)
                        ) {
                            Icon(
                                if (b.kind == "image") Icons.Outlined.Image else Icons.AutoMirrored.Outlined.InsertDriveFile,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = b.name,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }

        Surface(
            shape = RoundedCornerShape(
                topStart = 18.dp,
                topEnd = 18.dp,
                bottomStart = if (isUser) 18.dp else 4.dp,
                bottomEnd = if (isUser) 4.dp else 18.dp
            ),
            color = when {
                message.isError -> MaterialTheme.colorScheme.errorContainer
                isUser -> MaterialTheme.colorScheme.primary
                else -> MaterialTheme.colorScheme.surface
            },
            border = if (!isUser && !message.isError) BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant) else null,
            shadowElevation = if (!isUser && !message.isError) 0.5.dp else 0.dp,
            modifier = Modifier.widthIn(max = 560.dp)
        ) {
            Text(
                text = message.content,
                style = MaterialTheme.typography.bodyMedium,
                color = when {
                    message.isError -> MaterialTheme.colorScheme.onErrorContainer
                    isUser -> MaterialTheme.colorScheme.onPrimary
                    else -> MaterialTheme.colorScheme.onSurface
                },
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
            )
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            if (!isUser && showStats && !message.isError && message.tokensPerSecond > 0f) {
                val totalTok = if (message.totalTokens > 0) message.totalTokens else message.tokensGenerated
                Text(
                    text = "${String.format("%.1f", message.tokensPerSecond)} tok/s · ${message.tokensGenerated} tok · ${s.totalTokensLabel(totalTok)}",
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(end = 6.dp)
                )
            }
            IconButton(
                onClick = { clipboard.setText(AnnotatedString(message.content)) },
                modifier = Modifier.size(48.dp)
            ) {
                Icon(Icons.Outlined.ContentCopy, contentDescription = s.copy, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(16.dp))
            }
            if (isLastAssistant) {
                IconButton(onClick = onRegenerate, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Outlined.Refresh, contentDescription = s.regenerate, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(16.dp))
                }
            }
            IconButton(onClick = onDelete, modifier = Modifier.size(48.dp)) {
                Icon(Icons.Outlined.DeleteOutline, contentDescription = s.delete, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(16.dp))
            }
        }
    }
}

@Composable
private fun SliderRow(
    title: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(valueText, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        }
        Slider(value = value.coerceIn(range.start, range.endInclusive), onValueChange = onChange, valueRange = range)
    }
}

@Composable
private fun PendingAttachmentChip(
    attachment: PendingAttachment,
    onRemove: () -> Unit
) {
    val thumb by produceState<ImageBitmap?>(initialValue = null, key1 = attachment.localCachePath) {
        value = if (attachment.kind == AttachmentKind.IMAGE && attachment.localCachePath.isNotBlank()) {
            withContext(Dispatchers.IO) {
                runCatching {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(attachment.localCachePath, bounds)
                    var sample = 1
                    while (bounds.outWidth / sample > 160 || bounds.outHeight / sample > 160) {
                        sample *= 2
                    }
                    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                    val bmp = BitmapFactory.decodeFile(attachment.localCachePath, opts)
                    bmp?.asImageBitmap()
                }.getOrNull()
            }
        } else null
    }
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(start = 6.dp, end = 2.dp, top = 2.dp, bottom = 2.dp)
        ) {
            val localThumb = thumb
            if (localThumb != null) {
                Image(
                    bitmap = localThumb,
                    contentDescription = attachment.displayName,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(8.dp))
                )
            } else {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(MaterialTheme.colorScheme.primaryContainer)
                ) {
                    Icon(
                        if (attachment.kind == AttachmentKind.IMAGE) Icons.Outlined.Image
                        else Icons.AutoMirrored.Outlined.InsertDriveFile,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            Column(modifier = Modifier.widthIn(max = 140.dp)) {
                Text(
                    text = attachment.displayName,
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = attachment.extractionNote.ifBlank { formatSize(attachment.sizeBytes) },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(onClick = onRemove) {
                Icon(Icons.Outlined.Close, contentDescription = "移除附件", modifier = Modifier.size(16.dp))
            }
        }
    }
}
