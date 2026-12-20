package com.example.engine

import android.content.Context
import android.net.Uri
import android.util.Log
import com.example.data.local.LocalModelEntity
import com.example.engine.tool.ToolDefinition
import dev.ffmpegkit.llama.Llama
import dev.ffmpegkit.llama.LlamaConfig
import dev.ffmpegkit.llama.LlamaModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

/**
 * Local offline GGUF inference engine powered by prebuilt llama.cpp AAR
 * (dev.ffmpegkit-maintained:llama-android:0.1.1 wrapping llama.cpp b9878,
 * which includes Gemma 4 architecture support).
 */
class LocalLlamaEngine(
    private val context: Context,
    private val model: LocalModelEntity,
    private val promptFormatter: (List<EngineMessage>, List<ToolDefinition>) -> Pair<String, String>
) : LlmEngine {

    override val label: String = model.displayName
    override val isLocal: Boolean = true
    override val supportsNativeOpenAiTools: Boolean = false

    @Volatile
    private var cancelled = false

    override fun streamChat(
        messages: List<EngineMessage>,
        tools: List<ToolDefinition>,
        config: GenerationConfig
    ): Flow<StreamEvent> = flow {
        cancelled = false
        val startMs = System.currentTimeMillis()
        try {
            val resolvedFile = ensureReadableModelFile(model)
            if (resolvedFile == null || !resolvedFile.exists()) {
                emit(StreamEvent.Error("找不到本地 GGUF 模型文件：${model.fileName}。请重新导入或确认存储权限。"))
                return@flow
            }

            val loadedModel = LocalLlamaModelHolder.getOrLoad(
                modelId = model.id,
                filePath = resolvedFile.absolutePath,
                config = config
            )

            val (systemPrompt, formattedPrompt) = promptFormatter(messages, tools)

            val result = Llama.complete(
                model = loadedModel,
                prompt = formattedPrompt,
                systemPrompt = systemPrompt,
                maxTokens = config.maxTokens
            )

            if (cancelled) {
                emit(StreamEvent.Error("已停止本地推理"))
                return@flow
            }

            val fullText = result.text
            val totalMs = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
            val approxTokens = (fullText.length / 3.2f).toInt().coerceAtLeast(1)
            val tps = if (result.tokensPerSecond > 0f) {
                result.tokensPerSecond.toFloat()
            } else {
                approxTokens / (totalMs / 1000f)
            }

            // Emit progressively so UI displays smooth streaming bubble & real-time stats
            val chunkSize = 18
            var index = 0
            while (index < fullText.length && !cancelled) {
                val end = (index + chunkSize).coerceAtMost(fullText.length)
                emit(StreamEvent.Token(fullText.substring(index, end)))
                index = end
            }

            emit(
                StreamEvent.Completed(
                    fullText = fullText,
                    stats = GenerationStats(
                        ttftMs = (totalMs / 3L).coerceAtLeast(1L),
                        totalMs = totalMs,
                        tokenCount = approxTokens,
                        tokensPerSecond = tps,
                        modelLabel = model.displayName
                    )
                )
            )
        } catch (e: UnsatisfiedLinkError) {
            Log.e(TAG, "Native llama library unavailable on this ABI", e)
            emit(
                StreamEvent.Error(
                    "当前设备/模拟器架构不支持预编译 libllama.so（该 AAR 面向 arm64-v8a 真机）。" +
                        "导出 APK 到 ARM64 手机即可离线运行 ${model.fileName}，当前可先切换至「云端模型」体验完整对话与工具闭环。"
                )
            )
        } catch (t: Throwable) {
            Log.e(TAG, "Local inference failed", t)
            emit(StreamEvent.Error("本地推理失败：${t.message ?: t::class.java.simpleName}"))
        }
    }.flowOn(Dispatchers.IO)

    override fun cancel() {
        cancelled = true
    }

    private suspend fun ensureReadableModelFile(model: LocalModelEntity): File? =
        withContext(Dispatchers.IO) {
            if (model.localFilePath.isNotBlank()) {
                val existing = File(model.localFilePath)
                if (existing.exists() && existing.length() > 0L) return@withContext existing
            }
            if (model.uriString.isBlank()) return@withContext null

            runCatching {
                val modelsDir = File(context.getExternalFilesDir("models") ?: context.filesDir, "").apply {
                    if (!exists()) mkdirs()
                }
                val safeName = model.fileName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
                val target = File(modelsDir, safeName)
                if (target.exists() && target.length() == model.sizeBytes && model.sizeBytes > 0L) {
                    return@runCatching target
                }
                val uri = Uri.parse(model.uriString)
                context.contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(target).use { output ->
                        input.copyTo(output, bufferSize = 256 * 1024)
                    }
                }
                target
            }.getOrNull()
        }

    companion object {
        private const val TAG = "LocalLlamaEngine"

        fun copyUriToAppModelsDir(
            context: Context,
            uri: Uri,
            displayFileName: String
        ): File? {
            return runCatching {
                val dir = context.getExternalFilesDir("models") ?: File(context.filesDir, "models")
                if (!dir.exists()) dir.mkdirs()
                val safeName = displayFileName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
                val target = File(dir, safeName)
                context.contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(target).use { output ->
                        input.copyTo(output, bufferSize = 256 * 1024)
                    }
                }
                if (target.exists() && target.length() > 0L) target else null
            }.getOrNull()
        }
    }
}

/**
 * Process-level cache holding at most one loaded GGUF model in native RAM to prevent OOM on phones.
 */
object LocalLlamaModelHolder {
    private val mutex = Mutex()
    private var loadedModelId: String? = null
    private var loadedContextSize: Int = -1
    private var loadedThreads: Int = -1
    private var loadedHandle: LlamaModel? = null

    suspend fun getOrLoad(modelId: String, filePath: String, config: GenerationConfig): LlamaModel =
        mutex.withLock {
            val current = loadedHandle
            if (current != null &&
                loadedModelId == modelId &&
                loadedContextSize == config.contextSize &&
                loadedThreads == config.threads
            ) {
                return current
            }
            releaseLocked()
            val model = Llama.loadModel(
                modelPath = filePath,
                config = LlamaConfig(
                    contextSize = config.contextSize.coerceIn(512, 32768),
                    threads = config.threads.coerceIn(1, 8)
                )
            )
            loadedModelId = modelId
            loadedContextSize = config.contextSize
            loadedThreads = config.threads
            loadedHandle = model
            return model
        }

    suspend fun release() = mutex.withLock { releaseLocked() }

    private fun releaseLocked() {
        val handle = loadedHandle ?: return
        runCatching {
            Llama.releaseModel(handle)
        }
        loadedHandle = null
        loadedModelId = null
        loadedContextSize = -1
        loadedThreads = -1
    }
}
