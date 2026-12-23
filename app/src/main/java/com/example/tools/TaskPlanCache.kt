package com.example.tools

import net.ladenthin.llama.callback.ToolHandler
import net.ladenthin.llama.value.ToolDefinition
import org.json.JSONArray
import org.json.JSONObject

enum class PlanStepStatus(val key: String, val badge: String) {
    PENDING("pending", "待执行"),
    IN_PROGRESS("in_progress", "执行中"),
    DONE("done", "已完成"),
    FAILED("failed", "失败"),
    SKIPPED("skipped", "跳过");

    val isTerminal: Boolean get() = this == DONE || this == SKIPPED || this == FAILED

    companion object {
        fun fromKey(raw: String): PlanStepStatus =
            entries.firstOrNull { it.key.equals(raw.trim(), ignoreCase = true) } ?: PENDING
    }
}

data class PlanStep(
    val index: Int, // 1-based for natural model & UI indexing
    val title: String,
    val status: PlanStepStatus = PlanStepStatus.PENDING,
    val note: String = ""
)

data class SessionPlan(
    val sessionId: String,
    val steps: List<PlanStep>,
    val updatedAt: Long = System.currentTimeMillis()
) {
    val completedCount: Int get() = steps.count { it.status == PlanStepStatus.DONE }
    val remainingSteps: List<PlanStep> get() = steps.filterNot { it.status.isTerminal }
    val hasRemaining: Boolean get() = remainingSteps.isNotEmpty()
    val fingerprint: String get() = steps.joinToString("|") { "${it.index}:${it.status.key}:${it.note.take(24)}" }

    fun toJson(): JSONObject = JSONObject()
        .put("total", steps.size)
        .put("completed", completedCount)
        .put("remaining", remainingSteps.size)
        .put(
            "steps",
            JSONArray().apply {
                steps.forEach { s ->
                    put(
                        JSONObject()
                            .put("index", s.index)
                            .put("title", s.title)
                            .put("status", s.status.key)
                            .apply { if (s.note.isNotBlank()) put("note", s.note) }
                    )
                }
            }
        )

    fun compactStatusLine(): String {
        if (steps.isEmpty()) return ""
        val active = steps.firstOrNull { it.status == PlanStepStatus.IN_PROGRESS }
            ?: steps.firstOrNull { it.status == PlanStepStatus.PENDING }
        return if (active != null) {
            "计划 $completedCount/${steps.size} · 下一步：${active.title.take(28)}"
        } else {
            "计划 $completedCount/${steps.size} 全部完成"
        }
    }

    fun remainingPromptText(): String = buildString {
        appendLine("【任务计划未完成】清单里仍有未实际执行的步骤：")
        steps.forEach { s ->
            val mark = when (s.status) {
                PlanStepStatus.DONE -> "[✓]"
                PlanStepStatus.IN_PROGRESS -> "[进行中]"
                PlanStepStatus.PENDING -> "[待执行]"
                PlanStepStatus.FAILED -> "[失败]"
                PlanStepStatus.SKIPPED -> "[跳过]"
            }
            appendLine("${s.index}. $mark ${s.title}")
        }
        append("请立刻继续调用对应工具执行下一步，实际成功后再调用 plan_update 标 done；全部完成后再输出最终答复。")
    }
}

/**
 * Fast, session-scoped in-memory cache holding the model's multi-step execution checklist.
 * Zero disk/SAF overhead so local CPU tool rounds stay snappy.
 */
class TaskPlanCache {
    private val plans = mutableMapOf<String, SessionPlan>()

    @Synchronized
    fun setPlan(sessionId: String, titles: List<String>): SessionPlan {
        val cleaned = titles.map { it.trim() }.filter { it.isNotBlank() }.take(16)
        val steps = cleaned.mapIndexed { idx, title ->
            PlanStep(index = idx + 1, title = title, status = PlanStepStatus.PENDING)
        }
        return SessionPlan(sessionId, steps, System.currentTimeMillis()).also {
            plans[sessionId] = it
        }
    }

    @Synchronized
    fun updateStep(
        sessionId: String,
        index: Int,
        status: PlanStepStatus,
        note: String = ""
    ): SessionPlan? {
        val current = plans[sessionId] ?: return null
        if (current.steps.none { it.index == index }) return null
        val updatedSteps = current.steps.map { s ->
            if (s.index == index) s.copy(status = status, note = note.trim().take(120)) else s
        }
        return current.copy(steps = updatedSteps, updatedAt = System.currentTimeMillis()).also {
            plans[sessionId] = it
        }
    }

    @Synchronized
    fun getPlan(sessionId: String): SessionPlan? = plans[sessionId]

    @Synchronized
    fun clear(sessionId: String) {
        plans.remove(sessionId)
    }
}

/**
 * Ultra-lean tool definitions allowing local models to track multi-step tasks reliably.
 */
class TaskPlanToolsService(private val cache: TaskPlanCache) {
    fun buildToolDefinitions(): List<ToolDefinition> = listOf(
        ToolDefinition(
            TOOL_PLAN_SET,
            "为多步骤任务建立内部执行清单（如先搜索再汇总并保存文件），确保每步实际调用工具完成。",
            """{"type":"object","properties":{"steps":{"type":"array","items":{"type":"string"},"description":"按顺序排列的简短步骤列表"}},"required":["steps"]}"""
        ),
        ToolDefinition(
            TOOL_PLAN_UPDATE,
            "更新任务清单中某一步的实际状态（pending/in_progress/done/failed/skipped）。",
            """{"type":"object","properties":{"index":{"type":"integer","description":"步骤序号，从1开始"},"status":{"type":"string","description":"pending|in_progress|done|failed|skipped"},"note":{"type":"string","description":"可选简短结果"}},"required":["index","status"]}"""
        )
    )

    fun buildHandlers(
        sessionId: String,
        onActivity: (ToolActivityEvent) -> Unit,
        onPlanChanged: (SessionPlan) -> Unit = {}
    ): Map<String, ToolHandler> = mapOf(
        TOOL_PLAN_SET to ToolHandler { args ->
            val obj = runCatching { JSONObject(args.trim().ifBlank { "{}" }) }.getOrElse {
                onActivity(ToolActivityEvent(TOOL_PLAN_SET, "✗ 计划参数 JSON 错误"))
                return@ToolHandler JSONObject().put("error", "参数 JSON 解析失败").toString()
            }
            val arr = obj.optJSONArray("steps")
            val titles = buildList {
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val t = arr.optString(i).trim()
                        if (t.isNotBlank()) add(t)
                    }
                }
            }
            if (titles.isEmpty()) {
                onActivity(ToolActivityEvent(TOOL_PLAN_SET, "✗ 计划步骤为空"))
                return@ToolHandler JSONObject().put("error", "steps 不能为空").toString()
            }
            val plan = cache.setPlan(sessionId, titles)
            onPlanChanged(plan)
            onActivity(ToolActivityEvent(TOOL_PLAN_SET, "✓ 建立任务计划（${plan.steps.size} 步）"))
            plan.toJson().put("status", "ok").toString()
        },
        TOOL_PLAN_UPDATE to ToolHandler { args ->
            val obj = runCatching { JSONObject(args.trim().ifBlank { "{}" }) }.getOrElse {
                onActivity(ToolActivityEvent(TOOL_PLAN_UPDATE, "✗ 计划更新 JSON 错误"))
                return@ToolHandler JSONObject().put("error", "参数 JSON 解析失败").toString()
            }
            val idx = obj.optInt("index", -1)
            val status = PlanStepStatus.fromKey(obj.optString("status"))
            val note = obj.optString("note")
            val plan = cache.updateStep(sessionId, idx, status, note)
            if (plan == null) {
                onActivity(ToolActivityEvent(TOOL_PLAN_UPDATE, "✗ 未找到步骤 #$idx"))
                return@ToolHandler JSONObject().put("error", "未找到步骤序号 $idx，请先调用 plan_set").toString()
            }
            onPlanChanged(plan)
            onActivity(ToolActivityEvent(TOOL_PLAN_UPDATE, "✓ 计划 #$idx → ${status.badge}"))
            plan.toJson().put("status", "ok").toString()
        }
    )

    companion object {
        const val TOOL_PLAN_SET = "plan_set"
        const val TOOL_PLAN_UPDATE = "plan_update"
    }
}
