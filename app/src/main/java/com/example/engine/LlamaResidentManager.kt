package com.example.engine

import android.app.ActivityManager
import android.content.Context
import android.net.Uri
import android.os.StatFs
import android.os.SystemClock
import android.util.Log
import com.example.data.local.BenchmarkEntity
import com.example.data.local.EngineDiagnostics
import com.example.data.local.LocalModelEntity
import com.example.data.local.PocketSettings
import com.example.tools.ToolActivityEvent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import net.ladenthin.llama.LlamaIterator
import net.ladenthin.llama.LlamaModel
import net.ladenthin.llama.args.FlashAttn
import net.ladenthin.llama.args.LoadMode
import net.ladenthin.llama.args.ReasoningFormat
import net.ladenthin.llama.callback.LoadProgressCallback
import net.ladenthin.llama.callback.ToolHandler
import net.ladenthin.llama.parameters.ChatRequest
import net.ladenthin.llama.parameters.InferenceParameters
import net.ladenthin.llama.parameters.ModelParameters
import net.ladenthin.llama.value.ChatMessage
import net.ladenthin.llama.value.LlamaCppVersion
import net.ladenthin.llama.value.ToolDefinition
import java.io.File
import java.io.FileOutputStream

sealed interface ModelRuntimeState {
    data object Idle : ModelRuntimeState
    data class Copying(
        val modelId: String,
        val displayName: String,
        val percent: Int, // -1 = indeterminate
        val copiedMb: Int,
        val totalMb: Int
    ) : ModelRuntimeState
    data class Loading(
        val modelId: String,
        val displayName: String,
        val contextSize: Int,
        val threads: Int,
        val percent: Int = -1
    ) : ModelRuntimeState
    data class Ready(
        val modelId: String,
        val displayName: String,
        val filePath: String,
        val contextSize: Int,
        val threads: Int,
        val temperature: Float,
        val topP: Float,
        val topK: Int,
        val hasChatTemplate: Boolean = true,
        val supportsThinking: Boolean = false,
        val supportsVision: Boolean = false,
        val architecture: String = "",
        val chatTemplate: String = ""
    ) : ModelRuntimeState
    data class Error(
        val modelId: String,
        val displayName: String,
        val message: String
    ) : ModelRuntimeState
}

data class GenerationOutcome(
    val text: String,
    val thinking: String,
    val tokensGenerated: Int,
    val totalTokens: Int = 0,
    val tokensPerSecond: Float,
    val promptEvalMs: Long,
    val generateMs: Long,
    val wasCancelled: Boolean = false,
    val toolNotes: List<String> = emptyList(),
    val toolTrace: List<ToolExecutionRecord> = emptyList()
)

class LlamaResidentManager(
    private val context: Context,
    private val diagnostics: EngineDiagnostics
) {
    @OptIn(ExperimentalCoroutinesApi::class)
    private val nativeDispatcher = Dispatchers.IO.limitedParallelism(1)
    private val mutex = Mutex()

    private var loadedHandle: LlamaModel? = null
    private var loadedModelId: String? = null
    private var loadedFilePath: String? = null

    @Volatile
    private var activeIterator: LlamaIterator? = null

    @Volatile
    private var activeToolTaskId: Int = -1

    @Volatile
    private var cancelFlag: Boolean = false

    private val _state = MutableStateFlow<ModelRuntimeState>(ModelRuntimeState.Idle)
    val state: StateFlow<ModelRuntimeState> = _state.asStateFlow()

    @Volatile
    private var cachedSystemInfo: String = ""

    fun modelsDir(): File {
        val dir = File(context.getExternalFilesDir("models") ?: File(context.filesDir, "models"), "")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun getSystemInfo(): String {
        if (cachedSystemInfo.isBlank()) {
            val buildInfo = runCatching { LlamaModel.getLlamaCppBuildInfo() }.getOrElse { "" }
            val ver = runCatching { LlamaCppVersion.LLAMA_CPP_VERSION }.getOrElse { "b11887" }
            cachedSystemInfo = if (buildInfo.isNotBlank()) {
                "llama.cpp $ver · $buildInfo"
            } else {
                "llama.cpp $ver (ARM64 多指令集 CPU 调度 + KV 复用 + 流式)"
            }
        }
        return cachedSystemInfo
    }

    fun isRunning(modelId: String): Boolean {
        val s = _state.value
        return s is ModelRuntimeState.Ready && s.modelId == modelId && loadedHandle != null
    }

    fun activeModelId(): String? = (state.value as? ModelRuntimeState.Ready)?.modelId

    fun cancelActiveGeneration() {
        cancelFlag = true
        runCatching { activeIterator?.cancel() }
        val tid = activeToolTaskId
        val h = loadedHandle
        if (tid >= 0 && h != null) {
            net.ladenthin.llama.CancellableToolStream.cancelTask(h, tid)
        }
        diagnostics.log("CANCEL", "用户触发实时中断生成")
    }

    suspend fun loadModel(
        model: LocalModelEntity,
        defaults: PocketSettings,
        onStagedPath: suspend (String) -> Unit,
        onMmprojStagedPath: suspend (String) -> Unit = {},
        onCapabilitiesDetected: suspend (supportsThinking: Boolean, supportsVision: Boolean, arch: String) -> Unit = { _, _, _ -> },
        onMmprojStatus: (String) -> Unit = {}
    ): Result<String> = mutex.withLock {
        val ctx = (model.contextSize ?: defaults.contextSize).coerceIn(MIN_CONTEXT_SIZE, MAX_CONTEXT_SIZE)
        val threads = (model.threads ?: defaults.cpuThreads).coerceIn(1, 8)
        val temp = (model.temperature ?: defaults.temperature).coerceIn(0f, 2f)
        val topP = (model.topP ?: defaults.topP).coerceIn(0.05f, 1f)
        val topK = (model.topK ?: defaults.topK).coerceIn(1, 200)

        unloadLocked("切换新模型前释放旧模型内存")

        val file = stageIfNeeded(model).getOrElse { err ->
            val msg = err.message ?: "准备模型文件失败"
            diagnostics.log("STAGE_ERR", msg)
            _state.value = ModelRuntimeState.Error(model.id, model.displayName, msg)
            return@withLock Result.failure(err)
        }
        if (file.absolutePath != model.localFilePath) {
            onStagedPath(file.absolutePath)
        }

        val availMb = availableRamMb()
        if (model.estimatedRamMb > 0 && availMb in 1 until (model.estimatedRamMb + 200)) {
            diagnostics.log("RAM_WARN", "${model.displayName} 预计需 ${model.estimatedRamMb}MB，当前可用 ${availMb}MB")
        }

        _state.value = ModelRuntimeState.Loading(model.id, model.displayName, ctx, threads, 0)
        diagnostics.markInflight("加载模型 ${model.displayName} (ctx=$ctx, threads=$threads)")
        diagnostics.log("LOAD_START", "${model.displayName} -> ${file.name} (${file.length() / (1024 * 1024)}MB, ctx=$ctx, threads=$threads)")

        var lastPct = -1
        val progressCb = LoadProgressCallback { progress ->
            val pct = (progress * 100f).toInt().coerceIn(0, 100)
            if (pct != lastPct) {
                lastPct = pct
                _state.value = ModelRuntimeState.Loading(model.id, model.displayName, ctx, threads, pct)
            }
            true
        }

        var mmprojFile: File? = null
        if (model.mmprojPath.isNotBlank() || model.mmprojUri.isNotBlank()) {
            val stageRes = stageOptionalFile(
                modelId = model.id,
                displayName = "${model.displayName} 视觉组件",
                existingPath = model.mmprojPath,
                sourceUri = model.mmprojUri,
                fallbackName = "mmproj_${model.id.take(8)}.gguf"
            )
            mmprojFile = stageRes.getOrElse { err ->
                val warn = "视觉组件 mmproj 准备失败：${err.message ?: "无法读取文件"}"
                diagnostics.log("VISION_ERR", warn)
                onMmprojStatus(warn)
                null
            }
            if (mmprojFile != null && mmprojFile.absolutePath != model.mmprojPath) {
                onMmprojStagedPath(mmprojFile.absolutePath)
            }
        }

        val params = ModelParameters()
            .setModel(file.absolutePath)
            .setCtxSize(ctx)
            .setThreads(threads)
            .setThreadsBatch(threads)
            .setGpuLayers(0)
            .setParallel(1)
            .setFlashAttn(FlashAttn.AUTO)
            .setLoadMode(LoadMode.MMAP)
            .setCacheReuse(256)
            .setTemp(temp)
            .setTopP(topP)
            .setTopK(topK)
            .setReasoningFormat(ReasoningFormat.AUTO)
        if (mmprojFile != null) {
            params.setMmproj(mmprojFile.absolutePath)
                .setMmprojOffload(false)
            diagnostics.log("VISION", "已挂载 mmproj：${mmprojFile.name}")
        }

        return@withLock try {
            val t0 = SystemClock.elapsedRealtime()
            val handle = withContext(nativeDispatcher) {
                LlamaModel(params, progressCb)
            }
            val loadMs = SystemClock.elapsedRealtime() - t0
            diagnostics.clearInflight()

            val meta = runCatching { handle.modelMeta }.getOrNull()
            val chatTpl = meta?.chatTemplate.orEmpty()
            val hasTemplate = chatTpl.isNotBlank()
            val arch = meta?.architecture.orEmpty().ifBlank { model.architecture }
            val supportsThinking = model.supportsThinking || GgufMetadataReader.detectThinkingSupport(
                modelName = meta?.modelName.orEmpty().ifBlank { model.displayName },
                fileName = model.fileName,
                architecture = arch,
                chatTemplate = chatTpl
            )
            val engineVision = runCatching { handle.supportsVision() }.getOrDefault(false) ||
                (meta?.supportsVision() == true)
            val supportsVision = engineVision
            if (mmprojFile != null) {
                if (engineVision) {
                    onMmprojStatus("视觉组件已挂载并确认支持原生识图")
                } else {
                    val warn = "已读取视觉文件，但引擎未报告支持视觉，请确认 mmproj 是否与当前模型配套"
                    diagnostics.log("VISION_WARN", warn)
                    onMmprojStatus(warn)
                }
            }
            onCapabilitiesDetected(supportsThinking, supportsVision, arch)

            loadedHandle = handle
            loadedModelId = model.id
            loadedFilePath = file.absolutePath
            _state.value = ModelRuntimeState.Ready(
                modelId = model.id,
                displayName = model.displayName,
                filePath = file.absolutePath,
                contextSize = ctx,
                threads = threads,
                temperature = temp,
                topP = topP,
                topK = topK,
                hasChatTemplate = hasTemplate,
                supportsThinking = supportsThinking,
                supportsVision = supportsVision,
                architecture = arch,
                chatTemplate = chatTpl
            )
            diagnostics.log(
                "LOAD_OK",
                "${model.displayName} 常驻成功 (${loadMs}ms, arch=$arch, template=$hasTemplate, thinking=$supportsThinking, vision=$supportsVision, nCtxTrain=${meta?.nCtxTrain ?: 0})"
            )
            Result.success(file.absolutePath)
        } catch (t: Throwable) {
            diagnostics.clearInflight()
            val msg = when (t) {
                is OutOfMemoryError -> "内存不足，请尝试更小的量化模型或降低上下文窗口（如 2048）"
                is UnsatisfiedLinkError -> "原生推理库加载失败：${t.message ?: "ABI 不兼容"}"
                else -> "加载失败：${t.message ?: t::class.java.simpleName}"
            }
            Log.e("LlamaResident", msg, t)
            diagnostics.log("LOAD_ERR", msg)
            _state.value = ModelRuntimeState.Error(model.id, model.displayName, msg)
            Result.failure(IllegalStateException(msg, t))
        }
    }

    suspend fun unload(reason: String) = mutex.withLock {
        cancelActiveGeneration()
        unloadLocked(reason)
    }

    private suspend fun unloadLocked(reason: String) {
        val h = loadedHandle
        loadedHandle = null
        loadedModelId = null
        loadedFilePath = null
        if (h != null) {
            runCatching { withContext(nativeDispatcher) { h.close() } }
                .onFailure { diagnostics.log("UNLOAD_ERR", it.message ?: "release failed") }
            diagnostics.log("UNLOAD", "已释放内存（文件保留）：$reason")
        }
        _state.value = ModelRuntimeState.Idle
    }

    suspend fun streamChat(
        model: LocalModelEntity,
        messages: List<ChatMessage>,
        temperature: Float,
        topP: Float,
        topK: Int,
        maxTokens: Int,
        stopWords: List<String>,
        enableThinking: Boolean,
        showThinking: Boolean,
        onDelta: (displayBody: String, displayThinking: String, tokensEst: Int, decodeTps: Float, silentThinking: Boolean) -> Unit
    ): Result<GenerationOutcome> = mutex.withLock {
        val h = loadedHandle
        if (h == null || loadedModelId != model.id) {
            return@withLock Result.failure(IllegalStateException("本地模型尚未加载。请先在「模型」页点击「加载」。"))
        }

        cancelFlag = false
        val inferParams = InferenceParameters.empty()
            .withMessages(messages)
            .withCachePrompt(true)
            .withCacheReuse(256)
            .withNPredict(maxTokens.coerceIn(MIN_MAX_TOKENS, MAX_MAX_TOKENS))
            .withTemperature(temperature.coerceIn(0f, 2f))
            .withTopP(topP.coerceIn(0.05f, 1f))
            .withTopK(topK.coerceIn(1, 200))
            .withRepeatPenalty(1.05f)
            .withReasoningFormat(if (enableThinking) ReasoningFormat.AUTO else ReasoningFormat.NONE)
            .withReasoningBudgetTokens(if (enableThinking) -1 else 0)
            .withChatTemplateKwargs(mapOf("enable_thinking" to enableThinking.toString()))
            .withStream(true)
        if (stopWords.isNotEmpty()) {
            inferParams.withStopStrings(*stopWords.toTypedArray())
        }

        diagnostics.markInflight("流式对话 ${model.displayName} (maxTokens=$maxTokens, thinking=$enableThinking)")
        val startMs = SystemClock.elapsedRealtime()
        var firstTokenMs = 0L
        var lastUiEmitMs = 0L
        var chunks = 0
        val rawBuilder = StringBuilder()

        return@withLock try {
            withContext(nativeDispatcher) {
                h.generateChat(inferParams).use { iterable ->
                    val it = iterable.iterator()
                    activeIterator = it
                    try {
                        while (it.hasNext() && !cancelFlag) {
                            val out = it.next()
                            val piece = out.text ?: ""
                            if (piece.isNotEmpty()) {
                                val now = SystemClock.elapsedRealtime()
                                if (firstTokenMs == 0L) firstTokenMs = now
                                rawBuilder.append(piece)
                                chunks++
                                if (now - lastUiEmitMs >= 45L || out.stop) {
                                    lastUiEmitMs = now
                                    val decodeMs = (now - firstTokenMs).coerceAtLeast(1L)
                                    val tps = chunks / (decodeMs / 1000f)
                                    val cleaned = trimStops(rawBuilder.toString(), stopWords)
                                    val (think, body) = extractThinking(cleaned)
                                    val visibleThink = if (enableThinking && showThinking) think else ""
                                    val silentThinking = !showThinking && think.isNotBlank() && body.isBlank()
                                    onDelta(body, visibleThink, chunks, tps, silentThinking)
                                }
                            }
                            if (out.stop) break
                        }
                    } finally {
                        activeIterator = null
                    }
                }
            }
            diagnostics.clearInflight()

            val endMs = SystemClock.elapsedRealtime()
            val promptEvalMs = if (firstTokenMs > 0L) (firstTokenMs - startMs) else (endMs - startMs)
            val generateMs = if (firstTokenMs > 0L) (endMs - firstTokenMs).coerceAtLeast(1L) else 0L
            val decodeTps = if (generateMs > 0L && chunks > 0) chunks / (generateMs / 1000f) else 0f
            val cleaned = trimStops(rawBuilder.toString(), stopWords)
            val (thinking, body) = extractThinking(cleaned)
            val storedThinking = if (enableThinking && showThinking) thinking else ""

            diagnostics.log(
                if (cancelFlag) "CHAT_STOP" else "CHAT_OK",
                "tok=$chunks, ${String.format("%.1f", decodeTps)} tok/s, ttft=${promptEvalMs}ms, gen=${generateMs}ms, think=${enableThinking}"
            )
            val estPromptTok = messages.sumOf { it.content?.length ?: 0 } / 3
            Result.success(
                GenerationOutcome(
                    text = if (body.isBlank() && storedThinking.isBlank()) {
                        if (cancelFlag) "（已停止生成）" else "（模型未返回可见文本，请尝试重新生成或开启思考模式）"
                    } else {
                        body.ifBlank { "（仅输出了思考过程，可展开查看）" }
                    },
                    thinking = storedThinking,
                    tokensGenerated = chunks,
                    totalTokens = estPromptTok + chunks,
                    tokensPerSecond = decodeTps,
                    promptEvalMs = promptEvalMs,
                    generateMs = generateMs,
                    wasCancelled = cancelFlag
                )
            )
        } catch (t: Throwable) {
            diagnostics.clearInflight()
            if (cancelFlag) {
                val endMs = SystemClock.elapsedRealtime()
                val promptEvalMs = if (firstTokenMs > 0L) (firstTokenMs - startMs) else (endMs - startMs)
                val generateMs = if (firstTokenMs > 0L) (endMs - firstTokenMs).coerceAtLeast(1L) else 0L
                val decodeTps = if (generateMs > 0L && chunks > 0) chunks / (generateMs / 1000f) else 0f
                val (thinking, body) = extractThinking(trimStops(rawBuilder.toString(), stopWords))
                val storedThinking = if (enableThinking && showThinking) thinking else ""
                return@withLock Result.success(
                    GenerationOutcome(
                        text = body.ifBlank { "（已停止生成）" },
                        thinking = storedThinking,
                        tokensGenerated = chunks,
                        tokensPerSecond = decodeTps,
                        promptEvalMs = promptEvalMs,
                        generateMs = generateMs,
                        wasCancelled = true
                    )
                )
            }
            val msg = "生成失败：${t.message ?: t::class.java.simpleName}"
            diagnostics.log("CHAT_ERR", msg)
            Result.failure(IllegalStateException(msg, t))
        } finally {
            activeIterator = null
        }
    }

    /**
     * Real-time streaming & cancellable multi-round tool calling using llama.cpp's native
     * streaming task API (supports immediate stop via LlamaModel.cancelCompletion(taskId)).
     */
    suspend fun chatWithTools(
        model: LocalModelEntity,
        messages: List<ChatMessage>,
        temperature: Float,
        topP: Float,
        topK: Int,
        maxTokens: Int,
        stopWords: List<String>,
        enableThinking: Boolean,
        showThinking: Boolean,
        toolDefinitions: List<ToolDefinition>,
        toolHandlers: Map<String, ToolHandler>,
        maxToolRounds: Int = 24,
        unlimitedTokens: Boolean = true,
        minP: Float = 0.05f,
        toolNotes: MutableList<String> = mutableListOf(),
        hasRemainingPlanSteps: (() -> Boolean)? = null,
        remainingPlanPrompt: (() -> String)? = null,
        planFingerprint: (() -> String)? = null,
        watchdog: ExecutionWatchdog = ExecutionWatchdog(),
        onStatusUpdate: ((phase: String, elapsedSec: Int, idleSec: Int, errorCount: Int) -> Unit)? = null,
        onDelta: (displayBody: String, displayThinking: String, tokensEst: Int, decodeTps: Float, silentThinking: Boolean) -> Unit = { _, _, _, _, _ -> }
    ): Result<GenerationOutcome> = mutex.withLock {
        val h = loadedHandle
        if (h == null || loadedModelId != model.id) {
            return@withLock Result.failure(IllegalStateException("本地模型尚未加载。请先在「模型」页点击「加载」。"))
        }

        cancelFlag = false
        var watchdogAborted = false
        val safeRounds = maxToolRounds.coerceIn(1, 32)
        val readyMeta = _state.value as? ModelRuntimeState.Ready
        val modelSupportsThink = model.supportsThinking || (readyMeta?.supportsThinking == true)
        val hasNativeTpl = readyMeta?.hasChatTemplate ?: true
        val modelArch = readyMeta?.architecture.orEmpty().ifBlank { model.architecture }
        val chatTpl = readyMeta?.chatTemplate.orEmpty()
        val dialect = UnifiedToolCallAdapter.detectDialect(
            architecture = modelArch,
            displayName = model.displayName,
            fileName = model.fileName,
            chatTemplate = chatTpl
        )
        val nativeTemplateRendersToolCalls = UnifiedToolCallAdapter.templateSupportsNativeToolCalls(dialect, chatTpl)
        val protocolHint = UnifiedToolCallAdapter.buildProtocolHint(
            dialect = dialect,
            hasNativeTemplate = hasNativeTpl,
            tools = toolDefinitions
        )
        diagnostics.log("TOOL_ADAPT", "model=${model.displayName}, dialect=${dialect.name}, nativeTpl=$hasNativeTpl, nativeCalls=$nativeTemplateRendersToolCalls, think=$modelSupportsThink")

        val effectiveMessages = if (protocolHint.isNotBlank()) {
            val idxSys = messages.indexOfFirst { it.role == "system" }
            if (idxSys >= 0) {
                messages.mapIndexed { i, m ->
                    if (i == idxSys) ChatMessage("system", "${m.content.orEmpty()}\n\n$protocolHint".trim()) else m
                }
            } else {
                listOf(ChatMessage("system", protocolHint)) + messages
            }
        } else {
            messages
        }

        var req = ChatRequest.empty()
            .withMaxToolRounds(safeRounds)
            .withToolChoice("auto")
            .withInferenceCustomizer { p ->
                val nPred = if (unlimitedTokens) -1 else maxTokens.coerceIn(MIN_MAX_TOKENS, MAX_MAX_TOKENS)
                var base = p.withCachePrompt(true)
                    .withCacheReuse(256)
                    .withNPredict(nPred)
                    .withTemperature(temperature.coerceIn(0f, 2f))
                    .withTopP(topP.coerceIn(0.05f, 1f))
                    .withTopK(topK.coerceIn(1, 200))
                    .withRepeatPenalty(1.05f)
                    .withReasoningFormat(if (enableThinking && modelSupportsThink) ReasoningFormat.AUTO else ReasoningFormat.NONE)
                    .withReasoningBudgetTokens(if (enableThinking && modelSupportsThink) -1 else 0)
                if (modelSupportsThink) {
                    base = base.withChatTemplateKwargs(mapOf("enable_thinking" to enableThinking.toString()))
                }
                if (stopWords.isNotEmpty()) base.withStopStrings(*stopWords.toTypedArray()) else base
            }
        effectiveMessages.forEach { req = req.appendMessage(it) }
        toolDefinitions.forEach { req = req.appendTool(it) }

        val capLabel = if (unlimitedTokens) "不限" else maxTokens.toString()
        diagnostics.markInflight("工具对话 ${model.displayName} (${dialect.label}, tok上限=$capLabel)")
        val t0 = SystemClock.elapsedRealtime()
        var firstTokMs = 0L
        var lastEmitMs = 0L
        var totalChunks = 0
        var totalPromptMs = 0L
        var totalGenMs = 0L
        var totalPromptN = 0
        var totalPredN = 0
        var lastTps = 0f
        val allReasoning = StringBuilder()
        var finalRawContent = ""
        var lastToolName = ""
        var lastToolOutput = ""
        val executedTrace = mutableListOf<ToolExecutionRecord>()
        watchdog.start("正在理解指令")

        return@withLock coroutineScope {
            val monitorJob = launch(Dispatchers.Default) {
                while (isActive && !cancelFlag) {
                    delay(2000L)
                    if (cancelFlag) break
                    val snap = watchdog.snapshot()
                    onStatusUpdate?.invoke(snap.phase, snap.elapsedSeconds, snap.idleSeconds, snap.errorCount)
                    if (snap.shouldAbort) {
                        watchdogAborted = true
                        diagnostics.log(
                            "WATCHDOG_ABORT",
                            "长时间空闲(${snap.idleSeconds}s)且存在报错(${snap.errorCount})：${snap.lastError}"
                        )
                        cancelActiveGeneration()
                        break
                    }
                }
            }

            try {
                var needsFinalReplyRound = false
                var consecutiveNoProgressNudges = 0
                var lastNudgeFingerprint = ""
                var round = 0
                val knownTools = toolHandlers.keys
                while (round < safeRounds) {
                    round++
                    if (cancelFlag) break
                    watchdog.recordActivity(if (round == 1) "正在理解指令" else "正在处理下一步")
                    val roundContent = StringBuilder()
                    val roundReasoning = StringBuilder()
                    val res = withContext(nativeDispatcher) {
                        net.ladenthin.llama.CancellableToolStream.streamRound(
                            model = h,
                            request = req,
                            isCancelled = { cancelFlag },
                            onTaskStarted = { tid -> activeToolTaskId = tid },
                            onTaskFinished = { activeToolTaskId = -1 },
                            onTextDelta = { piece ->
                                val now = SystemClock.elapsedRealtime()
                                if (firstTokMs == 0L) firstTokMs = now
                                watchdog.recordActivity("正在生成回答")
                                roundContent.append(piece)
                                totalChunks++
                                if (now - lastEmitMs >= 50L) {
                                    lastEmitMs = now
                                    val decodeMs = (now - firstTokMs).coerceAtLeast(1L)
                                    val tps = totalChunks / (decodeMs / 1000f)
                                    val cleaned = trimStops(roundContent.toString(), stopWords)
                                    val (think, body) = extractThinking(cleaned)
                                    val combinedThink = (allReasoning.toString() + think + roundReasoning.toString()).trim()
                                    val visibleThink = if (enableThinking && showThinking) combinedThink else ""
                                    val silent = !showThinking && combinedThink.isNotBlank() && body.isBlank()
                                    onDelta(body, visibleThink, totalChunks, tps, silent)
                                }
                            },
                            onReasoningDelta = { rPiece ->
                                val now = SystemClock.elapsedRealtime()
                                if (firstTokMs == 0L) firstTokMs = now
                                watchdog.recordActivity("正在思考分析")
                                roundReasoning.append(rPiece)
                                totalChunks++
                                if (now - lastEmitMs >= 60L) {
                                    lastEmitMs = now
                                    val decodeMs = (now - firstTokMs).coerceAtLeast(1L)
                                    val tps = totalChunks / (decodeMs / 1000f)
                                    val cleaned = trimStops(roundContent.toString(), stopWords)
                                    val (think, body) = extractThinking(cleaned)
                                    val combinedThink = (allReasoning.toString() + roundReasoning.toString() + think).trim()
                                    val visibleThink = if (enableThinking && showThinking) combinedThink else ""
                                    val silent = !showThinking && combinedThink.isNotBlank() && body.isBlank()
                                    onDelta(body, visibleThink, totalChunks, tps, silent)
                                }
                            },
                            unlimitedTokens = unlimitedTokens,
                            minP = minP
                        )
                    }

                    totalPromptMs += res.promptMs
                    totalGenMs += res.predictedMs
                    totalPromptN += res.promptN
                    totalPredN += res.predictedN
                    if (res.predictedPerSecond > 0f) lastTps = res.predictedPerSecond
                    if (res.reasoning.isNotBlank()) allReasoning.append(res.reasoning).append('\n')
                    finalRawContent = res.content

                    if (cancelFlag || res.cancelled) break

                    // Native calls first; if empty, run UnifiedToolCallAdapter fallback parser for Hermes/Qwen/Llama3/Mistral.
                    var usedFallbackParser = false
                    val effectiveCalls = if (res.toolCalls.isNotEmpty()) {
                        res.toolCalls
                    } else {
                        val fb = UnifiedToolCallAdapter.extractFallbackToolCalls(res.content, knownTools)
                        if (fb.toolCalls.isNotEmpty()) {
                            usedFallbackParser = true
                            finalRawContent = fb.cleanedText
                            diagnostics.log("TOOL_FALLBACK", "r$round (${dialect.name}): 从文本解析出 ${fb.toolCalls.size} 个调用")
                        }
                        fb.toolCalls
                    }

                    if (effectiveCalls.isEmpty()) {
                        // If a multi-step TaskPlan still has unfinished items, nudge the model to continue executing tools.
                        val stillPending = hasRemainingPlanSteps?.invoke() == true
                        if (stillPending && remainingPlanPrompt != null && round < safeRounds) {
                            val fp = planFingerprint?.invoke().orEmpty()
                            if (fp != lastNudgeFingerprint) {
                                consecutiveNoProgressNudges = 0
                                lastNudgeFingerprint = fp
                            }
                            if (consecutiveNoProgressNudges < 2) {
                                consecutiveNoProgressNudges++
                                val nudge = remainingPlanPrompt()
                                diagnostics.log("PLAN_NUDGE", "r$round: 检测到未完成计划步骤，自动续跑 (#$consecutiveNoProgressNudges)")
                                if (res.content.isNotBlank()) {
                                    req = req.appendMessage(ChatMessage("assistant", res.content))
                                }
                                req = req.appendMessage(ChatMessage("user", nudge))
                                needsFinalReplyRound = true
                                continue
                            }
                        }

                        val (_, checkBody) = extractThinking(trimStops(res.content, stopWords))
                        if (checkBody.isBlank() && toolNotes.isNotEmpty()) {
                            diagnostics.log("EMPTY_AFTER_TOOL", "r$round: 工具已执行但模型未输出可见正文，触发自动补答")
                            needsFinalReplyRound = true
                        } else {
                            needsFinalReplyRound = false
                        }
                        diagnostics.log("TOOL_ROUND", "r$round: 模型未调用工具 (len=${res.content.length})")
                        break
                    }

                    needsFinalReplyRound = true
                    var madeRealProgress = false
                    diagnostics.log(
                        "TOOL_ROUND",
                        "r$round: 调用 ${effectiveCalls.joinToString { "${it.name}(${it.argumentsJson.take(120)})" }}"
                    )
                    val preserveAsNativeToolCalls = !usedFallbackParser && nativeTemplateRendersToolCalls
                    if (preserveAsNativeToolCalls) {
                        req = req.appendMessage(ChatMessage.assistantToolCalls(res.content, effectiveCalls))
                    } else {
                        val assistantCallContent = if (usedFallbackParser && res.content.isNotBlank()) {
                            res.content
                        } else {
                            UnifiedToolCallAdapter.formatAssistantToolCallsText(dialect, res.content, effectiveCalls)
                        }
                        req = req.appendMessage(ChatMessage("assistant", assistantCallContent))
                    }
                    for (tc in effectiveCalls) {
                        if (cancelFlag) break
                        watchdog.recordActivity("正在执行：${tc.name}")
                        val handler = toolHandlers[tc.name]
                        val toolOutput = if (handler == null) {
                            val err = """{"error":"未知工具：${tc.name}"}"""
                            toolNotes.add("✗ 未知工具：${tc.name}")
                            watchdog.recordError("未知工具：${tc.name}")
                            err
                        } else {
                            runCatching {
                                withContext(Dispatchers.IO) { handler.invoke(tc.argumentsJson) }
                            }.getOrElse { err ->
                                val msg = (err.message ?: "工具执行失败").replace("\"", "'")
                                toolNotes.add("✗ ${tc.name} 异常：$msg")
                                watchdog.recordError("${tc.name}: $msg")
                                """{"error":"$msg"}"""
                            }
                        }
                        lastToolName = tc.name
                        lastToolOutput = toolOutput
                        executedTrace.add(
                            ToolExecutionRecord(
                                id = tc.id,
                                name = tc.name,
                                argumentsJson = tc.argumentsJson,
                                resultCompact = toolOutput.take(400)
                            )
                        )
                        if (toolOutput.contains("\"error\"") && !toolOutput.contains("\"status\":\"ok\"")) {
                            watchdog.recordError("${tc.name}: ${toolOutput.take(120)}")
                        } else {
                            madeRealProgress = true
                            watchdog.clearErrorsOnProgress()
                        }
                        watchdog.recordActivity("已完成：${tc.name}")
                        diagnostics.log("TOOL_RESULT", "${tc.name} -> ${toolOutput.take(200)}")
                        if (preserveAsNativeToolCalls) {
                            req = req.appendMessage(ChatMessage.toolResult(tc.id, toolOutput))
                        } else {
                            req = req.appendMessage(
                                ChatMessage("user", UnifiedToolCallAdapter.formatFallbackToolResponse(tc.name, toolOutput))
                            )
                        }
                    }
                    if (madeRealProgress) {
                        consecutiveNoProgressNudges = 0
                    }
                }

                // Single recovery/summary round when tools ran on the final round OR model returned empty/thinking-only text.
                if (needsFinalReplyRound && !cancelFlag) {
                    watchdog.recordActivity("正在整理最终回答")
                    val summaryReq = req
                        .appendMessage(ChatMessage("user", "请直接基于上面的工具执行结果用简洁中文回答用户。"))
                        .withToolChoice("none")
                        .withInferenceCustomizer { p ->
                            var base = p.withCachePrompt(true)
                                .withCacheReuse(256)
                                .withNPredict(if (unlimitedTokens) -1 else maxTokens.coerceIn(MIN_MAX_TOKENS, MAX_MAX_TOKENS))
                                .withTemperature(temperature.coerceIn(0f, 2f))
                                .withTopP(topP.coerceIn(0.05f, 1f))
                                .withTopK(topK.coerceIn(1, 200))
                                .withRepeatPenalty(1.05f)
                                .withReasoningFormat(ReasoningFormat.NONE)
                                .withReasoningBudgetTokens(0)
                            if (modelSupportsThink) {
                                base = base.withChatTemplateKwargs(mapOf("enable_thinking" to "false"))
                            }
                            if (stopWords.isNotEmpty()) base.withStopStrings(*stopWords.toTypedArray()) else base
                        }
                    val roundContent = StringBuilder()
                    val res = withContext(nativeDispatcher) {
                        net.ladenthin.llama.CancellableToolStream.streamRound(
                            model = h,
                            request = summaryReq,
                            isCancelled = { cancelFlag },
                            onTaskStarted = { tid -> activeToolTaskId = tid },
                            onTaskFinished = { activeToolTaskId = -1 },
                            onTextDelta = { piece ->
                                val now = SystemClock.elapsedRealtime()
                                if (firstTokMs == 0L) firstTokMs = now
                                watchdog.recordActivity("正在整理最终回答")
                                roundContent.append(piece)
                                totalChunks++
                                if (now - lastEmitMs >= 50L) {
                                    lastEmitMs = now
                                    val decodeMs = (now - firstTokMs).coerceAtLeast(1L)
                                    val tps = totalChunks / (decodeMs / 1000f)
                                    val cleaned = trimStops(roundContent.toString(), stopWords)
                                    val (_, body) = extractThinking(cleaned)
                                    onDelta(body, if (enableThinking && showThinking) allReasoning.toString().trim() else "", totalChunks, tps, false)
                                }
                            },
                            onReasoningDelta = { watchdog.recordActivity("正在整理最终回答") },
                            unlimitedTokens = unlimitedTokens,
                            minP = minP
                        )
                    }
                    totalPromptMs += res.promptMs
                    totalGenMs += res.predictedMs
                    totalPromptN += res.promptN
                    totalPredN += res.predictedN
                    if (res.predictedPerSecond > 0f) lastTps = res.predictedPerSecond
                    if (res.content.isNotBlank()) finalRawContent = res.content
                }

                val wallMs = (SystemClock.elapsedRealtime() - t0).coerceAtLeast(1L)
                diagnostics.clearInflight()

                val cleaned = trimStops(finalRawContent, stopWords)
                val (thinkingFromBody, body) = extractThinking(cleaned)
                val mergedThinking = listOf(allReasoning.toString().trim(), thinkingFromBody)
                    .filter { it.isNotBlank() }.joinToString("\n\n")
                val storedThinking = if (enableThinking && showThinking) mergedThinking else ""

                val predN = if (totalPredN > 0) totalPredN else totalChunks
                val totalTok = if (totalPromptN > 0) totalPromptN + predN
                else predN + (effectiveMessages.sumOf { it.content?.length ?: 0 } / 3)
                val genMs = if (totalGenMs > 0L) totalGenMs else wallMs
                val decTps = if (lastTps > 0f) lastTps else if (genMs > 0L && predN > 0) predN / (genMs / 1000f) else 0f

                val statusTag = when {
                    watchdogAborted -> "WATCHDOG_ABORT"
                    cancelFlag -> "TOOL_CHAT_STOP"
                    else -> "TOOL_CHAT_OK"
                }
                diagnostics.log(statusTag, "tools=${toolNotes.size}, out=$predN, total=$totalTok, ${String.format("%.1f", decTps)} tok/s")

                val fallbackText = when {
                    watchdogAborted -> "（任务长时间空闲且存在报错，已由监视器中断：${watchdog.snapshot().lastError}）"
                    body.isNotBlank() -> body
                    cancelFlag -> "（已停止生成）"
                    lastToolOutput.isNotBlank() -> formatFallbackFromToolOutput(lastToolName, lastToolOutput)
                    else -> "（模型未返回可见文本，请重试）"
                }
                Result.success(
                    GenerationOutcome(
                        text = fallbackText,
                        thinking = storedThinking,
                        tokensGenerated = predN,
                        totalTokens = totalTok,
                        tokensPerSecond = decTps,
                        promptEvalMs = totalPromptMs,
                        generateMs = genMs,
                        wasCancelled = cancelFlag,
                        toolNotes = toolNotes.toList(),
                        toolTrace = executedTrace.toList()
                    )
                )
            } catch (t: Throwable) {
                diagnostics.clearInflight()
                if (cancelFlag || watchdogAborted) {
                    val cleaned = trimStops(finalRawContent, stopWords)
                    val (thinking, body) = extractThinking(cleaned)
                    val storedThinking = if (enableThinking && showThinking) {
                        (allReasoning.toString().trim() + "\n" + thinking).trim()
                    } else ""
                    val abortNote = if (watchdogAborted) {
                        "（任务长时间空闲且存在报错，已自动中断：${watchdog.snapshot().lastError}）"
                    } else {
                        "（已停止生成）"
                    }
                    return@coroutineScope Result.success(
                        GenerationOutcome(
                            text = body.ifBlank { abortNote },
                            thinking = storedThinking,
                            tokensGenerated = totalChunks,
                            totalTokens = totalPromptN + totalChunks,
                            tokensPerSecond = lastTps,
                            promptEvalMs = totalPromptMs,
                            generateMs = (SystemClock.elapsedRealtime() - t0).coerceAtLeast(1L),
                            wasCancelled = true,
                            toolNotes = toolNotes.toList(),
                            toolTrace = executedTrace.toList()
                        )
                    )
                }
                val msg = "工具对话失败：${t.message ?: t::class.java.simpleName}"
                watchdog.recordError(msg)
                diagnostics.log("TOOL_CHAT_ERR", msg)
                Result.failure(IllegalStateException(msg, t))
            } finally {
                monitorJob.cancel()
                activeToolTaskId = -1
            }
        }
    }

    private fun formatFallbackFromToolOutput(toolName: String, rawJson: String): String =
        runCatching {
            val obj = org.json.JSONObject(rawJson)
            if (obj.has("error")) {
                "工具 $toolName 返回错误：${obj.optString("error")}"
            } else if (toolName == "ws_list") {
                val arr = obj.optJSONArray("entries")
                if (arr == null || arr.length() == 0) {
                    "当前目录为空。"
                } else {
                    val items = (0 until arr.length()).mapNotNull { idx ->
                        val e = arr.optJSONObject(idx) ?: return@mapNotNull null
                        val suffix = if (e.optString("type") == "dir") "/" else ""
                        "- ${e.optString("name")}$suffix"
                    }
                    "已读取目录内容：\n" + items.joinToString("\n")
                }
            } else {
                "工具 $toolName 已执行完成：${rawJson.take(500)}"
            }
        }.getOrElse { "工具 $toolName 已执行完成：${rawJson.take(400)}" }

    suspend fun runBenchmark(model: LocalModelEntity): Result<BenchmarkEntity> = mutex.withLock {
        val h = loadedHandle
        val ready = _state.value as? ModelRuntimeState.Ready
        if (h == null || ready == null || loadedModelId != model.id) {
            return@withLock Result.failure(IllegalStateException("请先加载一个模型后再运行基准测试。"))
        }
        val req = ChatRequest.empty()
            .appendMessage("system", "You are a concise assistant.")
            .appendMessage("user", "请用简短清晰的中文列出三个提高专注力的实用方法，每条不超过一句话。")
            .withInferenceCustomizer { p ->
                p.withNPredict(64)
                    .withTemperature(0.0f)
                    .withCachePrompt(false)
                    .withReasoningBudgetTokens(0)
                    .withChatTemplateKwargs(mapOf("enable_thinking" to "false"))
            }

        return@withLock try {
            diagnostics.markInflight("基准测试 ${model.displayName}")
            val t0 = SystemClock.elapsedRealtime()
            val resp = withContext(nativeDispatcher) { h.chat(req) }
            val wallMs = (SystemClock.elapsedRealtime() - t0).coerceAtLeast(1L)
            diagnostics.clearInflight()

            val timings = resp.timings
            val promptN = (timings?.promptN ?: 0L).toInt().takeIf { it > 0 } ?: 32
            val predN = (timings?.predictedN ?: 0L).toInt().takeIf { it > 0 }
                ?: (resp.usage?.completionTokens?.toInt() ?: 0)
            val ppMs = (timings?.promptMs ?: 0.0).toLong().takeIf { it > 0L } ?: 0L
            val genMs = (timings?.predictedMs ?: 0.0).toLong().takeIf { it > 0L } ?: wallMs
            val ppTps = (timings?.promptPerSecond ?: 0.0).toFloat()
                .takeIf { it > 0f } ?: if (ppMs > 0L) promptN / (ppMs / 1000f) else 0f
            val decTps = (timings?.predictedPerSecond ?: 0.0).toFloat()
                .takeIf { it > 0f } ?: if (genMs > 0L && predN > 0) predN / (genMs / 1000f) else 0f

            diagnostics.log(
                "BENCH_OK",
                "pp=${String.format("%.1f", ppTps)} tok/s (${ppMs}ms), dec=${String.format("%.1f", decTps)} tok/s (${genMs}ms, $predN tok)"
            )
            Result.success(
                BenchmarkEntity(
                    modelName = model.displayName,
                    quantization = model.quantization,
                    contextSize = ready.contextSize,
                    threads = ready.threads,
                    promptTokensEst = promptN,
                    tokensGenerated = predN,
                    promptEvalMs = ppMs,
                    generateMs = genMs,
                    promptEvalTps = ppTps,
                    decodeTps = decTps
                )
            )
        } catch (t: Throwable) {
            diagnostics.clearInflight()
            Result.failure(IllegalStateException("基准测试失败：${t.message ?: t::class.java.simpleName}", t))
        }
    }

    fun deleteCachedCopyIfOwned(model: LocalModelEntity) {
        if (model.localFilePath.isBlank()) return
        val dir = modelsDir()
        val f = File(model.localFilePath)
        if (f.exists() && f.canonicalPath.startsWith(dir.canonicalPath)) {
            runCatching { f.delete() }
        }
    }

    fun storageUsedBytes(): Long {
        return runCatching {
            modelsDir().listFiles()?.filter { it.isFile }?.sumOf { it.length() } ?: 0L
        }.getOrDefault(0L)
    }

    private suspend fun stageIfNeeded(model: LocalModelEntity): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            if (model.localFilePath.isNotBlank()) {
                val f = File(model.localFilePath)
                if (f.exists() && f.length() > 1024L && (model.sizeBytes <= 0L || f.length() == model.sizeBytes)) {
                    return@runCatching f
                }
            }
            if (model.sourceUri.isBlank()) error("本地模型文件不存在，请重新导入或下载。")

            val dir = modelsDir()
            val safeName = model.fileName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
            val target = File(dir, safeName)
            if (target.exists() && target.length() > 1024L && (model.sizeBytes <= 0L || target.length() == model.sizeBytes)) {
                return@runCatching target
            }

            if (model.sizeBytes > 0L) {
                val free = StatFs(dir.absolutePath).availableBytes
                val need = model.sizeBytes + 250L * 1024L * 1024L
                if (free < need) {
                    error("存储空间不足（剩余 ${free / (1024 * 1024)}MB，需要 ${need / (1024 * 1024)}MB）")
                }
            }

            val part = File(dir, "$safeName.part")
            if (part.exists()) part.delete()
            val totalMb = if (model.sizeBytes > 0L) (model.sizeBytes / (1024L * 1024L)).toInt().coerceAtLeast(1) else 0
            var copied = 0L
            var lastKey = -1
            val input = context.contentResolver.openInputStream(Uri.parse(model.sourceUri))
                ?: error("无法读取该文件 URI（授权可能已过期），请重新导入。")

            _state.value = ModelRuntimeState.Copying(model.id, model.displayName, if (totalMb > 0) 0 else -1, 0, totalMb)
            try {
                input.use { ins ->
                    FileOutputStream(part).use { outs ->
                        val buf = ByteArray(512 * 1024)
                        while (true) {
                            val r = ins.read(buf)
                            if (r <= 0) break
                            outs.write(buf, 0, r)
                            copied += r
                            val mb = (copied / (1024L * 1024L)).toInt()
                            val pct = if (totalMb > 0) ((copied * 100L) / model.sizeBytes).toInt().coerceIn(0, 99) else -1
                            val key = if (totalMb > 0) pct else mb / 25
                            if (key != lastKey) {
                                lastKey = key
                                _state.value = ModelRuntimeState.Copying(model.id, model.displayName, pct, mb, totalMb)
                            }
                        }
                        outs.flush()
                    }
                }
            } catch (t: Throwable) {
                part.delete()
                throw t
            }
            if (target.exists()) target.delete()
            if (!part.renameTo(target)) {
                part.copyTo(target, overwrite = true)
                part.delete()
            }
            target
        }
    }

    private suspend fun stageOptionalFile(
        modelId: String,
        displayName: String,
        existingPath: String,
        sourceUri: String,
        fallbackName: String
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            if (existingPath.isNotBlank()) {
                val f = File(existingPath)
                if (f.exists() && f.length() > 1024L) return@runCatching f
            }
            if (sourceUri.isBlank()) error("未指定 mmproj 文件")
            val dir = modelsDir()
            val target = File(dir, fallbackName.replace(Regex("[^a-zA-Z0-9._-]"), "_"))
            if (target.exists() && target.length() > 1024L) return@runCatching target
            val input = context.contentResolver.openInputStream(Uri.parse(sourceUri))
                ?: error("无法读取 mmproj 文件 URI")
            val part = File(dir, "${target.name}.part")
            if (part.exists()) part.delete()
            var copied = 0L
            var lastMbBucket = -1
            _state.value = ModelRuntimeState.Copying(modelId, displayName, -1, 0, 0)
            try {
                input.use { ins ->
                    FileOutputStream(part).use { outs ->
                        val buf = ByteArray(512 * 1024)
                        while (true) {
                            val r = ins.read(buf)
                            if (r <= 0) break
                            outs.write(buf, 0, r)
                            copied += r
                            val mb = (copied / (1024L * 1024L)).toInt()
                            val bucket = mb / 20
                            if (bucket != lastMbBucket) {
                                lastMbBucket = bucket
                                _state.value = ModelRuntimeState.Copying(modelId, displayName, -1, mb, 0)
                            }
                        }
                        outs.flush()
                    }
                }
            } catch (t: Throwable) {
                part.delete()
                throw t
            }
            if (target.exists()) target.delete()
            if (!part.renameTo(target)) {
                part.copyTo(target, overwrite = true)
                part.delete()
            }
            target
        }
    }

    private fun availableRamMb(): Int = runCatching {
        val am = context.getSystemService(ActivityManager::class.java)
        val info = ActivityManager.MemoryInfo()
        am?.getMemoryInfo(info)
        (info.availMem / (1024L * 1024L)).toInt()
    }.getOrDefault(0)

    companion object {
        const val MIN_CONTEXT_SIZE = 512
        const val MAX_CONTEXT_SIZE = 60_000
        const val MIN_MAX_TOKENS = 64
        const val MAX_MAX_TOKENS = 60_000

        private val THINK_REGEX = Regex(
            """<think>(.*?)</think>|<\|channel>thought(.*?)<channel\|>""",
            setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
        )

        fun extractThinking(raw: String): Pair<String, String> {
            val thoughts = mutableListOf<String>()
            var body = THINK_REGEX.replace(raw) { m ->
                val p = (m.groupValues[1].ifBlank { m.groupValues[2] }).trim()
                if (p.isNotEmpty()) thoughts.add(p)
                ""
            }
            val openThink = body.indexOf("<think>", ignoreCase = true)
            if (openThink >= 0 && body.indexOf("</think>", openThink, ignoreCase = true) < 0) {
                thoughts.add(body.substring(openThink + 7).trim())
                body = body.substring(0, openThink)
            }
            val openChannel = body.indexOf("<|channel>thought", ignoreCase = true)
            if (openChannel >= 0 && body.indexOf("<channel|>", openChannel, ignoreCase = true) < 0) {
                thoughts.add(body.substring(openChannel + 17).trim())
                body = body.substring(0, openChannel)
            }
            return thoughts.joinToString("\n\n") to body.trim()
        }

        fun trimStops(raw: String, stops: List<String>): String {
            var out = raw
            for (s in stops) {
                if (s.isBlank()) continue
                val idx = out.indexOf(s)
                if (idx >= 0) out = out.substring(0, idx)
            }
            return out.trim()
        }
    }
}
