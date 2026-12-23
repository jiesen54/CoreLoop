package com.example.data.workspace

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile
import com.example.data.local.EngineDiagnostics
import com.example.data.local.PocketSettingsStore
import com.example.data.local.WorkspaceDao
import com.example.data.local.WorkspaceFileEntity
import com.example.data.local.WorkspaceProjectEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Pure a0 -> b0, b1... SAF Master Workspace Manager.
 *
 * Key architecture upgrades:
 * - Master folder a0 stays completely clean: ONLY independent b-level project folders live under a0.
 * - Live-synced b-level index (user project description + compact tree + PROJECT_MEMORY.md path)
 *   lives in Room so a0 has zero clutter and queries are instantaneous.
 * - Directory DocumentFile cache drastically cuts SAF Binder IPC overhead for fast reads/writes.
 * - Verified multi-mode SAF writes ("rwt" -> "wt" -> "w") prevent silent missed writes.
 * - Zero secondary confirmation blockers inside a0 (model has full authority strictly within a0).
 * - Automatic asynchronous backup of modified b-level projects (including PROJECT_MEMORY.md) to
 *   the user's designated backup folder, keeping the latest 2 revisions per project.
 */
data class BackupQuotaAlert(
    val usedBytes: Long,
    val quotaBytes: Long,
    val quotaGb: Float,
    val folderName: String
)

data class BackupUsageStats(
    val usedBytes: Long = 0L,
    val snapshotCount: Int = 0
)

class SafWorkspaceManager(
    private val context: Context,
    private val workspaceDao: WorkspaceDao,
    private val settingsStore: PocketSettingsStore,
    private val diagnostics: EngineDiagnostics
) {
    @Volatile
    var onBackupQuotaExceeded: ((BackupQuotaAlert) -> Unit)? = null

    @Volatile
    var onBackupUsageUpdated: ((BackupUsageStats) -> Unit)? = null

    private val bgScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val dirCache = ConcurrentHashMap<String, DocumentFile>()
    private val fileCache = ConcurrentHashMap<String, DocumentFile>()
    private val backupLocks = ConcurrentHashMap<String, Mutex>()

    @Volatile
    private var cachedRootUri: String = ""

    @Volatile
    private var cachedRootDoc: DocumentFile? = null

    private fun clearCaches() {
        dirCache.clear()
        fileCache.clear()
        cachedRootUri = ""
        cachedRootDoc = null
    }

    private fun putDirCache(key: String, doc: DocumentFile) {
        if (dirCache.size >= MAX_CACHE_ENTRIES && !dirCache.containsKey(key)) {
            dirCache.clear()
        }
        dirCache[key] = doc
    }

    private fun putFileCache(key: String, doc: DocumentFile) {
        if (fileCache.size >= MAX_CACHE_ENTRIES && !fileCache.containsKey(key)) {
            fileCache.clear()
        }
        fileCache[key] = doc
    }

    private fun lockForProject(bFolder: String): Mutex =
        backupLocks.getOrPut(bFolder) { Mutex() }

    suspend fun bindWorkspaceTree(treeUri: Uri): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val docId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrDefault("")
            WorkspacePathGuard.checkDangerousTreeDocId(docId)?.let { error(it) }

            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            runCatching { context.contentResolver.takePersistableUriPermission(treeUri, flags) }

            val root = DocumentFile.fromTreeUri(context, treeUri)
                ?: error("无法打开所选文件夹，请重试。")
            if (!root.canRead() || !root.canWrite()) {
                error("所选文件夹缺少读写权限，请重新选择。")
            }
            val name = root.name ?: docId.substringAfterLast('/').ifBlank { "工作区" }
            clearCaches()
            settingsStore.update {
                it.copy(workspaceTreeUri = treeUri.toString(), workspaceDisplayName = name)
            }
            cachedRootUri = treeUri.toString()
            cachedRootDoc = root
            rebuildIndexInternal(root)
            diagnostics.log("WS_BIND", "已绑定总工作区：$name")
            name
        }
    }

    suspend fun bindBackupTree(treeUri: Uri): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val docId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrDefault("")
            WorkspacePathGuard.checkDangerousTreeDocId(docId)?.let { error(it) }

            val wsUri = settingsStore.snapshot().workspaceTreeUri
            if (wsUri.isNotBlank() && wsUri == treeUri.toString()) {
                error("备份文件夹不能与总工作区为同一目录，请另选一个备份文件夹。")
            }

            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            runCatching { context.contentResolver.takePersistableUriPermission(treeUri, flags) }

            val backupRoot = DocumentFile.fromTreeUri(context, treeUri)
                ?: error("无法打开备份文件夹，请重试。")
            if (!backupRoot.canRead() || !backupRoot.canWrite()) {
                error("备份文件夹缺少读写权限，请重新选择。")
            }
            val name = backupRoot.name ?: docId.substringAfterLast('/').ifBlank { "备份目录" }
            settingsStore.update {
                it.copy(backupTreeUri = treeUri.toString(), backupDisplayName = name)
            }
            diagnostics.log("WS_BACKUP_BIND", "已绑定备份目录：$name")
            name
        }
    }

    suspend fun unbindWorkspace() = withContext(Dispatchers.IO) {
        clearCaches()
        settingsStore.update { it.copy(workspaceTreeUri = "", workspaceDisplayName = "") }
        workspaceDao.clearFiles()
        workspaceDao.clearProjects()
        workspaceDao.clearNotes()
        diagnostics.log("WS_UNBIND", "已解除总工作区绑定（原文件未删除）")
    }

    suspend fun unbindBackup() = withContext(Dispatchers.IO) {
        settingsStore.update { it.copy(backupTreeUri = "", backupDisplayName = "") }
        diagnostics.log("WS_BACKUP_UNBIND", "已解除备份文件夹绑定")
    }

    suspend fun isRootAccessible(): Boolean = withContext(Dispatchers.IO) {
        val uriStr = settingsStore.snapshot().workspaceTreeUri
        if (uriStr.isBlank()) return@withContext false
        val root = runCatching { DocumentFile.fromTreeUri(context, Uri.parse(uriStr)) }.getOrNull()
        root != null && root.exists() && root.canRead()
    }

    /**
     * Creates a direct child b-level project folder directly under a0.
     * User MUST provide both name and project description (saved into Room + PROJECT_MEMORY.md).
     */
    suspend fun createBProject(
        rawFolderName: String,
        rawDescription: String
    ): Result<WorkspaceProjectEntity> = withContext(Dispatchers.IO) {
        runCatching {
            val folderName = WorkspacePathGuard.validateBFolderName(rawFolderName).getOrThrow()
            val desc = rawDescription.trim()
            if (desc.isEmpty()) error("必须填写项目介绍（工作区将记录并留给模型阅读）")

            val root = requireRoot().getOrThrow()
            val existing = root.findFile(folderName)
            if (existing != null && !existing.isDirectory) {
                error("总目录下已存在同名文件：$folderName")
            }
            val bDir = existing ?: root.createDirectory(folderName)
                ?: error("创建项目文件夹失败：$folderName")
            val realFolderName = bDir.name ?: folderName
            putDirCache(realFolderName, bDir)

            val memPath = "$realFolderName/${WorkspacePathGuard.MEMORY_FILE_NAME}"
            val now = System.currentTimeMillis()
            val initialMemory = buildString {
                appendLine("# $realFolderName - 项目记忆")
                appendLine()
                appendLine("## 项目介绍")
                appendLine(desc)
                appendLine()
                appendLine("## 创建时间")
                appendLine(formatTs(now))
                appendLine()
                appendLine("## 变更记录")
                appendLine("- [${formatTs(now)}] 初始化项目文件夹与记忆文档。")
            }
            val memBytes = initialMemory.toByteArray(Charsets.UTF_8)
            val memDoc = findDirectChild(bDir, WorkspacePathGuard.MEMORY_FILE_NAME, wantDir = false)
                ?: bDir.createFile(safeCreateMimeForFile(WorkspacePathGuard.MEMORY_FILE_NAME), WorkspacePathGuard.MEMORY_FILE_NAME)
                ?: bDir.createFile("application/octet-stream", WorkspacePathGuard.MEMORY_FILE_NAME)
                ?: error("创建记忆文档失败：$memPath")
            val actualMemName = memDoc.name ?: WorkspacePathGuard.MEMORY_FILE_NAME
            val actualMemPath = "$realFolderName/$actualMemName"
            writeBytesVerified(memDoc, memBytes)
            putFileCache(actualMemPath, memDoc)
            if (actualMemPath != memPath) putFileCache(memPath, memDoc)

            val treeSummary = buildProjectTreeSummary(bDir, folderName)
            val prev = workspaceDao.getProjectByFolder(folderName)
            val entity = WorkspaceProjectEntity(
                id = prev?.id ?: UUID.randomUUID().toString(),
                folderName = folderName,
                displayName = folderName,
                category = "project",
                summary = desc,
                entryFile = memPath,
                treeSummary = treeSummary,
                memoryFile = memPath,
                lastBackupAt = prev?.lastBackupAt ?: 0L,
                createdAt = prev?.createdAt ?: now,
                updatedAt = now
            )
            workspaceDao.upsertProject(entity)
            workspaceDao.upsertFile(
                WorkspaceFileEntity(
                    id = workspaceDao.getFileByPath(memPath)?.id ?: UUID.randomUUID().toString(),
                    projectId = entity.id,
                    relativePath = memPath,
                    fileName = WorkspacePathGuard.MEMORY_FILE_NAME,
                    category = "notes",
                    mimeType = "text/markdown",
                    sizeBytes = memBytes.size.toLong(),
                    updatedAt = now
                )
            )
            scheduleAsyncBackup(folderName)
            diagnostics.log("WS_B_CREATE", "已创建 b 层项目：$folderName")
            entity
        }
    }

    suspend fun updateProjectDescription(project: WorkspaceProjectEntity, newDesc: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val clean = newDesc.trim()
                if (clean.isEmpty()) error("项目介绍不能为空")
                val now = System.currentTimeMillis()
                workspaceDao.upsertProject(project.copy(summary = clean, updatedAt = now))
                // Also sync intro header inside PROJECT_MEMORY.md if present.
                val root = requireRoot().getOrNull()
                if (root != null) {
                    val bDir = getOrCacheDir(root, project.folderName, create = false)
                    if (bDir != null) {
                        appendMemoryNote(bDir, project.folderName, "用户更新项目介绍：$clean")
                        refreshProjectTreeInDb(bDir, project.folderName)
                        scheduleAsyncBackup(project.folderName)
                    }
                }
            }
        }

    /**
     * Compact live-synced index injected/queried by the model — starting strictly from b-level folders.
     * Contains each project's name, user introduction, PROJECT_MEMORY.md path, and file structure summary.
     */
    suspend fun buildModelIndexJson(query: String = ""): JSONObject = withContext(Dispatchers.IO) {
        val q = query.trim().lowercase(Locale.ROOT)
        var projects = workspaceDao.getProjects()
        // Self-heal if disk has b-level folders not yet reflected in Room (e.g., after app restart or manual copy).
        val root = requireRoot().getOrNull()
        if (root != null) {
            val diskDirs = root.listFiles().filter { it.isDirectory }.mapNotNull { it.name }
            if (diskDirs.any { d -> projects.none { it.folderName.equals(d, ignoreCase = true) } }) {
                runCatching { rebuildIndexInternal(root) }
                projects = workspaceDao.getProjects()
            }
        }
        val matched = if (q.isEmpty()) projects else projects.filter { p ->
            p.folderName.lowercase(Locale.ROOT).contains(q) ||
                p.summary.lowercase(Locale.ROOT).contains(q) ||
                p.treeSummary.lowercase(Locale.ROOT).contains(q)
        }
        val arr = JSONArray()
        matched.take(30).forEach { p ->
            arr.put(
                JSONObject()
                    .put("folder", p.folderName)
                    .put("intro", p.summary.ifBlank { "（未填写介绍）" })
                    .put("memory", p.memoryFile.ifBlank { "${p.folderName}/${WorkspacePathGuard.MEMORY_FILE_NAME}" })
                    .put("tree", p.treeSummary.ifBlank { "${p.folderName}/" })
            )
        }
        JSONObject()
            .put("rule", "工作区根目录下直接存放各项目文件夹；读写路径直接从项目名开始（如 type/note.txt）。")
            .put("project_count", projects.size)
            .put("projects", arr)
    }

    /**
     * Concise 1-block live index string for tool prompt awareness (only when workspace is bound).
     */
    suspend fun buildCompactSystemIndex(): String = withContext(Dispatchers.IO) {
        var projects = workspaceDao.getProjects()
        val root = requireRoot().getOrNull()
        if (root != null && projects.isEmpty()) {
            val hasDirs = root.listFiles().any { it.isDirectory }
            if (hasDirs) {
                runCatching { rebuildIndexInternal(root) }
                projects = workspaceDao.getProjects()
            }
        }
        if (projects.isEmpty()) {
            return@withContext "工作区已绑定（当前无项目文件夹）。读写路径直接写 项目名/文件名；如需新建项目请提供文件夹名与介绍。"
        }
        buildString {
            appendLine("当前工作区项目实时索引（路径直接从项目名开始，如 ${projects.first().folderName}/note.txt）：")
            projects.take(16).forEach { p ->
                val shortIntro = p.summary.replace('\n', ' ').take(90)
                val shortTree = p.treeSummary.replace('\n', ' ').take(120)
                append("- [").append(p.folderName).append("] 介绍: ").append(shortIntro)
                if (shortTree.isNotBlank()) append(" | 结构: ").append(shortTree)
                appendLine()
            }
        }.trim()
    }

    /**
     * Immediate verified write inside any b-level project under a0.
     * Refuses loose files placed directly at a0 root to preserve the pure a0 -> b0, b1... rule.
     */
    suspend fun writeFileDirect(
        relativePath: String,
        content: String,
        memoryUpdate: String = ""
    ): Result<JSONObject> = withContext(Dispatchers.IO) {
        runCatching {
            val clean = normalizeModelPath(relativePath).getOrThrow()
            if (!clean.contains('/')) {
                error("工作区根目录仅存放项目文件夹，不能直接放散落文件。请先调用 ws_create_project 创建项目文件夹，或将路径写成 项目名/$clean。")
            }
            val bFolder = WorkspacePathGuard.extractBFolder(clean)
            val root = requireRoot().getOrThrow()

            val bDir = getOrCacheDir(root, bFolder, create = false)
                ?: error("项目文件夹「$bFolder」不存在，请先调用 ws_create_project 创建（传入 name 和 description）。")

            val parentRel = clean.substringBeforeLast('/')
            val fileName = clean.substringAfterLast('/')
            val parentDir = if (parentRel == bFolder) bDir else getOrCacheDir(root, parentRel, create = true)
                ?: error("无法创建子目录：$parentRel")

            val existing = fileCache[clean]?.takeIf { runCatching { it.exists() }.getOrDefault(false) }
                ?: findDirectChild(parentDir, fileName, wantDir = false)
            val createMime = safeCreateMimeForFile(fileName)
            val target = existing
                ?: parentDir.createFile(createMime, fileName)
                ?: parentDir.createFile("application/octet-stream", fileName)
                ?: error("SAF 创建文件失败：$clean")
            val realFileName = target.name ?: fileName
            val realClean = if (parentRel.isEmpty()) realFileName else "$parentRel/$realFileName"

            val bytes = content.toByteArray(Charsets.UTF_8)
            val written = writeBytesVerified(target, bytes)
            putFileCache(clean, target)
            putFileCache(realClean, target)

            val now = System.currentTimeMillis()
            val proj = ensureProjectRecord(bFolder, now)
            workspaceDao.upsertFile(
                WorkspaceFileEntity(
                    id = workspaceDao.getFileByPath(clean)?.id ?: UUID.randomUUID().toString(),
                    projectId = proj.id,
                    relativePath = clean,
                    fileName = fileName,
                    category = WorkspacePathGuard.categoryForFile(fileName),
                    mimeType = WorkspacePathGuard.mimeTypeForFile(fileName),
                    sizeBytes = written,
                    updatedAt = now
                )
            )

            // Maintain PROJECT_MEMORY.md automatically on every non-memory action!
            if (fileName != WorkspacePathGuard.MEMORY_FILE_NAME) {
                val note = memoryUpdate.trim().ifBlank {
                    "${if (existing != null) "更新" else "创建"}文件 `$clean` (${written}B)"
                }
                appendMemoryNote(bDir, bFolder, note)
            }
            refreshProjectTreeInDb(bDir, bFolder)
            scheduleAsyncBackup(bFolder)

            diagnostics.log("WS_WRITE_OK", "$clean (${written}B)")
            JSONObject()
                .put("status", if (existing != null) "updated" else "created")
                .put("path", clean)
                .put("bytes_written", written)
                .put("verified", true)
        }
    }

    suspend fun readFileDirect(relativePath: String, maxChars: Int = 8000): Result<JSONObject> = withContext(Dispatchers.IO) {
        runCatching {
            val clean = normalizeModelPath(relativePath).getOrThrow()
            val root = requireRoot().getOrThrow()
            val doc = findFileCached(root, clean) ?: error("文件不存在：$clean")
            if (!doc.isFile) error("目标不是文件：$clean")
            val maxBytes = (maxChars.coerceIn(500, 32_000) * 4).coerceAtMost(256 * 1024)
            val raw = readBytes(doc, maxBytes)
            val text = String(raw, Charsets.UTF_8)
            JSONObject()
                .put("path", clean)
                .put("size_bytes", doc.length())
                .put("truncated", doc.length() > raw.size || text.length > maxChars)
                .put("content", text.take(maxChars))
        }
    }

    suspend fun listDirDirect(relativePath: String = ""): Result<JSONObject> = withContext(Dispatchers.IO) {
        runCatching {
            val root = requireRoot().getOrThrow()
            val trimmed = relativePath.trim()
            val clean = if (trimmed.isEmpty() || trimmed == "/" || trimmed == "." || trimmed == "a0" || trimmed == "a0/") {
                ""
            } else {
                normalizeModelPath(trimmed).getOrThrow()
            }
            val dir = if (clean.isEmpty()) root else getOrCacheDir(root, clean, create = false)
                ?: error("目录不存在：$clean")
            val entries = JSONArray()
            dir.listFiles()
                .sortedWith(compareByDescending<DocumentFile> { it.isDirectory }.thenBy { it.name?.lowercase() })
                .take(80)
                .forEach { f ->
                    val name = f.name.orEmpty()
                    val fullRel = if (clean.isEmpty()) name else "$clean/$name"
                    if (f.isDirectory) putDirCache(fullRel, f) else putFileCache(fullRel, f)
                    entries.put(
                        JSONObject()
                            .put("name", name)
                            .put("type", if (f.isDirectory) "dir" else "file")
                            .put("size", if (f.isFile) f.length() else 0L)
                    )
                }
            JSONObject()
                .put("path", clean.ifEmpty { "/" })
                .put("entries", entries)
        }
    }

    suspend fun deleteDirect(relativePath: String, memoryUpdate: String = ""): Result<JSONObject> = withContext(Dispatchers.IO) {
        runCatching {
            val clean = normalizeModelPath(relativePath).getOrThrow()
            val root = requireRoot().getOrThrow()
            val isBRoot = !clean.contains('/')
            val bFolder = WorkspacePathGuard.extractBFolder(clean)

            val target = if (isBRoot) {
                getOrCacheDir(root, clean, create = false)
            } else {
                findFileCached(root, clean) ?: getOrCacheDir(root, clean, create = false)
            } ?: error("目标不存在：$clean")

            if (!target.delete()) error("删除失败：$clean")

            fileCache.remove(clean)
            dirCache.entries.removeIf { it.key == clean || it.key.startsWith("$clean/") }
            fileCache.entries.removeIf { it.key.startsWith("$clean/") }

            if (isBRoot) {
                workspaceDao.getProjectByFolder(clean)?.let { p ->
                    workspaceDao.deleteFilesByProject(p.id)
                    workspaceDao.deleteProjectById(p.id)
                }
            } else {
                workspaceDao.deleteFileByPath(clean)
                val bDir = getOrCacheDir(root, bFolder, create = false)
                if (bDir != null) {
                    val note = memoryUpdate.trim().ifBlank { "删除 `$clean`" }
                    appendMemoryNote(bDir, bFolder, note)
                    refreshProjectTreeInDb(bDir, bFolder)
                    scheduleAsyncBackup(bFolder)
                }
            }
            diagnostics.log("WS_DEL_OK", clean)
            JSONObject().put("status", "deleted").put("path", clean)
        }
    }

    suspend fun rebuildIndex(): Result<Pair<Int, Int>> = withContext(Dispatchers.IO) {
        runCatching {
            clearCaches()
            val root = requireRoot().getOrThrow()
            cachedRootUri = settingsStore.snapshot().workspaceTreeUri
            cachedRootDoc = root
            rebuildIndexInternal(root)
        }
    }

    /**
     * Manually snapshots all b-level projects into the designated backup folder (keeps latest 2 revisions).
     */
    suspend fun backupAllProjectsNow(): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val backupUriStr = settingsStore.snapshot().backupTreeUri
            if (backupUriStr.isBlank()) error("请先指定备份文件夹")
            val root = requireRoot().getOrThrow()
            val projects = workspaceDao.getProjects()
            var count = 0
            for (p in projects) {
                val bDir = getOrCacheDir(root, p.folderName, create = false) ?: continue
                val ok = lockForProject(p.folderName).withLock {
                    runBackupSnapshot(bDir, p.folderName)
                }
                if (ok) count++
            }
            count
        }
    }

    private fun scheduleAsyncBackup(bFolder: String) {
        bgScope.launch {
            runCatching {
                val cfg = settingsStore.snapshot()
                if (cfg.backupTreeUri.isBlank()) return@launch
                val root = requireRoot().getOrNull() ?: return@launch
                val bDir = getOrCacheDir(root, bFolder, create = false) ?: return@launch
                lockForProject(bFolder).withLock {
                    runBackupSnapshot(bDir, bFolder)
                }
            }.onFailure {
                diagnostics.log("WS_BACKUP_ERR", "$bFolder: ${it.message}")
            }
        }
    }

    suspend fun measureBackupUsageStats(): BackupUsageStats = withContext(Dispatchers.IO) {
        val uriStr = settingsStore.snapshot().backupTreeUri
        if (uriStr.isBlank()) return@withContext BackupUsageStats()
        val root = runCatching { DocumentFile.fromTreeUri(context, Uri.parse(uriStr)) }.getOrNull()
            ?: return@withContext BackupUsageStats()
        if (!root.exists() || !root.canRead()) return@withContext BackupUsageStats()
        measureBackupRootStats(root)
    }

    suspend fun measureBackupUsageBytes(): Long = measureBackupUsageStats().usedBytes

    private fun measureBackupRootStats(backupRoot: DocumentFile): BackupUsageStats {
        var bytes = 0L
        var snapshots = 0
        for (child in backupRoot.listFiles()) {
            if (child.isDirectory) {
                val projChildren = child.listFiles()
                var hasSnapshotDir = false
                for (sub in projChildren) {
                    if (sub.isDirectory) {
                        hasSnapshotDir = true
                        snapshots++
                        bytes += sumDirBytes(sub, depth = 2)
                    } else if (sub.isFile) {
                        bytes += safeFileLength(sub)
                    }
                }
                if (!hasSnapshotDir && projChildren.isEmpty()) {
                    // Empty project backup folder; keep count accurate at 0 snapshots.
                }
            } else if (child.isFile) {
                bytes += safeFileLength(child)
            }
        }
        return BackupUsageStats(usedBytes = bytes, snapshotCount = snapshots)
    }

    private fun sumDirBytes(dir: DocumentFile, depth: Int): Long {
        if (depth > 6) return 0L
        var total = 0L
        for (c in dir.listFiles()) {
            total += if (c.isDirectory) sumDirBytes(c, depth + 1) else safeFileLength(c)
        }
        return total
    }

    private fun safeFileLength(doc: DocumentFile): Long {
        val direct = runCatching { doc.length() }.getOrDefault(0L)
        if (direct > 0L) return direct
        return runCatching {
            context.contentResolver.openAssetFileDescriptor(doc.uri, "r")?.use { afd ->
                if (afd.length > 0L) afd.length else 0L
            } ?: 0L
        }.getOrDefault(0L)
    }

    private suspend fun runBackupSnapshot(bDir: DocumentFile, bFolder: String): Boolean {
        val cfg = settingsStore.snapshot()
        val backupUriStr = cfg.backupTreeUri
        if (backupUriStr.isBlank()) return false
        val backupRoot = runCatching { DocumentFile.fromTreeUri(context, Uri.parse(backupUriStr)) }.getOrNull()
            ?: return false
        if (!backupRoot.exists() || !backupRoot.canWrite()) return false

        val quotaGb = cfg.backupQuotaGb.coerceAtLeast(0.1f)
        val quotaBytes = (quotaGb.toDouble() * 1024.0 * 1024.0 * 1024.0).toLong().coerceAtLeast(1L)
        val beforeStats = measureBackupRootStats(backupRoot)
        if (beforeStats.usedBytes > quotaBytes) {
            onBackupUsageUpdated?.invoke(beforeStats)
            onBackupQuotaExceeded?.invoke(
                BackupQuotaAlert(beforeStats.usedBytes, quotaBytes, quotaGb, cfg.backupDisplayName.ifBlank { "备份目录" })
            )
            diagnostics.log("WS_BACKUP_QUOTA", "已超出备份上限（${formatBytesExact(beforeStats.usedBytes)} > ${quotaGb}GB），跳过本次备份")
            return false
        }

        val projBackupDir = backupRoot.findFile(bFolder)?.takeIf { it.isDirectory }
            ?: backupRoot.createDirectory(bFolder) ?: return false

        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val uniqueStamp = if (projBackupDir.findFile(stamp) == null) stamp
        else "${stamp}_${System.currentTimeMillis() % 1000}"

        val snapDir = projBackupDir.createDirectory(uniqueStamp) ?: return false
        copyDirRecursive(bDir, snapDir, depth = 0)

        // Retain strictly the latest 2 revisions per b-level project.
        val revisions = projBackupDir.listFiles()
            .filter { it.isDirectory }
            .sortedByDescending { it.name.orEmpty() }
        revisions.drop(WorkspacePathGuard.MAX_BACKUP_REVISIONS).forEach { old ->
            runCatching { old.delete() }
        }

        val now = System.currentTimeMillis()
        workspaceDao.getProjectByFolder(bFolder)?.let { p ->
            workspaceDao.upsertProject(p.copy(lastBackupAt = now))
        }

        val afterStats = measureBackupRootStats(backupRoot)
        onBackupUsageUpdated?.invoke(afterStats)
        if (afterStats.usedBytes > quotaBytes) {
            onBackupQuotaExceeded?.invoke(
                BackupQuotaAlert(afterStats.usedBytes, quotaBytes, quotaGb, cfg.backupDisplayName.ifBlank { "备份目录" })
            )
            diagnostics.log("WS_BACKUP_QUOTA", "本次备份后超出上限（${formatBytesExact(afterStats.usedBytes)} > ${quotaGb}GB）")
        }
        diagnostics.log("WS_BACKUP_OK", "$bFolder -> $uniqueStamp (${formatBytesExact(afterStats.usedBytes)}, ${afterStats.snapshotCount} 份快照)")
        return true
    }

    private fun copyDirRecursive(src: DocumentFile, dst: DocumentFile, depth: Int) {
        if (depth > 4) return
        for (child in src.listFiles()) {
            val name = child.name ?: continue
            if (child.isDirectory) {
                val subDst = dst.createDirectory(name) ?: continue
                copyDirRecursive(child, subDst, depth + 1)
            } else if (child.isFile) {
                val createMime = safeCreateMimeForFile(name)
                val outFile = dst.createFile(createMime, name)
                    ?: dst.createFile("application/octet-stream", name)
                    ?: continue
                runCatching {
                    context.contentResolver.openInputStream(child.uri)?.use { ins ->
                        context.contentResolver.openOutputStream(outFile.uri, "w")?.use { outs ->
                            ins.copyTo(outs, 64 * 1024)
                            outs.flush()
                        }
                    }
                }
            }
        }
    }

    private suspend fun rebuildIndexInternal(root: DocumentFile): Pair<Int, Int> {
        val oldDescriptions = workspaceDao.getProjects().associate { it.folderName to it.summary }
        val oldBackups = workspaceDao.getProjects().associate { it.folderName to it.lastBackupAt }
        workspaceDao.clearFiles()
        workspaceDao.clearProjects()

        var projectCount = 0
        var fileCount = 0
        for (bDir in root.listFiles()) {
            if (!bDir.isDirectory) continue
            val bName = bDir.name ?: continue
            putDirCache(bName, bDir)
            val memPath = "$bName/${WorkspacePathGuard.MEMORY_FILE_NAME}"
            val id = UUID.randomUUID().toString()
            val desc = oldDescriptions[bName].orEmpty().ifBlank {
                extractIntroFromMemory(bDir).ifBlank { "（尚未补充介绍）" }
            }
            val treeSummary = buildProjectTreeSummary(bDir, bName)
            workspaceDao.upsertProject(
                WorkspaceProjectEntity(
                    id = id,
                    folderName = bName,
                    displayName = bName,
                    category = "project",
                    summary = desc,
                    entryFile = memPath,
                    treeSummary = treeSummary,
                    memoryFile = memPath,
                    lastBackupAt = oldBackups[bName] ?: 0L,
                    createdAt = bDir.lastModified(),
                    updatedAt = bDir.lastModified()
                )
            )
            projectCount++
            fileCount += indexFilesRecursive(bDir, bName, id, depth = 0)
        }
        return projectCount to fileCount
    }

    private fun extractIntroFromMemory(bDir: DocumentFile): String {
        val mem = findDirectChild(bDir, WorkspacePathGuard.MEMORY_FILE_NAME, wantDir = false) ?: return ""
        return runCatching {
            val txt = String(readBytes(mem, 8192), Charsets.UTF_8)
            val marker = "## 项目介绍"
            val idx = txt.indexOf(marker)
            if (idx < 0) return@runCatching ""
            val after = txt.substring(idx + marker.length).trim()
            after.substringBefore("\n## ").trim().take(240)
        }.getOrDefault("")
    }

    private suspend fun indexFilesRecursive(
        dir: DocumentFile,
        prefix: String,
        projectId: String,
        depth: Int
    ): Int {
        if (depth > 4) return 0
        var count = 0
        for (child in dir.listFiles()) {
            val name = child.name ?: continue
            val rel = "$prefix/$name"
            if (child.isDirectory) {
                putDirCache(rel, child)
                count += indexFilesRecursive(child, rel, projectId, depth + 1)
            } else if (child.isFile) {
                putFileCache(rel, child)
                workspaceDao.upsertFile(
                    WorkspaceFileEntity(
                        projectId = projectId,
                        relativePath = rel,
                        fileName = name,
                        category = WorkspacePathGuard.categoryForFile(name),
                        mimeType = child.type ?: WorkspacePathGuard.mimeTypeForFile(name),
                        sizeBytes = child.length(),
                        updatedAt = child.lastModified()
                    )
                )
                count++
            }
        }
        return count
    }

    private fun appendMemoryNote(bDir: DocumentFile, bFolder: String, note: String) {
        runCatching {
            val memPath = "$bFolder/${WorkspacePathGuard.MEMORY_FILE_NAME}"
            val memDoc = fileCache[memPath]?.takeIf { it.exists() }
                ?: findDirectChild(bDir, WorkspacePathGuard.MEMORY_FILE_NAME, wantDir = false)
                ?: bDir.createFile(safeCreateMimeForFile(WorkspacePathGuard.MEMORY_FILE_NAME), WorkspacePathGuard.MEMORY_FILE_NAME)
                ?: return
            val existing = runCatching { String(readBytes(memDoc, 64 * 1024), Charsets.UTF_8) }.getOrDefault("")
            val base = if (existing.isBlank()) "# $bFolder - 项目记忆\n\n## 变更记录\n" else existing.trimEnd() + "\n"
            val updated = "$base- [${formatTs(System.currentTimeMillis())}] $note\n"
            // Keep memory doc concise (last ~24KB) so it stays fast to read by local models.
            val capped = if (updated.length > 24_000) updated.takeLast(24_000) else updated
            writeBytesVerified(memDoc, capped.toByteArray(Charsets.UTF_8))
            putFileCache(memPath, memDoc)
        }
    }

    private suspend fun refreshProjectTreeInDb(bDir: DocumentFile, bFolder: String) {
        val prev = workspaceDao.getProjectByFolder(bFolder) ?: return
        val tree = buildProjectTreeSummary(bDir, bFolder)
        workspaceDao.upsertProject(prev.copy(treeSummary = tree, updatedAt = System.currentTimeMillis()))
    }

    private fun buildProjectTreeSummary(bDir: DocumentFile, bFolder: String): String {
        val items = mutableListOf<String>()
        collectTreeNames(bDir, "", items, depth = 0)
        return if (items.isEmpty()) "$bFolder/ (空)" else "$bFolder/ [" + items.take(24).joinToString(", ") +
            (if (items.size > 24) ", ...共${items.size}项]" else "]")
    }

    private fun collectTreeNames(dir: DocumentFile, rel: String, out: MutableList<String>, depth: Int) {
        if (depth > 2 || out.size >= 36) return
        for (c in dir.listFiles()) {
            val n = c.name ?: continue
            val p = if (rel.isEmpty()) n else "$rel/$n"
            if (c.isDirectory) {
                out.add("$p/")
                collectTreeNames(c, p, out, depth + 1)
            } else {
                out.add(p)
            }
            if (out.size >= 36) break
        }
    }

    private suspend fun ensureProjectRecord(bFolder: String, now: Long): WorkspaceProjectEntity {
        workspaceDao.getProjectByFolder(bFolder)?.let { return it }
        val memPath = "$bFolder/${WorkspacePathGuard.MEMORY_FILE_NAME}"
        return WorkspaceProjectEntity(
            id = UUID.randomUUID().toString(),
            folderName = bFolder,
            displayName = bFolder,
            category = "project",
            summary = "（尚未填写介绍）",
            entryFile = memPath,
            memoryFile = memPath,
            createdAt = now,
            updatedAt = now
        ).also { workspaceDao.upsertProject(it) }
    }

    private suspend fun requireRoot(): Result<DocumentFile> {
        val uriStr = settingsStore.snapshot().workspaceTreeUri
        if (uriStr.isBlank()) return Result.failure(IllegalStateException("尚未指定总工作区文件夹，请先在「工作区」绑定目录。"))
        val cached = cachedRootDoc
        if (cached != null && cachedRootUri == uriStr && cached.exists()) return Result.success(cached)
        val root = runCatching { DocumentFile.fromTreeUri(context, Uri.parse(uriStr)) }.getOrNull()
            ?: return Result.failure(IllegalStateException("工作区不可访问，请重新选择文件夹。"))
        if (!root.exists() || !root.canRead()) {
            return Result.failure(IllegalStateException("工作区权限已失效，请重新授权。"))
        }
        cachedRootUri = uriStr
        cachedRootDoc = root
        return Result.success(root)
    }

    /**
     * Forgiving model-facing relative path normalizer:
     * strips harmless leading `/`, `./`, `a0/`, or `<workspaceDisplayName>/` prefixes while
     * still rejecting any `..`, drive letters, or null bytes.
     */
    suspend fun normalizeModelPath(raw: String): Result<String> {
        val rootName = settingsStore.snapshot().workspaceDisplayName.trim()
        return normalizeRelativeForRoot(raw, rootName)
    }

    private fun safeCreateMimeForFile(fileName: String): String {
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        // Only use text/plain for literal .txt files; OEM Android SAF providers append ".txt"
        // when creating .md / code / data files with text/plain MIME type.
        return when (ext) {
            "txt", "log" -> "text/plain"
            "md", "markdown", "ini", "csv", "json", "jsonl", "xml",
            "html", "htm", "kt", "java", "py", "js", "ts", "c", "cpp", "go", "rs",
            "sh", "sql", "yaml", "yml" -> "application/octet-stream"
            else -> WorkspacePathGuard.mimeTypeForFile(fileName)
        }
    }

    private fun findDirectChild(parent: DocumentFile, targetName: String, wantDir: Boolean): DocumentFile? {
        runCatching { parent.findFile(targetName) }.getOrNull()?.let { exact ->
            if (if (wantDir) exact.isDirectory else exact.isFile) return exact
        }
        val clean = targetName.trim()
        val children = runCatching { parent.listFiles() }.getOrNull() ?: return null
        children.firstOrNull { f ->
            val n = f.name?.trim() ?: return@firstOrNull false
            (if (wantDir) f.isDirectory else f.isFile) && n.equals(clean, ignoreCase = true)
        }?.let { return it }

        // Compatibility fallback for .md files previously saved as .md.txt by OEM SAF providers.
        if (!wantDir && clean.endsWith(".md", ignoreCase = true)) {
            val withTxt = "$clean.txt"
            children.firstOrNull { f ->
                f.isFile && f.name?.trim()?.equals(withTxt, ignoreCase = true) == true
            }?.let { return it }
        }
        return null
    }

    private fun getOrCacheDir(root: DocumentFile, rel: String, create: Boolean): DocumentFile? {
        dirCache[rel]?.let {
            val ok = runCatching { it.exists() && it.isDirectory }.getOrDefault(false)
            if (ok) return it else dirCache.remove(rel)
        }
        var cur = root
        var acc = ""
        for (seg in rel.split('/').filter { it.isNotBlank() }) {
            acc = if (acc.isEmpty()) seg else "$acc/$seg"
            val cached = dirCache[acc]
            if (cached != null && runCatching { cached.exists() && cached.isDirectory }.getOrDefault(false)) {
                cur = cached
                continue
            }
            dirCache.remove(acc)
            val found = findDirectChild(cur, seg, wantDir = true)
            cur = if (found != null) {
                found
            } else if (create) {
                cur.createDirectory(seg) ?: return null
            } else {
                return null
            }
            putDirCache(acc, cur)
        }
        return cur
    }

    private fun findFileCached(root: DocumentFile, cleanRel: String): DocumentFile? {
        fileCache[cleanRel]?.let {
            val ok = runCatching { it.exists() && it.isFile }.getOrDefault(false)
            if (ok) return it else fileCache.remove(cleanRel)
        }
        val parentRel = cleanRel.substringBeforeLast('/', "")
        val fileName = cleanRel.substringAfterLast('/')
        val parent = if (parentRel.isEmpty()) root else getOrCacheDir(root, parentRel, create = false) ?: return null
        val doc = findDirectChild(parent, fileName, wantDir = false) ?: return null
        putFileCache(cleanRel, doc)
        return doc
    }

    /**
     * Multi-mode SAF write with verification so writes never silently fail on ColorOS/MIUI/Samsung providers.
     */
    private fun writeBytesVerified(file: DocumentFile, bytes: ByteArray): Long {
        val modes = listOf("rwt", "wt", "w")
        var lastErr: Throwable? = null
        for (mode in modes) {
            try {
                val stream = context.contentResolver.openOutputStream(file.uri, mode) ?: continue
                stream.use { out ->
                    out.write(bytes)
                    out.flush()
                }
                val len = file.length()
                if (bytes.isEmpty() || len > 0L) {
                    return if (len > 0L) len else bytes.size.toLong()
                }
                // Some providers don't report length immediately; confirm by reading up to 1 byte.
                val readable = runCatching {
                    context.contentResolver.openInputStream(file.uri)?.use { it.read() >= 0 } ?: false
                }.getOrDefault(false)
                if (readable) return bytes.size.toLong()
            } catch (t: Throwable) {
                lastErr = t
            }
        }
        throw IllegalStateException("文件写入失败（SAF 存储返回异常）：${lastErr?.message ?: "无可用写入模式"}")
    }

    private fun readBytes(file: DocumentFile, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        context.contentResolver.openInputStream(file.uri)?.use { ins ->
            while (out.size() < maxBytes) {
                val r = ins.read(buf, 0, minOf(buf.size, maxBytes - out.size()))
                if (r <= 0) break
                out.write(buf, 0, r)
            }
        } ?: error("无法读取文件流：${file.name}")
        return out.toByteArray()
    }

    private fun formatTs(ts: Long): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(ts))

    companion object {
        private const val MAX_CACHE_ENTRIES = 400

        fun formatBytesExact(bytes: Long): String {
            val safe = bytes.coerceAtLeast(0L)
            return when {
                safe < 1024L -> "$safe B"
                safe < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", safe / 1024.0)
                safe < 1024L * 1024L * 1024L -> String.format(Locale.US, "%.2f MB", safe / (1024.0 * 1024.0))
                else -> String.format(Locale.US, "%.2f GB", safe / (1024.0 * 1024.0 * 1024.0))
            }
        }

        fun normalizeRelativeForRoot(raw: String, workspaceDisplayName: String = ""): Result<String> {
            var s = raw.trim().replace('\\', '/')
            // Strip harmless leading slash/dot-slash only when it isn't a system absolute path like /etc/passwd.
            while (s.startsWith("./")) s = s.removePrefix("./")
            if (s.startsWith("/")) {
                val stripped = s.trimStart('/')
                if (stripped.startsWith("etc/") || stripped.startsWith("system/") ||
                    stripped.startsWith("data/") || stripped.startsWith("sdcard/")
                ) {
                    return WorkspacePathGuard.normalizeRelativePath(s)
                }
                s = stripped
            }
            // Strip accidental literal "a0/" prefix or root folder name prefix emitted by local models.
            if (s.equals("a0", ignoreCase = true) || s.equals("a0/", ignoreCase = true)) {
                return Result.failure(IllegalArgumentException("路径指向了总目录根，请提供具体项目名或文件名"))
            }
            if (s.startsWith("a0/", ignoreCase = true)) {
                s = s.substring(3)
            }
            val cleanRoot = workspaceDisplayName.trim()
            if (cleanRoot.isNotEmpty() && s.startsWith("$cleanRoot/", ignoreCase = true)) {
                s = s.substring(cleanRoot.length + 1)
            }
            return WorkspacePathGuard.normalizeRelativePath(s)
        }
    }
}
