package com.example.engine

import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

data class GgufInspectionResult(
    val isValidGguf: Boolean,
    val version: Int = 0,
    val tensorCount: Long = 0L,
    val metadataCount: Long = 0L,
    val architecture: String = "unknown",
    val modelName: String = "",
    val quantization: String = "unknown",
    val hasChatTemplate: Boolean = false,
    val supportsThinking: Boolean = false,
    val isGemma4: Boolean = false,
    val recommendedDialect: String = "AUTO",
    val estimatedRamMb: Int = 0,
    val warningMessage: String? = null
)

object GgufMetadataReader {
    private const val GGUF_MAGIC = 0x46554747 // "GGUF" little-endian
    private const val MAX_KV_SCAN = 120
    private const val MAX_STRING_BYTES = 131_072L

    private object ValueType {
        const val UINT8 = 0
        const val INT8 = 1
        const val UINT16 = 2
        const val INT16 = 3
        const val UINT32 = 4
        const val INT32 = 5
        const val FLOAT32 = 6
        const val BOOL = 7
        const val STRING = 8
        const val ARRAY = 9
        const val UINT64 = 10
        const val INT64 = 11
        const val FLOAT64 = 12
    }

    fun inspect(fileName: String, sizeBytes: Long, inputStream: InputStream?): GgufInspectionResult {
        val quantFromName = detectQuantization(fileName)
        val archHintFromName = detectArchitectureFromName(fileName)

        var version = 0
        var tensorCount = 0L
        var kvCount = 0L
        var architecture = archHintFromName
        var modelName = ""
        var hasChatTemplate = false
        var chatTemplateContent = ""
        var validHeader = false

        if (inputStream != null) {
            runCatching {
                DataInputStream(BufferedInputStream(inputStream, 32 * 1024)).use { dis ->
                    val magic = readIntLE(dis)
                    if (magic == GGUF_MAGIC) {
                        validHeader = true
                        version = readIntLE(dis)
                        tensorCount = readLongLE(dis)
                        kvCount = readLongLE(dis)

                        val toRead = kvCount.coerceAtMost(MAX_KV_SCAN.toLong()).toInt()
                        for (i in 0 until toRead) {
                            val key = readStringLE(dis) ?: break
                            val type = readIntLE(dis)
                            when (key) {
                                "general.architecture" -> if (type == ValueType.STRING) {
                                    architecture = readStringLE(dis) ?: architecture
                                } else skipValue(dis, type)

                                "general.name" -> if (type == ValueType.STRING) {
                                    modelName = readStringLE(dis).orEmpty()
                                } else skipValue(dis, type)

                                "tokenizer.chat_template" -> {
                                    hasChatTemplate = true
                                    if (type == ValueType.STRING) {
                                        chatTemplateContent = readStringLE(dis).orEmpty()
                                    } else skipValue(dis, type)
                                }

                                else -> {
                                    if (key.startsWith("tokenizer.chat_template")) hasChatTemplate = true
                                    skipValue(dis, type)
                                }
                            }
                        }
                    }
                }
            }
        }

        val combined = "$fileName $modelName $architecture".lowercase()
        val isGemma4 = combined.contains("gemma4") ||
            combined.contains("gemma-4") ||
            combined.contains("gemma_4") ||
            combined.contains("gemma 4")

        val recommendedDialect = when {
            isGemma4 -> "GEMMA4_NATIVE"
            combined.contains("qwen") || combined.contains("hermes") || combined.contains("deepseek") -> "QWEN_XML"
            else -> "STRICT_JSON"
        }

        val fileMb = (sizeBytes / (1024.0 * 1024.0)).roundToInt()
        val estimatedRamMb = if (fileMb > 0) (fileMb * 1.15).roundToInt() + 650 else 0

        val warning = when {
            !validHeader && inputStream != null -> "未检测到标准 GGUF 魔数头（文件可能损坏或非标准格式）"
            isGemma4 && estimatedRamMb > 5500 -> "Gemma 4 预估占用约 ${estimatedRamMb}MB 内存，建议上下文保持在 1024～2048"
            estimatedRamMb > 4200 -> "预估内存占用约 ${estimatedRamMb}MB，建议关闭后台大应用后再启动"
            else -> null
        }

        val supportsThinking = detectThinkingSupport(
            modelName = modelName,
            fileName = fileName,
            architecture = architecture,
            chatTemplate = chatTemplateContent
        )

        return GgufInspectionResult(
            isValidGguf = validHeader,
            version = version,
            tensorCount = tensorCount,
            metadataCount = kvCount,
            architecture = if (isGemma4 && architecture == "unknown") "gemma4" else architecture,
            modelName = modelName.ifBlank { fileName.removeSuffix(".gguf").removeSuffix(".GGUF") },
            quantization = quantFromName,
            hasChatTemplate = hasChatTemplate,
            supportsThinking = supportsThinking,
            isGemma4 = isGemma4,
            recommendedDialect = recommendedDialect,
            estimatedRamMb = estimatedRamMb,
            warningMessage = warning
        )
    }

    fun detectThinkingSupport(
        modelName: String,
        fileName: String,
        architecture: String,
        chatTemplate: String
    ): Boolean {
        val tpl = chatTemplate.lowercase()
        if (tpl.contains("enable_thinking") ||
            tpl.contains("<think>") ||
            tpl.contains("</think>") ||
            tpl.contains("channel>thought") ||
            tpl.contains("reasoning_content") ||
            tpl.contains("thinking")
        ) {
            return true
        }
        val combined = "$fileName $modelName $architecture".lowercase()
        return combined.contains("gemma4") ||
            combined.contains("gemma-4") ||
            combined.contains("gemma_4") ||
            combined.contains("qwen3") ||
            combined.contains("qwen-3") ||
            combined.contains("deepseek-r1") ||
            combined.contains("deepseek_r1") ||
            combined.contains("qwq") ||
            combined.contains("-r1-") ||
            combined.contains("thinking") ||
            combined.contains("reasoner")
    }

    fun detectQuantization(fileName: String): String {
        val upper = fileName.uppercase()
        val patterns = listOf(
            "IQ1_S", "IQ2_XXS", "IQ2_XS", "IQ2_S", "IQ3_XXS", "IQ3_XS", "IQ3_S", "IQ4_XS", "IQ4_NL",
            "Q2_K", "Q3_K_S", "Q3_K_M", "Q3_K_L",
            "Q4_0", "Q4_1", "Q4_K_S", "Q4_K_M", "Q4_K",
            "Q5_0", "Q5_1", "Q5_K_S", "Q5_K_M",
            "Q6_K", "Q8_0", "F16", "BF16", "F32"
        )
        return patterns.firstOrNull { upper.contains(it) } ?: "unknown"
    }

    fun detectArchitectureFromName(fileName: String): String {
        val lower = fileName.lowercase()
        return when {
            lower.contains("gemma-4") || lower.contains("gemma4") || lower.contains("gemma_4") -> "gemma4"
            lower.contains("gemma") -> "gemma"
            lower.contains("qwen") -> "qwen2"
            lower.contains("llama") -> "llama"
            lower.contains("deepseek") -> "deepseek"
            lower.contains("phi") -> "phi3"
            lower.contains("mistral") -> "mistral"
            else -> "unknown"
        }
    }

    private fun readIntLE(dis: DataInputStream): Int {
        val buf = ByteArray(4)
        dis.readFully(buf)
        return ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN).int
    }

    private fun readLongLE(dis: DataInputStream): Long {
        val buf = ByteArray(8)
        dis.readFully(buf)
        return ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN).long
    }

    private fun readStringLE(dis: DataInputStream): String? {
        val len = readLongLE(dis)
        if (len < 0 || len > MAX_STRING_BYTES) return null
        val bytes = ByteArray(len.toInt())
        dis.readFully(bytes)
        return String(bytes, Charsets.UTF_8)
    }

    private fun skipFully(dis: DataInputStream, bytes: Long) {
        var remaining = bytes
        while (remaining > 0) {
            val skipped = dis.skip(remaining)
            if (skipped <= 0) {
                if (dis.read() == -1) break
                remaining -= 1
            } else remaining -= skipped
        }
    }

    private fun skipValue(dis: DataInputStream, type: Int) {
        when (type) {
            ValueType.UINT8, ValueType.INT8, ValueType.BOOL -> skipFully(dis, 1)
            ValueType.UINT16, ValueType.INT16 -> skipFully(dis, 2)
            ValueType.UINT32, ValueType.INT32, ValueType.FLOAT32 -> skipFully(dis, 4)
            ValueType.UINT64, ValueType.INT64, ValueType.FLOAT64 -> skipFully(dis, 8)
            ValueType.STRING -> {
                val len = readLongLE(dis)
                if (len in 0..50_000_000L) skipFully(dis, len)
            }
            ValueType.ARRAY -> {
                val elemType = readIntLE(dis)
                val count = readLongLE(dis).coerceAtMost(500_000L)
                when (elemType) {
                    ValueType.UINT8, ValueType.INT8, ValueType.BOOL -> skipFully(dis, count)
                    ValueType.UINT16, ValueType.INT16 -> skipFully(dis, count * 2)
                    ValueType.UINT32, ValueType.INT32, ValueType.FLOAT32 -> skipFully(dis, count * 4)
                    ValueType.UINT64, ValueType.INT64, ValueType.FLOAT64 -> skipFully(dis, count * 8)
                    else -> for (i in 0 until count) skipValue(dis, elemType)
                }
            }
        }
    }
}
