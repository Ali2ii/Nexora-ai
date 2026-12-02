package com.example.nexora

import android.app.Application
import android.content.Context
import com.example.nexora.data.db.NexoraDatabase
import com.example.nexora.data.repo.NexoraRepository
import com.example.nexora.data.repo.SettingsStore
import com.example.nexora.documents.LocalRagEngine
import com.example.nexora.hardware.HardwareDiagnosticsProvider
import com.example.nexora.inference.BackendRegistry
import com.example.nexora.models.ModelDownloadManager
import com.example.nexora.models.ModelFileManager
import com.example.nexora.security.ApiKeyManager
import com.example.nexora.server.LocalHttpServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class NexoraAppContainer(context: Context) {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val database: NexoraDatabase = NexoraDatabase.build(context)
    val repository: NexoraRepository = NexoraRepository(database)
    val settingsStore: SettingsStore = SettingsStore(context)
    val hardwareProvider: HardwareDiagnosticsProvider = HardwareDiagnosticsProvider(context)
    val backendRegistry: BackendRegistry = BackendRegistry()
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
        container = NexoraAppContainer(this)
    }
}
