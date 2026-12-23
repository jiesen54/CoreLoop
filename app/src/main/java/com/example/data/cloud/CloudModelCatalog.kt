package com.example.data.cloud

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

enum class CloudProvider(
    val label: String,
    val defaultBaseUrl: String,
    val keyPlaceholder: String
) {
    GEMINI("Google Gemini", "https://generativelanguage.googleapis.com", "AIza..."),
    OPENAI("OpenAI", "https://api.openai.com/v1", "sk-..."),
    ANTHROPIC("Anthropic Claude", "https://api.anthropic.com/v1", "sk-ant-..."),
    DEEPSEEK("DeepSeek", "https://api.deepseek.com/v1", "sk-..."),
    QWEN("阿里通义 DashScope", "https://dashscope.aliyuncs.com/compatible-mode/v1", "sk-..."),
    OPENROUTER("OpenRouter (Meta/多厂商)", "https://openrouter.ai/api/v1", "sk-or-...")
}

data class CloudModelSpec(
    val id: String,
    val displayName: String,
    val provider: CloudProvider,
    val modelId: String,
    val contextLabel: String,
    val description: String,
    val supportsVision: Boolean = false
)

object CloudModelCatalog {
    val MODELS: List<CloudModelSpec> = listOf(
        CloudModelSpec(
            id = "cloud_gemini_2_5_pro",
            displayName = "Gemini 2.5 Pro",
            provider = CloudProvider.GEMINI,
            modelId = "gemini-2.5-pro",
            contextLabel = "1M ctx",
            description = "Google 旗舰推理与多模态长上下文模型。",
            supportsVision = true
        ),
        CloudModelSpec(
            id = "cloud_gemini_2_5_flash",
            displayName = "Gemini 2.5 Flash",
            provider = CloudProvider.GEMINI,
            modelId = "gemini-2.5-flash",
            contextLabel = "1M ctx",
            description = "Google 高速高性价比全能模型，适合日常对话与工具调用。",
            supportsVision = true
        ),
        CloudModelSpec(
            id = "cloud_gpt_4o",
            displayName = "GPT-4o",
            provider = CloudProvider.OPENAI,
            modelId = "gpt-4o",
            contextLabel = "128K ctx",
            description = "OpenAI 经典全能多模态模型，工具与中文表现均衡。",
            supportsVision = true
        ),
        CloudModelSpec(
            id = "cloud_gpt_4_1",
            displayName = "GPT-4.1",
            provider = CloudProvider.OPENAI,
            modelId = "gpt-4.1",
            contextLabel = "1M ctx",
            description = "OpenAI 强指令遵循与代码长文本旗舰。",
            supportsVision = true
        ),
        CloudModelSpec(
            id = "cloud_claude_sonnet_4",
            displayName = "Claude Sonnet 4",
            provider = CloudProvider.ANTHROPIC,
            modelId = "claude-sonnet-4-20250514",
            contextLabel = "200K ctx",
            description = "Anthropic 均衡编程与写作主力模型。",
            supportsVision = true
        ),
        CloudModelSpec(
            id = "cloud_claude_opus_4",
            displayName = "Claude Opus 4",
            provider = CloudProvider.ANTHROPIC,
            modelId = "claude-opus-4-20250514",
            contextLabel = "200K ctx",
            description = "Anthropic 顶级深度推理与复杂任务模型。",
            supportsVision = true
        ),
        CloudModelSpec(
            id = "cloud_deepseek_v3",
            displayName = "DeepSeek V3",
            provider = CloudProvider.DEEPSEEK,
            modelId = "deepseek-chat",
            contextLabel = "64K ctx",
            description = "国产热门高性价比通用对话与代码模型。"
        ),
        CloudModelSpec(
            id = "cloud_deepseek_r1",
            displayName = "DeepSeek R1",
            provider = CloudProvider.DEEPSEEK,
            modelId = "deepseek-reasoner",
            contextLabel = "64K ctx",
            description = "深度思考推理模型，擅长数学、分析与复杂规划。"
        ),
        CloudModelSpec(
            id = "cloud_qwen_3_235b",
            displayName = "Qwen 3 235B",
            provider = CloudProvider.QWEN,
            modelId = "qwen3-235b-a22b",
            contextLabel = "128K ctx",
            description = "通义千问旗舰 MoE 模型，中文理解与工具调用出色。"
        ),
        CloudModelSpec(
            id = "cloud_llama_4_maverick",
            displayName = "Llama 4 Maverick",
            provider = CloudProvider.OPENROUTER,
            modelId = "meta-llama/llama-4-maverick",
            contextLabel = "1M ctx",
            description = "Meta 开源系旗舰多模态模型（经 OpenRouter 调用）。",
            supportsVision = true
        )
    )

    fun findById(id: String): CloudModelSpec? = MODELS.firstOrNull { it.id == id }

    fun decodeKeys(json: String): Map<String, String> {
        if (json.isBlank()) return emptyMap()
        return runCatching {
            val obj = JSONObject(json)
            buildMap {
                obj.keys().forEach { k ->
                    val v = obj.optString(k).trim()
                    if (v.isNotBlank()) put(k, v)
                }
            }
        }.getOrDefault(emptyMap())
    }

    fun encodeKeys(map: Map<String, String>): String {
        val obj = JSONObject()
        map.forEach { (k, v) -> if (v.isNotBlank()) obj.put(k, v.trim()) }
        return obj.toString()
    }
}

data class CloudReply(
    val text: String,
    val thinking: String = "",
    val outputTokens: Int = 0,
    val totalTokens: Int = 0,
    val latencyMs: Long = 0L,
    val tokensPerSecond: Float = 0f
)

/**
 * Direct HTTPS client for user-configured BYOK cloud models (Gemini, OpenAI, Anthropic,
 * DeepSeek, Qwen/DashScope, OpenRouter). Zero hardcoded keys and zero mock responses.
 */
class CloudChatClient(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .build()
) {
    suspend fun chat(
        spec: CloudModelSpec,
        apiKey: String,
        systemPrompt: String,
        turns: List<Pair<String, String>>, // ("user" | "assistant", text)
        temperature: Float,
        maxTokens: Int
    ): Result<CloudReply> = withContext(Dispatchers.IO) {
        val cleanKey = apiKey.trim()
        if (cleanKey.isBlank()) {
            return@withContext Result.failure(
                IllegalStateException("尚未填写 ${spec.provider.label} API Key。请在「模型管理 → 云端模型」中配置密钥后再发送。")
            )
        }
        val t0 = System.currentTimeMillis()
        runCatching {
            val reply = when (spec.provider) {
                CloudProvider.GEMINI -> callGemini(spec, cleanKey, systemPrompt, turns, temperature, maxTokens)
                CloudProvider.ANTHROPIC -> callAnthropic(spec, cleanKey, systemPrompt, turns, temperature, maxTokens)
                else -> callOpenAiCompatible(spec, cleanKey, systemPrompt, turns, temperature, maxTokens)
            }
            val elapsed = (System.currentTimeMillis() - t0).coerceAtLeast(1L)
            val estOut = if (reply.outputTokens > 0) reply.outputTokens else (reply.text.length / 2).coerceAtLeast(1)
            val tps = estOut / (elapsed / 1000f)
            reply.copy(outputTokens = estOut, latencyMs = elapsed, tokensPerSecond = tps)
        }
    }

    private fun callGemini(
        spec: CloudModelSpec,
        apiKey: String,
        systemPrompt: String,
        turns: List<Pair<String, String>>,
        temperature: Float,
        maxTokens: Int
    ): CloudReply {
        val contents = JSONArray()
        turns.forEach { (role, text) ->
            contents.put(
                JSONObject()
                    .put("role", if (role == "assistant") "model" else "user")
                    .put("parts", JSONArray().put(JSONObject().put("text", text)))
            )
        }
        val bodyObj = JSONObject()
            .put("contents", contents)
            .put(
                "generationConfig",
                JSONObject()
                    .put("temperature", temperature.toDouble())
                    .put("maxOutputTokens", maxTokens.coerceIn(256, 16_384))
            )
        if (systemPrompt.isNotBlank()) {
            bodyObj.put(
                "systemInstruction",
                JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemPrompt)))
            )
        }
        val url = "${spec.provider.defaultBaseUrl}/v1beta/models/${spec.modelId}:generateContent"
        val req = Request.Builder()
            .url(url)
            .header("x-goog-api-key", apiKey)
            .post(bodyObj.toString().toRequestBody(JSON_MEDIA))
            .build()
        return client.newCall(req).execute().use { resp ->
            val raw = readBodyCapped(resp)
            if (!resp.isSuccessful) error("Gemini 请求失败 HTTP ${resp.code}：${raw.take(240)}")
            val root = JSONObject(raw)
            val text = root.optJSONArray("candidates")
                ?.optJSONObject(0)
                ?.optJSONObject("content")
                ?.optJSONArray("parts")
                ?.let { arr ->
                    buildString {
                        for (i in 0 until arr.length()) {
                            arr.optJSONObject(i)?.optString("text")?.let(::append)
                        }
                    }
                }.orEmpty().trim()
            val usage = root.optJSONObject("usageMetadata")
            val outTok = usage?.optInt("candidatesTokenCount", 0) ?: 0
            val totTok = usage?.optInt("totalTokenCount", 0) ?: 0
            CloudReply(text = text.ifBlank { "（云端未返回文本）" }, outputTokens = outTok, totalTokens = totTok)
        }
    }

    private fun callAnthropic(
        spec: CloudModelSpec,
        apiKey: String,
        systemPrompt: String,
        turns: List<Pair<String, String>>,
        temperature: Float,
        maxTokens: Int
    ): CloudReply {
        val msgs = JSONArray()
        turns.forEach { (role, text) ->
            msgs.put(JSONObject().put("role", if (role == "assistant") "assistant" else "user").put("content", text))
        }
        val bodyObj = JSONObject()
            .put("model", spec.modelId)
            .put("max_tokens", maxTokens.coerceIn(256, 8192))
            .put("temperature", temperature.toDouble())
            .put("messages", msgs)
        if (systemPrompt.isNotBlank()) bodyObj.put("system", systemPrompt)
        val req = Request.Builder()
            .url("${spec.provider.defaultBaseUrl}/messages")
            .header("x-api-key", apiKey)
            .header("anthropic-version", "2023-06-01")
            .post(bodyObj.toString().toRequestBody(JSON_MEDIA))
            .build()
        return client.newCall(req).execute().use { resp ->
            val raw = readBodyCapped(resp)
            if (!resp.isSuccessful) error("Claude 请求失败 HTTP ${resp.code}：${raw.take(240)}")
            val root = JSONObject(raw)
            val contentArr = root.optJSONArray("content")
            val text = buildString {
                if (contentArr != null) {
                    for (i in 0 until contentArr.length()) {
                        val item = contentArr.optJSONObject(i) ?: continue
                        if (item.optString("type") == "text") append(item.optString("text"))
                    }
                }
            }.trim()
            val usage = root.optJSONObject("usage")
            val inTok = usage?.optInt("input_tokens", 0) ?: 0
            val outTok = usage?.optInt("output_tokens", 0) ?: 0
            CloudReply(text = text.ifBlank { "（云端未返回文本）" }, outputTokens = outTok, totalTokens = inTok + outTok)
        }
    }

    private fun callOpenAiCompatible(
        spec: CloudModelSpec,
        apiKey: String,
        systemPrompt: String,
        turns: List<Pair<String, String>>,
        temperature: Float,
        maxTokens: Int
    ): CloudReply {
        val msgs = JSONArray()
        if (systemPrompt.isNotBlank()) msgs.put(JSONObject().put("role", "system").put("content", systemPrompt))
        turns.forEach { (role, text) ->
            msgs.put(JSONObject().put("role", if (role == "assistant") "assistant" else "user").put("content", text))
        }
        val bodyObj = JSONObject()
            .put("model", spec.modelId)
            .put("messages", msgs)
            .put("temperature", temperature.toDouble())
            .put("max_tokens", maxTokens.coerceIn(256, 8192))
        val req = Request.Builder()
            .url("${spec.provider.defaultBaseUrl}/chat/completions")
            .header("Authorization", "Bearer $apiKey")
            .post(bodyObj.toString().toRequestBody(JSON_MEDIA))
            .build()
        return client.newCall(req).execute().use { resp ->
            val raw = readBodyCapped(resp)
            if (!resp.isSuccessful) error("${spec.provider.label} 请求失败 HTTP ${resp.code}：${raw.take(240)}")
            val root = JSONObject(raw)
            val msg = root.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")
            val text = msg?.optString("content").orEmpty().trim()
            val reasoning = msg?.optString("reasoning_content").orEmpty().trim()
            val usage = root.optJSONObject("usage")
            val outTok = usage?.optInt("completion_tokens", 0) ?: 0
            val totTok = usage?.optInt("total_tokens", 0) ?: 0
            CloudReply(
                text = text.ifBlank { "（云端未返回文本）" },
                thinking = reasoning,
                outputTokens = outTok,
                totalTokens = totTok
            )
        }
    }

    private fun readBodyCapped(resp: okhttp3.Response, maxBytes: Int = 4 * 1024 * 1024): String {
        val ins = resp.body?.byteStream() ?: return ""
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8192)
        ins.use { s ->
            while (out.size() < maxBytes) {
                val r = s.read(buf, 0, minOf(buf.size, maxBytes - out.size()))
                if (r <= 0) break
                out.write(buf, 0, r)
            }
        }
        return out.toString(Charsets.UTF_8.name())
    }

    companion object {
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    }
}
