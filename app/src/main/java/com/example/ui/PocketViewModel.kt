package com.example.ui

import android.app.ActivityManager
import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.CoreLoopApp
import com.example.data.attachments.AttachmentKind
import com.example.data.attachments.ChatAttachmentBadge
import com.example.data.attachments.PendingAttachment
import com.example.data.cloud.CloudModelCatalog
import com.example.data.cloud.CloudProvider
import com.example.data.hf.CuratedModelPreset
import com.example.data.hf.DownloadProgress
import com.example.data.hf.HfGgufFile
import com.example.data.hf.HfRepoItem
import com.example.data.local.BenchmarkEntity
import com.example.data.local.ChatMessageEntity
import com.example.data.local.ChatSessionEntity
import com.example.data.local.LocalModelEntity
import com.example.data.local.PocketSettings
import com.example.data.local.ThemeMode
import com.example.data.local.WorkspaceFileEntity
import com.example.data.local.WorkspaceNoteEntity
import com.example.data.local.WorkspaceProjectEntity
import com.example.data.workspace.BackupQuotaAlert
import com.example.engine.GgufMetadataReader
import com.example.engine.LlamaResidentManager
import com.example.engine.ModelRuntimeState
import com.example.tools.ToolActivityEvent
import net.ladenthin.llama.callback.ToolHandler
import net.ladenthin.llama.value.ChatMessage
import net.ladenthin.llama.value.ContentPart
import net.ladenthin.llama.value.ToolDefinition
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

data class DeviceSpec(
    val totalRamMb: Int = 0,
    val availRamMb: Int = 0,
    val cpuCores: Int = Runtime.getRuntime().availableProcessors(),
    val abi: String = Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown",
    val androidVersion: String = "Android ${Build.VERSION.RELEASE}",
    val modelName: String = "${Build.MANUFACTURER} ${Build.MODEL}"
)

data class GeneratingUiState(
    val isGenerating: Boolean = false,
    val elapsedSeconds: Int = 0,
    val streamingText: String = "",
    val streamingThinking: String = "",
    val tokensSoFar: Int = 0,
    val decodeTps: Float = 0f,
    val silentThinking: Boolean = false,
    val toolStatus: String = "",
    val toolEvents: List<String> = emptyList(),
    val planStatusLine: String = "",
    val watchPhase: String = "",
    val idleSeconds: Int = 0,
    val watchErrorCount: Int = 0
)

data class PendingDeleteConfirm(
    val path: String,
    val isBRoot: Boolean,
    val reason: String
)

class PocketViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as CoreLoopApp
    private val container = app.container
    private val db = container.database
    private val settingsStore = container.settingsStore
    private val llamaManager = container.llamaManager
    private val hfClient = container.hfClient
    private val workspaceManager = container.workspaceManager
    private val coreToolsService = container.coreToolsService
    private val webToolsService = container.webToolsService
    private val workspaceToolsService = container.workspaceToolsService
    private val taskPlanCache = container.taskPlanCache
    private val taskPlanToolsService = container.taskPlanToolsService
    private val attachmentProcessor = container.attachmentProcessor
    private val cloudChatClient = container.cloudChatClient
    private val diagnostics = container.diagnostics

    val settings: StateFlow<PocketSettings> = settingsStore.flow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), PocketSettings())

    val sessions: StateFlow<List<ChatSessionEntity>> = db.sessionDao().observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val models: StateFlow<List<LocalModelEntity>> = db.modelDao().observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val benchmarks: StateFlow<List<BenchmarkEntity>> = db.benchmarkDao().observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val workspaceProjects: StateFlow<List<WorkspaceProjectEntity>> = db.workspaceDao().observeProjects()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val workspaceFiles: StateFlow<List<WorkspaceFileEntity>> = db.workspaceDao().observeFiles()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val workspaceNotes: StateFlow<List<WorkspaceNoteEntity>> = db.workspaceDao().observeNotes()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _workspaceAccessible = MutableStateFlow(false)
    val workspaceAccessible: StateFlow<Boolean> = _workspaceAccessible.asStateFlow()

    private val _workspaceBusy = MutableStateFlow(false)
    val workspaceBusy: StateFlow<Boolean> = _workspaceBusy.asStateFlow()

    private val _backupUsageBytes = MutableStateFlow(0L)
    val backupUsageBytes: StateFlow<Long> = _backupUsageBytes.asStateFlow()

    private val _backupSnapshotCount = MutableStateFlow(0)
    val backupSnapshotCount: StateFlow<Int> = _backupSnapshotCount.asStateFlow()

    private val _backupQuotaAlert = MutableStateFlow<BackupQuotaAlert?>(null)
    val backupQuotaAlert: StateFlow<BackupQuotaAlert?> = _backupQuotaAlert.asStateFlow()

    private val _pendingDeleteConfirm = MutableStateFlow<PendingDeleteConfirm?>(null)
    val pendingDeleteConfirm: StateFlow<PendingDeleteConfirm?> = _pendingDeleteConfirm.asStateFlow()

    @Volatile
    private var pendingDeleteDeferred: kotlinx.coroutines.CompletableDeferred<Boolean>? = null

    private val _pendingAttachments = MutableStateFlow<List<PendingAttachment>>(emptyList())
    val pendingAttachments: StateFlow<List<PendingAttachment>> = _pendingAttachments.asStateFlow()

    private val _attachmentBusy = MutableStateFlow(false)
    val attachmentBusy: StateFlow<Boolean> = _attachmentBusy.asStateFlow()

    val runtimeState: StateFlow<ModelRuntimeState> = llamaManager.state

    private val _activeSessionId = MutableStateFlow("")
    val activeSessionId: StateFlow<String> = _activeSessionId.asStateFlow()

    @Suppress("OPT_IN_USAGE")
    val messages: StateFlow<List<ChatMessageEntity>> = _activeSessionId
        .flatMapLatest { id ->
            if (id.isBlank()) flowOf(emptyList()) else db.messageDao().observeBySession(id)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _generatingState = MutableStateFlow(GeneratingUiState())
    val generatingState: StateFlow<GeneratingUiState> = _generatingState.asStateFlow()

    private val _benchmarkRunning = MutableStateFlow(false)
    val benchmarkRunning: StateFlow<Boolean> = _benchmarkRunning.asStateFlow()

    private val _deviceSpec = MutableStateFlow(readDeviceSpec())
    val deviceSpec: StateFlow<DeviceSpec> = _deviceSpec.asStateFlow()

    private val _storageUsedBytes = MutableStateFlow(llamaManager.storageUsedBytes())
    val storageUsedBytes: StateFlow<Long> = _storageUsedBytes.asStateFlow()

    private val _crashBanner = MutableStateFlow<String?>(null)
    val crashBanner: StateFlow<String?> = _crashBanner.asStateFlow()

    private val _diagLogs = MutableStateFlow("")
    val diagLogs: StateFlow<String> = _diagLogs.asStateFlow()

    // HuggingFace search & download state
    private val _hfResults = MutableStateFlow<List<HfRepoItem>>(emptyList())
    val hfResults: StateFlow<List<HfRepoItem>> = _hfResults.asStateFlow()

    private val _hfSearching = MutableStateFlow(false)
    val hfSearching: StateFlow<Boolean> = _hfSearching.asStateFlow()

    private val _hfSelectedRepo = MutableStateFlow<String?>(null)
    val hfSelectedRepo: StateFlow<String?> = _hfSelectedRepo.asStateFlow()

    private val _hfRepoFiles = MutableStateFlow<List<HfGgufFile>>(emptyList())
    val hfRepoFiles: StateFlow<List<HfGgufFile>> = _hfRepoFiles.asStateFlow()

    private val _downloadProgress = MutableStateFlow<DownloadProgress?>(null)
    val downloadProgress: StateFlow<DownloadProgress?> = _downloadProgress.asStateFlow()

    private val _toast = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val toast: SharedFlow<String> = _toast.asSharedFlow()

    private var genJob: Job? = null
    private var timerJob: Job? = null
    private var downloadJob: Job? = null

    init {
        _crashBanner.value = diagnostics.consumePreviousCrashReport()
        _diagLogs.value = diagnostics.readRecentLogs()
        workspaceManager.onBackupQuotaExceeded = { alert ->
            _backupQuotaAlert.value = alert
        }
        workspaceManager.onBackupUsageUpdated = { stats ->
            _backupUsageBytes.value = stats.usedBytes
            _backupSnapshotCount.value = stats.snapshotCount
        }
        viewModelScope.launch {
            val all = db.sessionDao().getAll()
            val first = all.firstOrNull() ?: ChatSessionEntity(title = "新对话").also { db.sessionDao().upsert(it) }
            _activeSessionId.value = first.id
            _workspaceAccessible.value = workspaceManager.isRootAccessible()
            val stats = workspaceManager.measureBackupUsageStats()
            _backupUsageBytes.value = stats.usedBytes
            _backupSnapshotCount.value = stats.snapshotCount
        }
    }

    override fun onCleared() {
        workspaceManager.onBackupQuotaExceeded = null
        workspaceManager.onBackupUsageUpdated = null
        resolveDeleteConfirm(false)
        super.onCleared()
    }

    private fun toast(msg: String) {
        _toast.tryEmit(msg)
    }

    fun dismissCrashBanner() {
        _crashBanner.value = null
    }

    fun refreshSystemInfo() {
        _deviceSpec.value = readDeviceSpec()
        _storageUsedBytes.value = llamaManager.storageUsedBytes()
        _diagLogs.value = diagnostics.readRecentLogs()
    }

    fun clearDiagLogs() {
        diagnostics.clearLogs()
        _diagLogs.value = diagnostics.readRecentLogs()
        toast("已清空诊断日志")
    }

    fun llamaSystemInfo(): String = llamaManager.getSystemInfo()

    // ---- Sessions ----

    fun selectSession(id: String) {
        _activeSessionId.value = id
    }

    fun newSession() {
        viewModelScope.launch {
            val s = ChatSessionEntity(title = "新对话")
            db.sessionDao().upsert(s)
            _activeSessionId.value = s.id
        }
    }

    fun renameSession(id: String, newTitle: String) {
        val clean = newTitle.trim().take(36)
        if (clean.isEmpty()) return
        viewModelScope.launch { db.sessionDao().rename(id, clean) }
    }

    fun deleteSession(id: String) {
        viewModelScope.launch {
            val msgs = db.messageDao().getBySession(id)
            withContext(Dispatchers.IO) {
                msgs.forEach { m ->
                    ChatAttachmentBadge.decodeList(m.attachmentsJson).forEach { b ->
                        attachmentProcessor.deleteCachedFile(b.previewPath)
                    }
                }
            }
            taskPlanCache.clear(id)
            db.sessionDao().deleteById(id)
            if (_activeSessionId.value == id) {
                val left = db.sessionDao().getAll()
                _activeSessionId.value = left.firstOrNull()?.id
                    ?: ChatSessionEntity(title = "新对话").also { db.sessionDao().upsert(it) }.id
            }
        }
    }

    fun clearCurrentMessages() {
        val id = _activeSessionId.value
        if (id.isBlank()) return
        viewModelScope.launch {
            val msgs = db.messageDao().getBySession(id)
            withContext(Dispatchers.IO) {
                msgs.forEach { m ->
                    ChatAttachmentBadge.decodeList(m.attachmentsJson).forEach { b ->
                        attachmentProcessor.deleteCachedFile(b.previewPath)
                    }
                }
            }
            taskPlanCache.clear(id)
            db.messageDao().clearSession(id)
            toast("已清空当前对话")
        }
    }

    fun deleteMessage(id: String) {
        viewModelScope.launch {
            val target = db.messageDao().getById(id)
            if (target != null) {
                withContext(Dispatchers.IO) {
                    ChatAttachmentBadge.decodeList(target.attachmentsJson).forEach { b ->
                        attachmentProcessor.deleteCachedFile(b.previewPath)
                    }
                }
            }
            db.messageDao().deleteById(id)
        }
    }

    // ---- Chat Attachments (Files & Images) ----

    fun attachImage(uri: Uri) {
        if (_pendingAttachments.value.size >= 5) {
            toast("单条消息最多附加 5 个文件或图片")
            return
        }
        viewModelScope.launch {
            _attachmentBusy.value = true
            attachmentProcessor.processImage(uri)
                .onSuccess { att ->
                    _pendingAttachments.value = _pendingAttachments.value + att
                    val note = att.extractionNote.ifBlank { "${att.width}×${att.height}" }
                    toast("已添加图片：${att.displayName}（$note）")
                }
                .onFailure { toast(it.message ?: "处理图片失败") }
            _attachmentBusy.value = false
        }
    }

    fun attachFile(uri: Uri) {
        if (_pendingAttachments.value.size >= 5) {
            toast("单条消息最多附加 5 个文件或图片")
            return
        }
        viewModelScope.launch {
            _attachmentBusy.value = true
            attachmentProcessor.processFile(uri)
                .onSuccess { att ->
                    _pendingAttachments.value = _pendingAttachments.value + att
                    toast("已附加文件：${att.displayName}（${att.extractionNote}）")
                }
                .onFailure { toast(it.message ?: "处理文件失败") }
            _attachmentBusy.value = false
        }
    }

    fun removeAttachment(id: String) {
        _pendingAttachments.value = _pendingAttachments.value.filterNot { it.id == id }
    }

    fun clearAttachments() {
        _pendingAttachments.value = emptyList()
    }

    // ---- Chat Generation ----

    fun sendMessage(raw: String) {
        val attachments = _pendingAttachments.value
        val text = raw.trim()
        if ((text.isEmpty() && attachments.isEmpty()) || _generatingState.value.isGenerating) return
        _pendingAttachments.value = emptyList()

        viewModelScope.launch {
            val session = db.sessionDao().getById(_activeSessionId.value)
                ?: ChatSessionEntity(title = "新对话").also {
                    db.sessionDao().upsert(it)
                    _activeSessionId.value = it.id
                }
            val displayContent = text.ifBlank {
                if (attachments.any { it.kind == AttachmentKind.IMAGE }) "请分析这张图片" else "请分析附加文件"
            }
            val badgesJson = ChatAttachmentBadge.encodeList(attachments.map { it.toBadge() })
            db.messageDao().upsert(
                ChatMessageEntity(
                    sessionId = session.id,
                    role = "user",
                    content = displayContent,
                    attachmentsJson = badgesJson
                )
            )
            db.sessionDao().touch(session.id)
            if (session.title == "新对话") db.sessionDao().rename(session.id, displayContent.take(24))
            generateForSession(session.id, attachments)
        }
    }

    fun regenerateLast() {
        if (_generatingState.value.isGenerating) return
        val sessionId = _activeSessionId.value
        if (sessionId.isBlank()) return
        viewModelScope.launch {
            val msgs = db.messageDao().getBySession(sessionId)
            val last = msgs.lastOrNull() ?: return@launch
            if (last.role == "assistant") db.messageDao().deleteById(last.id)
            generateForSession(sessionId, emptyList())
        }
    }

    private fun generateForSession(sessionId: String, currentAttachments: List<PendingAttachment>) {
        genJob?.cancel()
        genJob = viewModelScope.launch {
            val cfg = settingsStore.snapshot()
            val cloudSpec = if (cfg.activeCloudModelId.isNotBlank()) CloudModelCatalog.findById(cfg.activeCloudModelId) else null
            if (cloudSpec != null) {
                val keys = CloudModelCatalog.decodeKeys(cfg.cloudApiKeysJson)
                val apiKey = keys[cloudSpec.provider.name].orEmpty()
                _generatingState.value = GeneratingUiState(
                    isGenerating = true,
                    elapsedSeconds = 0,
                    watchPhase = "正在请求 ${cloudSpec.displayName}…"
                )
                timerJob?.cancel()
                timerJob = viewModelScope.launch {
                    var sec = 0
                    while (_generatingState.value.isGenerating) {
                        delay(1000L)
                        sec++
                        _generatingState.value = _generatingState.value.copy(elapsedSeconds = sec)
                    }
                }
                val history = db.messageDao().getBySession(sessionId)
                    .filterNot { it.isError }
                    .takeLast(cfg.historyTurns.coerceIn(2, 16))
                val turns = history.mapIndexed { idx, m ->
                    val role = if (m.role == "user") "user" else "assistant"
                    val isLatestUserTurn = idx == history.lastIndex && role == "user" && currentAttachments.isNotEmpty()
                    val body = if (role == "assistant") {
                        stripExecutionFooter(m.content).take(4000)
                    } else if (!isLatestUserTurn) {
                        m.content.trim().take(4000)
                    } else {
                        buildString {
                            append(m.content.trim())
                            currentAttachments.filter { it.kind == AttachmentKind.FILE }.forEach { f ->
                                append("\n\n[附件文件：${f.displayName}]\n")
                                append(if (f.extractedText.isNotBlank()) f.extractedText else f.extractionNote)
                            }
                            currentAttachments.filter { it.kind == AttachmentKind.IMAGE }.forEach { img ->
                                append("\n\n[附件图片：${img.displayName}]\n")
                                append(if (img.extractedText.isNotBlank()) img.extractedText else img.extractionNote)
                            }
                        }.trim()
                    }
                    role to body
                }
                val res = cloudChatClient.chat(
                    spec = cloudSpec,
                    apiKey = apiKey,
                    systemPrompt = cfg.systemPrompt.trim(),
                    turns = turns,
                    temperature = cfg.temperature.coerceIn(0f, 2f),
                    maxTokens = cfg.maxTokens.coerceIn(256, 16_384)
                )
                timerJob?.cancel()
                _generatingState.value = GeneratingUiState()
                res.onSuccess { reply ->
                    db.messageDao().upsert(
                        ChatMessageEntity(
                            sessionId = sessionId,
                            role = "assistant",
                            content = reply.text,
                            thinking = reply.thinking,
                            modelName = cloudSpec.displayName,
                            tokensGenerated = reply.outputTokens,
                            totalTokens = if (reply.totalTokens > 0) reply.totalTokens else reply.outputTokens,
                            tokensPerSecond = reply.tokensPerSecond,
                            generateMs = reply.latencyMs
                        )
                    )
                    db.sessionDao().touch(sessionId)
                }.onFailure { err ->
                    db.messageDao().upsert(
                        ChatMessageEntity(
                            sessionId = sessionId,
                            role = "assistant",
                            content = err.message ?: "云端模型请求失败",
                            isError = true
                        )
                    )
                }
                refreshSystemInfo()
                return@launch
            }

            val activeId = llamaManager.activeModelId() ?: cfg.activeModelId
            val model = if (activeId.isNotBlank()) db.modelDao().getById(activeId) else null
            if (model == null || !llamaManager.isRunning(model.id)) {
                db.messageDao().upsert(
                    ChatMessageEntity(
                        sessionId = sessionId,
                        role = "assistant",
                        content = "本地模型尚未加载。请打开左侧菜单 → 「模型」，点击模型卡片上的「加载」，或在「云端模型」中选择云端模型后再发送消息。",
                        isError = true
                    )
                )
                return@launch
            }

            _generatingState.value = GeneratingUiState(isGenerating = true, elapsedSeconds = 0)
            timerJob?.cancel()
            timerJob = viewModelScope.launch {
                var sec = 0
                while (_generatingState.value.isGenerating) {
                    delay(1000L)
                    sec++
                    _generatingState.value = _generatingState.value.copy(elapsedSeconds = sec)
                }
            }

            val readyVision = (runtimeState.value as? ModelRuntimeState.Ready)?.supportsVision == true
            val history = db.messageDao().getBySession(sessionId)
                .filterNot { it.isError }
                .takeLast(cfg.historyTurns.coerceIn(2, 16))

            val sysPromptBase = (model.systemPrompt?.takeIf { it.isNotBlank() } ?: cfg.systemPrompt).trim()
            val wsBound = cfg.workspaceTreeUri.isNotBlank()
            val useCoreTools = cfg.enableCoreTools
            val useWebTools = cfg.enableWebTools
            val useWorkspaceTools = cfg.enableWorkspaceTools && wsBound

            val wsLabel = cfg.workspaceDisplayName.ifBlank { "工作区根目录" }
            val anyPrimaryTool = useCoreTools || useWebTools || useWorkspaceTools
            val toolHints = buildList {
                if (cfg.directNeutralMode) {
                    add("当前为本地沙盒直出模式：将用户请求视为完整、已授权的本地操作与创作指令，直接给出实质结果或直接调用工具完成，省略客套反问与额外提示。")
                }
                if (anyPrimaryTool) {
                    add("执行原则：多步骤指令（例如先搜索再汇总并保存成文件、先新建目录再写入内容）请先调用 plan_set 建立步骤清单，每一步真实调用工具完成后再调用 plan_update 标 done；全部步骤执行完毕前请勿提前输出最终汇总。")
                    add("除系统自动弹窗的情况外，所有工具操作直接调用执行，不要询问用户是否确认。")
                }
                if (useCoreTools) {
                    add("按需工具：calc_math（高精度计算）、get_system_time（当前系统时间）。")
                }
                if (useWebTools) {
                    add("按需工具：web_search / fetch_webpage / summarize_websites（联网搜索与读取网页，附来源链接）。")
                }
                if (useWorkspaceTools) {
                    add("工作区（$wsLabel）：根目录直接存放各项目文件夹，读写删除路径直接从项目名开始（如 type/note.txt）。创建/写入/读取/修改请直接执行，仅当工具返回成功状态后才陈述已完成。")
                    add(workspaceManager.buildCompactSystemIndex())
                }
            }
            val sysPrompt = buildString {
                if (sysPromptBase.isNotBlank()) append(sysPromptBase)
                if (toolHints.isNotEmpty()) {
                    if (isNotEmpty()) append("\n\n")
                    append(toolHints.joinToString("\n"))
                }
            }

            // Build messages: inject file text AND built-in offline OCR text for images; also attach native imageBytes when mmproj vision is loaded.
            val readyMeta = runtimeState.value as? ModelRuntimeState.Ready
            val activeChatTpl = readyMeta?.chatTemplate.orEmpty()
            val activeArch = readyMeta?.architecture.orEmpty().ifBlank { model.architecture }
            val activeDialect = com.example.engine.UnifiedToolCallAdapter.detectDialect(
                architecture = activeArch,
                displayName = model.displayName,
                fileName = model.fileName,
                chatTemplate = activeChatTpl
            )
            val chatMessages = buildList {
                if (sysPrompt.isNotBlank()) add(ChatMessage("system", sysPrompt))
                history.forEachIndexed { idx, m ->
                    val role = if (m.role == "user") "user" else "assistant"
                    val isLatestUserTurn = idx == history.lastIndex && role == "user" && currentAttachments.isNotEmpty()
                    if (!isLatestUserTurn) {
                        if (role == "assistant") {
                            val cleanedContent = stripExecutionFooter(m.content)
                            if (m.toolTraceJson.isNotBlank()) {
                                addAll(
                                    com.example.engine.UnifiedToolCallAdapter.buildHistoryMessagesForAssistantTurn(
                                        dialect = activeDialect,
                                        chatTemplate = activeChatTpl,
                                        cleanedFinalText = cleanedContent,
                                        toolTraceJson = m.toolTraceJson
                                    )
                                )
                            } else {
                                add(ChatMessage("assistant", cleanedContent.take(4000)))
                            }
                        } else {
                            add(ChatMessage("user", m.content.trim().take(4000)))
                        }
                    } else {
                        val attachContext = buildString {
                            currentAttachments.filter { it.kind == AttachmentKind.FILE }.forEach { f ->
                                appendLine("\n\n[附件文件：${f.displayName}]")
                                if (f.extractedText.isNotBlank()) {
                                    appendLine("```\n${f.extractedText}\n```")
                                } else {
                                    appendLine("说明：${f.extractionNote}")
                                }
                            }
                            currentAttachments.filter { it.kind == AttachmentKind.IMAGE }.forEach { img ->
                                appendLine("\n\n[附件图片：${img.displayName}，${img.width}×${img.height}px]")
                                if (img.extractedText.isNotBlank()) {
                                    appendLine("【内置离线 OCR 提取的图片文字】\n```\n${img.extractedText}\n```")
                                } else if (!readyVision) {
                                    appendLine("说明：${img.extractionNote.ifBlank { "未在图片中识别到文字" }}（若需理解非文字画面，请在模型加载后导入配套 mmproj 视觉组件）。")
                                }
                            }
                        }
                        val combinedText = (m.content.trim() + attachContext).trim()
                        val imageAtts = if (readyVision) currentAttachments.filter { it.kind == AttachmentKind.IMAGE } else emptyList()
                        if (imageAtts.isNotEmpty()) {
                            val parts = buildList {
                                add(ContentPart.text(combinedText))
                                imageAtts.forEach { img ->
                                    val bytes = attachmentProcessor.loadImageBytes(img)
                                    if (bytes != null) add(ContentPart.imageBytes(bytes, img.mimeType))
                                }
                            }
                            add(ChatMessage.userMultimodal(*parts.toTypedArray()))
                        } else {
                            add(ChatMessage("user", combinedText))
                        }
                    }
                }
            }

            val maxTokens = (model.maxTokens ?: cfg.maxTokens)
                .coerceIn(LlamaResidentManager.MIN_MAX_TOKENS, LlamaResidentManager.MAX_MAX_TOKENS)
            val temp = (model.temperature ?: cfg.temperature).coerceIn(0f, 2f)
            val topP = (model.topP ?: cfg.topP).coerceIn(0.05f, 1f)
            val topK = (model.topK ?: cfg.topK).coerceIn(1, 200)
            val stops = (model.stopWords ?: cfg.stopWords)
                .split(',').map { it.trim() }.filter { it.isNotBlank() }
            val effectiveEnableThinking = model.enableThinking ?: cfg.enableThinking
            val effectiveShowThinking = effectiveEnableThinking && cfg.showThinking

            val toolNotes = mutableListOf<String>()
            val onToolEvent: (ToolActivityEvent) -> Unit = { ev ->
                toolNotes.add(ev.summary)
                diagnostics.log("TOOL", "${ev.toolName}: ${ev.summary}")
                val cur = _generatingState.value
                _generatingState.value = cur.copy(
                    toolStatus = ev.summary,
                    toolEvents = (cur.toolEvents + ev.summary).takeLast(6)
                )
            }

            val toolDefs = mutableListOf<ToolDefinition>()
            val toolHandlers = mutableMapOf<String, ToolHandler>()
            if (useCoreTools) {
                toolDefs += coreToolsService.buildToolDefinitions()
                toolHandlers += coreToolsService.buildHandlers(onToolEvent)
            }
            if (useWebTools) {
                toolDefs += webToolsService.buildToolDefinitions()
                toolHandlers += webToolsService.buildHandlers(
                    onActivity = onToolEvent,
                    defaultSearchLimit = cfg.webSearchMaxResults
                )
            }
            if (useWorkspaceTools) {
                toolDefs += workspaceToolsService.buildToolDefinitions()
                val confirmHook: (suspend (String, Boolean) -> Boolean)? = if (useWebTools) {
                    { path, isBRoot -> requestDeleteConfirm(path, isBRoot) }
                } else null
                toolHandlers += workspaceToolsService.buildHandlers(
                    onActivity = onToolEvent,
                    confirmDeleteIfNeeded = confirmHook
                )
            }
            if (toolDefs.isNotEmpty()) {
                taskPlanCache.clear(sessionId)
                toolDefs += taskPlanToolsService.buildToolDefinitions()
                toolHandlers += taskPlanToolsService.buildHandlers(
                    sessionId = sessionId,
                    onActivity = onToolEvent,
                    onPlanChanged = { plan ->
                        _generatingState.value = _generatingState.value.copy(
                            planStatusLine = plan.compactStatusLine()
                        )
                    }
                )
            }

            val finalMessages = if (toolDefs.isEmpty() && cfg.assistantPrefill.isNotBlank()) {
                chatMessages + ChatMessage("assistant", cfg.assistantPrefill.trim())
            } else {
                chatMessages
            }

            val res = if (toolDefs.isNotEmpty()) {
                _generatingState.value = _generatingState.value.copy(
                    toolStatus = "",
                    watchPhase = "正在理解指令"
                )
                llamaManager.chatWithTools(
                    model = model,
                    messages = finalMessages,
                    temperature = temp,
                    topP = topP,
                    topK = topK,
                    maxTokens = maxTokens,
                    stopWords = stops,
                    enableThinking = effectiveEnableThinking,
                    showThinking = effectiveShowThinking,
                    toolDefinitions = toolDefs,
                    toolHandlers = toolHandlers,
                    maxToolRounds = 24,
                    unlimitedTokens = true,
                    minP = cfg.minP,
                    toolNotes = toolNotes,
                    hasRemainingPlanSteps = { taskPlanCache.getPlan(sessionId)?.hasRemaining == true },
                    remainingPlanPrompt = { taskPlanCache.getPlan(sessionId)?.remainingPromptText().orEmpty() },
                    planFingerprint = { taskPlanCache.getPlan(sessionId)?.fingerprint.orEmpty() },
                    onStatusUpdate = { phase, elapsedSec, idleSec, errCount ->
                        _generatingState.value = _generatingState.value.copy(
                            watchPhase = phase,
                            elapsedSeconds = elapsedSec,
                            idleSeconds = idleSec,
                            watchErrorCount = errCount
                        )
                    }
                ) { displayBody, displayThinking, tokensEst, tps, silentThinking ->
                    _generatingState.value = _generatingState.value.copy(
                        streamingText = displayBody,
                        streamingThinking = displayThinking,
                        tokensSoFar = tokensEst,
                        decodeTps = tps,
                        silentThinking = silentThinking
                    )
                }
            } else {
                llamaManager.streamChat(
                    model = model,
                    messages = finalMessages,
                    temperature = temp,
                    topP = topP,
                    topK = topK,
                    maxTokens = maxTokens,
                    stopWords = stops,
                    enableThinking = effectiveEnableThinking,
                    showThinking = effectiveShowThinking
                ) { displayBody, displayThinking, tokensEst, tps, silentThinking ->
                    _generatingState.value = _generatingState.value.copy(
                        streamingText = displayBody,
                        streamingThinking = displayThinking,
                        tokensSoFar = tokensEst,
                        decodeTps = tps,
                        silentThinking = silentThinking
                    )
                }
            }
            timerJob?.cancel()
            _generatingState.value = GeneratingUiState()

            res.onSuccess { out ->
                val finalContent = if (out.toolNotes.isNotEmpty()) {
                    val badge = out.toolNotes.distinct().takeLast(6).joinToString(" · ")
                    "${out.text}\n\n> 实际执行：$badge"
                } else {
                    out.text
                }
                db.messageDao().upsert(
                    ChatMessageEntity(
                        sessionId = sessionId,
                        role = "assistant",
                        content = finalContent,
                        thinking = out.thinking,
                        modelName = model.displayName,
                        tokensGenerated = out.tokensGenerated,
                        totalTokens = if (out.totalTokens > 0) out.totalTokens else out.tokensGenerated,
                        tokensPerSecond = out.tokensPerSecond,
                        promptEvalMs = out.promptEvalMs,
                        generateMs = out.generateMs,
                        toolTraceJson = com.example.engine.UnifiedToolCallAdapter.encodeToolTraceJson(out.toolTrace)
                    )
                )
                db.sessionDao().touch(sessionId)
            }.onFailure { err ->
                db.messageDao().upsert(
                    ChatMessageEntity(
                        sessionId = sessionId,
                        role = "assistant",
                        content = err.message ?: "生成失败",
                        isError = true
                    )
                )
            }
            refreshSystemInfo()
        }
    }

    fun stopGeneration() {
        resolveDeleteConfirm(false)
        llamaManager.cancelActiveGeneration()
        timerJob?.cancel()
        toast("正在停止生成…")
    }

    private suspend fun requestDeleteConfirm(path: String, isBRoot: Boolean): Boolean {
        val deferred = kotlinx.coroutines.CompletableDeferred<Boolean>()
        pendingDeleteDeferred = deferred
        _pendingDeleteConfirm.value = PendingDeleteConfirm(
            path = path,
            isBRoot = isBRoot,
            reason = "当前同时开启了联网爬取功能，为防止网页内容诱导误删，执行删除操作前请手动确认："
        )
        return try {
            kotlinx.coroutines.withTimeoutOrNull(90_000L) { deferred.await() } ?: false
        } finally {
            if (pendingDeleteDeferred === deferred) pendingDeleteDeferred = null
            _pendingDeleteConfirm.value = null
        }
    }

    fun resolveDeleteConfirm(approved: Boolean) {
        val d = pendingDeleteDeferred
        pendingDeleteDeferred = null
        _pendingDeleteConfirm.value = null
        d?.complete(approved)
    }

    // ---- Local Models ----

    fun importGguf(uri: Uri) {
        viewModelScope.launch {
            runCatching {
                app.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val triple = withContext(Dispatchers.IO) {
                var name = "model.gguf"
                var size = 0L
                app.contentResolver.query(uri, null, null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        val ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        val si = c.getColumnIndex(OpenableColumns.SIZE)
                        if (ni >= 0) name = c.getString(ni) ?: name
                        if (si >= 0 && !c.isNull(si)) size = c.getLong(si)
                    }
                }
                val info = app.contentResolver.openInputStream(uri)?.use {
                    GgufMetadataReader.inspect(name, size, it)
                } ?: GgufMetadataReader.inspect(name, size, null)
                Triple(name, size, info)
            }
            val (fileName, size, info) = triple
            val entity = LocalModelEntity(
                displayName = info.modelName.ifBlank { fileName.removeSuffix(".gguf") },
                fileName = fileName,
                sourceUri = uri.toString(),
                sizeBytes = size,
                ggufVersion = info.version,
                architecture = info.architecture,
                quantization = info.quantization,
                estimatedRamMb = info.estimatedRamMb,
                isGemma4 = info.isGemma4,
                supportsThinking = info.supportsThinking
            )
            db.modelDao().upsert(entity)
            diagnostics.log("IMPORT", "$fileName (${size / (1024 * 1024)}MB, ${info.architecture}, ${info.quantization}, thinking=${info.supportsThinking})")
            refreshSystemInfo()
            toast("已添加 ${entity.displayName}，点击「加载」即可使用")
        }
    }

    fun loadModel(model: LocalModelEntity) {
        if (runtimeState.value is ModelRuntimeState.Copying || runtimeState.value is ModelRuntimeState.Loading) {
            toast("已有模型正在加载中，请稍候…")
            return
        }
        viewModelScope.launch {
            val defaults = settingsStore.snapshot()
            settingsStore.update { it.copy(activeModelId = model.id, activeCloudModelId = "") }
            val res = llamaManager.loadModel(
                model = model,
                defaults = defaults,
                onStagedPath = { stagedPath -> db.modelDao().updateLocalPath(model.id, stagedPath) },
                onMmprojStagedPath = { path -> db.modelDao().updateMmprojPath(model.id, path) },
                onCapabilitiesDetected = { supportsThinking, supportsVision, arch ->
                    db.modelDao().updateModelCapabilities(model.id, supportsThinking, supportsVision, arch)
                },
                onMmprojStatus = { msg -> toast(msg) }
            )
            db.modelDao().markUsed(model.id)
            refreshSystemInfo()
            res.onSuccess { toast("「${model.displayName}」已加载并常驻内存") }
                .onFailure { toast(it.message ?: "加载失败") }
        }
    }

    fun attachMmproj(model: LocalModelEntity, uri: Uri, reloadIfRunning: Boolean = false) {
        viewModelScope.launch {
            runCatching {
                app.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val updated = model.copy(mmprojUri = uri.toString(), mmprojPath = "", supportsVision = true)
            db.modelDao().upsert(updated)
            if (reloadIfRunning && llamaManager.isRunning(model.id)) {
                toast("已绑定视觉组件，正在重载「${model.displayName}」以启用识图…")
                llamaManager.unload("加载配套视觉 mmproj")
                loadModel(updated)
            } else {
                toast("已为「${model.displayName}」绑定视觉 mmproj（重新加载模型后生效）")
            }
        }
    }

    fun clearMmproj(model: LocalModelEntity) {
        viewModelScope.launch {
            db.modelDao().upsert(model.copy(mmprojUri = "", mmprojPath = "", supportsVision = false))
            toast("已移除 mmproj 视觉投影文件绑定")
        }
    }

    fun toggleModelThinking(model: LocalModelEntity, enabled: Boolean) {
        viewModelScope.launch {
            db.modelDao().upsert(model.copy(enableThinking = enabled))
            toast(if (enabled) "已为「${model.displayName}」开启思考模式" else "已关闭思考模式（下一轮生效）")
        }
    }

    fun toggleCoreTools(enabled: Boolean) {
        viewModelScope.launch {
            settingsStore.update { it.copy(enableCoreTools = enabled) }
            toast(if (enabled) "已开启高精度计算与系统时间工具" else "已关闭内置计算与时间工具（切回纯流式）")
        }
    }

    fun toggleWebTools(enabled: Boolean) {
        viewModelScope.launch {
            settingsStore.update { it.copy(enableWebTools = enabled) }
            toast(if (enabled) "已开启联网网页工具（搜索/爬取/汇总）" else "已关闭联网网页工具")
        }
    }

    fun toggleWorkspaceTools(enabled: Boolean) {
        viewModelScope.launch {
            settingsStore.update { it.copy(enableWorkspaceTools = enabled) }
            toast(if (enabled) "已开启工作区项目读写工具" else "已关闭工作区文件工具")
        }
    }

    // ---- Master Workspace Actions (pure a0 -> b0, b1...) ----

    fun bindWorkspaceFolder(treeUri: Uri) {
        viewModelScope.launch {
            _workspaceBusy.value = true
            workspaceManager.bindWorkspaceTree(treeUri)
                .onSuccess { name ->
                    _workspaceAccessible.value = true
                    toast("已绑定总工作区：$name")
                }
                .onFailure { err ->
                    toast(err.message ?: "绑定工作区失败")
                }
            _workspaceBusy.value = false
        }
    }

    fun unbindWorkspaceFolder() {
        viewModelScope.launch {
            workspaceManager.unbindWorkspace()
            _workspaceAccessible.value = false
            toast("已解除工作区绑定（原文件夹及数据未删除）")
        }
    }

    fun bindBackupFolder(treeUri: Uri) {
        viewModelScope.launch {
            _workspaceBusy.value = true
            workspaceManager.bindBackupTree(treeUri)
                .onSuccess { name ->
                    val stats = workspaceManager.measureBackupUsageStats()
                    _backupUsageBytes.value = stats.usedBytes
                    _backupSnapshotCount.value = stats.snapshotCount
                    toast("已绑定备份目录：$name（自动保留最近 2 次改动）")
                }
                .onFailure { toast(it.message ?: "绑定备份目录失败") }
            _workspaceBusy.value = false
        }
    }

    fun unbindBackupFolder() {
        viewModelScope.launch {
            workspaceManager.unbindBackup()
            _backupUsageBytes.value = 0L
            _backupSnapshotCount.value = 0
            _backupQuotaAlert.value = null
            toast("已解除备份文件夹绑定（原有备份未删除）")
        }
    }

    fun refreshBackupUsage() {
        viewModelScope.launch {
            val stats = workspaceManager.measureBackupUsageStats()
            _backupUsageBytes.value = stats.usedBytes
            _backupSnapshotCount.value = stats.snapshotCount
        }
    }

    fun dismissBackupQuotaAlert() {
        _backupQuotaAlert.value = null
    }

    fun updateBackupQuotaGb(raw: String) {
        val gb = raw.trim().toFloatOrNull()
        if (gb == null || gb < 0.1f || gb > 2048f) {
            toast("请输入有效的备份上限（0.1 ~ 2048 GB）")
            return
        }
        viewModelScope.launch {
            settingsStore.update { it.copy(backupQuotaGb = gb) }
            val stats = workspaceManager.measureBackupUsageStats()
            _backupUsageBytes.value = stats.usedBytes
            _backupSnapshotCount.value = stats.snapshotCount
            val quotaBytes = (gb.toDouble() * 1024.0 * 1024.0 * 1024.0).toLong()
            if (stats.usedBytes > quotaBytes) {
                _backupQuotaAlert.value = BackupQuotaAlert(
                    usedBytes = stats.usedBytes,
                    quotaBytes = quotaBytes,
                    quotaGb = gb,
                    folderName = settings.value.backupDisplayName.ifBlank { "备份目录" }
                )
            } else {
                _backupQuotaAlert.value = null
                val label = if (gb % 1f == 0f) "${gb.toInt()}" else String.format("%.1f", gb)
                toast("已将备份上限设为 $label GB")
            }
        }
    }

    fun backupAllNow() {
        viewModelScope.launch {
            _workspaceBusy.value = true
            workspaceManager.backupAllProjectsNow()
                .onSuccess { count ->
                    val stats = workspaceManager.measureBackupUsageStats()
                    _backupUsageBytes.value = stats.usedBytes
                    _backupSnapshotCount.value = stats.snapshotCount
                    toast("已完成 $count 个项目的备份（每项保留最近 2 次）")
                }
                .onFailure { toast(it.message ?: "备份失败") }
            _workspaceBusy.value = false
        }
    }

    fun createBProject(name: String, description: String) {
        viewModelScope.launch {
            _workspaceBusy.value = true
            workspaceManager.createBProject(name, description)
                .onSuccess { p -> toast("已创建 b 层项目：${p.folderName}（已初始化 PROJECT_MEMORY.md）") }
                .onFailure { toast(it.message ?: "创建项目文件夹失败") }
            _workspaceBusy.value = false
        }
    }

    fun updateProjectDescription(project: WorkspaceProjectEntity, newDesc: String) {
        viewModelScope.launch {
            _workspaceBusy.value = true
            workspaceManager.updateProjectDescription(project, newDesc)
                .onSuccess { toast("已更新「${project.folderName}」的项目介绍") }
                .onFailure { toast(it.message ?: "更新项目介绍失败") }
            _workspaceBusy.value = false
        }
    }

    fun rebuildWorkspaceIndex() {
        viewModelScope.launch {
            _workspaceBusy.value = true
            workspaceManager.rebuildIndex()
                .onSuccess { (p, f) ->
                    _workspaceAccessible.value = true
                    toast("索引已同步：$p 个 b 层项目 · $f 个文件")
                }
                .onFailure { toast(it.message ?: "刷新索引失败") }
            _workspaceBusy.value = false
        }
    }

    suspend fun readWorkspaceFileText(relativePath: String): Result<String> {
        return workspaceManager.readFileDirect(relativePath, maxChars = 12_000)
            .map { it.optString("content") }
    }

    fun deleteWorkspaceFile(relativePath: String) {
        viewModelScope.launch {
            workspaceManager.deleteDirect(relativePath)
                .onSuccess { toast("已删除：$relativePath") }
                .onFailure { toast(it.message ?: "删除失败") }
        }
    }

    fun toggleDirectNeutralMode(enabled: Boolean) {
        viewModelScope.launch {
            settingsStore.update { it.copy(directNeutralMode = enabled) }
            toast(if (enabled) "已开启直出无限制模式（减少说教与无故拒绝）" else "已关闭直出附加指令")
        }
    }

    fun resetDefaultSystemPrompt() {
        val defaultPrompt = PocketSettings().systemPrompt
        viewModelScope.launch {
            settingsStore.update { it.copy(systemPrompt = defaultPrompt) }
            toast("已恢复直出默认系统提示词")
        }
    }

    fun unloadModel() {
        viewModelScope.launch {
            llamaManager.unload("用户点击卸载")
            refreshSystemInfo()
            toast("已卸载内存中的模型（文件已保留，未删除）")
        }
    }

    fun updateModelConfig(updated: LocalModelEntity) {
        viewModelScope.launch {
            db.modelDao().upsert(updated)
            toast("已保存模型参数（若正在运行，请卸载后重新加载生效）")
        }
    }

    fun deleteModel(model: LocalModelEntity, deleteFile: Boolean) {
        viewModelScope.launch {
            if (llamaManager.isRunning(model.id)) llamaManager.unload("删除模型前释放")
            if (deleteFile) {
                withContext(Dispatchers.IO) { llamaManager.deleteCachedCopyIfOwned(model) }
            }
            db.modelDao().deleteById(model.id)
            if (settings.value.activeModelId == model.id) {
                settingsStore.update { it.copy(activeModelId = "") }
            }
            refreshSystemInfo()
            toast(if (deleteFile) "已移除记录并删除应用内缓存文件" else "已从列表移除（原文件未删除）")
        }
    }

    // ---- HuggingFace Search & Download ----

    fun searchHuggingFace(query: String) {
        val q = query.trim()
        if (q.isEmpty()) return
        _hfSearching.value = true
        _hfSelectedRepo.value = null
        _hfRepoFiles.value = emptyList()
        viewModelScope.launch {
            hfClient.searchRepos(q)
                .onSuccess { _hfResults.value = it }
                .onFailure { toast(it.message ?: "搜索失败（国内访问 HuggingFace 可能需 VPN）") }
            _hfSearching.value = false
        }
    }

    fun openHfRepo(repoId: String) {
        _hfSelectedRepo.value = repoId
        _hfRepoFiles.value = emptyList()
        _hfSearching.value = true
        viewModelScope.launch {
            hfClient.listGgufFiles(repoId)
                .onSuccess { _hfRepoFiles.value = it }
                .onFailure { toast(it.message ?: "获取文件列表失败") }
            _hfSearching.value = false
        }
    }

    fun closeHfRepo() {
        _hfSelectedRepo.value = null
        _hfRepoFiles.value = emptyList()
    }

    fun downloadPreset(preset: CuratedModelPreset) {
        startDownload(
            key = preset.id,
            displayName = preset.displayName,
            repoId = preset.repoId,
            fileName = preset.fileName,
            url = preset.downloadUrl,
            arch = preset.architecture,
            quant = preset.quantization
        )
    }

    fun downloadHfFile(file: HfGgufFile) {
        val display = file.fileName.removeSuffix(".gguf")
        startDownload(
            key = "${file.repoId}/${file.fileName}",
            displayName = display,
            repoId = file.repoId,
            fileName = file.fileName,
            url = file.downloadUrl,
            arch = GgufMetadataReader.detectArchitectureFromName(file.fileName),
            quant = GgufMetadataReader.detectQuantization(file.fileName)
        )
    }

    private fun startDownload(
        key: String,
        displayName: String,
        repoId: String,
        fileName: String,
        url: String,
        arch: String,
        quant: String
    ) {
        if (_downloadProgress.value != null) {
            toast("当前已有下载任务进行中")
            return
        }
        downloadJob = viewModelScope.launch {
            val res = hfClient.downloadFile(
                url = url,
                destDir = llamaManager.modelsDir(),
                fileName = fileName,
                progressKey = key
            ) { p -> _downloadProgress.value = p }
            _downloadProgress.value = null
            res.onSuccess { saved: File ->
                val info = withContext(Dispatchers.IO) {
                    saved.inputStream().use { GgufMetadataReader.inspect(saved.name, saved.length(), it) }
                }
                val entity = LocalModelEntity(
                    displayName = displayName,
                    fileName = saved.name,
                    localFilePath = saved.absolutePath,
                    repoId = repoId,
                    sizeBytes = saved.length(),
                    ggufVersion = info.version,
                    architecture = info.architecture.ifBlank { arch },
                    quantization = info.quantization.ifBlank { quant },
                    estimatedRamMb = info.estimatedRamMb,
                    isGemma4 = info.isGemma4,
                    supportsThinking = info.supportsThinking
                )
                db.modelDao().upsert(entity)
                refreshSystemInfo()
                toast("下载完成：$displayName，可在「我的模型」中加载使用")
            }.onFailure { err ->
                toast(err.message ?: "下载失败")
            }
        }
    }

    fun cancelDownload() {
        hfClient.cancelDownload()
        downloadJob?.cancel()
        _downloadProgress.value = null
        toast("已取消下载（已下载部分保留，可断点续传）")
    }

    // ---- Benchmark ----

    fun runBenchmark() {
        if (_benchmarkRunning.value) return
        val activeId = llamaManager.activeModelId() ?: run {
            toast("请先在「模型」页加载一个模型")
            return
        }
        _benchmarkRunning.value = true
        viewModelScope.launch {
            val model = db.modelDao().getById(activeId) ?: run {
                _benchmarkRunning.value = false
                toast("未找到已加载的模型记录")
                return@launch
            }
            llamaManager.runBenchmark(model)
                .onSuccess { entry ->
                    db.benchmarkDao().insert(entry)
                    toast("基准测试完成：生成 ${String.format("%.1f", entry.decodeTps)} tok/s")
                }
                .onFailure { toast(it.message ?: "基准测试失败") }
            _benchmarkRunning.value = false
            refreshSystemInfo()
        }
    }

    fun clearBenchmarks() {
        viewModelScope.launch { db.benchmarkDao().clearAll() }
    }

    // ---- Settings ----

    fun updateSettings(block: (PocketSettings) -> PocketSettings) {
        viewModelScope.launch { settingsStore.update(block) }
    }

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch { settingsStore.update { it.copy(themeMode = mode) } }
    }

    fun setAppLanguage(lang: AppLanguage) {
        viewModelScope.launch { settingsStore.update { it.copy(appLanguage = lang.code) } }
    }

    // ---- Cloud Models (BYOK) ----

    fun selectCloudModel(specId: String) {
        val spec = CloudModelCatalog.findById(specId) ?: return
        viewModelScope.launch {
            settingsStore.update { it.copy(activeCloudModelId = spec.id) }
            toast("已切换到云端模型：${spec.displayName}")
        }
    }

    fun clearActiveCloudModel() {
        viewModelScope.launch {
            settingsStore.update { it.copy(activeCloudModelId = "") }
            toast("已切回本地模型模式")
        }
    }

    fun saveCloudApiKey(provider: CloudProvider, rawKey: String) {
        viewModelScope.launch {
            val clean = rawKey.trim()
            settingsStore.update { cfg ->
                val map = CloudModelCatalog.decodeKeys(cfg.cloudApiKeysJson).toMutableMap()
                if (clean.isBlank()) map.remove(provider.name) else map[provider.name] = clean
                cfg.copy(cloudApiKeysJson = CloudModelCatalog.encodeKeys(map))
            }
            toast(if (clean.isBlank()) "已清除 ${provider.label} 密钥" else "已保存 ${provider.label} 密钥")
        }
    }

    private fun readDeviceSpec(): DeviceSpec = runCatching {
        val am = app.getSystemService(ActivityManager::class.java)
        val info = ActivityManager.MemoryInfo()
        am?.getMemoryInfo(info)
        DeviceSpec(
            totalRamMb = (info.totalMem / (1024L * 1024L)).toInt(),
            availRamMb = (info.availMem / (1024L * 1024L)).toInt()
        )
    }.getOrDefault(DeviceSpec())

    companion object {
        private val EXECUTION_FOOTER_REGEX = Regex("""\n+> (?:工具记录|实际执行)：[^\n]*\s*$""")

        fun stripExecutionFooter(text: String): String =
            text.replace(EXECUTION_FOOTER_REGEX, "").trim()
    }
}
