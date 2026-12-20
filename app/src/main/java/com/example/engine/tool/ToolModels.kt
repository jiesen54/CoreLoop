package com.example.engine.tool

import org.json.JSONArray
import org.json.JSONObject

data class ToolParamSpec(
    val name: String,
    val type: String, // "string" | "integer" | "number" | "boolean"
    val description: String,
    val required: Boolean = false
)

data class ToolDefinition(
    val name: String,
    val description: String,
    val parameters: List<ToolParamSpec>,
    val category: String = "general" // "web" | "workspace" | "utility"
) {
    fun toOpenAiFunctionJson(): JSONObject {
        val props = JSONObject()
        val req = JSONArray()
        parameters.forEach { p ->
            props.put(
                p.name,
                JSONObject()
                    .put("type", p.type)
                    .put("description", p.description)
            )
            if (p.required) req.put(p.name)
        }
        return JSONObject()
            .put("type", "function")
            .put(
                "function",
                JSONObject()
                    .put("name", name)
                    .put("description", description)
                    .put(
                        "parameters",
                        JSONObject()
                            .put("type", "object")
                            .put("properties", props)
                            .put("required", req)
                    )
            )
    }

    fun toGemma4Declaration(): String {
        val props = parameters.joinToString(",") { p ->
            "${p.name}:{description:<|\\\"|>${p.description}<|\\\"|>,type:${p.type}}"
        }
        val req = parameters.filter { it.required }.joinToString(",") { "<|\\\"|>${it.name}<|\\\"|>" }
        val reqPart = if (req.isNotEmpty()) ",required:[$req]" else ""
        return "<|tool>declaration:$name{description:<|\\\"|>$description<|\\\"|>,parameters:{type:object,properties:{$props}$reqPart}}<tool|>"
    }

    fun toCompactJsonSchemaString(): String {
        val argsDesc = parameters.joinToString(", ") { p ->
            val mark = if (p.required) "*" else ""
            "\"${p.name}$mark\": \"${p.type} (${p.description})\""
        }
        return """{"name": "$name", "desc": "$description", "args": {$argsDesc}}"""
    }
}

data class ToolCall(
    val id: String,
    val name: String,
    val arguments: Map<String, String>,
    val dialectUsed: String,
    val rawText: String = ""
) {
    fun argumentsJson(): String = JSONObject(arguments).toString()
}

data class ToolResult(
    val callId: String,
    val toolName: String,
    val content: String,
    val isSuccess: Boolean,
    val durationMs: Long = 0L,
    val dialectUsed: String = "",
    val retryCount: Int = 0
)

data class ToolParseOutcome(
    val calls: List<ToolCall>,
    val cleanedText: String,
    val extractedThinking: String,
    val dialectDetected: String,
    val validationErrors: List<String> = emptyList()
)

object CoreLoopTools {
    val ALL: List<ToolDefinition> = listOf(
        ToolDefinition(
            name = "web_search",
            description = "联网搜索最新资讯与事实（默认免Key聚合），返回标题、URL与摘要",
            category = "web",
            parameters = listOf(
                ToolParamSpec("query", "string", "搜索关键词", required = true),
                ToolParamSpec("max_results", "integer", "返回条数，默认5", required = false)
            )
        ),
        ToolDefinition(
            name = "web_fetch",
            description = "抓取指定网页并去噪提取正文文本（自动截断防上下文溢出）",
            category = "web",
            parameters = listOf(
                ToolParamSpec("url", "string", "以http/https开头的网页地址", required = true),
                ToolParamSpec("max_chars", "integer", "最大返回字符数，默认3600", required = false)
            )
        ),
        ToolDefinition(
            name = "list_dir",
            description = "列出授权工作区内的目录与文件",
            category = "workspace",
            parameters = listOf(
                ToolParamSpec("path", "string", "相对路径，根目录传空字符串或.", required = false)
            )
        ),
        ToolDefinition(
            name = "read_file",
            description = "读取工作区内文件内容（自动限制长度防爆上下文）",
            category = "workspace",
            parameters = listOf(
                ToolParamSpec("path", "string", "相对路径，如 strategies/main.md", required = true)
            )
        ),
        ToolDefinition(
            name = "read_file_range",
            description = "按行号范围精确读取工作区文件",
            category = "workspace",
            parameters = listOf(
                ToolParamSpec("path", "string", "相对路径", required = true),
                ToolParamSpec("start_line", "integer", "起始行号（从1开始）", required = true),
                ToolParamSpec("end_line", "integer", "结束行号（含）", required = true)
            )
        ),
        ToolDefinition(
            name = "search_workspace",
            description = "在授权工作区的所有文本文件中检索关键词",
            category = "workspace",
            parameters = listOf(
                ToolParamSpec("query", "string", "关键词", required = true),
                ToolParamSpec("max_hits", "integer", "最大命中条数，默认15", required = false)
            )
        ),
        ToolDefinition(
            name = "write_file",
            description = "向工作区新建或覆写文件（覆写前会自动备份快照）",
            category = "workspace",
            parameters = listOf(
                ToolParamSpec("path", "string", "相对路径，如 reports/summary.md", required = true),
                ToolParamSpec("content", "string", "完整文件内容", required = true),
                ToolParamSpec("append", "boolean", "是否追加写入而非覆写，默认false", required = false)
            )
        ),
        ToolDefinition(
            name = "patch_file",
            description = "局部替换工作区文件中的指定片段（比整文件重写更稳、更省Token）",
            category = "workspace",
            parameters = listOf(
                ToolParamSpec("path", "string", "相对路径", required = true),
                ToolParamSpec("target", "string", "要替换的原文本片段", required = true),
                ToolParamSpec("replacement", "string", "替换后的新文本", required = true)
            )
        ),
        ToolDefinition(
            name = "delete_file",
            description = "删除工作区内的指定文件（删除前会保存回滚快照）",
            category = "workspace",
            parameters = listOf(
                ToolParamSpec("path", "string", "相对路径", required = true)
            )
        ),
        ToolDefinition(
            name = "get_datetime",
            description = "获取当前设备本地日期、时间与星期",
            category = "utility",
            parameters = emptyList()
        ),
        ToolDefinition(
            name = "calculate",
            description = "精确计算数学四则运算表达式（支持括号与小数）",
            category = "utility",
            parameters = listOf(
                ToolParamSpec("expression", "string", "算术表达式，如 (12.5 + 3.5) * 4", required = true)
            )
        )
    )

    fun byName(name: String): ToolDefinition? = ALL.firstOrNull { it.name == name }
}
