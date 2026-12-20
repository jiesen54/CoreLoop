package com.example.engine.tool

import org.json.JSONObject

/**
 * Layer 3 pluggable parser registry covering:
 *  1) Gemma 4 native (<|tool_call>call:name{key: "val"}<|/tool_call> or <tool_call|>)
 *  2) Qwen / Hermes XML (<tool_call>{...}</tool_call>)
 *  3) Fenced JSON / tool_call markdown blocks
 *  4) Raw JSON envelope {"tool_call": {"name": ..., "arguments": {...}}}
 * Also extracts and strips <think>...</think> and Gemma 4 thought channels cleanly.
 */
object DialectParsers {

    private val THINK_TAG_REGEX = Regex(
        """<think>(.*?)</think>""",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
    )
    private val GEMMA_THOUGHT_REGEX = Regex(
        """<\|channel>thought\s*(.*?)<channel\|>""",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
    )
    private val GEMMA4_TOOL_REGEX = Regex(
        """<\|tool_call>\s*call:([a-zA-Z0-9_]+)\s*(\{.*?\})\s*(?:<\|/tool_call>|<tool_call\|>|</tool_call>)""",
        setOf(RegexOption.DOT_MATCHES_ALL)
    )
    private val QWEN_XML_REGEX = Regex(
        """<tool_call>\s*(\{.*?\})\s*</tool_call>""",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
    )
    private val FENCED_TOOL_REGEX = Regex(
        """```(?:json|tool_call|tool)\s*(\{.*?\})\s*```""",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
    )

    fun extractThinking(raw: String): Pair<String, String> {
        val thoughts = mutableListOf<String>()
        var cleaned = THINK_TAG_REGEX.replace(raw) { m ->
            val t = m.groupValues[1].trim()
            if (t.isNotEmpty()) thoughts.add(t)
            ""
        }
        cleaned = GEMMA_THOUGHT_REGEX.replace(cleaned) { m ->
            val t = m.groupValues[1].trim()
            if (t.isNotEmpty()) thoughts.add(t)
            ""
        }
        return thoughts.joinToString("\n\n").trim() to cleaned.trim()
    }

    fun parse(rawOutput: String): ToolParseOutcome {
        val (thinking, withoutThinking) = extractThinking(rawOutput)
        val calls = mutableListOf<ToolCall>()
        var dialect = "NONE"
        var cleaned = withoutThinking

        // 1. Gemma 4 Native syntax
        val gemmaMatches = GEMMA4_TOOL_REGEX.findAll(withoutThinking).toList()
        if (gemmaMatches.isNotEmpty()) {
            dialect = "GEMMA4_NATIVE"
            gemmaMatches.forEachIndexed { idx, m ->
                val name = m.groupValues[1].trim()
                val rawArgs = m.groupValues[2].trim()
                val parsedArgs = parseLooseKeyValueOrJson(rawArgs)
                calls.add(
                    ToolCall(
                        id = "gemma4_${System.nanoTime()}_$idx",
                        name = name,
                        arguments = parsedArgs,
                        dialectUsed = "GEMMA4_NATIVE",
                        rawText = m.value
                    )
                )
            }
            cleaned = GEMMA4_TOOL_REGEX.replace(cleaned, "").trim()
        }

        // 2. Qwen / Hermes XML syntax
        if (calls.isEmpty()) {
            val xmlMatches = QWEN_XML_REGEX.findAll(withoutThinking).toList()
            if (xmlMatches.isNotEmpty()) {
                dialect = "QWEN_XML"
                xmlMatches.forEachIndexed { idx, m ->
                    parseToolJsonEnvelope(m.groupValues[1], "QWEN_XML", idx, m.value)?.let {
                        calls.add(it)
                    }
                }
                if (calls.isNotEmpty()) {
                    cleaned = QWEN_XML_REGEX.replace(cleaned, "").trim()
                }
            }
        }

        // 3. Fenced markdown json / tool_call blocks
        if (calls.isEmpty()) {
            val fencedMatches = FENCED_TOOL_REGEX.findAll(withoutThinking).toList()
            fencedMatches.forEachIndexed { idx, m ->
                val parsed = parseToolJsonEnvelope(m.groupValues[1], "STRICT_JSON", idx, m.value)
                if (parsed != null) {
                    calls.add(parsed)
                    cleaned = cleaned.replace(m.value, "").trim()
                }
            }
            if (calls.isNotEmpty()) dialect = "STRICT_JSON"
        }

        // 4. Bare top-level JSON object containing tool_call or name+arguments
        if (calls.isEmpty()) {
            val trimmed = withoutThinking.trim()
            if (trimmed.startsWith("{") && trimmed.endsWith("}")) {
                val parsed = parseToolJsonEnvelope(trimmed, "RAW_JSON", 0, trimmed)
                if (parsed != null) {
                    calls.add(parsed)
                    dialect = "RAW_JSON"
                    cleaned = ""
                }
            }
        }

        // Guard against stray unclosed Gemma 4 tokens leaking to UI
        if (calls.isEmpty() && withoutThinking.contains("<|tool_call>")) {
            val errors = listOf("检测到未闭合的 <|tool_call> 标签，请检查参数引号并完整输出闭合标签。")
            return ToolParseOutcome(
                calls = emptyList(),
                cleanedText = withoutThinking.replace("<|tool_call>", "").trim(),
                extractedThinking = thinking,
                dialectDetected = "MALFORMED_GEMMA4",
                validationErrors = errors
            )
        }

        val validationErrors = validateCalls(calls)
        return ToolParseOutcome(
            calls = calls,
            cleanedText = cleaned,
            extractedThinking = thinking,
            dialectDetected = dialect,
            validationErrors = validationErrors
        )
    }

    private fun validateCalls(calls: List<ToolCall>): List<String> {
        val errs = mutableListOf<String>()
        calls.forEach { call ->
            val spec = CoreLoopTools.byName(call.name)
            if (spec == null) {
                errs.add("未知工具 '${call.name}'，请仅使用声明过的工具名。")
            } else {
                spec.parameters.filter { it.required }.forEach { req ->
                    if (!call.arguments.containsKey(req.name) || call.arguments[req.name].isNullOrBlank()) {
                        errs.add("工具 '${call.name}' 缺少必填参数 '${req.name}'。")
                    }
                }
            }
        }
        return errs
    }

    private fun parseToolJsonEnvelope(
        jsonStr: String,
        dialect: String,
        idx: Int,
        rawText: String
    ): ToolCall? {
        return runCatching {
            val obj = JSONObject(jsonStr.trim())
            val inner = when {
                obj.has("tool_call") && obj.optJSONObject("tool_call") != null -> obj.getJSONObject("tool_call")
                obj.has("function") && obj.optJSONObject("function") != null -> obj.getJSONObject("function")
                else -> obj
            }
            val name = inner.optString("name", inner.optString("tool", "")).trim()
            if (name.isBlank()) return null

            val looksLikeTool = obj.has("tool_call") ||
                obj.has("tool") ||
                inner.has("arguments") ||
                inner.has("parameters") ||
                inner.has("args") ||
                CoreLoopTools.byName(name) != null
            if (!looksLikeTool) return null

            val argsObj = inner.optJSONObject("arguments")
                ?: inner.optJSONObject("parameters")
                ?: inner.optJSONObject("args")
                ?: JSONObject()

            val argsMap = linkedMapOf<String, String>()
            val keys = argsObj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                argsMap[k] = argsObj.opt(k)?.toString().orEmpty()
            }
            ToolCall(
                id = "${dialect.lowercase()}_${System.nanoTime()}_$idx",
                name = name,
                arguments = argsMap,
                dialectUsed = dialect,
                rawText = rawText
            )
        }.getOrNull()
    }

    /**
     * Parses both standard JSON objects and Gemma 4 native unquoted-key syntax
     * including special quote delimiters `<|"|>` / `<|\"|>`.
     */
    fun parseLooseKeyValueOrJson(raw: String): Map<String, String> {
        var normalized = raw.trim()
        // Replace Gemma 4 special quote tokens with standard double quotes
        normalized = normalized
            .replace("<|\\\"|>", "\"")
            .replace("<|\"|>", "\"")

        // First try strict JSON
        runCatching {
            val obj = JSONObject(normalized)
            val map = linkedMapOf<String, String>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                map[k] = obj.opt(k)?.toString().orEmpty()
            }
            return map
        }

        // Fallback: quote unquoted keys like {location: "Tokyo", limit: 3}
        val quotedKeys = normalized.replace(
            Regex("""([\{,]\s*)([a-zA-Z_][a-zA-Z0-9_]*)\s*:""")
        ) { m -> "${m.groupValues[1]}\"${m.groupValues[2]}\":" }

        runCatching {
            val obj = JSONObject(quotedKeys)
            val map = linkedMapOf<String, String>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                map[k] = obj.opt(k)?.toString().orEmpty()
            }
            return map
        }

        // Last resort manual key:value scan inside braces
        val inner = normalized.removePrefix("{").removeSuffix("}")
        val fallback = linkedMapOf<String, String>()
        val pairRegex = Regex("""([a-zA-Z_][a-zA-Z0-9_]*)\s*:\s*(?:"((?:\\.|[^"\\])*)"|'([^']*)'|([^,}]+))""")
        pairRegex.findAll(inner).forEach { m ->
            val key = m.groupValues[1]
            val value = when {
                m.groupValues[2].isNotEmpty() -> m.groupValues[2]
                    .replace("\\n", "\n")
                    .replace("\\\"", "\"")
                m.groupValues[3].isNotEmpty() -> m.groupValues[3]
                else -> m.groupValues[4].trim()
            }
            fallback[key] = value
        }
        return fallback
    }
}
