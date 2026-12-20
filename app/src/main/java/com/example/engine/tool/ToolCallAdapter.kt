package com.example.engine.tool

import com.example.data.local.LocalModelEntity
import com.example.data.local.ToolDialectMode
import com.example.engine.EngineMessage

/**
 * Coordinates the 3-layer unified tool calling engine:
 *  Layer 1: Model-native dialect declarations (Gemma 4 / Qwen XML)
 *  Layer 2: Strict JSON envelope fallback
 *  Layer 3: Pluggable parser registry + schema validation + repair prompt
 */
object ToolCallAdapter {

    fun resolveDialect(
        configuredMode: ToolDialectMode,
        localModel: LocalModelEntity?
    ): ToolDialectMode {
        if (configuredMode != ToolDialectMode.AUTO) return configuredMode
        if (localModel == null) return ToolDialectMode.STRICT_JSON
        return when {
            localModel.isGemma4 || localModel.architecture.contains("gemma4", ignoreCase = true) ->
                ToolDialectMode.GEMMA4_NATIVE
            localModel.dialectHint == "GEMMA4_NATIVE" -> ToolDialectMode.GEMMA4_NATIVE
            localModel.dialectHint == "QWEN_XML" ||
                localModel.architecture.contains("qwen", ignoreCase = true) ||
                localModel.architecture.contains("deepseek", ignoreCase = true) ->
                ToolDialectMode.QWEN_XML
            else -> ToolDialectMode.STRICT_JSON
        }
    }

    fun buildSystemPromptWithTools(
        baseSystemPrompt: String,
        tools: List<ToolDefinition>,
        dialect: ToolDialectMode,
        workspaceConfigured: Boolean
    ): String {
        if (tools.isEmpty()) return baseSystemPrompt

        val workspaceNote = if (workspaceConfigured) {
            "当前已挂载用户授权的 SAF 工作区目录（包含 memory/、knowledge/、strategies/、reports/、logs/）。"
        } else {
            "当前尚未挂载外部 SAF 工作区目录；若用户要求读写文件，请先提示其在「工作区」页面选择合法文件夹。"
        }

        val toolProtocolBlock = when (dialect) {
            ToolDialectMode.GEMMA4_NATIVE -> buildString {
                appendLine("【工具声明（Gemma 4 原生协议）】")
                tools.forEach { appendLine(it.toGemma4Declaration()) }
                appendLine()
                appendLine("当你需要调用工具时，请严格输出以下原生格式（可一次输出多个，不要加 Markdown 代码块）：")
                appendLine("<|tool_call>call:工具名{参数名: \"参数值\"}<|/tool_call>")
                appendLine("收到 <|tool_response> 后，再基于结果继续思考或向用户汇报。")
            }

            ToolDialectMode.QWEN_XML -> buildString {
                appendLine("【工具声明（XML 协议）】")
                appendLine("<tools>")
                tools.forEach { appendLine(it.toCompactJsonSchemaString()) }
                appendLine("</tools>")
                appendLine("当你需要调用工具时，请严格输出：")
                appendLine("<tool_call>{\"name\": \"工具名\", \"arguments\": {\"参数名\": \"参数值\"}}</tool_call>")
            }

            ToolDialectMode.STRICT_JSON, ToolDialectMode.AUTO -> buildString {
                appendLine("【工具声明（统一 JSON 协议）】")
                tools.forEach { appendLine("- ${it.toCompactJsonSchemaString()}") }
                appendLine()
                appendLine("若需要调用工具，请仅输出一段合法 JSON（不要掺杂多余解释）：")
                appendLine("{\"tool_call\": {\"name\": \"工具名\", \"arguments\": {\"参数名\": \"参数值\"}}}")
            }
        }

        return buildString {
            appendLine(baseSystemPrompt.trim())
            appendLine()
            appendLine(workspaceNote)
            appendLine()
            appendLine(toolProtocolBlock.trim())
            appendLine()
            appendLine("不需要调用工具时，直接用清晰中文回复用户即可。")
        }
    }

    fun formatLocalPrompt(
        messages: List<EngineMessage>,
        tools: List<ToolDefinition>,
        dialect: ToolDialectMode,
        workspaceConfigured: Boolean
    ): Pair<String, String> {
        val baseSystem = messages.firstOrNull { it.role == "system" }?.content
            ?: "你是 CoreLoop 智能助手。"
        val fullSystem = buildSystemPromptWithTools(baseSystem, tools, dialect, workspaceConfigured)

        val sb = StringBuilder()
        messages.filter { it.role != "system" }.forEach { msg ->
            when (msg.role) {
                "user" -> sb.appendLine("用户：${msg.content}")
                "assistant" -> {
                    if (msg.toolCalls.isNotEmpty() && dialect == ToolDialectMode.GEMMA4_NATIVE) {
                        msg.toolCalls.forEach { tc ->
                            val argsInline = tc.arguments.entries.joinToString(", ") { (k, v) ->
                                "$k: \"${v.replace("\"", "\\\"")}\""
                            }
                            sb.appendLine("助手：<|tool_call>call:${tc.name}{$argsInline}<|/tool_call>")
                        }
                    } else {
                        sb.appendLine("助手：${msg.content}")
                    }
                }
                "tool" -> {
                    if (dialect == ToolDialectMode.GEMMA4_NATIVE) {
                        sb.appendLine("<|tool_response>response:${msg.name ?: "tool"}{result: \"${msg.content.take(2800).replace("\"", "'")}\"}<tool_response|>")
                    } else {
                        sb.appendLine("[工具结果 ${msg.name ?: "tool"}]：${msg.content.take(2800)}")
                    }
                }
            }
        }
        sb.append("助手：")
        return fullSystem to sb.toString()
    }

    fun formatRepairPrompt(errors: List<String>, dialect: ToolDialectMode): String {
        val hint = when (dialect) {
            ToolDialectMode.GEMMA4_NATIVE -> "<|tool_call>call:工具名{参数名: \"参数值\"}<|/tool_call>"
            ToolDialectMode.QWEN_XML -> "<tool_call>{\"name\": \"工具名\", \"arguments\": {...}}</tool_call>"
            else -> "{\"tool_call\": {\"name\": \"工具名\", \"arguments\": {...}}}"
        }
        return "上一次工具调用格式校验失败：${errors.joinToString("；")}。请修正后严格按此格式重新输出一次：$hint"
    }

    fun parseModelOutput(rawText: String): ToolParseOutcome = DialectParsers.parse(rawText)
}
