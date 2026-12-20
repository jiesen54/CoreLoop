package com.example.engine

import com.example.data.local.CloudProviderEntity
import com.example.data.local.KeystoreCrypto
import com.example.engine.tool.ToolCall
import com.example.engine.tool.ToolDefinition
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit

/**
 * OpenAI-compatible streaming SSE chat client supporting DeepSeek, OpenAI, Qwen,
 * OpenRouter, SiliconFlow, Ollama, vLLM, and any custom Base URL + API Key endpoint.
 */
class CloudOpenAiEngine(
    private val provider: CloudProviderEntity,
    private val okHttpClient: OkHttpClient = defaultClient()
) : LlmEngine {

    override val label: String = "${provider.name} · ${provider.modelId}"
    override val isLocal: Boolean = false
    override val supportsNativeOpenAiTools: Boolean = provider.supportsToolCalling

    @Volatile
    private var activeCall: Call? = null

    @Volatile
    private var cancelled = false

    override fun streamChat(
        messages: List<EngineMessage>,
        tools: List<ToolDefinition>,
        config: GenerationConfig
    ): Flow<StreamEvent> = flow {
        cancelled = false
        val apiKey = KeystoreCrypto.decrypt(provider.encryptedApiKey)
        val isLocalLan = provider.baseUrl.startsWith("http://192.168.") ||
            provider.baseUrl.startsWith("http://127.") ||
            provider.baseUrl.startsWith("http://10.") ||
            provider.baseUrl.startsWith("http://localhost")

        if (apiKey.isBlank() && !isLocalLan) {
            emit(StreamEvent.Error("请先在「模型 → 云端接口」中为 ${provider.name} 填写 API Key。"))
            return@flow
        }

        val endpoint = buildChatCompletionsUrl(provider.baseUrl)
        val payload = buildRequestJson(messages, tools, config)
        val requestBuilder = Request.Builder()
            .url(endpoint)
            .header("Content-Type", "application/json")
            .header("Accept", "text/event-stream")
            .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))

        if (apiKey.isNotBlank()) {
            requestBuilder.header("Authorization", "Bearer $apiKey")
        }

        val startMs = System.currentTimeMillis()
        var firstTokenMs = 0L
        val textBuilder = StringBuilder()
        val thinkingBuilder = StringBuilder()
        val toolCallAccumulators = linkedMapOf<Int, MutableToolAccumulator>()

        try {
            val call = okHttpClient.newCall(requestBuilder.build())
            activeCall = call
            val response = call.execute()
            response.use { resp ->
                if (!resp.isSuccessful) {
                    val errBody = resp.body?.string().orEmpty().take(360)
                    emit(StreamEvent.Error("云端接口 HTTP ${resp.code}：$errBody"))
                    return@flow
                }

                val body = resp.body ?: run {
                    emit(StreamEvent.Error("云端接口返回空响应体"))
                    return@flow
                }

                val contentType = resp.header("Content-Type").orEmpty()
                if (contentType.contains("application/json") && !contentType.contains("event-stream")) {
                    val raw = body.string()
                    val json = JSONObject(raw)
                    val choice = json.optJSONArray("choices")?.optJSONObject(0)
                    val msg = choice?.optJSONObject("message")
                    val content = msg?.optString("content").orEmpty()
                    val reasoning = msg?.optString("reasoning_content").orEmpty()
                    if (reasoning.isNotBlank()) emit(StreamEvent.Thinking(reasoning))
                    if (content.isNotBlank()) emit(StreamEvent.Token(content))

                    val calls = parseCompleteToolCalls(msg?.optJSONArray("tool_calls"))
                    if (calls.isNotEmpty()) emit(StreamEvent.NativeToolCalls(calls))

                    val totalMs = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
                    val usageTokens = json.optJSONObject("usage")?.optInt("completion_tokens") ?: 0
                    val tokens = if (usageTokens > 0) usageTokens else (content.length / 3).coerceAtLeast(1)
                    emit(
                        StreamEvent.Completed(
                            fullText = content,
                            thinkingText = reasoning,
                            stats = GenerationStats(
                                ttftMs = totalMs,
                                totalMs = totalMs,
                                tokenCount = tokens,
                                tokensPerSecond = tokens / (totalMs / 1000f),
                                modelLabel = provider.modelId
                            )
                        )
                    )
                    return@flow
                }

                BufferedReader(InputStreamReader(body.byteStream(), Charsets.UTF_8)).use { reader ->
                    while (!cancelled) {
                        val line = reader.readLine() ?: break
                        if (!line.startsWith("data:")) continue
                        val data = line.removePrefix("data:").trim()
                        if (data.isEmpty() || data == "[DONE]") break

                        val chunk = runCatching { JSONObject(data) }.getOrNull() ?: continue
                        val delta = chunk.optJSONArray("choices")
                            ?.optJSONObject(0)
                            ?.optJSONObject("delta") ?: continue

                        val reasoningPiece = delta.optString("reasoning_content", "")
                        if (reasoningPiece.isNotEmpty()) {
                            if (firstTokenMs == 0L) firstTokenMs = System.currentTimeMillis() - startMs
                            thinkingBuilder.append(reasoningPiece)
                            emit(StreamEvent.Thinking(reasoningPiece))
                        }

                        val contentPiece = delta.optString("content", "")
                        if (contentPiece.isNotEmpty()) {
                            if (firstTokenMs == 0L) firstTokenMs = System.currentTimeMillis() - startMs
                            textBuilder.append(contentPiece)
                            emit(StreamEvent.Token(contentPiece))
                        }

                        val tcArray = delta.optJSONArray("tool_calls")
                        if (tcArray != null) {
                            for (i in 0 until tcArray.length()) {
                                val item = tcArray.optJSONObject(i) ?: continue
                                val idx = item.optInt("index", i)
                                val acc = toolCallAccumulators.getOrPut(idx) { MutableToolAccumulator() }
                                val id = item.optString("id", "")
                                if (id.isNotBlank()) acc.id = id
                                val fn = item.optJSONObject("function")
                                if (fn != null) {
                                    val name = fn.optString("name", "")
                                    if (name.isNotBlank()) acc.name = name
                                    val argsPart = fn.optString("arguments", "")
                                    if (argsPart.isNotEmpty()) acc.arguments.append(argsPart)
                                }
                            }
                        }
                    }
                }
            }

            if (cancelled) {
                emit(StreamEvent.Error("已取消云端生成"))
                return@flow
            }

            val assembledCalls = toolCallAccumulators.values.mapNotNull { acc ->
                if (acc.name.isBlank()) null
                else {
                    val argsMap = parseJsonObjectToMap(acc.arguments.toString())
                    ToolCall(
                        id = acc.id.ifBlank { "call_${System.nanoTime()}" },
                        name = acc.name,
                        arguments = argsMap,
                        dialectUsed = "OPENAI_NATIVE",
                        rawText = acc.arguments.toString()
                    )
                }
            }
            if (assembledCalls.isNotEmpty()) {
                emit(StreamEvent.NativeToolCalls(assembledCalls))
            }

            val totalMs = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
            val fullText = textBuilder.toString()
            val approxTokens = (fullText.length / 3.2f).toInt().coerceAtLeast(1)
            emit(
                StreamEvent.Completed(
                    fullText = fullText,
                    thinkingText = thinkingBuilder.toString(),
                    stats = GenerationStats(
                        ttftMs = if (firstTokenMs > 0L) firstTokenMs else totalMs,
                        totalMs = totalMs,
                        tokenCount = approxTokens,
                        tokensPerSecond = approxTokens / (totalMs / 1000f),
                        modelLabel = provider.modelId
                    )
                )
            )
        } catch (t: Throwable) {
            if (!cancelled) {
                emit(StreamEvent.Error("请求失败：${t.message ?: t::class.java.simpleName}"))
            }
        } finally {
            activeCall = null
        }
    }.flowOn(Dispatchers.IO)

    override fun cancel() {
        cancelled = true
        activeCall?.cancel()
    }

    private fun buildRequestJson(
        messages: List<EngineMessage>,
        tools: List<ToolDefinition>,
        config: GenerationConfig
    ): JSONObject {
        val msgArray = JSONArray()
        messages.forEach { m ->
            val obj = JSONObject()
                .put("role", m.role)
                .put("content", m.content)
            if (m.role == "tool" && !m.toolCallId.isNullOrBlank()) {
                obj.put("tool_call_id", m.toolCallId)
            }
            if (m.role == "assistant" && m.toolCalls.isNotEmpty()) {
                val tcArr = JSONArray()
                m.toolCalls.forEach { tc ->
                    tcArr.put(
                        JSONObject()
                            .put("id", tc.id)
                            .put("type", "function")
                            .put(
                                "function",
                                JSONObject()
                                    .put("name", tc.name)
                                    .put("arguments", JSONObject(tc.arguments).toString())
                            )
                    )
                }
                obj.put("tool_calls", tcArr)
            }
            msgArray.put(obj)
        }

        val root = JSONObject()
            .put("model", provider.modelId)
            .put("messages", msgArray)
            .put("stream", true)
            .put("temperature", config.temperature.toDouble())
            .put("top_p", config.topP.toDouble())
            .put("max_tokens", config.maxTokens)

        if (provider.supportsToolCalling && tools.isNotEmpty()) {
            val toolsArray = JSONArray()
            tools.forEach { t ->
                toolsArray.put(t.toOpenAiFunctionJson())
            }
            root.put("tools", toolsArray)
            root.put("tool_choice", "auto")
        }
        return root
    }

    private fun parseCompleteToolCalls(arr: JSONArray?): List<ToolCall> {
        if (arr == null) return emptyList()
        val list = mutableListOf<ToolCall>()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val fn = item.optJSONObject("function") ?: continue
            val name = fn.optString("name", "")
            val rawArgs = fn.optString("arguments", "{}")
            if (name.isNotBlank()) {
                list.add(
                    ToolCall(
                        id = item.optString("id", "call_$i"),
                        name = name,
                        arguments = parseJsonObjectToMap(rawArgs),
                        dialectUsed = "OPENAI_NATIVE",
                        rawText = rawArgs
                    )
                )
            }
        }
        return list
    }

    private fun parseJsonObjectToMap(raw: String): Map<String, String> {
        return runCatching {
            val obj = JSONObject(raw.ifBlank { "{}" })
            val map = linkedMapOf<String, String>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                map[k] = obj.opt(k)?.toString().orEmpty()
            }
            map
        }.getOrDefault(emptyMap())
    }

    private data class MutableToolAccumulator(
        var id: String = "",
        var name: String = "",
        val arguments: StringBuilder = StringBuilder()
    )

    companion object {
        fun buildChatCompletionsUrl(baseUrl: String): String {
            val clean = baseUrl.trim().trimEnd('/')
            return if (clean.endsWith("/chat/completions")) clean else "$clean/chat/completions"
        }

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
    }
}
