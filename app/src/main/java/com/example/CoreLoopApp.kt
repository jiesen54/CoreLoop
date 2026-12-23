package com.example

import android.app.Application
import android.content.ComponentCallbacks2
import android.util.Log
import com.example.data.attachments.AttachmentProcessor
import com.example.data.cloud.CloudChatClient
import com.example.data.hf.HuggingFaceClient
import com.example.data.local.EngineDiagnostics
import com.example.data.local.PocketDatabase
import com.example.data.local.PocketSettingsStore
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import com.example.data.workspace.SafWorkspaceManager
import com.example.engine.LlamaResidentManager
import com.example.tools.CoreBuiltInToolsService
import com.example.tools.TaskPlanCache
import com.example.tools.TaskPlanToolsService
import com.example.tools.WebToolsService
import com.example.tools.WorkspaceToolsService

class AppContainer(app: Application) {
    val database: PocketDatabase = PocketDatabase.getInstance(app)
    val settingsStore: PocketSettingsStore = PocketSettingsStore(app)
    val diagnostics: EngineDiagnostics = EngineDiagnostics(app)
    val llamaManager: LlamaResidentManager = LlamaResidentManager(app, diagnostics)
    private val sharedHttpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()
    val hfClient: HuggingFaceClient = HuggingFaceClient(
        sharedHttpClient.newBuilder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    )
    val cloudChatClient: CloudChatClient = CloudChatClient(
        sharedHttpClient.newBuilder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS)
            .build()
    )
    val workspaceManager: SafWorkspaceManager = SafWorkspaceManager(
        context = app,
        workspaceDao = database.workspaceDao(),
        settingsStore = settingsStore,
        diagnostics = diagnostics
    )
    val coreToolsService: CoreBuiltInToolsService = CoreBuiltInToolsService()
    val webToolsService: WebToolsService = WebToolsService(
        sharedHttpClient.newBuilder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    )
    val workspaceToolsService: WorkspaceToolsService = WorkspaceToolsService(workspaceManager)
    val taskPlanCache: TaskPlanCache = TaskPlanCache()
    val taskPlanToolsService: TaskPlanToolsService = TaskPlanToolsService(taskPlanCache)
    val attachmentProcessor: AttachmentProcessor = AttachmentProcessor(app)
}

class CoreLoopApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching {
                val trace = Log.getStackTraceString(throwable).take(1500)
                container.diagnostics.recordFatalCrash(
                    "线程 ${thread.name} 未捕获异常：${throwable::class.java.simpleName}: ${throwable.message}\n$trace"
                )
            }
            previous?.uncaughtException(thread, throwable)
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
            level == ComponentCallbacks2.TRIM_MEMORY_COMPLETE
        ) {
            runCatching {
                container.diagnostics.log("RAM_TRIM", "系统内存紧张 (level=$level)")
            }
        }
    }
}
