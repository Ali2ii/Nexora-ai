package com.nexora.ai

import android.app.Application
import android.content.Context
import com.nexora.ai.data.db.NexoraDatabase
import com.nexora.ai.data.repo.NexoraRepository
import com.nexora.ai.data.repo.SettingsStore
import com.nexora.ai.documents.LocalRagEngine
import com.nexora.ai.hardware.HardwareDiagnosticsProvider
import com.nexora.ai.inference.BackendRegistry
import com.nexora.ai.models.ModelDownloadManager
import com.nexora.ai.models.ModelFileManager
import com.nexora.ai.security.ApiKeyManager
import com.nexora.ai.server.LocalHttpServer
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class NexoraAppContainer(context: Context) {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val database: NexoraDatabase = NexoraDatabase.build(context)
    val repository: NexoraRepository = NexoraRepository(database)
    val settingsStore: SettingsStore = SettingsStore(context)
    val hardwareProvider: HardwareDiagnosticsProvider = HardwareDiagnosticsProvider(context)
    val backendRegistry: BackendRegistry = BackendRegistry(
        onRuntimeLog = { level, category, message ->
            appScope.launch {
                repository.log(level, category, message)
            }
        }
    )
    val modelFileManager: ModelFileManager = ModelFileManager(context, repository)
    val modelDownloadManager: ModelDownloadManager = ModelDownloadManager(repository, modelFileManager, appScope)
    val apiKeyManager: ApiKeyManager = ApiKeyManager(repository)
    val ragEngine: LocalRagEngine = LocalRagEngine(context, repository)
    val localServer: LocalHttpServer = LocalHttpServer(
        context = context,
        repository = repository,
        backendRegistry = backendRegistry,
        hardwareProvider = hardwareProvider,
        apiKeyManager = apiKeyManager,
        ragEngine = ragEngine
    )
}

class NexoraApplication : Application() {
    lateinit var container: NexoraAppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        runCatching { PDFBoxResourceLoader.init(applicationContext) }
        container = NexoraAppContainer(this)
    }
}
