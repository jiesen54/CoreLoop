package com.example.engine.tool

import com.example.data.local.CoreLoopSettings
import com.example.data.local.ToolLogEntity
import com.example.data.repository.CoreLoopRepository
import com.example.data.workspace.SafWorkspaceManager
import com.example.tools.WebFetchService
import com.example.tools.WebSearchService
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class ToolExecutor(
    private val repository: CoreLoopRepository,
    private val workspaceManager: SafWorkspaceManager,
    private val webSearchService: WebSearchService,
    private val webFetchService: WebFetchService
) {

    suspend fun execute(
        call: ToolCall,
        settings: CoreLoopSettings,
        sessionId: String = "",
        loopRunId: String = "",
        retryCount: Int = 0
    ): ToolResult {
        val startMs = System.currentTimeMillis()
        val outcome: Result<String> = when (call.name) {
            "web_search" -> {
                val query = call.arguments["query"].orEmpty()
                val max = call.arguments["max_results"]?.toIntOrNull() ?: 5
                webSearchService.search(
                    query = query,
                    mode = settings.searchProviderMode,
                    maxResults = max,
                    encryptedTavilyKey = settings.encryptedTavilyKey,
                    encryptedBraveKey = settings.encryptedBraveKey
                ).map { hits ->
                    if (hits.isEmpty()) "未搜索到与「$query」相关的结果。"
                    else hits.mapIndexed { idx, h ->
                        "${idx + 1}. [${h.source}] ${h.title}\n   URL: ${h.url}\n   摘要: ${h.snippet}"
                    }.joinToString("\n\n")
                }
            }

            "web_fetch" -> {
                val url = call.arguments["url"].orEmpty()
                val maxChars = call.arguments["max_chars"]?.toIntOrNull() ?: settings.fetchMaxChars
                webFetchService.fetch(url, maxChars).map { page ->
                    "标题：${page.title}\nURL：${page.url}\n字符：${page.originalCharCount}\n\n${page.cleanText}"
                }
            }

            "list_dir" -> {
                val path = call.arguments["path"].orEmpty()
                ensureWorkspace(settings) { uri ->
                    workspaceManager.listDir(uri, path).map { entries ->
                        if (entries.isEmpty()) "(空目录)"
                        else entries.joinToString("\n") { e ->
                            val tag = if (e.isDirectory) "[目录]" else "[文件 ${e.sizeBytes}B]"
                            "$tag ${e.relativePath}"
                        }
                    }
                }
            }

            "read_file" -> {
                val path = call.arguments["path"].orEmpty()
                ensureWorkspace(settings) { uri -> workspaceManager.readFile(uri, path) }
            }

            "read_file_range" -> {
                val path = call.arguments["path"].orEmpty()
                val s = call.arguments["start_line"]?.toIntOrNull() ?: 1
                val e = call.arguments["end_line"]?.toIntOrNull() ?: (s + 40)
                ensureWorkspace(settings) { uri -> workspaceManager.readFileRange(uri, path, s, e) }
            }

            "search_workspace" -> {
                val q = call.arguments["query"].orEmpty()
                val max = call.arguments["max_hits"]?.toIntOrNull() ?: 15
                ensureWorkspace(settings) { uri -> workspaceManager.searchWorkspace(uri, q, max) }
            }

            "write_file" -> {
                val path = call.arguments["path"].orEmpty()
                val content = call.arguments["content"].orEmpty()
                val append = call.arguments["append"]?.toBooleanStrictOrNull() ?: false
                ensureWorkspace(settings) { uri ->
                    workspaceManager.writeFile(
                        uri, path, content, append,
                        settings.workspacePermissionMode,
                        settings.autoBackupBeforeWrite
                    )
                }
            }

            "patch_file" -> {
                val path = call.arguments["path"].orEmpty()
                val target = call.arguments["target"].orEmpty()
                val replacement = call.arguments["replacement"].orEmpty()
                ensureWorkspace(settings) { uri ->
                    workspaceManager.patchFile(
                        uri, path, target, replacement,
                        settings.workspacePermissionMode,
                        settings.autoBackupBeforeWrite
                    )
                }
            }

            "delete_file" -> {
                val path = call.arguments["path"].orEmpty()
                ensureWorkspace(settings) { uri ->
                    workspaceManager.deleteFile(
                        uri, path,
                        settings.workspacePermissionMode,
                        settings.autoBackupBeforeWrite
                    )
                }
            }

            "get_datetime" -> {
                val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss EEEE", Locale.CHINA)
                Result.success("当前时间：${fmt.format(Date())}")
            }

            "calculate" -> {
                val expr = call.arguments["expression"].orEmpty()
                runCatching {
                    val value = evaluateExpression(expr)
                    val formatted = if (value % 1.0 == 0.0) value.toLong().toString() else value.toString()
                    "$expr = $formatted"
                }
            }

            else -> Result.failure(IllegalArgumentException("不支持的工具：${call.name}"))
        }

        val durationMs = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
        val resultText = outcome.fold(
            onSuccess = { it },
            onFailure = { "工具执行失败：${it.message ?: "未知错误"}" }
        )

        repository.logToolCall(
            ToolLogEntity(
                sessionId = sessionId,
                loopRunId = loopRunId,
                toolName = call.name,
                dialectUsed = call.dialectUsed,
                rawCallText = call.rawText.take(600),
                argumentsJson = call.argumentsJson().take(600),
                resultPreview = resultText.take(500),
                isSuccess = outcome.isSuccess,
                durationMs = durationMs,
                retryCount = retryCount
            )
        )

        return ToolResult(
            callId = call.id,
            toolName = call.name,
            content = resultText,
            isSuccess = outcome.isSuccess,
            durationMs = durationMs,
            dialectUsed = call.dialectUsed,
            retryCount = retryCount
        )
    }

    private suspend fun ensureWorkspace(
        settings: CoreLoopSettings,
        block: suspend (String) -> Result<String>
    ): Result<String> {
        if (settings.workspaceTreeUri.isBlank()) {
            return Result.failure(IllegalStateException("尚未挂载外部 SAF 工作区目录，请前往「工作区」页面选择合法文件夹。"))
        }
        return block(settings.workspaceTreeUri)
    }

    /**
     * Safe recursive-descent arithmetic evaluator supporting +, -, *, /, %, ^, and parentheses.
     */
    fun evaluateExpression(expr: String): Double {
        val clean = expr.replace(" ", "").replace("×", "*").replace("÷", "/")
        require(clean.isNotEmpty() && clean.length <= 120) { "表达式为空或过长" }
        var pos = 0

        fun peek(): Char? = if (pos < clean.length) clean[pos] else null

        lateinit var parseExpr: () -> Double
        lateinit var parseTerm: () -> Double
        lateinit var parseFactor: () -> Double

        parseExpr = {
            var v = parseTerm()
            while (peek() == '+' || peek() == '-') {
                val op = clean[pos++]
                val rhs = parseTerm()
                v = if (op == '+') v + rhs else v - rhs
            }
            v
        }

        parseTerm = {
            var v = parseFactor()
            while (peek() == '*' || peek() == '/' || peek() == '%') {
                val op = clean[pos++]
                val rhs = parseFactor()
                v = when (op) {
                    '*' -> v * rhs
                    '/' -> {
                        require(rhs != 0.0) { "除数不能为 0" }
                        v / rhs
                    }
                    else -> v % rhs
                }
            }
            v
        }

        parseFactor = {
            if (peek() == '+') {
                pos++
                parseFactor()
            } else if (peek() == '-') {
                pos++
                -parseFactor()
            } else if (peek() == '(') {
                pos++
                val inner = parseExpr()
                require(peek() == ')') { "缺少右括号 )" }
                pos++
                inner
            } else {
                val start = pos
                while (peek() != null && (peek()!!.isDigit() || peek() == '.')) pos++
                require(pos > start) { "表达式语法错误，位置 $pos" }
                val base = clean.substring(start, pos).toDouble()
                if (peek() == '^') {
                    pos++
                    Math.pow(base, parseFactor())
                } else base
            }
        }

        val result = parseExpr()
        require(pos == clean.length) { "存在无法识别的字符：${clean.substring(pos)}" }
        return result
    }
}
