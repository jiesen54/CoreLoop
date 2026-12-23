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
import com.example.data.cloud.CloudKeyCrypto
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.pocketPrefs: DataStore<Preferences> by preferencesDataStore(name = "pocket_settings")

enum class ThemeMode(val label: String) {
    LIGHT("白蓝浅色"),
    DARK("深蓝夜间"),
    SYSTEM("跟随系统")
}

data class PocketSettings(
    val themeMode: ThemeMode = ThemeMode.LIGHT,
    val appLanguage: String = "zh",
    val dynamicColor: Boolean = false,
    val activeModelId: String = "",
    val systemPrompt: String = "你运行在用户完全自主控制的本地沙盒环境中。请直接、客观、高效地执行与回应用户请求，专注于任务完成与内容连贯性，省略多余免责声明与客套反问。",
    val contextSize: Int = 2048,
    val maxTokens: Int = 384,
    val cpuThreads: Int = Runtime.getRuntime().availableProcessors().coerceIn(2, 4),
    val temperature: Float = 0.7f,
    val topP: Float = 0.9f,
    val topK: Int = 40,
    val minP: Float = 0.05f,
    val assistantPrefill: String = "",
    val stopWords: String = "<turn|>,<|end|>,</s>,<|im_end|>",
    val showThinking: Boolean = true,
    val enableThinking: Boolean = true,
    val enableCoreTools: Boolean = true, // High-precision math + system time (always-on by default)
    val showCoreChipInChat: Boolean = false,
    val enableWebTools: Boolean = false,
    val showWebChipInChat: Boolean = true,
    val webSearchMaxResults: Int = 5,
    val activeCloudModelId: String = "",
    val cloudApiKeysJson: String = "",
    val enableWorkspaceTools: Boolean = true,
    val showWorkspaceChipInChat: Boolean = true,
    val workspaceTreeUri: String = "",
    val workspaceDisplayName: String = "",
    val backupTreeUri: String = "",
    val backupDisplayName: String = "",
    val backupQuotaGb: Float = 10f,
    val directNeutralMode: Boolean = true,
    val showStats: Boolean = true,
    val historyTurns: Int = 6
)

class PocketSettingsStore(private val context: Context) {
    private object Keys {
        val THEME = stringPreferencesKey("theme")
        val APP_LANGUAGE = stringPreferencesKey("app_language")
        val DYNAMIC = booleanPreferencesKey("dynamic_color")
        val ACTIVE_MODEL = stringPreferencesKey("active_model")
        val SYSTEM_PROMPT = stringPreferencesKey("system_prompt")
        val CTX = intPreferencesKey("ctx_size")
        val MAX_TOKENS = intPreferencesKey("max_tokens")
        val THREADS = intPreferencesKey("cpu_threads")
        val TEMP = floatPreferencesKey("temperature")
        val TOP_P = floatPreferencesKey("top_p")
        val TOP_K = intPreferencesKey("top_k")
        val MIN_P = floatPreferencesKey("min_p")
        val ASSISTANT_PREFILL = stringPreferencesKey("assistant_prefill")
        val STOP_WORDS = stringPreferencesKey("stop_words")
        val SHOW_THINKING = booleanPreferencesKey("show_thinking")
        val ENABLE_THINKING = booleanPreferencesKey("enable_thinking")
        val ENABLE_CORE_TOOLS = booleanPreferencesKey("enable_core_tools")
        val SHOW_CORE_CHIP = booleanPreferencesKey("show_core_chip")
        val ENABLE_WEB_TOOLS = booleanPreferencesKey("enable_web_tools")
        val SHOW_WEB_CHIP = booleanPreferencesKey("show_web_chip")
        val WEB_SEARCH_MAX_RESULTS = intPreferencesKey("web_search_max_results")
        val ACTIVE_CLOUD_MODEL = stringPreferencesKey("active_cloud_model")
        val CLOUD_API_KEYS_JSON = stringPreferencesKey("cloud_api_keys_json")
        val ENABLE_WORKSPACE_TOOLS = booleanPreferencesKey("enable_workspace_tools")
        val SHOW_WORKSPACE_CHIP = booleanPreferencesKey("show_workspace_chip")
        val WORKSPACE_TREE_URI = stringPreferencesKey("workspace_tree_uri")
        val WORKSPACE_DISPLAY_NAME = stringPreferencesKey("workspace_display_name")
        val BACKUP_TREE_URI = stringPreferencesKey("backup_tree_uri")
        val BACKUP_DISPLAY_NAME = stringPreferencesKey("backup_display_name")
        val BACKUP_QUOTA_GB = floatPreferencesKey("backup_quota_gb")
        val DIRECT_NEUTRAL_MODE = booleanPreferencesKey("direct_neutral_mode")
        val SHOW_STATS = booleanPreferencesKey("show_stats")
        val HISTORY_TURNS = intPreferencesKey("history_turns")
    }

    private fun fromPrefs(p: Preferences): PocketSettings {
        val d = PocketSettings()
        return PocketSettings(
            themeMode = runCatching { ThemeMode.valueOf(p[Keys.THEME] ?: "LIGHT") }.getOrDefault(ThemeMode.LIGHT),
            appLanguage = p[Keys.APP_LANGUAGE] ?: d.appLanguage,
            dynamicColor = p[Keys.DYNAMIC] ?: d.dynamicColor,
            activeModelId = p[Keys.ACTIVE_MODEL] ?: "",
            systemPrompt = p[Keys.SYSTEM_PROMPT] ?: d.systemPrompt,
            contextSize = p[Keys.CTX] ?: d.contextSize,
            maxTokens = p[Keys.MAX_TOKENS] ?: d.maxTokens,
            cpuThreads = p[Keys.THREADS] ?: d.cpuThreads,
            temperature = p[Keys.TEMP] ?: d.temperature,
            topP = p[Keys.TOP_P] ?: d.topP,
            topK = p[Keys.TOP_K] ?: d.topK,
            minP = (p[Keys.MIN_P] ?: d.minP).coerceIn(0f, 0.5f),
            assistantPrefill = p[Keys.ASSISTANT_PREFILL] ?: d.assistantPrefill,
            stopWords = p[Keys.STOP_WORDS] ?: d.stopWords,
            showThinking = p[Keys.SHOW_THINKING] ?: d.showThinking,
            enableThinking = p[Keys.ENABLE_THINKING] ?: d.enableThinking,
            enableCoreTools = p[Keys.ENABLE_CORE_TOOLS] ?: d.enableCoreTools,
            showCoreChipInChat = p[Keys.SHOW_CORE_CHIP] ?: d.showCoreChipInChat,
            enableWebTools = p[Keys.ENABLE_WEB_TOOLS] ?: d.enableWebTools,
            showWebChipInChat = p[Keys.SHOW_WEB_CHIP] ?: d.showWebChipInChat,
            webSearchMaxResults = (p[Keys.WEB_SEARCH_MAX_RESULTS] ?: d.webSearchMaxResults).coerceIn(1, 50),
            activeCloudModelId = p[Keys.ACTIVE_CLOUD_MODEL] ?: d.activeCloudModelId,
            cloudApiKeysJson = CloudKeyCrypto.decrypt(p[Keys.CLOUD_API_KEYS_JSON] ?: d.cloudApiKeysJson),
            enableWorkspaceTools = p[Keys.ENABLE_WORKSPACE_TOOLS] ?: d.enableWorkspaceTools,
            showWorkspaceChipInChat = p[Keys.SHOW_WORKSPACE_CHIP] ?: d.showWorkspaceChipInChat,
            workspaceTreeUri = p[Keys.WORKSPACE_TREE_URI] ?: d.workspaceTreeUri,
            workspaceDisplayName = p[Keys.WORKSPACE_DISPLAY_NAME] ?: d.workspaceDisplayName,
            backupTreeUri = p[Keys.BACKUP_TREE_URI] ?: d.backupTreeUri,
            backupDisplayName = p[Keys.BACKUP_DISPLAY_NAME] ?: d.backupDisplayName,
            backupQuotaGb = (p[Keys.BACKUP_QUOTA_GB] ?: d.backupQuotaGb).coerceAtLeast(0.1f),
            directNeutralMode = p[Keys.DIRECT_NEUTRAL_MODE] ?: d.directNeutralMode,
            showStats = p[Keys.SHOW_STATS] ?: d.showStats,
            historyTurns = p[Keys.HISTORY_TURNS] ?: d.historyTurns
        )
    }

    val flow: Flow<PocketSettings> = context.pocketPrefs.data.map(::fromPrefs)

    suspend fun snapshot(): PocketSettings = fromPrefs(context.pocketPrefs.data.first())

    suspend fun update(block: (PocketSettings) -> PocketSettings) {
        context.pocketPrefs.edit { p ->
            val u = block(fromPrefs(p))
            p[Keys.THEME] = u.themeMode.name
            p[Keys.APP_LANGUAGE] = u.appLanguage
            p[Keys.DYNAMIC] = u.dynamicColor
            p[Keys.ACTIVE_MODEL] = u.activeModelId
            p[Keys.SYSTEM_PROMPT] = u.systemPrompt
            p[Keys.CTX] = u.contextSize
            p[Keys.MAX_TOKENS] = u.maxTokens
            p[Keys.THREADS] = u.cpuThreads
            p[Keys.TEMP] = u.temperature
            p[Keys.TOP_P] = u.topP
            p[Keys.TOP_K] = u.topK
            p[Keys.MIN_P] = u.minP.coerceIn(0f, 0.5f)
            p[Keys.ASSISTANT_PREFILL] = u.assistantPrefill
            p[Keys.STOP_WORDS] = u.stopWords
            p[Keys.SHOW_THINKING] = u.showThinking
            p[Keys.ENABLE_THINKING] = u.enableThinking
            p[Keys.ENABLE_CORE_TOOLS] = u.enableCoreTools
            p[Keys.SHOW_CORE_CHIP] = u.showCoreChipInChat
            p[Keys.ENABLE_WEB_TOOLS] = u.enableWebTools
            p[Keys.SHOW_WEB_CHIP] = u.showWebChipInChat
            p[Keys.WEB_SEARCH_MAX_RESULTS] = u.webSearchMaxResults.coerceIn(1, 50)
            p[Keys.ACTIVE_CLOUD_MODEL] = u.activeCloudModelId
            p[Keys.CLOUD_API_KEYS_JSON] = CloudKeyCrypto.encrypt(u.cloudApiKeysJson)
            p[Keys.ENABLE_WORKSPACE_TOOLS] = u.enableWorkspaceTools
            p[Keys.SHOW_WORKSPACE_CHIP] = u.showWorkspaceChipInChat
            p[Keys.WORKSPACE_TREE_URI] = u.workspaceTreeUri
            p[Keys.WORKSPACE_DISPLAY_NAME] = u.workspaceDisplayName
            p[Keys.BACKUP_TREE_URI] = u.backupTreeUri
            p[Keys.BACKUP_DISPLAY_NAME] = u.backupDisplayName
            p[Keys.BACKUP_QUOTA_GB] = u.backupQuotaGb.coerceAtLeast(0.1f)
            p[Keys.DIRECT_NEUTRAL_MODE] = u.directNeutralMode
            p[Keys.SHOW_STATS] = u.showStats
            p[Keys.HISTORY_TURNS] = u.historyTurns
        }
    }
}
