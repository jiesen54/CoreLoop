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
    val updatedAt: Long = System.currentTimeMillis()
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
    val role: String, // "user" | "assistant"
    val content: String,
    val thinking: String = "",
    val modelName: String = "",
    val tokensGenerated: Int = 0,
    val totalTokens: Int = 0,
    val tokensPerSecond: Float = 0f,
    val promptEvalMs: Long = 0L,
    val generateMs: Long = 0L,
    val isError: Boolean = false,
    val attachmentsJson: String = "",
    val toolTraceJson: String = "",
    val timestamp: Long = System.currentTimeMillis()
)

@Entity(tableName = "local_models")
data class LocalModelEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val displayName: String,
    val fileName: String,
    val sourceUri: String = "",       // SAF content:// URI if imported
    val localFilePath: String = "",   // App-private cached/downloaded .gguf path
    val repoId: String = "",          // HuggingFace repo id if downloaded
    val sizeBytes: Long = 0L,
    val ggufVersion: Int = 0,
    val architecture: String = "unknown",
    val quantization: String = "unknown",
    val estimatedRamMb: Int = 0,
    val isGemma4: Boolean = false,
    val supportsThinking: Boolean = false,
    val supportsVision: Boolean = false,
    val mmprojUri: String = "",
    val mmprojPath: String = "",
    // PocketPal-style per-model parameter overrides (null = use global default)
    val contextSize: Int? = null,
    val threads: Int? = null,
    val temperature: Float? = null,
    val topP: Float? = null,
    val topK: Int? = null,
    val maxTokens: Int? = null,
    val enableThinking: Boolean? = null,
    val systemPrompt: String? = null,
    val stopWords: String? = null,
    val addedAt: Long = System.currentTimeMillis(),
    val lastUsedAt: Long = 0L
)

@Entity(tableName = "benchmarks")
data class BenchmarkEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val modelName: String,
    val quantization: String,
    val contextSize: Int,
    val threads: Int,
    val promptTokensEst: Int,
    val tokensGenerated: Int,
    val promptEvalMs: Long,
    val generateMs: Long,
    val promptEvalTps: Float,
    val decodeTps: Float,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "workspace_projects")
data class WorkspaceProjectEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val folderName: String,
    val displayName: String,
    val category: String = "project",
    val summary: String = "",        // Required user-written project introduction for the model
    val tags: String = "",
    val entryFile: String = "",      // Main file path relative to a0
    val treeSummary: String = "",    // Live-synced compact directory/file structure summary for the model
    val memoryFile: String = "",     // Relative path to PROJECT_MEMORY.md inside this b folder
    val lastBackupAt: Long = 0L,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "workspace_files",
    indices = [Index("projectId"), Index(value = ["relativePath"], unique = true)]
)
data class WorkspaceFileEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val projectId: String = "",
    val relativePath: String,
    val fileName: String,
    val category: String = "notes",
    val mimeType: String = "text/plain",
    val sizeBytes: Long = 0L,
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "workspace_notes")
data class WorkspaceNoteEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val scope: String = "memory", // memory | evolution | lesson
    val title: String,
    val relativePath: String,
    val tags: String = "",
    val updatedAt: Long = System.currentTimeMillis()
)
