package com.example

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import com.example.data.local.CoreLoopDatabase
import com.example.data.local.SettingsStore
import com.example.data.repository.CoreLoopRepository
import com.example.data.workspace.SafWorkspaceManager
import com.example.engine.tool.ToolExecutor
import com.example.tools.WebFetchService
import com.example.tools.WebSearchService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class AppContainer(app: Application) {
    val database: CoreLoopDatabase = CoreLoopDatabase.getInstance(app)
    val settingsStore: SettingsStore = SettingsStore(app)
    val repository: CoreLoopRepository = CoreLoopRepository(database, settingsStore)
    val workspaceManager: SafWorkspaceManager = SafWorkspaceManager(app)
    val webSearchService: WebSearchService = WebSearchService()
    val webFetchService: WebFetchService = WebFetchService()
    val toolExecutor: ToolExecutor = ToolExecutor(
        repository = repository,
        workspaceManager = workspaceManager,
        webSearchService = webSearchService,
        webFetchService = webFetchService
    )
}

class CoreLoopApp : Application() {
    lateinit var container: AppContainer
        private set

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        createNotificationChannels()
        appScope.launch {
            container.repository.seedDefaultsIfNeeded()
        }
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_LOOP_ID,
                getString(R.string.notification_channel_loop),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notification_channel_loop_desc)
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm?.createNotificationChannel(channel)
        }
    }

    companion object {
        const val CHANNEL_LOOP_ID = "coreloop_patrol_channel"
    }
}
