package com.example.data.workspace

sealed class WorkspaceValidationResult {
    data class Allowed(val normalizedDisplayPath: String) : WorkspaceValidationResult()
    data class Rejected(val reason: String, val detectedSegment: String) : WorkspaceValidationResult()
}

/**
 * Validates user-selected SAF tree URIs and relative paths inside the workspace.
 * Rejects dangerous phone root/system/media directories (per project plan; easily tunable later).
 */
object WorkspacePathGuard {

    private val BLOCKED_TOP_LEVEL_DIRS = setOf(
        "android",
        "dcim",
        "pictures",
        "movies",
        "music",
        "notifications",
        "alarms",
        "ringtones",
        "podcasts",
        "audiobooks",
        "system",
        "data",
        "lost.dir",
        ".android_secure",
        ".trash",
        "record",
        "recordings",
        "miui",
        "coloros",
        "emui"
    )

    // These folders cannot be granted directly at their root, though a dedicated subfolder inside them IS allowed.
    private val ROOT_ONLY_PROTECTED_PARENTS = setOf(
        "download",
        "downloads",
        "documents"
    )

    /**
     * Extracts a readable storage path segment from an Android SAF Tree Document ID.
     * Example: "primary:Documents/CoreLoop" -> "Documents/CoreLoop"
     */
    fun extractRelativeFromDocId(treeDocId: String): String {
        val raw = treeDocId.trim()
        val afterColon = if (raw.contains(":")) raw.substringAfter(":") else raw
        return afterColon.trim().trim('/')
    }

    fun validateTreeDocumentId(treeDocId: String): WorkspaceValidationResult {
        val docId = treeDocId.trim()
        val relative = extractRelativeFromDocId(docId)

        if (relative.isEmpty() || relative == "." || docId.endsWith(":") || docId.equals("home:", ignoreCase = true)) {
            return WorkspaceValidationResult.Rejected(
                reason = "拒绝授权存储根目录：为了避免模型误操作全盘文件，请在文件管理器中新建专用子文件夹（如 Documents/CoreLoop）后再选择。",
                detectedSegment = "存储根目录"
            )
        }

        val segments = relative.split('/').filter { it.isNotBlank() }
        val firstLower = segments.first().lowercase()

        // Any hidden segment starting with '.'
        val hiddenSeg = segments.firstOrNull { it.startsWith(".") }
        if (hiddenSeg != null) {
            return WorkspaceValidationResult.Rejected(
                reason = "拒绝授权隐藏/系统目录（$hiddenSeg），请选择常规可见的专用工作区文件夹。",
                detectedSegment = hiddenSeg
            )
        }

        // Android/, Android/data, Android/obb, DCIM/, Pictures/, etc.
        if (firstLower in BLOCKED_TOP_LEVEL_DIRS) {
            return WorkspaceValidationResult.Rejected(
                reason = "拒绝授权系统或个人敏感目录「${segments.first()}」。请改选如 Documents/CoreLoop 或 Download/CoreLoop 等独立子目录。",
                detectedSegment = segments.first()
            )
        }

        // Root of Download/ or Documents/ itself
        if (segments.size == 1 && firstLower in ROOT_ONLY_PROTECTED_PARENTS) {
            return WorkspaceValidationResult.Rejected(
                reason = "不能直接将「${segments.first()}」根目录作为模型工作区，请在其中新建专用子目录（例如 ${segments.first()}/CoreLoop）。",
                detectedSegment = segments.first()
            )
        }

        return WorkspaceValidationResult.Allowed(normalizedDisplayPath = segments.joinToString("/"))
    }

    /**
     * Sanitizes any relative path requested by a model tool call to prevent directory traversal (`../`).
     */
    fun sanitizeRelativePath(requested: String): Result<String> {
        val raw = requested.trim().replace('\\', '/')
        if (raw.isEmpty() || raw == "." || raw == "/") return Result.success("")
        if (raw.startsWith("/")) {
            return Result.failure(SecurityException("禁止使用绝对路径：$requested"))
        }
        val parts = raw.split('/').filter { it.isNotBlank() && it != "." }
        if (parts.any { it == ".." }) {
            return Result.failure(SecurityException("检测到越权路径跳转（..），已拦截：$requested"))
        }
        return Result.success(parts.joinToString("/"))
    }
}
