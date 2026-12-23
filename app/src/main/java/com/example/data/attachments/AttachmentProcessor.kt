package com.example.data.attachments

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.provider.OpenableColumns
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipInputStream
import kotlin.coroutines.resume

enum class AttachmentKind { IMAGE, FILE }

data class PendingAttachment(
    val id: String = UUID.randomUUID().toString(),
    val kind: AttachmentKind,
    val displayName: String,
    val mimeType: String,
    val sizeBytes: Long,
    val localCachePath: String = "",
    val width: Int = 0,
    val height: Int = 0,
    val extractedText: String = "",
    val extractionNote: String = ""
) {
    fun toBadge(): ChatAttachmentBadge = ChatAttachmentBadge(
        kind = kind.name.lowercase(Locale.ROOT),
        name = displayName,
        sizeBytes = sizeBytes,
        width = width,
        height = height,
        previewPath = localCachePath,
        note = extractionNote
    )
}

data class ChatAttachmentBadge(
    val kind: String,
    val name: String,
    val sizeBytes: Long = 0L,
    val width: Int = 0,
    val height: Int = 0,
    val previewPath: String = "",
    val note: String = ""
) {
    companion object {
        fun encodeList(list: List<ChatAttachmentBadge>): String {
            if (list.isEmpty()) return ""
            val arr = JSONArray()
            list.forEach { b ->
                arr.put(JSONObject()
                    .put("k", b.kind)
                    .put("n", b.name)
                    .put("s", b.sizeBytes)
                    .put("w", b.width)
                    .put("h", b.height)
                    .put("p", b.previewPath)
                    .put("note", b.note)
                )
            }
            return arr.toString()
        }

        fun decodeList(json: String): List<ChatAttachmentBadge> {
            if (json.isBlank()) return emptyList()
            return runCatching {
                val arr = JSONArray(json)
                buildList {
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        add(ChatAttachmentBadge(
                            kind = o.optString("k", "file"),
                            name = o.optString("n", "附件"),
                            sizeBytes = o.optLong("s", 0L),
                            width = o.optInt("w", 0),
                            height = o.optInt("h", 0),
                            previewPath = o.optString("p"),
                            note = o.optString("note")
                        ))
                    }
                }
            }.getOrDefault(emptyList())
        }
    }
}

/**
 * Robust attachment pipeline:
 * - Images: uses API 28+ ImageDecoder (handles HEIF/HEIC/WebP/PNG/JPG & EXIF orientation natively)
 *   with BitmapFactory fallback -> caches resized JPEG for optional mmproj native vision ->
 *   ALWAYS runs offline bundled ML Kit Chinese+Latin OCR so even text-only models can read image text!
 * - Files: streams text/code/JSON/CSV/MD, extracts .docx/.xlsx/.epub via ZipInputStream + Jsoup,
 *   and gracefully handles PDF/binary metadata without writing clutter into workspace a0.
 */
class AttachmentProcessor(
    private val context: Context
) {
    private val ocrClient by lazy {
        TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
    }

    private fun cacheDir(): File {
        val dir = File(context.cacheDir, "chat_attachments")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    suspend fun processImage(uri: Uri): Result<PendingAttachment> = withContext(Dispatchers.IO) {
        runCatching {
            pruneOldCache()
            val (name, rawSize, _) = queryMetaSafe(uri, "image_${System.currentTimeMillis() % 10000}.jpg", "image/jpeg")
            val decoded = decodeBitmapRobust(uri, maxEdge = 1600)
            var thumb: Bitmap? = null
            val jpegBytes: ByteArray
            val ocrText: String
            val w: Int
            val h: Int
            try {
                ocrText = runOfflineOcr(decoded).take(MAX_EXTRACTED_CHARS)
                // Cache a compact <=1024px JPEG copy for UI thumbnail & optional mmproj vision model.
                val scaled = scaleDownIfNeeded(decoded, maxEdge = 1024)
                thumb = scaled
                val out = ByteArrayOutputStream()
                scaled.compress(Bitmap.CompressFormat.JPEG, 85, out)
                jpegBytes = out.toByteArray()
                w = scaled.width
                h = scaled.height
            } finally {
                if (thumb != null && thumb !== decoded) runCatching { thumb.recycle() }
                runCatching { decoded.recycle() }
            }

            val cached = File(cacheDir(), "img_${UUID.randomUUID().toString().take(8)}.jpg")
            cached.writeBytes(jpegBytes)

            val note = if (ocrText.isNotBlank()) {
                "已识别文字 ${ocrText.length} 字 · ${w}×${h}"
            } else {
                "未识别到文字 · ${w}×${h}"
            }

            PendingAttachment(
                kind = AttachmentKind.IMAGE,
                displayName = name,
                mimeType = "image/jpeg",
                sizeBytes = if (rawSize > 0L) rawSize else jpegBytes.size.toLong(),
                localCachePath = cached.absolutePath,
                width = w,
                height = h,
                extractedText = ocrText,
                extractionNote = note
            )
        }
    }

    suspend fun processFile(uri: Uri): Result<PendingAttachment> = withContext(Dispatchers.IO) {
        runCatching {
            val (name, rawSize, mime) = queryMetaSafe(uri, "document.txt", "application/octet-stream")
            val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
            val rawBytes = context.contentResolver.openInputStream(uri)?.use { readCapped(it, MAX_FILE_READ_BYTES) }
                ?: error("无法读取所选文件流（请检查文件权限或重新选择）")

            val (extracted, note) = extractFileText(name, ext, mime, rawBytes)
            PendingAttachment(
                kind = AttachmentKind.FILE,
                displayName = name,
                mimeType = mime,
                sizeBytes = if (rawSize > 0L) rawSize else rawBytes.size.toLong(),
                extractedText = extracted,
                extractionNote = note
            )
        }
    }

    fun loadImageBytes(att: PendingAttachment): ByteArray? {
        if (att.localCachePath.isBlank()) return null
        val f = File(att.localCachePath)
        return if (f.exists() && f.isFile) runCatching { f.readBytes() }.getOrNull() else null
    }

    fun deleteCachedFile(path: String) {
        if (path.isBlank()) return
        runCatching {
            val f = File(path)
            if (f.exists() && f.canonicalPath.startsWith(cacheDir().canonicalPath)) {
                f.delete()
            }
        }
    }

    private fun pruneOldCache() {
        runCatching {
            val now = System.currentTimeMillis()
            val maxAgeMs = 7L * 24L * 60L * 60L * 1000L
            val files = cacheDir().listFiles()?.filter { it.isFile }?.sortedByDescending { it.lastModified() } ?: return
            files.forEachIndexed { idx, file ->
                if (idx >= MAX_CACHED_FILES || (now - file.lastModified()) > maxAgeMs) {
                    runCatching { file.delete() }
                }
            }
        }
    }

    private fun decodeBitmapRobust(uri: Uri, maxEdge: Int): Bitmap {
        // Primary: API 28+ ImageDecoder handles HEIF/WebP/PNG/JPG + EXIF orientation cleanly.
        val fromDecoder = runCatching {
            val source = ImageDecoder.createSource(context.contentResolver, uri)
            ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val srcW = info.size.width
                val srcH = info.size.height
                val longest = maxOf(srcW, srcH)
                if (longest > maxEdge) {
                    val scale = maxEdge.toFloat() / longest.toFloat()
                    decoder.setTargetSize(
                        (srcW * scale).toInt().coerceAtLeast(1),
                        (srcH * scale).toInt().coerceAtLeast(1)
                    )
                }
            }
        }.getOrNull()
        if (fromDecoder != null) return fromDecoder

        // Fallback: copy to temp file first (fixes providers that fail on double openInputStream).
        val temp = File(cacheDir(), "tmp_${UUID.randomUUID().toString().take(8)}.img")
        try {
            context.contentResolver.openInputStream(uri)?.use { ins ->
                temp.outputStream().use { outs -> ins.copyTo(outs, 64 * 1024) }
            } ?: error("无法打开图片输入流")
            if (temp.length() <= 0L) error("图片内容为空")

            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(temp.absolutePath, bounds)
            val longest = maxOf(bounds.outWidth, bounds.outHeight)
            if (longest <= 0) error("不支持的图片格式或文件已损坏")
            var sample = 1
            while (longest / sample > maxEdge * 2) sample *= 2
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val bmp = BitmapFactory.decodeFile(temp.absolutePath, opts)
                ?: error("解码图片失败")
            val scaled = scaleDownIfNeeded(bmp, maxEdge)
            if (scaled != bmp) bmp.recycle()
            return scaled
        } finally {
            runCatching { temp.delete() }
        }
    }

    private fun scaleDownIfNeeded(src: Bitmap, maxEdge: Int): Bitmap {
        val longest = maxOf(src.width, src.height)
        if (longest <= maxEdge) return src
        val ratio = maxEdge.toFloat() / longest.toFloat()
        val tw = (src.width * ratio).toInt().coerceAtLeast(1)
        val th = (src.height * ratio).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(src, tw, th, true)
    }

    private suspend fun runOfflineOcr(bitmap: Bitmap): String = suspendCancellableCoroutine { cont ->
        runCatching {
            val image = InputImage.fromBitmap(bitmap, 0)
            ocrClient.process(image)
                .addOnSuccessListener { result ->
                    if (cont.isActive) cont.resume(result.text.trim())
                }
                .addOnFailureListener {
                    if (cont.isActive) cont.resume("")
                }
        }.onFailure {
            if (cont.isActive) cont.resume("")
        }
    }

    private fun queryMetaSafe(uri: Uri, fallbackName: String, fallbackMime: String): Triple<String, Long, String> {
        var name = fallbackName
        var size = 0L
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val si = c.getColumnIndex(OpenableColumns.SIZE)
                    if (ni >= 0 && !c.isNull(ni)) name = c.getString(ni) ?: name
                    if (si >= 0 && !c.isNull(si)) size = c.getLong(si)
                }
            }
        }
        if (name == fallbackName) {
            uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }?.let {
                name = it
            }
        }
        val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull() ?: fallbackMime
        return Triple(name, size, mime)
    }

    companion object {
        const val MAX_FILE_READ_BYTES = 512 * 1024
        const val MAX_EXTRACTED_CHARS = 12_000
        private const val MAX_CACHED_FILES = 60

        private val TEXT_EXTS = setOf(
            "txt", "md", "markdown", "log", "json", "jsonl", "csv", "tsv", "xml", "html", "htm",
            "kt", "java", "py", "js", "ts", "tsx", "jsx", "c", "cpp", "h", "hpp", "cs", "go",
            "rs", "php", "rb", "swift", "sql", "sh", "bat", "yaml", "yml", "toml", "ini", "gradle",
            "kts", "properties", "css", "scss"
        )

        fun extractFileText(name: String, ext: String, mime: String, rawBytes: ByteArray): Pair<String, String> {
            return when {
                ext == "docx" || ext == "epub" || ext == "xlsx" -> {
                    val text = extractZipXmlText(rawBytes, ext)
                    if (text.isNotBlank()) text.take(MAX_EXTRACTED_CHARS) to "已提取 ${minOf(text.length, MAX_EXTRACTED_CHARS)} 字"
                    else "" to "未能提取正文（可能加密或为空）"
                }
                ext == "pdf" -> {
                    "" to "PDF 文件（当前离线版未内置 PDF 文本解析，仅附带文件信息）"
                }
                ext in TEXT_EXTS || mime.startsWith("text/") || mime == "application/json" || mime == "application/xml" -> {
                    val text = String(rawBytes, Charsets.UTF_8).trim()
                    val truncatedNote = if (text.length > MAX_EXTRACTED_CHARS) "（截断前 $MAX_EXTRACTED_CHARS 字）" else ""
                    text.take(MAX_EXTRACTED_CHARS) to "文本 ${minOf(text.length, MAX_EXTRACTED_CHARS)} 字$truncatedNote"
                }
                else -> {
                    "" to "二进制文件（仅附带元数据）"
                }
            }
        }

        private fun extractZipXmlText(bytes: ByteArray, ext: String): String {
            return runCatching {
                val sb = StringBuilder()
                ZipInputStream(bytes.inputStream()).use { zis ->
                    var entry = zis.nextEntry
                    while (entry != null && sb.length < MAX_EXTRACTED_CHARS * 2) {
                        val n = entry.name.lowercase(Locale.ROOT)
                        val match = when (ext) {
                            "docx" -> n == "word/document.xml"
                            "xlsx" -> n == "xl/sharedstrings.xml" || n.startsWith("xl/worksheets/sheet")
                            "epub" -> n.endsWith(".xhtml") || n.endsWith(".html") || n.endsWith(".htm")
                            else -> false
                        }
                        if (match) {
                            val xml = readCapped(zis, 256 * 1024).toString(Charsets.UTF_8)
                            val parsed = Jsoup.parse(xml).text().trim()
                            if (parsed.isNotBlank()) sb.appendLine(parsed)
                        }
                        zis.closeEntry()
                        entry = zis.nextEntry
                    }
                }
                sb.toString().trim()
            }.getOrDefault("")
        }

        private fun readCapped(ins: InputStream, maxBytes: Int): ByteArray {
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            while (out.size() < maxBytes) {
                val r = ins.read(buf, 0, minOf(buf.size, maxBytes - out.size()))
                if (r <= 0) break
                out.write(buf, 0, r)
            }
            return out.toByteArray()
        }
    }
}
