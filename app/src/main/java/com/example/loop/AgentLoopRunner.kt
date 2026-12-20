package com.example.loop

import com.example.data.local.CoreLoopSettings
import com.example.data.local.ToolDialectMode
import com.example.engine.EngineMessage
import com.example.engine.GenerationConfig
import com.example.engine.GenerationStats
import com.example.engine.LlmEngine
import com.example.engine.StreamEvent
import com.example.engine.tool.CoreLoopTools
import com.example.engine.tool.ToolCall
import com.example.engine.tool.ToolCallAdapter
import com.example.engine.tool.ToolExecutor
import com.example.engine.tool.ToolResult
import org.json.JSONArray
import org.json.JSONObject

sealed interface LoopProgressEvent {
    data class StreamingToken(val accumulatedText: String, val thinkingText: String) : LoopProgressEvent
    data class ToolStepStarted(val step: Int, val call: ToolCall) : LoopProgressEvent
    data class ToolStepFinished(val step: Int, val result: ToolResult) : LoopProgressEvent
    data class RetryingFormat(val attempt: Int, val reason: String) : LoopProgressEvent
    data class HybridFallback(val reason: String, val targetLabel: String) : LoopProgressEvent
}

data class ToolTraceStep(
    val step: Int,
    val toolName: String,
    val dialectUsed: String,
    val argumentsJson: String,
    val resultPreview: String,
    val isSuccess: Boolean,
    val durationMs: Long
) {
    fun toJson(): JSONObject = JSONObject()
        .put("step", step)
        .put("toolName", toolName)
        .put("dialectUsed", dialectUsed)
        .put("argumentsJson", argumentsJson)
        .put("resultPreview", resultPreview)
        .put("isSuccess", isSuccess)
        .put("durationMs", durationMs)

    companion object {
        fun listToJson(list: List<ToolTraceStep>): String {
            if (list.isEmpty()) return ""
            val arr = JSONArray()
            list.forEach { arr.put(it.toJson()) }
            return arr.toString()
        }

        fun listFromJson(json: String): List<ToolTraceStep> {
            if (json.isBlank()) return emptyList()
            return runCatching {
                val arr = JSONArray(json)
                (0 until arr.length()).map { i ->
                    val o = arr.getJSONObject(i)
                    ToolTraceStep(
                        step = o.optInt("step", i + 1),
                        toolName = o.optString("toolName"),
                        dialectUsed = o.optString("dialectUsed"),
                        argumentsJson = o.optString("argumentsJson"),
                        resultPreview = o.optString("resultPreview"),
                        isSuccess = o.optBoolean("isSuccess", true),
                        durationMs = o.optLong("durationMs", 0L)
                    )
                }
            }.getOrDefault(emptyList())
        }
    }
}

data class LoopExecutionResult(
    val finalText: String,
    val thinkingText: String,
    val trace: List<ToolTraceStep>,
    val stats: GenerationStats,
    val webCallsExecuted: Int,
    val filesModified: Int,
    val isError: Boolean = false
)

/**
 * Orchestrates multi-step ReAct agent loops across local (GGUF) and cloud engines
 * with strict step/web budgets, Layer 3 self-healing retries, and optional hybrid fallback.
 */
class AgentLoopRunner(
    private val toolExecutor: ToolExecutor
) {
    @Volatile
    private var cancelled = false

    fun cancel() {
        cancelled = true
    }

    suspend fun run(
        primaryEngine: LlmEngine,
        fallbackCloudEngine: LlmEngine?,
        conversation: List<EngineMessage>,
        settings: CoreLoopSettings,
        generationConfig: GenerationConfig,
        dialect: ToolDialectMode,
        toolsAllowed: Boolean,
        reactLoopAllowed: Boolean,
        sessionId: String = "",
        loopRunId: String = "",
        onProgress: (LoopProgressEvent) -> Unit
    ): LoopExecutionResult {
        cancelled = false
        val workingMessages = conversation.toMutableList()
        val trace = mutableListOf<ToolTraceStep>()
        val tools = if (toolsAllowed && settings.toolsEnabled) CoreLoopTools.ALL else emptyList()
        val maxSteps = if (tools.isNotEmpty() && reactLoopAllowed) settings.maxLoopSteps.coerceIn(1, 12) else 1

        var currentEngine = primaryEngine
        var webCalls = 0
        var filesModified = 0
        var formatRetries = 0
        var lastStats = GenerationStats(modelLabel = primaryEngine.label)
        val combinedThinking = StringBuilder()

        for (step in 1..maxSteps) {
            if (cancelled) {
                return LoopExecutionResult(
                    finalText = "已手动停止当前 Loop 执行。",
                    thinkingText = combinedThinking.toString().trim(),
                    trace = trace,
                    stats = lastStats,
                    webCallsExecuted = webCalls,
                    filesModified = filesModified,
                    isError = false
                )
            }

            val streamText = StringBuilder()
            val streamThinking = StringBuilder()
            var nativeCalls: List<ToolCall> = emptyList()
            var errorMessage: String? = null

            currentEngine.streamChat(workingMessages, tools, generationConfig).collect { event ->
                when (event) {
                    is StreamEvent.Token -> {
                        streamText.append(event.text)
                        onProgress(LoopProgressEvent.StreamingToken(streamText.toString(), streamThinking.toString()))
                    }
                    is StreamEvent.Thinking -> {
                        streamThinking.append(event.text)
                        onProgress(LoopProgressEvent.StreamingToken(streamText.toString(), streamThinking.toString()))
                    }
                    is StreamEvent.NativeToolCalls -> {
                        nativeCalls = event.calls
                    }
                    is StreamEvent.Completed -> {
                        lastStats = event.stats
                        if (streamText.isEmpty() && event.fullText.isNotEmpty()) {
                            streamText.append(event.fullText)
                        }
                        if (streamThinking.isEmpty() && event.thinkingText.isNotEmpty()) {
                            streamThinking.append(event.thinkingText)
                        }
                    }
                    is StreamEvent.Error -> {
                        errorMessage = event.message
                    }
                }
            }

            if (errorMessage != null) {
                return LoopExecutionResult(
                    finalText = errorMessage!!,
                    thinkingText = combinedThinking.toString().trim(),
                    trace = trace,
                    stats = lastStats,
                    webCallsExecuted = webCalls,
                    filesModified = filesModified,
                    isError = true
                )
            }

            val parsed = if (nativeCalls.isNotEmpty()) {
                ToolCallAdapter.parseModelOutput(streamText.toString()).copy(
                    calls = nativeCalls,
                    dialectDetected = "OPENAI_NATIVE",
                    validationErrors = emptyList()
                )
            } else {
                ToolCallAdapter.parseModelOutput(streamText.toString())
            }

            val stepThought = listOf(streamThinking.toString().trim(), parsed.extractedThinking.trim())
                .filter { it.isNotBlank() }
                .joinToString("\n")
            if (stepThought.isNotBlank()) {
                if (combinedThinking.isNotEmpty()) combinedThinking.append("\n---\n")
                combinedThinking.append(stepThought)
            }

            // Self-healing retry on malformed or missing-parameter tool call
            if (parsed.validationErrors.isNotEmpty() && tools.isNotEmpty() && reactLoopAllowed) {
                if (formatRetries < settings.maxToolRetries) {
                    formatRetries++
                    onProgress(
                        LoopProgressEvent.RetryingFormat(
                            formatRetries,
                            parsed.validationErrors.joinToString("；")
                        )
                    )
                    workingMessages.add(EngineMessage(role = "assistant", content = streamText.toString()))
                    workingMessages.add(
                        EngineMessage(
                            role = "user",
                            content = ToolCallAdapter.formatRepairPrompt(parsed.validationErrors, dialect)
                        )
                    )
                    continue
                } else if (fallbackCloudEngine != null && currentEngine.isLocal && settings.hybridCloudFallback) {
                    currentEngine = fallbackCloudEngine
                    formatRetries = 0
                    onProgress(
                        LoopProgressEvent.HybridFallback(
                            "本地模型连续工具格式校验失败，已切换至云端协同兜底",
                            fallbackCloudEngine.label
                        )
                    )
                    continue
                }
            }

            // No tool calls -> final answer reached!
            if (parsed.calls.isEmpty() || !toolsAllowed || !settings.toolsEnabled || !reactLoopAllowed) {
                val finalAnswer = parsed.cleanedText.ifBlank { streamText.toString().trim() }
                return LoopExecutionResult(
                    finalText = finalAnswer.ifBlank { "(模型未返回文本内容)" },
                    thinkingText = combinedThinking.toString().trim(),
                    trace = trace,
                    stats = lastStats,
                    webCallsExecuted = webCalls,
                    filesModified = filesModified
                )
            }

            // Append assistant call turn
            workingMessages.add(
                EngineMessage(
                    role = "assistant",
                    content = parsed.cleanedText,
                    toolCalls = parsed.calls
                )
            )

            // Execute each parsed tool call with budgets
            for (call in parsed.calls) {
                if (call.name == "web_search" || call.name == "web_fetch") {
                    if (webCalls >= settings.maxLoopWebCalls) {
                        val budgetResult = ToolResult(
                            callId = call.id,
                            toolName = call.name,
                            content = "已达到单次 Loop 最大联网次数上限（${settings.maxLoopWebCalls}），请直接基于已有信息汇总汇报。",
                            isSuccess = false,
                            dialectUsed = call.dialectUsed
                        )
                        workingMessages.add(
                            EngineMessage(
                                role = "tool",
                                name = call.name,
                                toolCallId = call.id,
                                content = budgetResult.content
                            )
                        )
                        continue
                    }
                    webCalls++
                }

                onProgress(LoopProgressEvent.ToolStepStarted(step, call))
                val res = toolExecutor.execute(
                    call = call,
                    settings = settings,
                    sessionId = sessionId,
                    loopRunId = loopRunId,
                    retryCount = formatRetries
                )
                if (res.isSuccess && (call.name == "write_file" || call.name == "patch_file" || call.name == "delete_file")) {
                    filesModified++
                }
                trace.add(
                    ToolTraceStep(
                        step = step,
                        toolName = call.name,
                        dialectUsed = res.dialectUsed,
                        argumentsJson = call.argumentsJson(),
                        resultPreview = res.content.take(400),
                        isSuccess = res.isSuccess,
                        durationMs = res.durationMs
                    )
                )
                onProgress(LoopProgressEvent.ToolStepFinished(step, res))
                workingMessages.add(
                    EngineMessage(
                        role = "tool",
                        name = call.name,
                        toolCallId = call.id,
                        content = res.content
                    )
                )
            }
        }

        return LoopExecutionResult(
            finalText = "已达到单次 Loop 最大步数上限（$maxSteps 步），已保存全部工具执行结果，可在工具卡片或工作区日志中查看。",
            thinkingText = combinedThinking.toString().trim(),
            trace = trace,
            stats = lastStats,
            webCallsExecuted = webCalls,
            filesModified = filesModified
        )
    }
}
