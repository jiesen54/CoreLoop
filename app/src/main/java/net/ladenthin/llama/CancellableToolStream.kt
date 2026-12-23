package net.ladenthin.llama

import net.ladenthin.llama.json.ChatStreamChunkParser
import net.ladenthin.llama.parameters.ChatRequest
import net.ladenthin.llama.parameters.InferenceParameters
import net.ladenthin.llama.value.ToolCall
import org.json.JSONArray
import org.json.JSONObject

/**
 * Same-package bridge around LlamaModel's native streaming task API so multi-round
 * tool-calling conversations support true real-time token streaming AND immediate
 * native task cancellation via LlamaModel.cancelCompletion(taskId).
 */
object CancellableToolStream {

    data class StreamRoundResult(
        val content: String,
        val reasoning: String,
        val toolCalls: List<ToolCall>,
        val promptMs: Long,
        val predictedMs: Long,
        val promptN: Int,
        val predictedN: Int,
        val predictedPerSecond: Float,
        val cancelled: Boolean
    )

    data class ParsedEvent(
        val contentDelta: String = "",
        val reasoningDelta: String = "",
        val toolCallDeltas: List<ToolCallDelta> = emptyList(),
        val promptMs: Long? = null,
        val predictedMs: Long? = null,
        val promptN: Int? = null,
        val predictedN: Int? = null,
        val predictedPerSecond: Float? = null
    )

    data class ToolCallDelta(
        val index: Int,
        val id: String,
        val name: String,
        val argumentsChunk: String
    )

    internal class ToolCallAcc(
        var id: String = "",
        var name: String = "",
        val args: StringBuilder = StringBuilder()
    )

    internal fun mergeToolCallDelta(tcMap: MutableMap<Int, ToolCallAcc>, tcd: ToolCallDelta) {
        val acc = tcMap.getOrPut(tcd.index) { ToolCallAcc() }
        if (tcd.id.isNotEmpty() && acc.id.isEmpty()) acc.id = tcd.id
        if (tcd.name.isNotEmpty()) {
            val cleanName = tcd.name.trim()
            // Some llama.cpp builds resend the full tool name instead of a delta chunk.
            when {
                acc.name.isEmpty() -> acc.name = cleanName
                acc.name == cleanName || acc.name.endsWith(cleanName) -> Unit
                cleanName.startsWith(acc.name) -> acc.name = cleanName
                else -> acc.name += cleanName
            }
        }
        if (tcd.argumentsChunk.isNotEmpty()) {
            val curArgs = acc.args.toString()
            if (curArgs != tcd.argumentsChunk) {
                // Handle providers that resend the complete JSON arguments object on the final event.
                if (tcd.argumentsChunk.trimStart().startsWith("{") && curArgs.isNotEmpty() &&
                    tcd.argumentsChunk.startsWith(curArgs)
                ) {
                    acc.args.setLength(0)
                    acc.args.append(tcd.argumentsChunk)
                } else {
                    acc.args.append(tcd.argumentsChunk)
                }
            }
        }
    }

    internal fun finalizeToolCalls(tcMap: Map<Int, ToolCallAcc>): List<ToolCall> =
        tcMap.entries.sortedBy { it.key }.mapNotNull { (idx, acc) ->
            val name = acc.name.trim()
            if (name.isBlank()) null
            else ToolCall(
                acc.id.ifBlank { "call_$idx" },
                name,
                acc.args.toString().trim().ifBlank { "{}" }
            )
        }

    fun cancelTask(model: LlamaModel, taskId: Int) {
        if (taskId < 0) return
        runCatching { model.cancelCompletion(taskId) }
    }

    fun patchInferenceJson(rawJson: String, unlimitedTokens: Boolean, minP: Float?): String {
        val obj = runCatching { JSONObject(rawJson) }.getOrNull() ?: return rawJson
        if (unlimitedTokens) {
            obj.put("n_predict", -1)
            obj.remove("max_tokens")
        }
        if (minP != null && minP in 0f..1f) {
            obj.put("min_p", minP.toDouble())
        }
        return obj.toString()
    }

    fun streamRound(
        model: LlamaModel,
        request: ChatRequest,
        isCancelled: () -> Boolean,
        onTaskStarted: (Int) -> Unit,
        onTaskFinished: () -> Unit,
        onTextDelta: (String) -> Unit,
        onReasoningDelta: (String) -> Unit,
        unlimitedTokens: Boolean = false,
        minP: Float? = null
    ): StreamRoundResult {
        var inf = InferenceParameters.empty()
            .withMessagesJson(request.buildMessagesJson())
            .withStream(true)
        request.buildToolsJson().ifPresent { toolsJson ->
            inf = inf.withToolsJson(toolsJson)
        }
        request.toolChoice.ifPresent { tc ->
            inf = inf.withToolChoice(tc)
        }
        request.parallelToolCalls.ifPresent { ptc ->
            inf = inf.withParallelToolCalls(ptc)
        }
        inf = request.applyCustomizer(inf).withStream(true)

        val finalJson = patchInferenceJson(inf.toJson(), unlimitedTokens = unlimitedTokens, minP = minP)
        val taskId = model.requestChatCompletionStream(finalJson)
        onTaskStarted(taskId)

        val contentBuf = StringBuilder()
        val reasoningBuf = StringBuilder()
        val tcMap = sortedMapOf<Int, ToolCallAcc>()
        var promptMs = 0L
        var predictedMs = 0L
        var promptN = 0
        var predictedN = 0
        var predictedTps = 0f
        var done = false
        val parser = ChatStreamChunkParser()

        try {
            while (!done && !isCancelled()) {
                val raw = model.receiveChatCompletionChunk(taskId)
                if (isCancelled()) break
                done = parser.feed(raw) { eventJson ->
                    val ev = parseSseEvent(eventJson)
                    if (ev.reasoningDelta.isNotEmpty()) {
                        reasoningBuf.append(ev.reasoningDelta)
                        onReasoningDelta(ev.reasoningDelta)
                    }
                    if (ev.contentDelta.isNotEmpty()) {
                        contentBuf.append(ev.contentDelta)
                        onTextDelta(ev.contentDelta)
                    }
                    for (tcd in ev.toolCallDeltas) {
                        mergeToolCallDelta(tcMap, tcd)
                    }
                    ev.promptMs?.let { promptMs = it }
                    ev.predictedMs?.let { predictedMs = it }
                    ev.promptN?.let { promptN = it }
                    ev.predictedN?.let { predictedN = it }
                    ev.predictedPerSecond?.let { predictedTps = it }
                }
            }
        } finally {
            if (!done) {
                runCatching { model.cancelCompletion(taskId) }
            }
            onTaskFinished()
        }

        val toolCalls = finalizeToolCalls(tcMap)
        return StreamRoundResult(
            content = contentBuf.toString(),
            reasoning = reasoningBuf.toString(),
            toolCalls = toolCalls,
            promptMs = promptMs,
            predictedMs = predictedMs,
            promptN = promptN,
            predictedN = predictedN,
            predictedPerSecond = predictedTps,
            cancelled = isCancelled()
        )
    }

    /**
     * Pure parser for OpenAI-compatible SSE chunk JSON events produced by ChatStreamChunkParser.
     */
    fun parseSseEvent(eventJson: String): ParsedEvent {
        val obj = runCatching { JSONObject(eventJson) }.getOrNull() ?: return ParsedEvent()
        val choices = obj.optJSONArray("choices")
        var content = ""
        var reasoning = ""
        val deltas = mutableListOf<ToolCallDelta>()

        if (choices != null && choices.length() > 0) {
            val c0 = choices.optJSONObject(0)
            val delta = c0?.optJSONObject("delta") ?: c0?.optJSONObject("message")
            if (delta != null) {
                if (!delta.isNull("content")) {
                    content = delta.optString("content", "")
                }
                if (!delta.isNull("reasoning_content")) {
                    reasoning = delta.optString("reasoning_content", "")
                }
                val tcs: JSONArray? = delta.optJSONArray("tool_calls")
                if (tcs != null) {
                    for (i in 0 until tcs.length()) {
                        val tc = tcs.optJSONObject(i) ?: continue
                        val idx = tc.optInt("index", i)
                        val id = if (tc.isNull("id")) "" else tc.optString("id", "")
                        val fn = tc.optJSONObject("function")
                        val name = if (fn != null && !fn.isNull("name")) fn.optString("name", "") else ""
                        val args = if (fn != null && !fn.isNull("arguments")) fn.optString("arguments", "") else ""
                        deltas.add(ToolCallDelta(idx, id, name, args))
                    }
                }
            }
        }

        val timings = obj.optJSONObject("timings")
        return ParsedEvent(
            contentDelta = content,
            reasoningDelta = reasoning,
            toolCallDeltas = deltas,
            promptMs = timings?.takeIf { it.has("prompt_ms") }?.optDouble("prompt_ms")?.toLong(),
            predictedMs = timings?.takeIf { it.has("predicted_ms") }?.optDouble("predicted_ms")?.toLong(),
            promptN = timings?.takeIf { it.has("prompt_n") }?.optInt("prompt_n"),
            predictedN = timings?.takeIf { it.has("predicted_n") }?.optInt("predicted_n"),
            predictedPerSecond = timings?.takeIf { it.has("predicted_per_second") }?.optDouble("predicted_per_second")?.toFloat()
        )
    }
}
