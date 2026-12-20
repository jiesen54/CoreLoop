package com.example.data.repository

import com.example.data.local.ChatMessageEntity
import com.example.data.local.ChatSessionEntity
import com.example.data.local.CloudProviderEntity
import com.example.data.local.CoreLoopDatabase
import com.example.data.local.CoreLoopSettings
import com.example.data.local.KeystoreCrypto
import com.example.data.local.LocalModelEntity
import com.example.data.local.LoopRunEntity
import com.example.data.local.PersonaEntity
import com.example.data.local.SettingsStore
import com.example.data.local.ToolLogEntity
import kotlinx.coroutines.flow.Flow

class CoreLoopRepository(
    private val db: CoreLoopDatabase,
    val settingsStore: SettingsStore
) {
    val sessions: Flow<List<ChatSessionEntity>> = db.chatSessionDao().observeSessions()
    val localModels: Flow<List<LocalModelEntity>> = db.localModelDao().observeModels()
    val cloudProviders: Flow<List<CloudProviderEntity>> = db.cloudProviderDao().observeProviders()
    val personas: Flow<List<PersonaEntity>> = db.personaDao().observePersonas()
    val recentToolLogs: Flow<List<ToolLogEntity>> = db.toolLogDao().observeRecentLogs()
    val loopRuns: Flow<List<LoopRunEntity>> = db.loopRunDao().observeRuns()
    val settings: Flow<CoreLoopSettings> = settingsStore.settingsFlow

    fun observeMessages(sessionId: String): Flow<List<ChatMessageEntity>> =
        db.chatMessageDao().observeMessages(sessionId)

    suspend fun getMessages(sessionId: String): List<ChatMessageEntity> =
        db.chatMessageDao().getMessages(sessionId)

    suspend fun seedDefaultsIfNeeded() {
        if (db.cloudProviderDao().count() == 0) {
            db.cloudProviderDao().insertAllIgnore(defaultCloudPresets())
        }
        if (db.personaDao().count() == 0) {
            db.personaDao().insertAllIgnore(defaultPersonas())
        }
    }

    suspend fun createSession(title: String = "新对话", personaId: String = "default_coreloop"): ChatSessionEntity {
        val session = ChatSessionEntity(title = title, personaId = personaId)
        db.chatSessionDao().upsert(session)
        return session
    }

    suspend fun getOrCreateSession(sessionId: String?): ChatSessionEntity {
        if (!sessionId.isNullOrBlank()) {
            db.chatSessionDao().getSession(sessionId)?.let { return it }
        }
        return createSession()
    }

    suspend fun renameSession(sessionId: String, title: String) {
        db.chatSessionDao().touchAndRename(sessionId, title.take(40))
    }

    suspend fun deleteSession(sessionId: String) {
        db.chatSessionDao().deleteById(sessionId)
    }

    suspend fun saveMessage(message: ChatMessageEntity) {
        db.chatMessageDao().upsert(message)
        db.chatSessionDao().touch(message.sessionId)
    }

    suspend fun clearSessionMessages(sessionId: String) {
        db.chatMessageDao().clearSession(sessionId)
    }

    suspend fun upsertLocalModel(model: LocalModelEntity) = db.localModelDao().upsert(model)

    suspend fun getLocalModel(id: String): LocalModelEntity? = db.localModelDao().getById(id)

    suspend fun markLocalModelUsed(id: String) = db.localModelDao().markUsed(id)

    suspend fun deleteLocalModel(id: String) = db.localModelDao().deleteById(id)

    suspend fun saveCloudProvider(
        existingId: String? = null,
        name: String,
        vendorPreset: String,
        baseUrl: String,
        modelId: String,
        plainApiKey: String?,
        supportsToolCalling: Boolean,
        maxContextTokens: Int,
        isBuiltInPreset: Boolean = false
    ): CloudProviderEntity {
        val previous = existingId?.let { db.cloudProviderDao().getById(it) }
        val (encrypted, preview) = when {
            plainApiKey == null && previous != null -> previous.encryptedApiKey to previous.keyPreview
            plainApiKey.isNullOrBlank() -> "" to ""
            else -> KeystoreCrypto.encrypt(plainApiKey.trim()) to KeystoreCrypto.maskKeyPreview(plainApiKey)
        }
        val entity = CloudProviderEntity(
            id = existingId ?: java.util.UUID.randomUUID().toString(),
            name = name.trim(),
            vendorPreset = vendorPreset,
            baseUrl = baseUrl.trim().trimEnd('/'),
            modelId = modelId.trim(),
            encryptedApiKey = encrypted,
            keyPreview = preview,
            supportsToolCalling = supportsToolCalling,
            maxContextTokens = maxContextTokens,
            isBuiltInPreset = previous?.isBuiltInPreset ?: isBuiltInPreset,
            isEnabled = true,
            createdAt = previous?.createdAt ?: System.currentTimeMillis()
        )
        db.cloudProviderDao().upsert(entity)
        return entity
    }

    suspend fun getCloudProvider(id: String): CloudProviderEntity? = db.cloudProviderDao().getById(id)

    suspend fun deleteCloudProvider(id: String) = db.cloudProviderDao().deleteById(id)

    suspend fun upsertPersona(persona: PersonaEntity) = db.personaDao().upsert(persona)

    suspend fun getPersona(id: String): PersonaEntity? = db.personaDao().getById(id)

    suspend fun deletePersona(id: String) = db.personaDao().deleteById(id)

    suspend fun logToolCall(log: ToolLogEntity) = db.toolLogDao().insert(log)

    suspend fun clearToolLogs() = db.toolLogDao().clearAll()

    suspend fun upsertLoopRun(run: LoopRunEntity) = db.loopRunDao().upsert(run)

    suspend fun clearLoopRuns() = db.loopRunDao().clearAll()

    suspend fun saveSearchKey(isTavily: Boolean, plainKey: String) {
        val enc = if (plainKey.isBlank()) "" else KeystoreCrypto.encrypt(plainKey.trim())
        val preview = KeystoreCrypto.maskKeyPreview(plainKey)
        settingsStore.update {
            if (isTavily) {
                it.copy(encryptedTavilyKey = enc, tavilyKeyPreview = preview)
            } else {
                it.copy(encryptedBraveKey = enc, braveKeyPreview = preview)
            }
        }
    }

    companion object {
        fun defaultCloudPresets(): List<CloudProviderEntity> = listOf(
            CloudProviderEntity(
                id = "preset_deepseek",
                name = "DeepSeek API",
                vendorPreset = "DeepSeek",
                baseUrl = "https://api.deepseek.com/v1",
                modelId = "deepseek-chat",
                supportsToolCalling = true,
                maxContextTokens = 65536,
                isBuiltInPreset = true
            ),
            CloudProviderEntity(
                id = "preset_openai",
                name = "OpenAI",
                vendorPreset = "OpenAI",
                baseUrl = "https://api.openai.com/v1",
                modelId = "gpt-4o-mini",
                supportsToolCalling = true,
                maxContextTokens = 128000,
                isBuiltInPreset = true
            ),
            CloudProviderEntity(
                id = "preset_qwen",
                name = "通义千问 (DashScope)",
                vendorPreset = "Qwen",
                baseUrl = "https://dashscope.aliyuncs.com/compatible-mode/v1",
                modelId = "qwen-plus",
                supportsToolCalling = true,
                maxContextTokens = 131072,
                isBuiltInPreset = true
            ),
            CloudProviderEntity(
                id = "preset_openrouter",
                name = "OpenRouter",
                vendorPreset = "OpenRouter",
                baseUrl = "https://openrouter.ai/api/v1",
                modelId = "google/gemma-4-31b-it",
                supportsToolCalling = true,
                maxContextTokens = 131072,
                isBuiltInPreset = true
            ),
            CloudProviderEntity(
                id = "preset_siliconflow",
                name = "硅基流动 (SiliconFlow)",
                vendorPreset = "SiliconFlow",
                baseUrl = "https://api.siliconflow.cn/v1",
                modelId = "Qwen/Qwen2.5-7B-Instruct",
                supportsToolCalling = true,
                maxContextTokens = 32768,
                isBuiltInPreset = true
            ),
            CloudProviderEntity(
                id = "preset_ollama",
                name = "局域网 Ollama / vLLM",
                vendorPreset = "Ollama",
                baseUrl = "http://192.168.1.100:11434/v1",
                modelId = "gemma4:e4b",
                supportsToolCalling = true,
                maxContextTokens = 16384,
                isBuiltInPreset = true
            )
        )

        fun defaultPersonas(): List<PersonaEntity> = listOf(
            PersonaEntity(
                id = "default_coreloop",
                name = "CoreLoop 策略助手",
                tag = "AGENT",
                systemPrompt = "你是 CoreLoop，一位高效、严谨的端侧自主助手。需要最新信息时主动调用联网搜索与抓取工具，需要持久化记忆、策略或汇报时调用工作区文件工具。汇报简洁清晰并附来源链接。",
                temperature = 0.6f,
                topP = 0.9f,
                topK = 40,
                repeatPenalty = 1.1f,
                enableTools = true,
                isDefault = true
            ),
            PersonaEntity(
                id = "pal_researcher",
                name = "Gemma 4 研究员",
                tag = "RESEARCH",
                systemPrompt = "你专注信息检索、网页去噪提炼与多源交叉对比。每次只抓取核心摘要，将结构化结论沉淀到 knowledge/ 与 reports/ 目录。",
                temperature = 0.4f,
                topP = 0.85f,
                topK = 32,
                repeatPenalty = 1.12f,
                enableTools = true
            ),
            PersonaEntity(
                id = "pal_offline_chat",
                name = "离线纯净对话",
                tag = "OFFLINE",
                systemPrompt = "你是一个完全离线的私人 AI 伙伴，回答直接、准确、有条理。除非用户明确要求，否则不要调用联网工具。",
                temperature = 0.75f,
                topP = 0.92f,
                topK = 40,
                repeatPenalty = 1.08f,
                enableTools = false
            )
        )
    }
}
