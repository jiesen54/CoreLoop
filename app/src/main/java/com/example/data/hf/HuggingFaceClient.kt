package com.example.data.hf

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

data class CuratedModelPreset(
    val id: String,
    val displayName: String,
    val repoId: String,
    val fileName: String,
    val sizeLabel: String,
    val ramHint: String,
    val description: String,
    val architecture: String,
    val quantization: String
) {
    val downloadUrl: String
        get() = "https://huggingface.co/$repoId/resolve/main/$fileName?download=true"
}

data class HfRepoItem(
    val repoId: String,
    val downloads: Int,
    val likes: Int
)

data class HfGgufFile(
    val repoId: String,
    val fileName: String,
    val sizeBytes: Long
) {
    val downloadUrl: String
        get() = "https://huggingface.co/$repoId/resolve/main/$fileName?download=true"
}

data class DownloadProgress(
    val key: String,
    val fileName: String,
    val percent: Int,
    val downloadedMb: Int,
    val totalMb: Int
)

class HuggingFaceClient(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()
) {
    @Volatile
    private var activeCall: Call? = null

    @Volatile
    private var cancelRequested = false

    fun cancelDownload() {
        cancelRequested = true
        activeCall?.cancel()
    }

    suspend fun searchRepos(query: String): Result<List<HfRepoItem>> = withContext(Dispatchers.IO) {
        runCatching {
            val encoded = URLEncoder.encode(query.trim(), "UTF-8")
            val url = "https://huggingface.co/api/models?search=$encoded&filter=gguf&sort=downloads&direction=-1&limit=15"
            val req = Request.Builder().url(url).header("User-Agent", "CoreLoop-PocketPal/1.0").get().build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("HuggingFace HTTP ${resp.code}")
                val arr = JSONArray(resp.body?.string().orEmpty())
                buildList {
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val id = o.optString("id")
                        if (id.isNotBlank()) {
                            add(HfRepoItem(id, o.optInt("downloads", 0), o.optInt("likes", 0)))
                        }
                    }
                }
            }
        }
    }

    suspend fun listGgufFiles(repoId: String): Result<List<HfGgufFile>> = withContext(Dispatchers.IO) {
        runCatching {
            val url = "https://huggingface.co/api/models/$repoId?blobs=true"
            val req = Request.Builder().url(url).header("User-Agent", "CoreLoop-PocketPal/1.0").get().build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("获取文件列表失败 HTTP ${resp.code}")
                val obj = JSONObject(resp.body?.string().orEmpty())
                val siblings = obj.optJSONArray("siblings") ?: JSONArray()
                buildList {
                    for (i in 0 until siblings.length()) {
                        val s = siblings.optJSONObject(i) ?: continue
                        val name = s.optString("rfilename")
                        if (name.endsWith(".gguf", ignoreCase = true) && !name.contains("mmproj", ignoreCase = true)) {
                            add(HfGgufFile(repoId, name, s.optLong("size", 0L)))
                        }
                    }
                }.sortedBy { it.fileName.lowercase() }
            }
        }
    }

    suspend fun downloadFile(
        url: String,
        destDir: File,
        fileName: String,
        progressKey: String,
        onProgress: (DownloadProgress) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        cancelRequested = false
        runCatching {
            if (!destDir.exists()) destDir.mkdirs()
            val safeName = fileName.substringAfterLast('/').replace(Regex("[^a-zA-Z0-9._-]"), "_")
            val target = File(destDir, safeName)
            val part = File(destDir, "$safeName.part")
            val existingBytes = if (part.exists()) part.length() else 0L

            val reqBuilder = Request.Builder()
                .url(url)
                .header("User-Agent", "CoreLoop-PocketPal/1.0")
            if (existingBytes > 0L) {
                reqBuilder.header("Range", "bytes=$existingBytes-")
            }

            val call = client.newCall(reqBuilder.build())
            activeCall = call
            call.execute().use { resp ->
                if (!resp.isSuccessful && resp.code != 416) {
                    error("下载失败 HTTP ${resp.code}（国内访问 HuggingFace 可能需要 VPN 或镜像）")
                }
                val isResume = resp.code == 206 && existingBytes > 0L
                val body = resp.body ?: error("响应体为空")
                val contentLen = body.contentLength()
                val totalBytes = if (contentLen > 0L) {
                    if (isResume) existingBytes + contentLen else contentLen
                } else 0L
                val totalMb = if (totalBytes > 0L) (totalBytes / (1024L * 1024L)).toInt().coerceAtLeast(1) else 0
                var downloaded = if (isResume) existingBytes else 0L
                var lastKey = -1

                onProgress(DownloadProgress(progressKey, safeName, if (totalMb > 0) 0 else -1, (downloaded / (1024L * 1024L)).toInt(), totalMb))

                body.byteStream().use { input ->
                    FileOutputStream(part, isResume).use { output ->
                        val buf = ByteArray(256 * 1024)
                        while (!cancelRequested) {
                            val r = input.read(buf)
                            if (r <= 0) break
                            output.write(buf, 0, r)
                            downloaded += r
                            val mb = (downloaded / (1024L * 1024L)).toInt()
                            val pct = if (totalMb > 0) ((downloaded * 100L) / totalBytes).toInt().coerceIn(0, 99) else -1
                            val reportKey = if (totalMb > 0) pct else mb / 10
                            if (reportKey != lastKey) {
                                lastKey = reportKey
                                onProgress(DownloadProgress(progressKey, safeName, pct, mb, totalMb))
                            }
                        }
                        output.flush()
                    }
                }
                if (cancelRequested) error("已取消下载")
                if (target.exists()) target.delete()
                if (!part.renameTo(target)) {
                    part.copyTo(target, overwrite = true)
                    part.delete()
                }
                target
            }
        }.also { activeCall = null }
    }

    companion object {
        val CURATED_PRESETS: List<CuratedModelPreset> = listOf(
            CuratedModelPreset(
                id = "qwen25_05b",
                displayName = "Qwen2.5 0.5B Instruct",
                repoId = "Qwen/Qwen2.5-0.5B-Instruct-GGUF",
                fileName = "qwen2.5-0.5b-instruct-q4_k_m.gguf",
                sizeLabel = "~490 MB",
                ramHint = "2GB+ RAM",
                description = "极速轻量中文对话，几乎所有手机都能流畅运行，适合首选测试。",
                architecture = "qwen2",
                quantization = "Q4_K_M"
            ),
            CuratedModelPreset(
                id = "llama32_1b",
                displayName = "Llama 3.2 1B Instruct",
                repoId = "bartowski/Llama-3.2-1B-Instruct-GGUF",
                fileName = "Llama-3.2-1B-Instruct-Q4_K_M.gguf",
                sizeLabel = "~800 MB",
                ramHint = "3GB+ RAM",
                description = "PocketPal 经典轻量推荐，英文与通用对话响应极快。",
                architecture = "llama",
                quantization = "Q4_K_M"
            ),
            CuratedModelPreset(
                id = "qwen25_15b",
                displayName = "Qwen2.5 1.5B Instruct",
                repoId = "Qwen/Qwen2.5-1.5B-Instruct-GGUF",
                fileName = "qwen2.5-1.5b-instruct-q4_k_m.gguf",
                sizeLabel = "~1.1 GB",
                ramHint = "4GB+ RAM",
                description = "中文理解与速度的黄金甜点，手机端日常体验最佳。",
                architecture = "qwen2",
                quantization = "Q4_K_M"
            ),
            CuratedModelPreset(
                id = "gemma3_1b",
                displayName = "Gemma 3 1B it",
                repoId = "bartowski/google_gemma-3-1b-it-GGUF",
                fileName = "google_gemma-3-1b-it-Q4_K_M.gguf",
                sizeLabel = "~806 MB",
                ramHint = "3GB+ RAM",
                description = "Google 新一代轻量端侧模型，速度快、占用小。",
                architecture = "gemma3",
                quantization = "Q4_K_M"
            ),
            CuratedModelPreset(
                id = "phi35_mini",
                displayName = "Phi-3.5 Mini 3.8B",
                repoId = "bartowski/Phi-3.5-mini-instruct-GGUF",
                fileName = "Phi-3.5-mini-instruct-Q4_K_M.gguf",
                sizeLabel = "~2.4 GB",
                ramHint = "6GB+ RAM",
                description = "推理与逻辑能力强，适合中高端手机。",
                architecture = "phi3",
                quantization = "Q4_K_M"
            )
        )
    }
}
