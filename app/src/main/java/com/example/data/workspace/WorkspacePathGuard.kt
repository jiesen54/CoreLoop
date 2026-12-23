package com.example.data.workspace

import java.util.Locale

/**
 * Path guard & naming rules for the pure a0 -> b0, b1... workspace architecture.
 * - a0 (master root) contains ONLY independent b-level project folders.
 * - Each b folder owns its own PROJECT_MEMORY.md maintained on every action.
 * - All model operations stay strictly inside a0; no traversal or system roots allowed.
 */
object WorkspacePathGuard {
    const val MEMORY_FILE_NAME = "PROJECT_MEMORY.md"
    const val MAX_BACKUP_REVISIONS = 2

    private val BLOCKED_DOC_IDS = setOf(
        "primary:",
        "primary",
        "primary:Android",
        "primary:Android/data",
        "primary:Android/obb",
        "primary:DCIM",
        "primary:Download",
        "primary:Downloads"
    )

    private val ILLEGAL_CHARS = Regex("""[<>:"|?*\u0000-\u001F]""")

    fun checkDangerousTreeDocId(docId: String): String? {
        val clean = docId.trim().trimEnd('/')
        if (clean.isEmpty()) return "不能直接授权设备根目录，请新建或选择一个专用工作区文件夹。"
        if (clean.endsWith(":")) return "不能直接选择存储根目录，请新建一个专用文件夹（例如 CoreLoopWorkspace）。"
        if (BLOCKED_DOC_IDS.any { clean.equals(it, ignoreCase = true) }) {
            return "请勿直接选择系统/相册/下载根目录（$clean），请在其下新建专用文件夹。"
        }
        val lower = clean.lowercase(Locale.ROOT)
        if (lower.contains(":android/data/") || lower.contains(":android/obb/") ||
            lower.endsWith(":android/data") || lower.endsWith(":android/obb")
        ) {
            return "Android/data 与 Android/obb 受系统保护，请选择其他专用文件夹。"
        }
        return null
    }

    /**
     * Validates a direct child b-level project folder name under a0.
     * Strictly forbids path separators or traversal so it can NEVER create nested/outside folders.
     */
    fun validateBFolderName(raw: String): Result<String> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return Result.failure(IllegalArgumentException("项目文件夹名称不能为空"))
        if (trimmed.contains('/') || trimmed.contains('\\')) {
            return Result.failure(IllegalArgumentException("只能创建总文件夹下的直接子目录（不能包含 / 或 \\）"))
        }
        if (trimmed == "." || trimmed == ".." || trimmed.contains("..")) {
            return Result.failure(IllegalArgumentException("文件夹名称不能包含 .."))
        }
        if (ILLEGAL_CHARS.containsMatchIn(trimmed)) {
            return Result.failure(IllegalArgumentException("文件夹名称包含非法字符"))
        }
        if (trimmed.length > 64) {
            return Result.failure(IllegalArgumentException("文件夹名称请控制在 64 个字符以内"))
        }
        return Result.success(trimmed)
    }

    /**
     * Validates and normalizes a path relative to master root a0.
     */
    fun normalizeRelativePath(raw: String): Result<String> {
        val replaced = raw.trim().replace('\\', '/')
        if (replaced.isEmpty()) return Result.failure(IllegalArgumentException("路径不能为空"))
        if (replaced.startsWith("/") || replaced.contains('\u0000')) {
            return Result.failure(IllegalArgumentException("仅允许工作区内的相对路径"))
        }
        if (Regex("""^[A-Za-z]:/""").containsMatchIn(replaced)) {
            return Result.failure(IllegalArgumentException("禁止使用绝对盘符路径"))
        }
        val parts = replaced.split('/').filter { it.isNotEmpty() && it != "." }
        if (parts.isEmpty()) return Result.failure(IllegalArgumentException("路径不能为空"))
        for (part in parts) {
            if (part == "..") return Result.failure(IllegalArgumentException("禁止包含 .. 越出工作区"))
            if (ILLEGAL_CHARS.containsMatchIn(part)) {
                return Result.failure(IllegalArgumentException("路径包含非法字符：$part"))
            }
        }
        return Result.success(parts.joinToString("/"))
    }

    fun extractBFolder(cleanRelativePath: String): String =
        cleanRelativePath.substringBefore('/').trim()

    fun sanitizeName(raw: String, fallback: String = "project"): String {
        val cleaned = raw.trim()
            .replace(ILLEGAL_CHARS, "_")
            .replace(Regex("""[/\\]+"""), "_")
            .replace(Regex("""\s+"""), "_")
            .replace(Regex("""_+"""), "_")
            .trim('_', '.', ' ')
            .take(48)
        return cleaned.ifBlank { fallback }
    }

    fun categoryForFile(fileName: String): String {
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return when (ext) {
            "txt", "md", "markdown", "rst", "log", "org", "doc", "docx", "pdf", "rtf" -> "notes"
            "kt", "java", "py", "js", "ts", "tsx", "jsx", "c", "cpp", "h", "hpp", "rs", "go",
            "html", "css", "scss", "sh", "bat", "gradle", "kts", "sql", "yaml", "yml", "toml", "ini" -> "src"
            "json", "jsonl", "csv", "tsv", "xml", "xlsx", "xls", "db", "sqlite" -> "data"
            "png", "jpg", "jpeg", "webp", "gif", "bmp", "svg", "mp3", "wav", "m4a", "mp4" -> "assets"
            else -> "notes"
        }
    }

    fun mimeTypeForFile(fileName: String): String {
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return when (ext) {
            "txt", "log", "ini" -> "text/plain"
            "md", "markdown" -> "text/markdown"
            "json", "jsonl" -> "application/json"
            "csv" -> "text/csv"
            "xml", "svg" -> "application/xml"
            "html", "htm" -> "text/html"
            "kt", "java", "py", "js", "ts", "c", "cpp", "go", "rs", "sh", "sql", "yaml", "yml" -> "text/plain"
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            "pdf" -> "application/pdf"
            else -> "application/octet-stream"
        }
    }
}
