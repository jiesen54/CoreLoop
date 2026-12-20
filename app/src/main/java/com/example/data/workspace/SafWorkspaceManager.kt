package com.example.data.workspace

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile
import com.example.data.local.WorkspacePermissionMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class WorkspaceEntry(
    val name: String,
    val relativePath: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val lastModified: Long
)

data class SnapshotItem(
    val snapshotFileName: String,
    val originalPathHint: String,
    val sizeBytes: Long,
    val lastModified: Long
)

class SafWorkspaceManager(private val context: Context) {

    companion object {
        val STANDARD_DIRS = listOf("memory", "knowledge", "strategies", "reports", "logs", ".coreloop_history")
        private const val HISTORY_DIR = ".coreloop_history"
        private const val MAX_READ_CHARS = 6000
    }

    fun validateAndInspectTreeUri(treeUri: Uri): WorkspaceValidationResult {
        val docId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull().orEmpty()
        return WorkspacePathGuard.validateTreeDocumentId(docId)
    }

    suspend fun initializeWorkspaceStructure(treeUriString: String): Result<Int> =
        withContext(Dispatchers.IO) {
            runCatching {
                val root = getRootDocument(treeUriString)
                    ?: error("无法访问已授权的 SAF 工作区，请重新选择文件夹。")
                var createdCount = 0
                STANDARD_DIRS.forEach { dirName ->
                    if (root.findFile(dirName) == null) {
                        if (root.createDirectory(dirName) != null) createdCount++
                    }
                }
                // Seed starter strategy template if missing
                val stratDir = root.findFile("strategies")
                if (stratDir != null && stratDir.findFile("main.md") == null) {
                    val file = stratDir.createFile("text/markdown", "main.md")
                    if (file != null) {
                        writeDocumentText(
                            file,
                            """
                            # CoreLoop 核心策略模板

                            ## 巡检目标
                            - 跟踪个人关注的技术主题与待办决策
                            - 汇总可靠来源并沉淀到 knowledge/ 与 reports/

                            ## 输出约定
                            - 每次更新尽量使用 patch_file 局部修订
                            - 保留结论来源 URL 与执行时间戳
                            """.trimIndent()
                        )
                        createdCount++
                    }
                }
                createdCount
            }
        }

    suspend fun listDir(treeUriString: String, relativePath: String = ""): Result<List<WorkspaceEntry>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val cleanPath = WorkspacePathGuard.sanitizeRelativePath(relativePath).getOrThrow()
                val root = getRootDocument(treeUriString) ?: error("尚未授权 SAF 工作区")
                val target = if (cleanPath.isEmpty()) root else findDocument(root, cleanPath)
                    ?: error("目录不存在：$cleanPath")
                if (!target.isDirectory) error("不是目录：$cleanPath")

                target.listFiles()
                    .mapNotNull { doc ->
                        val name = doc.name ?: return@mapNotNull null
                        val childRel = if (cleanPath.isEmpty()) name else "$cleanPath/$name"
                        WorkspaceEntry(
                            name = name,
                            relativePath = childRel,
                            isDirectory = doc.isDirectory,
                            sizeBytes = doc.length(),
                            lastModified = doc.lastModified()
                        )
                    }
                    .sortedWith(compareByDescending<WorkspaceEntry> { it.isDirectory }.thenBy { it.name.lowercase() })
            }
        }

    suspend fun readFile(treeUriString: String, relativePath: String, maxChars: Int = MAX_READ_CHARS): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val cleanPath = WorkspacePathGuard.sanitizeRelativePath(relativePath).getOrThrow()
                require(cleanPath.isNotEmpty()) { "文件路径不能为空" }
                val root = getRootDocument(treeUriString) ?: error("尚未授权 SAF 工作区")
                val doc = findDocument(root, cleanPath) ?: error("文件不存在：$cleanPath")
                if (doc.isDirectory) error("目标是目录而非文件：$cleanPath")
                val text = readDocumentText(doc)
                if (text.length > maxChars) {
                    text.take(maxChars) + "\n\n[...文件已截断，总计 ${text.length} 字符，如需后续请使用 read_file_range]"
                } else text
            }
        }

    suspend fun readFileRange(
        treeUriString: String,
        relativePath: String,
        startLine: Int,
        endLine: Int
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanPath = WorkspacePathGuard.sanitizeRelativePath(relativePath).getOrThrow()
            val root = getRootDocument(treeUriString) ?: error("尚未授权 SAF 工作区")
            val doc = findDocument(root, cleanPath) ?: error("文件不存在：$cleanPath")
            val lines = readDocumentText(doc).lines()
            val safeStart = startLine.coerceIn(1, (lines.size).coerceAtLeast(1))
            val safeEnd = endLine.coerceIn(safeStart, lines.size.coerceAtLeast(1))
            if (lines.isEmpty()) return@runCatching "(空文件)"
            (safeStart..safeEnd).joinToString("\n") { lineNo ->
                "$lineNo: ${lines[lineNo - 1]}"
            }
        }
    }

    suspend fun searchWorkspace(
        treeUriString: String,
        query: String,
        maxHits: Int = 15
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val needle = query.trim()
            require(needle.isNotEmpty()) { "检索关键词不能为空" }
            val root = getRootDocument(treeUriString) ?: error("尚未授权 SAF 工作区")
            val hits = mutableListOf<String>()
            fun walk(dir: DocumentFile, prefix: String) {
                if (hits.size >= maxHits) return
                for (doc in dir.listFiles()) {
                    val name = doc.name ?: continue
                    if (name == HISTORY_DIR) continue
                    val rel = if (prefix.isEmpty()) name else "$prefix/$name"
                    if (doc.isDirectory) {
                        walk(doc, rel)
                    } else if (doc.length() in 1..(1_500_000L) && isProbablyText(name)) {
                        val content = runCatching { readDocumentText(doc) }.getOrDefault("")
                        content.lines().forEachIndexed { idx, line ->
                            if (hits.size < maxHits && line.contains(needle, ignoreCase = true)) {
                                hits.add("$rel:${idx + 1}: ${line.trim().take(160)}")
                            }
                        }
                    }
                    if (hits.size >= maxHits) return
                }
            }
            walk(root, "")
            if (hits.isEmpty()) "未在工作区中找到与 \"$needle\" 匹配的内容。"
            else hits.joinToString("\n")
        }
    }

    suspend fun writeFile(
        treeUriString: String,
        relativePath: String,
        content: String,
        append: Boolean,
        permissionMode: WorkspacePermissionMode,
        autoBackup: Boolean
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            if (permissionMode == WorkspacePermissionMode.READ_ONLY) {
                error("当前工作区为「只读模式」，已拦截写入：$relativePath")
            }
            val cleanPath = WorkspacePathGuard.sanitizeRelativePath(relativePath).getOrThrow()
            require(cleanPath.isNotEmpty()) { "文件路径不能为空" }
            val root = getRootDocument(treeUriString) ?: error("尚未授权 SAF 工作区")
            val existing = findDocument(root, cleanPath)

            if (existing != null && !append && permissionMode == WorkspacePermissionMode.APPEND_CREATE) {
                error("当前工作区为「新建与追加模式」，禁止覆写已有文件：$cleanPath")
            }

            val finalContent = if (existing != null && append) {
                val old = readDocumentText(existing)
                if (old.isEmpty()) content else "$old\n$content"
            } else content

            if (existing != null && autoBackup && !cleanPath.startsWith(HISTORY_DIR)) {
                saveSnapshot(root, cleanPath, readDocumentText(existing))
            }

            val targetDoc = existing ?: createFileWithParents(root, cleanPath)
                ?: error("创建文件失败：$cleanPath")
            writeDocumentText(targetDoc, finalContent)
            "已${if (append && existing != null) "追加" else "写入"} $cleanPath（${finalContent.length} 字符）"
        }
    }

    suspend fun patchFile(
        treeUriString: String,
        relativePath: String,
        target: String,
        replacement: String,
        permissionMode: WorkspacePermissionMode,
        autoBackup: Boolean
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            if (permissionMode != WorkspacePermissionMode.FULL_READ_WRITE) {
                error("局部替换 patch_file 需要将工作区设为「全权读写」模式。")
            }
            val cleanPath = WorkspacePathGuard.sanitizeRelativePath(relativePath).getOrThrow()
            val root = getRootDocument(treeUriString) ?: error("尚未授权 SAF 工作区")
            val doc = findDocument(root, cleanPath) ?: error("文件不存在：$cleanPath")
            val oldText = readDocumentText(doc)
            if (!oldText.contains(target)) {
                error("在 $cleanPath 中未找到目标片段，请先用 read_file_range 确认精确内容。")
            }
            if (autoBackup && !cleanPath.startsWith(HISTORY_DIR)) {
                saveSnapshot(root, cleanPath, oldText)
            }
            val newText = oldText.replaceFirst(target, replacement)
            writeDocumentText(doc, newText)
            "已局部更新 $cleanPath（并已保留修改前快照）"
        }
    }

    suspend fun deleteFile(
        treeUriString: String,
        relativePath: String,
        permissionMode: WorkspacePermissionMode,
        autoBackup: Boolean
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            if (permissionMode != WorkspacePermissionMode.FULL_READ_WRITE) {
                error("删除文件需要将工作区设为「全权读写」模式。")
            }
            val cleanPath = WorkspacePathGuard.sanitizeRelativePath(relativePath).getOrThrow()
            val root = getRootDocument(treeUriString) ?: error("尚未授权 SAF 工作区")
            val doc = findDocument(root, cleanPath) ?: error("文件不存在：$cleanPath")
            if (autoBackup && doc.isFile && !cleanPath.startsWith(HISTORY_DIR)) {
                saveSnapshot(root, cleanPath, runCatching { readDocumentText(doc) }.getOrDefault(""))
            }
            val deleted = doc.delete()
            if (!deleted) error("删除失败：$cleanPath")
            "已删除 $cleanPath（快照已存入 .coreloop_history/）"
        }
    }

    suspend fun listSnapshots(treeUriString: String): Result<List<SnapshotItem>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val root = getRootDocument(treeUriString) ?: return@runCatching emptyList()
                val histDir = root.findFile(HISTORY_DIR) ?: return@runCatching emptyList()
                histDir.listFiles()
                    .filter { it.isFile && it.name != null }
                    .map { doc ->
                        val name = doc.name.orEmpty()
                        val originalHint = name.substringAfter("__").removeSuffix(".bak")
                            .replace("___", "/")
                        SnapshotItem(
                            snapshotFileName = name,
                            originalPathHint = originalHint,
                            sizeBytes = doc.length(),
                            lastModified = doc.lastModified()
                        )
                    }
                    .sortedByDescending { it.lastModified }
            }
        }

    suspend fun restoreSnapshot(treeUriString: String, snapshotFileName: String): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val root = getRootDocument(treeUriString) ?: error("尚未授权 SAF 工作区")
                val histDir = root.findFile(HISTORY_DIR) ?: error("快照目录不存在")
                val snapDoc = histDir.findFile(snapshotFileName) ?: error("找不到快照：$snapshotFileName")
                val targetRelPath = snapshotFileName.substringAfter("__").removeSuffix(".bak")
                    .replace("___", "/")
                val content = readDocumentText(snapDoc)
                val dest = findDocument(root, targetRelPath) ?: createFileWithParents(root, targetRelPath)
                    ?: error("无法恢复目标文件：$targetRelPath")
                writeDocumentText(dest, content)
                "已从快照恢复 $targetRelPath"
            }
        }

    private fun getRootDocument(treeUriString: String): DocumentFile? {
        if (treeUriString.isBlank()) return null
        return runCatching {
            DocumentFile.fromTreeUri(context, Uri.parse(treeUriString))
        }.getOrNull()
    }

    private fun findDocument(root: DocumentFile, relativePath: String): DocumentFile? {
        var current: DocumentFile? = root
        val parts = relativePath.split('/').filter { it.isNotBlank() }
        for (part in parts) {
            current = current?.findFile(part) ?: return null
        }
        return current
    }

    private fun createFileWithParents(root: DocumentFile, relativePath: String): DocumentFile? {
        val parts = relativePath.split('/').filter { it.isNotBlank() }
        if (parts.isEmpty()) return null
        var dir: DocumentFile = root
        for (i in 0 until parts.size - 1) {
            val seg = parts[i]
            dir = dir.findFile(seg) ?: dir.createDirectory(seg) ?: return null
        }
        val fileName = parts.last()
        val mime = when {
            fileName.endsWith(".md", true) -> "text/markdown"
            fileName.endsWith(".json", true) -> "application/json"
            fileName.endsWith(".jsonl", true) -> "application/x-ndjson"
            fileName.endsWith(".csv", true) -> "text/csv"
            else -> "text/plain"
        }
        return dir.findFile(fileName) ?: dir.createFile(mime, fileName)
    }

    private fun saveSnapshot(root: DocumentFile, relativePath: String, content: String) {
        val histDir = root.findFile(HISTORY_DIR) ?: root.createDirectory(HISTORY_DIR) ?: return
        val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val encoded = relativePath.replace("/", "___")
        val snapName = "${ts}__${encoded}.bak"
        val doc = histDir.createFile("text/plain", snapName) ?: return
        runCatching { writeDocumentText(doc, content) }
    }

    private fun readDocumentText(doc: DocumentFile): String {
        return context.contentResolver.openInputStream(doc.uri)?.bufferedReader(Charsets.UTF_8)?.use {
            it.readText()
        }.orEmpty()
    }

    private fun writeDocumentText(doc: DocumentFile, text: String) {
        context.contentResolver.openOutputStream(doc.uri, "wt")?.bufferedWriter(Charsets.UTF_8)?.use {
            it.write(text)
            it.flush()
        } ?: error("无法打开文件输出流：${doc.name}")
    }

    private fun isProbablyText(name: String): Boolean {
        val lower = name.lowercase()
        val exts = listOf(".md", ".txt", ".json", ".jsonl", ".yaml", ".yml", ".csv", ".log", ".xml", ".kt", ".py", ".js", ".ts")
        return exts.any { lower.endsWith(it) } || !lower.contains(".")
    }
}
