package com.example.tools

import com.example.data.workspace.SafWorkspaceManager
import kotlinx.coroutines.runBlocking
import net.ladenthin.llama.callback.ToolHandler
import net.ladenthin.llama.value.ToolDefinition
import org.json.JSONObject

/**
 * Lean, high-speed workspace tools strictly confined to master folder a0 -> b0, b1...
 * Minimal schema token footprint keeps mobile CPU prompt-eval fast across tool rounds.
 * All operations execute immediately with zero secondary confirmation.
 */
class WorkspaceToolsService(
    private val workspace: SafWorkspaceManager
) {
    fun buildToolDefinitions(): List<ToolDefinition> = listOf(
        ToolDefinition(
            TOOL_INDEX,
            "读取工作区实时项目索引（项目介绍、目录结构与 PROJECT_MEMORY.md 路径）。",
            """{"type":"object","properties":{"query":{"type":"string","description":"可选关键词"}},"required":[]}"""
        ),
        ToolDefinition(
            TOOL_CREATE_PROJECT,
            "在工作区根目录下新建项目文件夹并初始化 PROJECT_MEMORY.md。",
            """{"type":"object","properties":{"name":{"type":"string","description":"项目文件夹名"},"description":{"type":"string","description":"项目介绍"}},"required":["name","description"]}"""
        ),
        ToolDefinition(
            TOOL_READ,
            "读取工作区文件（路径直接从项目名开始，如 type/note.txt）。",
            """{"type":"object","properties":{"path":{"type":"string","description":"相对工作区根目录的路径"},"max_chars":{"type":"integer","description":"可选最大字符数"}},"required":["path"]}"""
        ),
        ToolDefinition(
            TOOL_WRITE,
            "直接创建或覆盖项目内任意文件（自动建子目录、验证落盘、更新 PROJECT_MEMORY.md 与备份）。",
            """{"type":"object","properties":{"path":{"type":"string","description":"如 type/notes/todo.txt"},"content":{"type":"string","description":"完整文件内容"},"memory_update":{"type":"string","description":"可选：本次改动的一句话记忆摘要"}},"required":["path","content"]}"""
        ),
        ToolDefinition(
            TOOL_LIST,
            "列出工作区根目录或指定项目目录内的直接子项。",
            """{"type":"object","properties":{"path":{"type":"string","description":"留空列出工作区根目录"}},"required":[]}"""
        ),
        ToolDefinition(
            TOOL_DELETE,
            "删除工作区内的指定文件或目录。",
            """{"type":"object","properties":{"path":{"type":"string","description":"相对工作区根目录的路径"}},"required":["path"]}"""
        )
    )

    fun buildHandlers(
        onActivity: (ToolActivityEvent) -> Unit,
        confirmDeleteIfNeeded: (suspend (path: String, isBRoot: Boolean) -> Boolean)? = null
    ): Map<String, ToolHandler> = mapOf(
        TOOL_INDEX to ToolHandler { args ->
            val o = parseJsonResult(args).getOrElse { err ->
                onActivity(ToolActivityEvent(TOOL_INDEX, "✗ 索引参数错误"))
                return@ToolHandler errJson(err.message)
            }
            val q = o.optString("query")
            val result = runBlocking { workspace.buildModelIndexJson(q) }
            val count = result.optJSONArray("projects")?.length() ?: 0
            onActivity(ToolActivityEvent(TOOL_INDEX, "✓ 读取索引（${count}个项目）${if (q.isNotBlank()) "：$q" else ""}"))
            result.toString()
        },
        TOOL_CREATE_PROJECT to ToolHandler { args ->
            val o = parseJsonResult(args).getOrElse { err ->
                onActivity(ToolActivityEvent(TOOL_CREATE_PROJECT, "✗ 新建项目参数错误"))
                return@ToolHandler errJson(err.message)
            }
            val name = o.optString("name").trim()
            val desc = o.optString("description").trim()
            if (name.isBlank() || desc.isBlank()) {
                onActivity(ToolActivityEvent(TOOL_CREATE_PROJECT, "⊘ 新建项目缺少名称或介绍"))
                return@ToolHandler JSONObject()
                    .put("status", "need_user_input")
                    .put("message", "创建 b 层项目必须同时提供「文件夹名称」和「项目介绍」，请先向用户询问这两项后再调用。")
                    .toString()
            }
            runBlocking {
                workspace.createBProject(name, desc).fold(
                    onSuccess = { p ->
                        onActivity(ToolActivityEvent(TOOL_CREATE_PROJECT, "✓ 新建项目：${p.folderName}"))
                        JSONObject()
                            .put("status", "created")
                            .put("folder", p.folderName)
                            .put("memory_file", p.memoryFile)
                            .toString()
                    },
                    onFailure = { err ->
                        onActivity(ToolActivityEvent(TOOL_CREATE_PROJECT, "✗ 新建项目失败：$name（${shortErr(err.message)}）"))
                        errJson(err.message)
                    }
                )
            }
        },
        TOOL_READ to ToolHandler { args ->
            val o = parseJsonResult(args).getOrElse { err ->
                onActivity(ToolActivityEvent(TOOL_READ, "✗ 读取参数错误"))
                return@ToolHandler errJson(err.message)
            }
            val path = o.optString("path").trim()
            val label = path.substringAfterLast('/').ifBlank { path.ifBlank { "空路径" } }
            if (path.isBlank()) {
                onActivity(ToolActivityEvent(TOOL_READ, "✗ 读取失败：路径为空"))
                return@ToolHandler errJson("读取路径不能为空")
            }
            val maxChars = o.optInt("max_chars", 8000)
            runBlocking {
                workspace.readFileDirect(path, maxChars).fold(
                    onSuccess = { res ->
                        val actualLabel = res.optString("path", path).substringAfterLast('/').ifBlank { label }
                        onActivity(ToolActivityEvent(TOOL_READ, "✓ 读取：$actualLabel"))
                        res.toString()
                    },
                    onFailure = { err ->
                        onActivity(ToolActivityEvent(TOOL_READ, "✗ 读取失败：$label（${shortErr(err.message)}）"))
                        errJson(err.message)
                    }
                )
            }
        },
        TOOL_WRITE to ToolHandler { args ->
            val o = parseJsonResult(args).getOrElse { err ->
                onActivity(ToolActivityEvent(TOOL_WRITE, "✗ 写入参数错误"))
                return@ToolHandler errJson(err.message)
            }
            val path = o.optString("path").trim()
            val label = path.substringAfterLast('/').ifBlank { path.ifBlank { "空路径" } }
            if (path.isBlank()) {
                onActivity(ToolActivityEvent(TOOL_WRITE, "✗ 写入失败：路径为空"))
                return@ToolHandler errJson("写入路径不能为空")
            }
            val content = o.optString("content")
            val memUpdate = o.optString("memory_update")
            runBlocking {
                workspace.writeFileDirect(path, content, memUpdate).fold(
                    onSuccess = { res ->
                        val actualLabel = res.optString("path", path).substringAfterLast('/').ifBlank { label }
                        val bytes = res.optLong("bytes_written", res.optLong("bytes", 0L))
                        onActivity(ToolActivityEvent(TOOL_WRITE, "✓ 写入：$actualLabel (${bytes}B)"))
                        res.toString()
                    },
                    onFailure = { err ->
                        onActivity(ToolActivityEvent(TOOL_WRITE, "✗ 写入失败：$label（${shortErr(err.message)}）"))
                        errJson(err.message)
                    }
                )
            }
        },
        TOOL_LIST to ToolHandler { args ->
            val o = parseJsonResult(args).getOrElse { err ->
                onActivity(ToolActivityEvent(TOOL_LIST, "✗ 浏览参数错误"))
                return@ToolHandler errJson(err.message)
            }
            val path = o.optString("path").trim()
            val label = path.ifBlank { "工作区根目录" }
            runBlocking {
                workspace.listDirDirect(path).fold(
                    onSuccess = { res ->
                        val count = res.optJSONArray("entries")?.length() ?: 0
                        onActivity(ToolActivityEvent(TOOL_LIST, "✓ 浏览：$label（${count}项）"))
                        res.toString()
                    },
                    onFailure = { err ->
                        onActivity(ToolActivityEvent(TOOL_LIST, "✗ 浏览失败：$label（${shortErr(err.message)}）"))
                        errJson(err.message)
                    }
                )
            }
        },
        TOOL_DELETE to ToolHandler { args ->
            val o = parseJsonResult(args).getOrElse { err ->
                onActivity(ToolActivityEvent(TOOL_DELETE, "✗ 删除参数错误"))
                return@ToolHandler errJson(err.message)
            }
            val path = o.optString("path").trim()
            if (path.isBlank()) {
                onActivity(ToolActivityEvent(TOOL_DELETE, "✗ 删除失败：路径为空"))
                return@ToolHandler errJson("删除路径不能为空")
            }
            val normalized = runBlocking { workspace.normalizeModelPath(path) }.getOrElse { err ->
                onActivity(ToolActivityEvent(TOOL_DELETE, "✗ 删除失败：${path.substringAfterLast('/')}（${shortErr(err.message)}）"))
                return@ToolHandler errJson(err.message)
            }
            if (confirmDeleteIfNeeded != null) {
                val isBRoot = !normalized.contains('/')
                val approved = runBlocking { confirmDeleteIfNeeded(normalized, isBRoot) }
                if (!approved) {
                    onActivity(ToolActivityEvent(TOOL_DELETE, "⊘ 已取消删除：$normalized"))
                    return@ToolHandler JSONObject()
                        .put("status", "cancelled")
                        .put("path", normalized)
                        .put("message", "用户拒绝或取消了该删除操作（当前同时开启了联网爬取，删除前需确认）。")
                        .toString()
                }
            }
            val label = normalized.substringAfterLast('/').ifBlank { normalized }
            runBlocking {
                workspace.deleteDirect(normalized).fold(
                    onSuccess = { res ->
                        onActivity(ToolActivityEvent(TOOL_DELETE, "✓ 删除：$label"))
                        res.toString()
                    },
                    onFailure = { err ->
                        onActivity(ToolActivityEvent(TOOL_DELETE, "✗ 删除失败：$label（${shortErr(err.message)}）"))
                        errJson(err.message)
                    }
                )
            }
        }
    )

    private fun parseJsonResult(raw: String): Result<JSONObject> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return Result.success(JSONObject())
        return runCatching { JSONObject(trimmed) }.recoverCatching {
            throw IllegalArgumentException("参数 JSON 解析失败，请检查格式后重试")
        }
    }

    private fun shortErr(msg: String?): String =
        (msg ?: "失败").replace('\n', ' ').trim().take(36)

    private fun errJson(msg: String?): String = JSONObject().put("error", msg ?: "工作区操作失败").toString()

    companion object {
        const val TOOL_INDEX = "ws_index"
        const val TOOL_CREATE_PROJECT = "ws_create_project"
        const val TOOL_READ = "ws_read"
        const val TOOL_WRITE = "ws_write"
        const val TOOL_LIST = "ws_list"
        const val TOOL_DELETE = "ws_delete"
    }
}
