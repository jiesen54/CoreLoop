package com.example.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.coreLoopDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "coreloop_settings"
)

enum class ThemeMode(val label: String) {
    DARK("深色极客"),
    LIGHT("浅色极简"),
    SYSTEM("跟随系统")
}

enum class ActiveModelType {
    LOCAL,
    CLOUD
}

enum class ToolDialectMode(val label: String, val description: String) {
    AUTO("自动适配", "按模型架构自动切换 Gemma 4 / Qwen / 通用 JSON"),
    GEMMA4_NATIVE("Gemma 4 原生", "使用 <|tool_call>call:...<|/tool_call> 原生语法"),
    QWEN_XML("Qwen XML", "使用 <tool_call>{JSON}</tool_call> 标签语法"),
    STRICT_JSON("统一 JSON", "强约束 JSON 信封，兼容性最稳")
}

enum class SearchProviderMode(val label: String, val requiresKey: Boolean) {
    KEYLESS_AUTO("免 Key 智能聚合", false),
    DUCKDUCKGO_HTML("DuckDuckGo HTML (免 Key)", false),
    WIKIPEDIA("Wikipedia 搜索 (免 Key)", false),
    TAVILY_API("Tavily Search (需 Key)", true),
    BRAVE_API("Brave Search (需 Key)", true)
}

enum class WorkspacePermissionMode(val label: String, val description: String) {
    READ_ONLY("只读模式", "模型仅可浏览和检索文件，禁止修改"),
    APPEND_CREATE("新建与追加", "允许新建笔记/报告，不允许覆盖或删除已有文件"),
    FULL_READ_WRITE("全权读写", "允许新建、局部替换、覆写（自动快照备份）")
}

data class CoreLoopSettings(
    val themeMode: ThemeMode = ThemeMode.DARK,
    val dynamicColor: Boolean = false,
    val activeModelType: ActiveModelType = ActiveModelType.LOCAL,
    val activeModelId: String = "",
    // Inference parameters (PocketPal & ChatterUI inspired)
    val temperature: Float = 0.7f,
    val topP: Float = 0.9f,
    val topK: Int = 40,
    val minP: Float = 0.05f,
    val repeatPenalty: Float = 1.1f,
    val contextSize: Int = 4096,
    val maxTokens: Int = 1024,
    val cpuThreads: Int = 4,
    val gpuLayers: Int = 0,
    val batchSize: Int = 256,
    val useMmap: Boolean = true,
    val showThinking: Boolean = true,
    val showPerfStats: Boolean = true,
    val stopSequences: String = "<turn|>,<|end|>,</s>,<|im_end|>",
    // 3-layer tool engine
    val toolsEnabled: Boolean = true,
    val toolDialectMode: ToolDialectMode = ToolDialectMode.AUTO,
    val maxToolRetries: Int = 2,
    // Web search & fetch
    val searchProviderMode: SearchProviderMode = SearchProviderMode.KEYLESS_AUTO,
    val fetchMaxChars: Int = 3600,
    val encryptedTavilyKey: String = "",
    val tavilyKeyPreview: String = "",
    val encryptedBraveKey: String = "",
    val braveKeyPreview: String = "",
    // SAF Workspace
    val workspaceTreeUri: String = "",
    val workspaceDisplayPath: String = "",
    val workspacePermissionMode: WorkspacePermissionMode = WorkspacePermissionMode.FULL_READ_WRITE,
    val autoBackupBeforeWrite: Boolean = true,
    // Dual Loop modes (both supported, toggled here!)
    val enableChatReactLoop: Boolean = true,
    val enableBackgroundPatrol: Boolean = false,
    val patrolIntervalMinutes: Int = 60,
    val maxLoopSteps: Int = 6,
    val maxLoopWebCalls: Int = 3,
    val loopGoalPrompt: String = "读取 strategies/ 下当前策略，检查今日待关注主题，如有需要执行轻量联网搜索汇总，并将优化建议写入 reports/patrol_latest.md 与 logs/。",
    val hybridCloudFallback: Boolean = false,
    val fallbackCloudProviderId: String = ""
)

class SettingsStore(private val context: Context) {

    private object Keys {
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val DYNAMIC_COLOR = booleanPreferencesKey("dynamic_color")
        val ACTIVE_MODEL_TYPE = stringPreferencesKey("active_model_type")
        val ACTIVE_MODEL_ID = stringPreferencesKey("active_model_id")

        val TEMPERATURE = floatPreferencesKey("temperature")
        val TOP_P = floatPreferencesKey("top_p")
        val TOP_K = intPreferencesKey("top_k")
        val MIN_P = floatPreferencesKey("min_p")
        val REPEAT_PENALTY = floatPreferencesKey("repeat_penalty")
        val CONTEXT_SIZE = intPreferencesKey("context_size")
        val MAX_TOKENS = intPreferencesKey("max_tokens")
        val CPU_THREADS = intPreferencesKey("cpu_threads")
        val GPU_LAYERS = intPreferencesKey("gpu_layers")
        val BATCH_SIZE = intPreferencesKey("batch_size")
        val USE_MMAP = booleanPreferencesKey("use_mmap")
        val SHOW_THINKING = booleanPreferencesKey("show_thinking")
        val SHOW_PERF_STATS = booleanPreferencesKey("show_perf_stats")
        val STOP_SEQUENCES = stringPreferencesKey("stop_sequences")

        val TOOLS_ENABLED = booleanPreferencesKey("tools_enabled")
        val TOOL_DIALECT_MODE = stringPreferencesKey("tool_dialect_mode")
        val MAX_TOOL_RETRIES = intPreferencesKey("max_tool_retries")

        val SEARCH_PROVIDER = stringPreferencesKey("search_provider")
        val FETCH_MAX_CHARS = intPreferencesKey("fetch_max_chars")
        val TAVILY_KEY_ENC = stringPreferencesKey("tavily_key_enc")
        val TAVILY_KEY_PREVIEW = stringPreferencesKey("tavily_key_preview")
        val BRAVE_KEY_ENC = stringPreferencesKey("brave_key_enc")
        val BRAVE_KEY_PREVIEW = stringPreferencesKey("brave_key_preview")

        val WORKSPACE_URI = stringPreferencesKey("workspace_uri")
        val WORKSPACE_DISPLAY = stringPreferencesKey("workspace_display")
        val WORKSPACE_PERM = stringPreferencesKey("workspace_perm")
        val AUTO_BACKUP = booleanPreferencesKey("auto_backup")

        val LOOP_CHAT_REACT = booleanPreferencesKey("loop_chat_react")
        val LOOP_BG_PATROL = booleanPreferencesKey("loop_bg_patrol")
        val LOOP_INTERVAL_MIN = intPreferencesKey("loop_interval_min")
        val LOOP_MAX_STEPS = intPreferencesKey("loop_max_steps")
        val LOOP_MAX_WEB = intPreferencesKey("loop_max_web")
        val LOOP_GOAL = stringPreferencesKey("loop_goal")
        val HYBRID_FALLBACK = booleanPreferencesKey("hybrid_fallback")
        val FALLBACK_CLOUD_ID = stringPreferencesKey("fallback_cloud_id")
    }

    val settingsFlow: Flow<CoreLoopSettings> = context.coreLoopDataStore.data.map { p ->
        val defaultThreads = Runtime.getRuntime().availableProcessors().coerceIn(2, 6)
        CoreLoopSettings(
            themeMode = runCatching { ThemeMode.valueOf(p[Keys.THEME_MODE] ?: "DARK") }.getOrDefault(ThemeMode.DARK),
            dynamicColor = p[Keys.DYNAMIC_COLOR] ?: false,
            activeModelType = runCatching { ActiveModelType.valueOf(p[Keys.ACTIVE_MODEL_TYPE] ?: "LOCAL") }.getOrDefault(ActiveModelType.LOCAL),
            activeModelId = p[Keys.ACTIVE_MODEL_ID] ?: "",
            temperature = p[Keys.TEMPERATURE] ?: 0.7f,
            topP = p[Keys.TOP_P] ?: 0.9f,
            topK = p[Keys.TOP_K] ?: 40,
            minP = p[Keys.MIN_P] ?: 0.05f,
            repeatPenalty = p[Keys.REPEAT_PENALTY] ?: 1.1f,
            contextSize = p[Keys.CONTEXT_SIZE] ?: 4096,
            maxTokens = p[Keys.MAX_TOKENS] ?: 1024,
            cpuThreads = p[Keys.CPU_THREADS] ?: defaultThreads,
            gpuLayers = p[Keys.GPU_LAYERS] ?: 0,
            batchSize = p[Keys.BATCH_SIZE] ?: 256,
            useMmap = p[Keys.USE_MMAP] ?: true,
            showThinking = p[Keys.SHOW_THINKING] ?: true,
            showPerfStats = p[Keys.SHOW_PERF_STATS] ?: true,
            stopSequences = p[Keys.STOP_SEQUENCES] ?: "<turn|>,<|end|>,</s>,<|im_end|>",
            toolsEnabled = p[Keys.TOOLS_ENABLED] ?: true,
            toolDialectMode = runCatching { ToolDialectMode.valueOf(p[Keys.TOOL_DIALECT_MODE] ?: "AUTO") }.getOrDefault(ToolDialectMode.AUTO),
            maxToolRetries = p[Keys.MAX_TOOL_RETRIES] ?: 2,
            searchProviderMode = runCatching { SearchProviderMode.valueOf(p[Keys.SEARCH_PROVIDER] ?: "KEYLESS_AUTO") }.getOrDefault(SearchProviderMode.KEYLESS_AUTO),
            fetchMaxChars = p[Keys.FETCH_MAX_CHARS] ?: 3600,
            encryptedTavilyKey = p[Keys.TAVILY_KEY_ENC] ?: "",
            tavilyKeyPreview = p[Keys.TAVILY_KEY_PREVIEW] ?: "",
            encryptedBraveKey = p[Keys.BRAVE_KEY_ENC] ?: "",
            braveKeyPreview = p[Keys.BRAVE_KEY_PREVIEW] ?: "",
            workspaceTreeUri = p[Keys.WORKSPACE_URI] ?: "",
            workspaceDisplayPath = p[Keys.WORKSPACE_DISPLAY] ?: "",
            workspacePermissionMode = runCatching { WorkspacePermissionMode.valueOf(p[Keys.WORKSPACE_PERM] ?: "FULL_READ_WRITE") }.getOrDefault(WorkspacePermissionMode.FULL_READ_WRITE),
            autoBackupBeforeWrite = p[Keys.AUTO_BACKUP] ?: true,
            enableChatReactLoop = p[Keys.LOOP_CHAT_REACT] ?: true,
            enableBackgroundPatrol = p[Keys.LOOP_BG_PATROL] ?: false,
            patrolIntervalMinutes = p[Keys.LOOP_INTERVAL_MIN] ?: 60,
            maxLoopSteps = p[Keys.LOOP_MAX_STEPS] ?: 6,
            maxLoopWebCalls = p[Keys.LOOP_MAX_WEB] ?: 3,
            loopGoalPrompt = p[Keys.LOOP_GOAL] ?: CoreLoopSettings().loopGoalPrompt,
            hybridCloudFallback = p[Keys.HYBRID_FALLBACK] ?: false,
            fallbackCloudProviderId = p[Keys.FALLBACK_CLOUD_ID] ?: ""
        )
    }

    suspend fun update(transform: (CoreLoopSettings) -> CoreLoopSettings) {
        val current = mutableSnapshot()
        val updated = transform(current)
        context.coreLoopDataStore.edit { p ->
            p[Keys.THEME_MODE] = updated.themeMode.name
            p[Keys.DYNAMIC_COLOR] = updated.dynamicColor
            p[Keys.ACTIVE_MODEL_TYPE] = updated.activeModelType.name
            p[Keys.ACTIVE_MODEL_ID] = updated.activeModelId
            p[Keys.TEMPERATURE] = updated.temperature
            p[Keys.TOP_P] = updated.topP
            p[Keys.TOP_K] = updated.topK
            p[Keys.MIN_P] = updated.minP
            p[Keys.REPEAT_PENALTY] = updated.repeatPenalty
            p[Keys.CONTEXT_SIZE] = updated.contextSize
            p[Keys.MAX_TOKENS] = updated.maxTokens
            p[Keys.CPU_THREADS] = updated.cpuThreads
            p[Keys.GPU_LAYERS] = updated.gpuLayers
            p[Keys.BATCH_SIZE] = updated.batchSize
            p[Keys.USE_MMAP] = updated.useMmap
            p[Keys.SHOW_THINKING] = updated.showThinking
            p[Keys.SHOW_PERF_STATS] = updated.showPerfStats
            p[Keys.STOP_SEQUENCES] = updated.stopSequences
            p[Keys.TOOLS_ENABLED] = updated.toolsEnabled
            p[Keys.TOOL_DIALECT_MODE] = updated.toolDialectMode.name
            p[Keys.MAX_TOOL_RETRIES] = updated.maxToolRetries
            p[Keys.SEARCH_PROVIDER] = updated.searchProviderMode.name
            p[Keys.FETCH_MAX_CHARS] = updated.fetchMaxChars
            p[Keys.TAVILY_KEY_ENC] = updated.encryptedTavilyKey
            p[Keys.TAVILY_KEY_PREVIEW] = updated.tavilyKeyPreview
            p[Keys.BRAVE_KEY_ENC] = updated.encryptedBraveKey
            p[Keys.BRAVE_KEY_PREVIEW] = updated.braveKeyPreview
            p[Keys.WORKSPACE_URI] = updated.workspaceTreeUri
            p[Keys.WORKSPACE_DISPLAY] = updated.workspaceDisplayPath
            p[Keys.WORKSPACE_PERM] = updated.workspacePermissionMode.name
            p[Keys.AUTO_BACKUP] = updated.autoBackupBeforeWrite
            p[Keys.LOOP_CHAT_REACT] = updated.enableChatReactLoop
            p[Keys.LOOP_BG_PATROL] = updated.enableBackgroundPatrol
            p[Keys.LOOP_INTERVAL_MIN] = updated.patrolIntervalMinutes
            p[Keys.LOOP_MAX_STEPS] = updated.maxLoopSteps
            p[Keys.LOOP_MAX_WEB] = updated.maxLoopWebCalls
            p[Keys.LOOP_GOAL] = updated.loopGoalPrompt
            p[Keys.HYBRID_FALLBACK] = updated.hybridCloudFallback
            p[Keys.FALLBACK_CLOUD_ID] = updated.fallbackCloudProviderId
        }
    }

    suspend fun mutableSnapshot(): CoreLoopSettings {
        var latest = CoreLoopSettings()
        context.coreLoopDataStore.edit { p ->
            val defaultThreads = Runtime.getRuntime().availableProcessors().coerceIn(2, 6)
            latest = CoreLoopSettings(
                themeMode = runCatching { ThemeMode.valueOf(p[Keys.THEME_MODE] ?: "DARK") }.getOrDefault(ThemeMode.DARK),
                dynamicColor = p[Keys.DYNAMIC_COLOR] ?: false,
                activeModelType = runCatching { ActiveModelType.valueOf(p[Keys.ACTIVE_MODEL_TYPE] ?: "LOCAL") }.getOrDefault(ActiveModelType.LOCAL),
                activeModelId = p[Keys.ACTIVE_MODEL_ID] ?: "",
                temperature = p[Keys.TEMPERATURE] ?: 0.7f,
                topP = p[Keys.TOP_P] ?: 0.9f,
                topK = p[Keys.TOP_K] ?: 40,
                minP = p[Keys.MIN_P] ?: 0.05f,
                repeatPenalty = p[Keys.REPEAT_PENALTY] ?: 1.1f,
                contextSize = p[Keys.CONTEXT_SIZE] ?: 4096,
                maxTokens = p[Keys.MAX_TOKENS] ?: 1024,
                cpuThreads = p[Keys.CPU_THREADS] ?: defaultThreads,
                gpuLayers = p[Keys.GPU_LAYERS] ?: 0,
                batchSize = p[Keys.BATCH_SIZE] ?: 256,
                useMmap = p[Keys.USE_MMAP] ?: true,
                showThinking = p[Keys.SHOW_THINKING] ?: true,
                showPerfStats = p[Keys.SHOW_PERF_STATS] ?: true,
                stopSequences = p[Keys.STOP_SEQUENCES] ?: "<turn|>,<|end|>,</s>,<|im_end|>",
                toolsEnabled = p[Keys.TOOLS_ENABLED] ?: true,
                toolDialectMode = runCatching { ToolDialectMode.valueOf(p[Keys.TOOL_DIALECT_MODE] ?: "AUTO") }.getOrDefault(ToolDialectMode.AUTO),
                maxToolRetries = p[Keys.MAX_TOOL_RETRIES] ?: 2,
                searchProviderMode = runCatching { SearchProviderMode.valueOf(p[Keys.SEARCH_PROVIDER] ?: "KEYLESS_AUTO") }.getOrDefault(SearchProviderMode.KEYLESS_AUTO),
                fetchMaxChars = p[Keys.FETCH_MAX_CHARS] ?: 3600,
                encryptedTavilyKey = p[Keys.TAVILY_KEY_ENC] ?: "",
                tavilyKeyPreview = p[Keys.TAVILY_KEY_PREVIEW] ?: "",
                encryptedBraveKey = p[Keys.BRAVE_KEY_ENC] ?: "",
                braveKeyPreview = p[Keys.BRAVE_KEY_PREVIEW] ?: "",
                workspaceTreeUri = p[Keys.WORKSPACE_URI] ?: "",
                workspaceDisplayPath = p[Keys.WORKSPACE_DISPLAY] ?: "",
                workspacePermissionMode = runCatching { WorkspacePermissionMode.valueOf(p[Keys.WORKSPACE_PERM] ?: "FULL_READ_WRITE") }.getOrDefault(WorkspacePermissionMode.FULL_READ_WRITE),
                autoBackupBeforeWrite = p[Keys.AUTO_BACKUP] ?: true,
                enableChatReactLoop = p[Keys.LOOP_CHAT_REACT] ?: true,
                enableBackgroundPatrol = p[Keys.LOOP_BG_PATROL] ?: false,
                patrolIntervalMinutes = p[Keys.LOOP_INTERVAL_MIN] ?: 60,
                maxLoopSteps = p[Keys.LOOP_MAX_STEPS] ?: 6,
                maxLoopWebCalls = p[Keys.LOOP_MAX_WEB] ?: 3,
                loopGoalPrompt = p[Keys.LOOP_GOAL] ?: CoreLoopSettings().loopGoalPrompt,
                hybridCloudFallback = p[Keys.HYBRID_FALLBACK] ?: false,
                fallbackCloudProviderId = p[Keys.FALLBACK_CLOUD_ID] ?: ""
            )
        }
        return latest
    }
}
