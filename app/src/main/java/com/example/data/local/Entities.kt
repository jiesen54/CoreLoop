package com.example.data.local

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import java.util.UUID

@Entity(tableName = "chat_sessions")
data class ChatSessionEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val title: String,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val personaId: String = "default_coreloop",
    val pinned: Boolean = false
)

@Entity(
    tableName = "chat_messages",
    foreignKeys = [
        ForeignKey(
            entity = ChatSessionEntity::class,
            parentColumns = ["id"],
            childColumns = ["sessionId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("sessionId")]
)
data class ChatMessageEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val sessionId: String,
    val role: String, // "user" | "assistant" | "system" | "tool"
    val content: String,
    val thinking: String = "",
    val toolTraceJson: String = "",
    val timestamp: Long = System.currentTimeMillis(),
    val ttftMs: Long = 0L,
    val tokensPerSecond: Float = 0f,
    val tokenCount: Int = 0,
    val modelLabel: String = "",
    val isError: Boolean = false
)

@Entity(tableName = "local_models")
data class LocalModelEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val displayName: String,
    val fileName: String,
    val uriString: String,
    val localFilePath: String,
    val sizeBytes: Long,
    val ggufVersion: Int = 0,
    val architecture: String = "unknown",
    val quantization: String = "unknown",
    val estimatedRamMb: Int = 0,
    val isGemma4: Boolean = false,
    val hasChatTemplate: Boolean = false,
    val dialectHint: String = "AUTO", // AUTO | GEMMA4_NATIVE | QWEN_XML | STRICT_JSON
    val contextSizeOverride: Int? = null,
    val threadsOverride: Int? = null,
    val gpuLayersOverride: Int? = null,
    val temperatureOverride: Float? = null,
    val topPOverride: Float? = null,
    val addedAt: Long = System.currentTimeMillis(),
    val lastUsedAt: Long = 0L
)

@Entity(tableName = "cloud_providers")
data class CloudProviderEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val name: String,
    val vendorPreset: String, // OpenAI | DeepSeek | Qwen | OpenRouter | SiliconFlow | GeminiCompat | Ollama | Custom
    val baseUrl: String,
    val modelId: String,
    val encryptedApiKey: String = "",
    val keyPreview: String = "",
    val supportsToolCalling: Boolean = true,
    val maxContextTokens: Int = 32768,
    val isBuiltInPreset: Boolean = false,
    val isEnabled: Boolean = true,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "personas")
data class PersonaEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val name: String,
    val tag: String,
    val systemPrompt: String,
    val temperature: Float = 0.7f,
    val topP: Float = 0.9f,
    val topK: Int = 40,
    val repeatPenalty: Float = 1.1f,
    val enableTools: Boolean = true,
    val isDefault: Boolean = false
)

@Entity(tableName = "tool_logs")
data class ToolLogEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val sessionId: String = "",
    val loopRunId: String = "",
    val toolName: String,
    val dialectUsed: String,
    val rawCallText: String,
    val argumentsJson: String,
    val resultPreview: String,
    val isSuccess: Boolean,
    val durationMs: Long,
    val retryCount: Int = 0,
    val timestamp: Long = System.currentTimeMillis()
)

@Entity(tableName = "loop_runs")
data class LoopRunEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val triggerType: String, // CHAT_REACT | SCHEDULED | MANUAL
    val goal: String,
    val status: String, // RUNNING | COMPLETED | STOPPED | FAILED
    val stepsExecuted: Int = 0,
    val webCallsExecuted: Int = 0,
    val filesModified: Int = 0,
    val summary: String = "",
    val startedAt: Long = System.currentTimeMillis(),
    val finishedAt: Long = 0L
)
