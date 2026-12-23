package com.example.engine

import net.ladenthin.llama.value.ToolCall
import net.ladenthin.llama.value.ToolDefinition
import org.json.JSONArray
import org.json.JSONObject

enum class ModelToolDialect(val label: String) {
    NATIVE_OPENAI("原生 OpenAI / Jinja"),
    HERMES_XML("Hermes / Qwen XML (<tool_call>)"),
    LLAMA3_PYTHON("Llama 3.x (<|python_tag|>)"),
    MISTRAL_CALLS("Mistral ([TOOL_CALLS])"),
    GEMMA_NATIVE("Gemma 原生")
}

data class FallbackParseResult(
    val toolCalls: List<ToolCall>,
    val cleanedText: String
)

data class ToolExecutionRecord(
    val id: String,
    val name: String,
    val argumentsJson: String,
    val resultCompact: String
)

/**
 * Unified multi-model tool-calling adapter inspired by llama.cpp common/chat.cpp,
 * Ollama, and LiteLLM format handlers.
 *
 * Bridges differences across Hermes 2/3, Qwen 2.5/3, DeepSeek, Llama 3.1/3.2/3.3,
 * Mistral/Mixtral, and Gemma GGUFs — especially when third-party GGUFs ship with
 * incomplete or missing embedded tokenizer.chat_template entries.
 */
object UnifiedToolCallAdapter {

    fun detectDialect(
        architecture: String,
        displayName: String,
        fileName: String,
        chatTemplate: String = ""
    ): ModelToolDialect {
        val combined = "$architecture $displayName $fileName".lowercase()
        val tpl = chatTemplate.lowercase()
        return when {
            combined.contains("hermes") || combined.contains("nous") -> ModelToolDialect.HERMES_XML
            combined.contains("qwen") || combined.contains("deepseek") ||
                combined.contains("glm") || combined.contains("yi-") ||
                combined.contains("internlm") || combined.contains("command-r") -> ModelToolDialect.HERMES_XML
            combined.contains("mistral") || combined.contains("mixtral") ||
                combined.contains("devstral") || tpl.contains("[tool_calls]") -> ModelToolDialect.MISTRAL_CALLS
            combined.contains("gemma") -> ModelToolDialect.GEMMA_NATIVE
            combined.contains("llama-3") || combined.contains("llama3") ||
                combined.contains("llama_3") || tpl.contains("<|python_tag|>") -> ModelToolDialect.LLAMA3_PYTHON
            tpl.contains("<tool_call>") -> ModelToolDialect.HERMES_XML
            else -> ModelToolDialect.NATIVE_OPENAI
        }
    }

    fun templateSupportsNativeToolCalls(
        dialect: ModelToolDialect,
        chatTemplate: String
    ): Boolean {
        if (dialect == ModelToolDialect.GEMMA_NATIVE || dialect == ModelToolDialect.NATIVE_OPENAI) {
            return true
        }
        return chatTemplate.contains("tool_calls", ignoreCase = true)
    }

    /**
     * Builds a compact tool protocol instruction block for models whose embedded Jinja
     * templates frequently omit or mis-declare tool definitions (e.g., Hermes-3, Llama 3.1,
     * Mistral, or any GGUF with empty chat_template).
     */
    fun buildProtocolHint(
        dialect: ModelToolDialect,
        hasNativeTemplate: Boolean,
        tools: List<ToolDefinition>
    ): String {
        if (tools.isEmpty()) return ""
        val needsExplicitSchema = !hasNativeTemplate || dialect in setOf(
            ModelToolDialect.HERMES_XML,
            ModelToolDialect.LLAMA3_PYTHON,
            ModelToolDialect.MISTRAL_CALLS
        )
        if (!needsExplicitSchema) return ""

        val schemaLines = tools.joinToString("\n") { t ->
            """- ${t.name}: ${t.description} 参数JSON: ${t.parametersSchemaJson}"""
        }
        return when (dialect) {
            ModelToolDialect.MISTRAL_CALLS ->
                "可用工具（需要调用时严格按 `[TOOL_CALLS] [{\"name\":\"工具名\",\"arguments\":{...}}]` 输出，不要虚构执行结果）：\n$schemaLines"
            ModelToolDialect.LLAMA3_PYTHON ->
                "可用工具（需要调用时严格按 `<tool_call>{\"name\":\"工具名\",\"arguments\":{...}}</tool_call>` 或 `<|python_tag|>{\"name\":\"工具名\",\"parameters\":{...}}` 输出）：\n$schemaLines"
            else ->
                "可用工具（需要调用时严格按 `<tool_call>{\"name\":\"工具名\",\"arguments\":{...}}</tool_call>` 输出，可连续多次调用）：\n$schemaLines"
        }
    }

    /**
     * Fallback extractor invoked when llama.cpp's native parser returned zero structured toolCalls.
     * Supports:
     * 1) `<tool_call>...</tool_call>` (including unclosed `<tool_call>{...}` cut off by stop tokens)
     * 2) `<function=name>{...}</function>` (XML function variants)
     * 3) `[TOOL_CALLS] [...]` (Mistral / Mixtral / Devstral)
     * 4) `<|python_tag|>{...}` (Llama 3.1/3.2/3.3)
     * 5) Fenced ```tool_call ...``` or ```json ...``` ONLY matching known registered tool names
     */
    fun extractFallbackToolCalls(
        rawText: String,
        knownToolNames: Set<String>
    ): FallbackParseResult {
        if (rawText.isBlank()) return FallbackParseResult(emptyList(), rawText)
        val found = mutableListOf<ToolCall>()
        var cleaned = rawText
        var seq = 1

        fun addFromJson(jsonText: String): Boolean {
            val trimmed = jsonText.trim()
            if (trimmed.isEmpty()) return false
            val sanitized = trimmed.replace(Regex(""",\s*([}\]])"""), "$1")
            return runCatching {
                val parsed = mutableListOf<JSONObject>()
                if (sanitized.startsWith("[")) {
                    val arr = JSONArray(sanitized)
                    for (i in 0 until arr.length()) arr.optJSONObject(i)?.let(parsed::add)
                } else {
                    parsed.add(JSONObject(sanitized))
                }
                var addedAny = false
                for (obj in parsed) {
                    val tc = jsonObjectToToolCall(obj, knownToolNames, seq)
                    if (tc != null) {
                        found.add(tc)
                        seq++
                        addedAny = true
                    }
                }
                addedAny
            }.getOrDefault(false)
        }

        // 1) <tool_call>...</tool_call>
        val xmlRegex = Regex("""<tool_call>\s*(.*?)\s*</tool_call>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        cleaned = xmlRegex.replace(cleaned) { m ->
            if (addFromJson(m.groupValues[1])) "" else m.value
        }

        // 1b) Unclosed <tool_call>{...} when <|im_end|> / EOS stopped generation before </tool_call>
        val unclosedXmlRegex = Regex("""<tool_call>\s*(\{.*\}|\[.*\])\s*$""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        cleaned = unclosedXmlRegex.replace(cleaned) { m ->
            if (addFromJson(m.groupValues[1])) "" else m.value
        }

        // 2) <function=tool_name>{...}</function>
        val fnTagRegex = Regex("""<function\s*=\s*([a-zA-Z0-9_]+)\s*>\s*(.*?)\s*</function>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        cleaned = fnTagRegex.replace(cleaned) { m ->
            val name = m.groupValues[1].trim()
            val body = m.groupValues[2].trim().ifBlank { "{}" }
            if (knownToolNames.isEmpty() || name in knownToolNames) {
                val argsOk = runCatching { JSONObject(body).toString() }.getOrNull()
                if (argsOk != null) {
                    found.add(ToolCall("fb_${seq++}", name, argsOk))
                    return@replace ""
                }
            }
            m.value
        }

        // 3) [TOOL_CALLS] [...] or [TOOL_CALLS] {...}
        val mistralRegex = Regex("""\[TOOL_CALLS\]\s*(\[.*?\]|\{.*\})""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        cleaned = mistralRegex.replace(cleaned) { m ->
            if (addFromJson(m.groupValues[1])) "" else m.value
        }

        // 4) <|python_tag|>{...}
        val pyTagRegex = Regex("""<\|python_tag\|>\s*(\{.*\})""", RegexOption.DOT_MATCHES_ALL)
        cleaned = pyTagRegex.replace(cleaned) { m ->
            if (addFromJson(m.groupValues[1])) "" else m.value
        }

        // 5) Fenced ```tool_call or ```json matching known tool names only
        if (found.isEmpty() && knownToolNames.isNotEmpty()) {
            val fenceRegex = Regex("""```(?:tool_call|json)?\s*\n(.*?)\n```""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
            cleaned = fenceRegex.replace(cleaned) { m ->
                val block = m.groupValues[1].trim()
                if (block.startsWith("{") || block.startsWith("[")) {
                    val before = found.size
                    addFromJson(block)
                    if (found.size > before) "" else m.value
                } else m.value
            }
        }

        return FallbackParseResult(
            toolCalls = found,
            cleanedText = cleaned.replace(Regex("""\n{3,}"""), "\n\n").trim()
        )
    }

    fun formatAssistantToolCallsText(
        dialect: ModelToolDialect,
        leadingText: String,
        calls: List<ToolCall>
    ): String {
        val blocks = when (dialect) {
            ModelToolDialect.MISTRAL_CALLS -> {
                val arr = JSONArray()
                calls.forEach { tc ->
                    val argsObj = runCatching { JSONObject(tc.argumentsJson) }.getOrElse { tc.argumentsJson }
                    arr.put(JSONObject().put("name", tc.name).put("arguments", argsObj))
                }
                "[TOOL_CALLS] $arr"
            }
            ModelToolDialect.LLAMA3_PYTHON -> {
                calls.joinToString("\n") { tc ->
                    val argsObj = runCatching { JSONObject(tc.argumentsJson) }.getOrElse { tc.argumentsJson }
                    val payload = JSONObject().put("name", tc.name).put("arguments", argsObj)
                    "<tool_call>\n$payload\n</tool_call>"
                }
            }
            else -> {
                calls.joinToString("\n") { tc ->
                    val argsObj = runCatching { JSONObject(tc.argumentsJson) }.getOrElse { tc.argumentsJson }
                    val payload = JSONObject().put("name", tc.name).put("arguments", argsObj)
                    "<tool_call>\n$payload\n</tool_call>"
                }
            }
        }
        return if (leadingText.isBlank()) blocks else "${leadingText.trim()}\n$blocks"
    }

    fun formatFallbackToolResponse(toolName: String, outputJson: String): String =
        "<tool_response>\n" +
            JSONObject()
                .put("name", toolName)
                .put("content", runCatching { JSONObject(outputJson) }.getOrElse { outputJson })
                .toString() +
            "\n</tool_response>"

    fun encodeToolTraceJson(records: List<ToolExecutionRecord>): String {
        if (records.isEmpty()) return ""
        val arr = JSONArray()
        records.forEach { r ->
            arr.put(
                JSONObject()
                    .put("id", r.id)
                    .put("name", r.name)
                    .put("arguments", r.argumentsJson)
                    .put("result", r.resultCompact)
            )
        }
        return arr.toString()
    }

    fun decodeToolTraceJson(raw: String): List<ToolExecutionRecord> {
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val name = o.optString("name").trim()
                    if (name.isEmpty()) continue
                    add(
                        ToolExecutionRecord(
                            id = o.optString("id").ifBlank { "hist_$i" },
                            name = name,
                            argumentsJson = o.optString("arguments").ifBlank { "{}" },
                            resultCompact = o.optString("result").ifBlank { "{}" }
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    /**
     * Reconstructs an assistant turn that executed tools into authentic context messages so
     * models like Hermes-3-Llama-3.1-8B keep seeing real <tool_call>/<tool_response> examples
     * across conversation turns instead of plain-text-only replies that induce hallucination.
     */
    fun buildHistoryMessagesForAssistantTurn(
        dialect: ModelToolDialect,
        chatTemplate: String,
        cleanedFinalText: String,
        toolTraceJson: String
    ): List<net.ladenthin.llama.value.ChatMessage> {
        val trace = decodeToolTraceJson(toolTraceJson)
        if (trace.isEmpty()) {
            return listOf(net.ladenthin.llama.value.ChatMessage("assistant", cleanedFinalText.take(4000)))
        }
        val calls = trace.map { ToolCall(it.id, it.name, it.argumentsJson) }
        val useNative = templateSupportsNativeToolCalls(dialect, chatTemplate)
        val out = mutableListOf<net.ladenthin.llama.value.ChatMessage>()
        if (useNative) {
            out += net.ladenthin.llama.value.ChatMessage.assistantToolCalls("", calls)
            trace.forEach { rec ->
                out += net.ladenthin.llama.value.ChatMessage.toolResult(rec.id, rec.resultCompact)
            }
        } else {
            out += net.ladenthin.llama.value.ChatMessage(
                "assistant",
                formatAssistantToolCallsText(dialect, "", calls)
            )
            val combinedResp = trace.joinToString("\n") { rec ->
                formatFallbackToolResponse(rec.name, rec.resultCompact)
            }
            out += net.ladenthin.llama.value.ChatMessage("user", combinedResp)
        }
        val reply = cleanedFinalText.trim().take(4000)
        if (reply.isNotBlank()) {
            out += net.ladenthin.llama.value.ChatMessage("assistant", reply)
        } else if (!useNative) {
            // Preserve strict user/assistant alternation before the next user message.
            out += net.ladenthin.llama.value.ChatMessage("assistant", "已完成上述工具执行。")
        }
        return out
    }

    private fun jsonObjectToToolCall(
        obj: JSONObject,
        knownToolNames: Set<String>,
        seq: Int
    ): ToolCall? {
        val fnObj = obj.optJSONObject("function")
        val name = (fnObj?.optString("name") ?: obj.optString("name")).trim()
        if (name.isBlank()) return null
        if (knownToolNames.isNotEmpty() && name !in knownToolNames) return null

        val rawArgs = when {
            fnObj?.has("arguments") == true -> fnObj.get("arguments")
            obj.has("arguments") -> obj.get("arguments")
            obj.has("parameters") -> obj.get("parameters")
            obj.has("args") -> obj.get("args")
            else -> JSONObject()
        }
        val argsJson = when (rawArgs) {
            is JSONObject -> rawArgs.toString()
            is String -> rawArgs.trim().ifBlank { "{}" }
            else -> "{}"
        }
        val id = obj.optString("id").trim().ifBlank { "fb_$seq" }
        return ToolCall(id, name, argsJson)
    }
}
