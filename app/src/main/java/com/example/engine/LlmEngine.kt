package com.example.engine

import com.example.engine.tool.ToolCall
import com.example.engine.tool.ToolDefinition
import kotlinx.coroutines.flow.Flow

data class EngineMessage(
    val role: String, // "system" | "user" | "assistant" | "tool"
    val content: String,
    val name: String? = null,
    val toolCallId: String? = null,
    val toolCalls: List<ToolCall> = emptyList()
)

data class GenerationConfig(
    val temperature: Float = 0.7f,
    val topP: Float = 0.9f,
    val topK: Int = 40,
    val minP: Float = 0.05f,
    val repeatPenalty: Float = 1.1f,
    val contextSize: Int = 4096,
    val maxTokens: Int = 1024,
    val threads: Int = 4,
    val gpuLayers: Int = 0,
    val batchSize: Int = 256,
    val useMmap: Boolean = true,
    val stopSequences: List<String> = emptyList()
)

data class GenerationStats(
    val ttftMs: Long = 0L,
    val totalMs: Long = 0L,
    val tokenCount: Int = 0,
    val tokensPerSecond: Float = 0f,
    val modelLabel: String = ""
)

sealed interface StreamEvent {
    data class Token(val text: String) : StreamEvent
    data class Thinking(val text: String) : StreamEvent
    data class NativeToolCalls(val calls: List<ToolCall>) : StreamEvent
    data class Completed(
        val fullText: String,
        val thinkingText: String = "",
        val stats: GenerationStats = GenerationStats()
    ) : StreamEvent
    data class Error(val message: String) : StreamEvent
}

interface LlmEngine {
    val label: String
    val isLocal: Boolean
    val supportsNativeOpenAiTools: Boolean

    fun streamChat(
        messages: List<EngineMessage>,
        tools: List<ToolDefinition>,
        config: GenerationConfig
    ): Flow<StreamEvent>

    fun cancel() {}
}
