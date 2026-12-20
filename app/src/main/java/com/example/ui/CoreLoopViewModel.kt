package com.example.ui

import android.app.ActivityManager
import android.app.Application
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.CoreLoopApp
import com.example.data.local.ActiveModelType
import com.example.data.local.ChatMessageEntity
import com.example.data.local.ChatSessionEntity
import com.example.data.local.CloudProviderEntity
import com.example.data.local.CoreLoopSettings
import com.example.data.local.KeystoreCrypto
import com.example.data.local.LocalModelEntity
import com.example.data.local.LoopRunEntity
import com.example.data.local.PersonaEntity
import com.example.data.local.SearchProviderMode
import com.example.data.local.ThemeMode
import com.example.data.local.ToolDialectMode
import com.example.data.local.ToolLogEntity
import com.example.data.local.WorkspacePermissionMode
import com.example.data.workspace.SnapshotItem
import com.example.data.workspace.WorkspaceEntry
import com.example.data.workspace.WorkspaceValidationResult
import com.example.engine.CloudOpenAiEngine
import com.example.engine.EngineMessage
import com.example.engine.GenerationConfig
import com.example.engine.GgufMetadataReader
import com.example.engine.LocalLlamaEngine
import com.example.engine.tool.ToolCallAdapter
import com.example.loop.AgentLoopRunner
import com.example.loop.LoopProgressEvent
import com.example.loop.LoopScheduler
import com.example.loop.ToolTraceStep
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

data class LiveGenerationState(
    val isGenerating: Boolean = false,
    val streamingText: String = "",
    val streamingThinking: String = "",
    val statusBadge: String = "",
    val liveTrace: List<ToolTraceStep> = emptyList()
)

data class WorkspaceUiState(
    val currentPath: String = "",
    val entries: List<WorkspaceEntry> = emptyList(),
    val snapshots: List<SnapshotItem> = emptyList(),
    val previewTitle: String? = null,
    val previewContent: String? = null,
    val isLoading: Boolean = false,
    val rejectionBanner: String? = null
)

data class RamTelemetry(
    val availableMb: Int = 0,
    val totalMb: Int = 0
)

class CoreLoopViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as CoreLoopApp
    private val container = app.container
    private val repo = container.repository
    private val workspaceManager = container.workspaceManager

    val settings: StateFlow<CoreLoopSettings> = repo.settings
        .stateIn(viewModelScope, SharingStarted.Eagerly, CoreLoopSettings())

    val sessions: StateFlow<List<ChatSessionEntity>> = repo.sessions
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val localModels: StateFlow<List<LocalModelEntity>> = repo.localModels
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val cloudProviders: StateFlow<List<CloudProviderEntity>> = repo.cloudProviders
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val personas: StateFlow<List<PersonaEntity>> = repo.personas
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val toolLogs: StateFlow<List<ToolLogEntity>> = repo.recentToolLogs
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val loopRuns: StateFlow<List<LoopRunEntity>> = repo.loopRuns
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _currentSessionId = MutableStateFlow<String?>(null)
    val currentSessionId: StateFlow<String?> = _currentSessionId.asStateFlow()

    @OptIn(ExperimentalCoroutinesApi::class)
    val currentMessages: StateFlow<List<ChatMessageEntity>> = _currentSessionId
        .flatMapLatest { id ->
            if (id.isNullOrBlank()) flowOf(emptyList()) else repo.observeMessages(id)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _liveGen = MutableStateFlow(LiveGenerationState())
    val liveGen: StateFlow<LiveGenerationState> = _liveGen.asStateFlow()

    private val _workspaceUi = MutableStateFlow(WorkspaceUiState())
    val workspaceUi: StateFlow<WorkspaceUiState> = _workspaceUi.asStateFlow()

    private val _toastMessage = MutableStateFlow<String?>(null)
    val toastMessage: StateFlow<String?> = _toastMessage.asStateFlow()

    private val _ramTelemetry = MutableStateFlow(readDeviceRam())
    val ramTelemetry: StateFlow<RamTelemetry> = _ramTelemetry.asStateFlow()

    private val _isTestingProviderId = MutableStateFlow<String?>(null)
    val isTestingProviderId: StateFlow<String?> = _isTestingProviderId.asStateFlow()

    private var activeRunner: AgentLoopRunner? = null
    private var activeJob: Job? = null

    init {
        viewModelScope.launch {
            repo.seedDefaultsIfNeeded()
            val existing = repo.sessions
            existing.collect { list ->
                if (_currentSessionId.value == null && list.isNotEmpty()) {
                    _currentSessionId.value = list.first().id
                }
            }
        }
    }

    fun consumeToast() {
        _toastMessage.value = null
    }

    fun showToast(message: String) {
        _toastMessage.value = message
    }

    fun refreshRamTelemetry() {
        _ramTelemetry.value = readDeviceRam()
    }

    private fun readDeviceRam(): RamTelemetry {
        return runCatching {
            val am = app.getSystemService(ActivityManager::class.java)
            val memInfo = ActivityManager.MemoryInfo()
            am?.getMemoryInfo(memInfo)
            RamTelemetry(
                availableMb = (memInfo.availMem / (1024L * 1024L)).toInt(),
                totalMb = (memInfo.totalMem / (1024L * 1024L)).toInt()
            )
        }.getOrDefault(RamTelemetry())
    }

    // ---- Chat Sessions & Messages ----

    fun startNewSession() {
        viewModelScope.launch {
            val s = repo.createSession("新对话")
            _currentSessionId.value = s.id
        }
    }

    fun selectSession(sessionId: String) {
        _currentSessionId.value = sessionId
    }

    fun deleteSession(sessionId: String) {
        viewModelScope.launch {
            repo.deleteSession(sessionId)
            if (_currentSessionId.value == sessionId) {
                _currentSessionId.value = sessions.value.firstOrNull { it.id != sessionId }?.id
            }
        }
    }

    fun clearCurrentSession() {
        val sid = _currentSessionId.value ?: return
        viewModelScope.launch {
            repo.clearSessionMessages(sid)
            showToast("已清空当前会话")
        }
    }

    fun selectSessionPersona(personaId: String) {
        viewModelScope.launch {
            val session = repo.getOrCreateSession(_currentSessionId.value)
            _currentSessionId.value = session.id
            repo.renameSession(session.id, session.title)
        }
    }

    fun sendMessage(userText: String) {
        val trimmed = userText.trim()
        if (trimmed.isEmpty() || _liveGen.value.isGenerating) return

        activeJob = viewModelScope.launch {
            val s = settings.value
            val session = repo.getOrCreateSession(_currentSessionId.value)
            _currentSessionId.value = session.id

            val userMsg = ChatMessageEntity(
                sessionId = session.id,
                role = "user",
                content = trimmed
            )
            repo.saveMessage(userMsg)

            val historyBefore = repo.getMessages(session.id)
            if (historyBefore.size <= 1 && (session.title == "新对话" || session.title.isBlank())) {
                repo.renameSession(session.id, trimmed.take(20))
            }

            val localModel = if (s.activeModelType == ActiveModelType.LOCAL && s.activeModelId.isNotBlank()) {
                repo.getLocalModel(s.activeModelId)
            } else null
            val cloudProvider = if (s.activeModelType == ActiveModelType.CLOUD && s.activeModelId.isNotBlank()) {
                repo.getCloudProvider(s.activeModelId)
            } else null

            if (localModel == null && cloudProvider == null) {
                repo.saveMessage(
                    ChatMessageEntity(
                        sessionId = session.id,
                        role = "assistant",
                        content = "尚未激活任何模型。请先前往「模型」页面导入本地 .gguf 模型（如 gemma-4-E4B-it-Q4_0.gguf），或在「云端接口」中选择厂商并配置 API Key。",
                        isError = true,
                        modelLabel = "系统提示"
                    )
                )
                return@launch
            }

            val persona = repo.getPersona(session.personaId) ?: personas.value.firstOrNull()
            val dialect = ToolCallAdapter.resolveDialect(s.toolDialectMode, localModel)
            val workspaceReady = s.workspaceTreeUri.isNotBlank()

            val primaryEngine = when {
                cloudProvider != null -> CloudOpenAiEngine(cloudProvider)
                else -> LocalLlamaEngine(app, localModel!!) { msgs, tools ->
                    ToolCallAdapter.formatLocalPrompt(msgs, tools, dialect, workspaceReady)
                }
            }

            val fallbackCloud = if (s.hybridCloudFallback && s.fallbackCloudProviderId.isNotBlank()) {
                repo.getCloudProvider(s.fallbackCloudProviderId)?.let { CloudOpenAiEngine(it) }
            } else null

            val sysPrompt = persona?.systemPrompt
                ?: "你是 CoreLoop，一位高效严谨的端侧自主助手。"

            val engineMessages = buildList {
                add(EngineMessage(role = "system", content = sysPrompt))
                historyBefore.takeLast(14).forEach { m ->
                    if (m.role == "user" || m.role == "assistant") {
                        add(EngineMessage(role = m.role, content = m.content))
                    }
                }
            }

            val genConfig = GenerationConfig(
                temperature = localModel?.temperatureOverride ?: persona?.temperature ?: s.temperature,
                topP = localModel?.topPOverride ?: persona?.topP ?: s.topP,
                topK = persona?.topK ?: s.topK,
                minP = s.minP,
                repeatPenalty = persona?.repeatPenalty ?: s.repeatPenalty,
                contextSize = localModel?.contextSizeOverride ?: s.contextSize,
                maxTokens = s.maxTokens,
                threads = localModel?.threadsOverride ?: s.cpuThreads,
                gpuLayers = localModel?.gpuLayersOverride ?: s.gpuLayers,
                batchSize = s.batchSize,
                useMmap = s.useMmap,
                stopSequences = s.stopSequences.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            )

            _liveGen.value = LiveGenerationState(
                isGenerating = true,
                statusBadge = if (primaryEngine.isLocal) "离线推理 · ${dialect.label}" else "云端流式 · ${primaryEngine.label}"
            )

            val runner = AgentLoopRunner(container.toolExecutor)
            activeRunner = runner

            val liveTraceAcc = mutableListOf<ToolTraceStep>()
            val result = runner.run(
                primaryEngine = primaryEngine,
                fallbackCloudEngine = fallbackCloud,
                conversation = engineMessages,
                settings = s,
                generationConfig = genConfig,
                dialect = dialect,
                toolsAllowed = (persona?.enableTools ?: true) && s.toolsEnabled,
                reactLoopAllowed = s.enableChatReactLoop,
                sessionId = session.id
            ) { evt ->
                when (evt) {
                    is LoopProgressEvent.StreamingToken -> {
                        _liveGen.update {
                            it.copy(
                                streamingText = evt.accumulatedText,
                                streamingThinking = evt.thinkingText
                            )
                        }
                    }
                    is LoopProgressEvent.ToolStepStarted -> {
                        _liveGen.update {
                            it.copy(statusBadge = "步骤 ${evt.step} · 调用工具 ${evt.call.name}")
                        }
                    }
                    is LoopProgressEvent.ToolStepFinished -> {
                        liveTraceAcc.add(
                            ToolTraceStep(
                                step = evt.step,
                                toolName = evt.result.toolName,
                                dialectUsed = evt.result.dialectUsed,
                                argumentsJson = "",
                                resultPreview = evt.result.content.take(360),
                                isSuccess = evt.result.isSuccess,
                                durationMs = evt.result.durationMs
                            )
                        )
                        _liveGen.update {
                            it.copy(
                                liveTrace = liveTraceAcc.toList(),
                                statusBadge = "工具完成 · 继续汇总推理"
                            )
                        }
                    }
                    is LoopProgressEvent.RetryingFormat -> {
                        _liveGen.update {
                            it.copy(statusBadge = "格式自愈重试 #${evt.attempt}")
                        }
                    }
                    is LoopProgressEvent.HybridFallback -> {
                        _liveGen.update {
                            it.copy(statusBadge = "云端协同兜底 · ${evt.targetLabel}")
                        }
                    }
                }
            }

            if (localModel != null) {
                repo.markLocalModelUsed(localModel.id)
            }

            repo.saveMessage(
                ChatMessageEntity(
                    sessionId = session.id,
                    role = "assistant",
                    content = result.finalText,
                    thinking = result.thinkingText,
                    toolTraceJson = ToolTraceStep.listToJson(result.trace),
                    ttftMs = result.stats.ttftMs,
                    tokensPerSecond = result.stats.tokensPerSecond,
                    tokenCount = result.stats.tokenCount,
                    modelLabel = result.stats.modelLabel.ifBlank { primaryEngine.label },
                    isError = result.isError
                )
            )

            _liveGen.value = LiveGenerationState()
            activeRunner = null
            refreshRamTelemetry()
        }
    }

    fun stopGeneration() {
        activeRunner?.cancel()
        activeJob?.cancel()
        _liveGen.value = LiveGenerationState()
    }

    // ---- Local GGUF Models ----

    fun importLocalGgufUri(uri: Uri) {
        viewModelScope.launch {
            runCatching {
                app.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            val (displayName, sizeBytes) = withContext(Dispatchers.IO) {
                var name = uri.lastPathSegment?.substringAfterLast('/') ?: "model.gguf"
                var size = 0L
                app.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (cursor.moveToFirst()) {
                        if (nameIdx >= 0) name = cursor.getString(nameIdx) ?: name
                        if (sizeIdx >= 0) size = cursor.getLong(sizeIdx)
                    }
                }
                name to size
            }

            val inspection = withContext(Dispatchers.IO) {
                app.contentResolver.openInputStream(uri)?.use { stream ->
                    GgufMetadataReader.inspect(displayName, sizeBytes, stream)
                } ?: GgufMetadataReader.inspect(displayName, sizeBytes, null)
            }

            val entity = LocalModelEntity(
                displayName = inspection.modelName,
                fileName = displayName,
                uriString = uri.toString(),
                localFilePath = "",
                sizeBytes = sizeBytes,
                ggufVersion = inspection.version,
                architecture = inspection.architecture,
                quantization = inspection.quantization,
                estimatedRamMb = inspection.estimatedRamMb,
                isGemma4 = inspection.isGemma4,
                hasChatTemplate = inspection.hasChatTemplate,
                dialectHint = inspection.recommendedDialect
            )
            repo.upsertLocalModel(entity)
            activateLocalModel(entity.id)

            val note = buildString {
                append("已导入 ${entity.displayName}")
                if (entity.isGemma4) append("（已识别 Gemma 4 原生工具语法）")
                if (inspection.warningMessage != null) append(" · ${inspection.warningMessage}")
            }
            showToast(note)
        }
    }

    fun activateLocalModel(modelId: String) {
        viewModelScope.launch {
            repo.settingsStore.update {
                it.copy(activeModelType = ActiveModelType.LOCAL, activeModelId = modelId)
            }
            repo.markLocalModelUsed(modelId)
        }
    }

    fun updateLocalModelOverrides(
        model: LocalModelEntity,
        contextOverride: Int?,
        threadsOverride: Int?,
        tempOverride: Float?,
        dialectHint: String
    ) {
        viewModelScope.launch {
            repo.upsertLocalModel(
                model.copy(
                    contextSizeOverride = contextOverride,
                    threadsOverride = threadsOverride,
                    temperatureOverride = tempOverride,
                    dialectHint = dialectHint
                )
            )
            showToast("已保存 ${model.displayName} 专属参数")
        }
    }

    fun deleteLocalModel(modelId: String) {
        viewModelScope.launch {
            repo.deleteLocalModel(modelId)
            if (settings.value.activeModelId == modelId && settings.value.activeModelType == ActiveModelType.LOCAL) {
                repo.settingsStore.update { it.copy(activeModelId = "") }
            }
        }
    }

    // ---- Cloud Providers ----

    fun activateCloudProvider(providerId: String) {
        viewModelScope.launch {
            repo.settingsStore.update {
                it.copy(activeModelType = ActiveModelType.CLOUD, activeModelId = providerId)
            }
        }
    }

    fun saveCloudProvider(
        existingId: String?,
        name: String,
        vendorPreset: String,
        baseUrl: String,
        modelId: String,
        plainApiKey: String?,
        supportsTools: Boolean,
        maxContext: Int
    ) {
        if (name.isBlank() || baseUrl.isBlank() || modelId.isBlank()) {
            showToast("名称、Base URL 与 Model ID 均不能为空")
            return
        }
        viewModelScope.launch {
            val saved = repo.saveCloudProvider(
                existingId = existingId,
                name = name,
                vendorPreset = vendorPreset,
                baseUrl = baseUrl,
                modelId = modelId,
                plainApiKey = plainApiKey,
                supportsToolCalling = supportsTools,
                maxContextTokens = maxContext
            )
            showToast("已保存云端配置：${saved.name}")
        }
    }

    fun deleteCloudProvider(id: String) {
        viewModelScope.launch {
            repo.deleteCloudProvider(id)
            if (settings.value.activeModelId == id && settings.value.activeModelType == ActiveModelType.CLOUD) {
                repo.settingsStore.update { it.copy(activeModelId = "") }
            }
        }
    }

    fun testCloudConnection(provider: CloudProviderEntity) {
        viewModelScope.launch {
            _isTestingProviderId.value = provider.id
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val key = KeystoreCrypto.decrypt(provider.encryptedApiKey)
                    val modelsUrl = "${provider.baseUrl.trimEnd('/')}/models"
                    val client = OkHttpClient.Builder()
                        .connectTimeout(10, TimeUnit.SECONDS)
                        .readTimeout(10, TimeUnit.SECONDS)
                        .build()
                    val reqBuilder = Request.Builder().url(modelsUrl).get()
                    if (key.isNotBlank()) reqBuilder.header("Authorization", "Bearer $key")
                    val t0 = System.currentTimeMillis()
                    client.newCall(reqBuilder.build()).execute().use { resp ->
                        val ms = System.currentTimeMillis() - t0
                        if (resp.isSuccessful) "连通成功（HTTP ${resp.code} · ${ms}ms）"
                        else "服务端响应 HTTP ${resp.code}（请检查 URL/Key）"
                    }
                }
            }
            _isTestingProviderId.value = null
            showToast(result.fold({ it }, { "连接失败：${it.message}" }))
        }
    }

    // ---- SAF Workspace & Dangerous Folder Rejection ----

    fun onWorkspaceTreeSelected(treeUri: Uri) {
        viewModelScope.launch {
            val validation = workspaceManager.validateAndInspectTreeUri(treeUri)
            when (validation) {
                is WorkspaceValidationResult.Rejected -> {
                    _workspaceUi.update { it.copy(rejectionBanner = validation.reason) }
                    showToast("已拒绝危险目录：${validation.detectedSegment}")
                }
                is WorkspaceValidationResult.Allowed -> {
                    runCatching {
                        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                        app.contentResolver.takePersistableUriPermission(treeUri, flags)
                    }
                    repo.settingsStore.update {
                        it.copy(
                            workspaceTreeUri = treeUri.toString(),
                            workspaceDisplayPath = validation.normalizedDisplayPath
                        )
                    }
                    val initRes = workspaceManager.initializeWorkspaceStructure(treeUri.toString())
                    _workspaceUi.update { it.copy(rejectionBanner = null, currentPath = "") }
                    initRes.onSuccess { count ->
                        showToast("工作区已挂载：${validation.normalizedDisplayPath}（初始化 $count 项）")
                    }.onFailure {
                        showToast("挂载完成，但初始化目录失败：${it.message}")
                    }
                    refreshWorkspace("")
                }
            }
        }
    }

    fun dismissRejectionBanner() {
        _workspaceUi.update { it.copy(rejectionBanner = null) }
    }

    fun disconnectWorkspace() {
        viewModelScope.launch {
            repo.settingsStore.update {
                it.copy(workspaceTreeUri = "", workspaceDisplayPath = "")
            }
            _workspaceUi.value = WorkspaceUiState()
            showToast("已断开工作区挂载")
        }
    }

    fun refreshWorkspace(path: String = _workspaceUi.value.currentPath) {
        val uri = settings.value.workspaceTreeUri
        if (uri.isBlank()) return
        viewModelScope.launch {
            _workspaceUi.update { it.copy(isLoading = true, currentPath = path) }
            val entries = workspaceManager.listDir(uri, path).getOrDefault(emptyList())
            val snaps = workspaceManager.listSnapshots(uri).getOrDefault(emptyList())
            _workspaceUi.update {
                it.copy(
                    entries = entries,
                    snapshots = snaps,
                    isLoading = false
                )
            }
        }
    }

    fun openWorkspaceFilePreview(entry: WorkspaceEntry) {
        val uri = settings.value.workspaceTreeUri
        if (uri.isBlank()) return
        if (entry.isDirectory) {
            refreshWorkspace(entry.relativePath)
            return
        }
        viewModelScope.launch {
            val content = workspaceManager.readFile(uri, entry.relativePath, maxChars = 12_000)
                .fold({ it }, { "读取失败：${it.message}" })
            _workspaceUi.update {
                it.copy(previewTitle = entry.relativePath, previewContent = content)
            }
        }
    }

    fun closeFilePreview() {
        _workspaceUi.update { it.copy(previewTitle = null, previewContent = null) }
    }

    fun restoreSnapshot(snapshot: SnapshotItem) {
        val uri = settings.value.workspaceTreeUri
        if (uri.isBlank()) return
        viewModelScope.launch {
            val res = workspaceManager.restoreSnapshot(uri, snapshot.snapshotFileName)
            showToast(res.fold({ it }, { "恢复失败：${it.message}" }))
            refreshWorkspace()
        }
    }

    fun clearToolLogs() {
        viewModelScope.launch { repo.clearToolLogs() }
    }

    // ---- Settings & Dual Loop Controls ----

    fun updateSettings(transform: (CoreLoopSettings) -> CoreLoopSettings) {
        viewModelScope.launch {
            val prev = settings.value
            repo.settingsStore.update(transform)
            val updated = repo.settingsStore.mutableSnapshot()
            if (prev.enableBackgroundPatrol != updated.enableBackgroundPatrol ||
                prev.patrolIntervalMinutes != updated.patrolIntervalMinutes
            ) {
                LoopScheduler.syncPeriodicSchedule(
                    app,
                    updated.enableBackgroundPatrol,
                    updated.patrolIntervalMinutes
                )
            }
        }
    }

    fun setThemeMode(mode: ThemeMode) = updateSettings { it.copy(themeMode = mode) }

    fun setToolDialectMode(mode: ToolDialectMode) = updateSettings { it.copy(toolDialectMode = mode) }

    fun setSearchProviderMode(mode: SearchProviderMode) = updateSettings { it.copy(searchProviderMode = mode) }

    fun setWorkspacePermissionMode(mode: WorkspacePermissionMode) = updateSettings { it.copy(workspacePermissionMode = mode) }

    fun saveSearchApiKey(isTavily: Boolean, plainKey: String) {
        viewModelScope.launch {
            repo.saveSearchKey(isTavily, plainKey)
            showToast(if (isTavily) "已加密保存 Tavily Key" else "已加密保存 Brave Key")
        }
    }

    fun triggerManualLoopPatrol() {
        LoopScheduler.triggerImmediateRun(app)
        showToast("已派发一次后台巡检任务，可在「工作区 → 巡检记录」查看进度")
    }

    fun stopAllBackgroundLoops() {
        LoopScheduler.cancelAll(app)
        updateSettings { it.copy(enableBackgroundPatrol = false) }
        showToast("已停止全部后台巡检计划")
    }

    fun clearLoopRuns() {
        viewModelScope.launch { repo.clearLoopRuns() }
    }

    fun savePersona(persona: PersonaEntity) {
        viewModelScope.launch {
            repo.upsertPersona(persona)
            showToast("已保存人设：${persona.name}")
        }
    }

    fun deletePersona(id: String) {
        viewModelScope.launch { repo.deletePersona(id) }
    }
}
