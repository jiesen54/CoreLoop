package com.example.loop

import android.app.Notification
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import com.example.CoreLoopApp
import com.example.R
import com.example.data.local.ActiveModelType
import com.example.data.local.LoopRunEntity
import com.example.engine.CloudOpenAiEngine
import com.example.engine.EngineMessage
import com.example.engine.GenerationConfig
import com.example.engine.LocalLlamaEngine
import com.example.engine.tool.ToolCallAdapter

class AutonomousLoopWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? CoreLoopApp ?: return Result.failure()
        val container = app.container
        val repo = container.repository
        val settings = repo.settingsStore.mutableSnapshot()

        val runEntity = LoopRunEntity(
            triggerType = if (settings.enableBackgroundPatrol) "SCHEDULED" else "MANUAL",
            goal = settings.loopGoalPrompt,
            status = "RUNNING"
        )
        repo.upsertLoopRun(runEntity)

        runCatching { setForeground(createForegroundInfo(runEntity.goal.take(40))) }

        val localModel = if (settings.activeModelType == ActiveModelType.LOCAL && settings.activeModelId.isNotBlank()) {
            repo.getLocalModel(settings.activeModelId)
        } else null
        val cloudProvider = if (settings.activeModelType == ActiveModelType.CLOUD && settings.activeModelId.isNotBlank()) {
            repo.getCloudProvider(settings.activeModelId)
        } else null

        val dialect = ToolCallAdapter.resolveDialect(settings.toolDialectMode, localModel)
        val workspaceReady = settings.workspaceTreeUri.isNotBlank()

        val engine = when {
            cloudProvider != null -> CloudOpenAiEngine(cloudProvider)
            localModel != null -> LocalLlamaEngine(applicationContext, localModel) { msgs, tools ->
                ToolCallAdapter.formatLocalPrompt(msgs, tools, dialect, workspaceReady)
            }
            else -> null
        }

        if (engine == null) {
            repo.upsertLoopRun(
                runEntity.copy(
                    status = "FAILED",
                    summary = "未选择可用的本地 GGUF 模型或云端 API 模型。",
                    finishedAt = System.currentTimeMillis()
                )
            )
            return Result.success()
        }

        val fallbackCloud = if (settings.hybridCloudFallback && settings.fallbackCloudProviderId.isNotBlank()) {
            repo.getCloudProvider(settings.fallbackCloudProviderId)?.let { CloudOpenAiEngine(it) }
        } else null

        val runner = AgentLoopRunner(container.toolExecutor)
        val result = runner.run(
            primaryEngine = engine,
            fallbackCloudEngine = fallbackCloud,
            conversation = listOf(
                EngineMessage(
                    role = "system",
                    content = "你是 CoreLoop 后台自主巡检引擎。请按预算精简执行工具调用，完成后给出清晰简短的策略迭代汇报。"
                ),
                EngineMessage(role = "user", content = settings.loopGoalPrompt)
            ),
            settings = settings,
            generationConfig = GenerationConfig(
                temperature = settings.temperature,
                topP = settings.topP,
                topK = settings.topK,
                minP = settings.minP,
                repeatPenalty = settings.repeatPenalty,
                contextSize = settings.contextSize,
                maxTokens = settings.maxTokens,
                threads = settings.cpuThreads,
                gpuLayers = settings.gpuLayers,
                batchSize = settings.batchSize,
                useMmap = settings.useMmap
            ),
            dialect = dialect,
            toolsAllowed = settings.toolsEnabled,
            reactLoopAllowed = true,
            loopRunId = runEntity.id,
            onProgress = {}
        )

        repo.upsertLoopRun(
            runEntity.copy(
                status = if (result.isError) "FAILED" else "COMPLETED",
                stepsExecuted = result.trace.size,
                webCallsExecuted = result.webCallsExecuted,
                filesModified = result.filesModified,
                summary = result.finalText.take(600),
                finishedAt = System.currentTimeMillis()
            )
        )
        return Result.success()
    }

    private fun createForegroundInfo(subtitle: String): ForegroundInfo {
        val notification: Notification = NotificationCompat.Builder(
            applicationContext,
            CoreLoopApp.CHANNEL_LOOP_ID
        )
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(applicationContext.getString(R.string.notification_loop_running))
            .setContentText(subtitle)
            .setOngoing(true)
            .setSilent(true)
            .build()

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(
                1001,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            ForegroundInfo(1001, notification)
        }
    }
}
