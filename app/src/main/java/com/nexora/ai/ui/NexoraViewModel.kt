package com.nexora.ai.ui

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.nexora.ai.NexoraAppContainer
import com.nexora.ai.data.db.ApiKeyEntity
import com.nexora.ai.data.db.BenchmarkSessionEntity
import com.nexora.ai.data.db.ConversationEntity
import com.nexora.ai.data.db.DocumentEntity
import com.nexora.ai.data.db.KnowledgeCollectionEntity
import com.nexora.ai.data.db.MessageEntity
import com.nexora.ai.data.db.ModelDownloadEntity
import com.nexora.ai.data.db.ModelEntity
import com.nexora.ai.data.db.RuntimeLogEntity
import com.nexora.ai.data.db.ServerSettingsEntity
import com.nexora.ai.data.repo.WorkstationPreferences
import com.nexora.ai.documents.ActiveEmbeddingModelInfo
import com.nexora.ai.documents.RagHit
import com.nexora.ai.hardware.HardwareSnapshot
import com.nexora.ai.hardware.TelemetrySample
import com.nexora.ai.inference.GenerationEvent
import com.nexora.ai.inference.GenerationRequest
import com.nexora.ai.inference.InferenceMetrics
import com.nexora.ai.inference.ModelLoadConfig
import com.nexora.ai.inference.RuntimeInfo
import com.nexora.ai.models.CatalogModelEntry
import com.nexora.ai.models.ModelCatalog
import com.nexora.ai.server.LocalAiServerService
import com.nexora.ai.server.LocalServerState
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class ChatRuntimeConfig(
    val temperature: Float = 0.7f,
    val topP: Float = 0.9f,
    val contextSize: Int = 2048,
    val maxTokens: Int = 512,
    val cpuThreads: Int = 4,
    val thinkingEnabled: Boolean = false
)

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class NexoraViewModel(
    private val appContext: Context,
    private val container: NexoraAppContainer
) : ViewModel() {

    private val repo = container.repository
    private val settingsStore = container.settingsStore
    private val hardwareProvider = container.hardwareProvider
    private val backendRegistry = container.backendRegistry
    private val modelFileManager = container.modelFileManager
    private val downloadManager = container.modelDownloadManager
    private val apiKeyManager = container.apiKeyManager
    private val ragEngine = container.ragEngine
    private val localServer = container.localServer

    val preferences: StateFlow<WorkstationPreferences> = settingsStore.preferences
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), WorkstationPreferences())

    val models: StateFlow<List<ModelEntity>> = repo.models
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val downloads: StateFlow<List<ModelDownloadEntity>> = repo.downloads
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val catalogEntries: List<CatalogModelEntry> = ModelCatalog.entries

    val conversations: StateFlow<List<ConversationEntity>> = repo.conversations
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val collections: StateFlow<List<KnowledgeCollectionEntity>> = repo.collections
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val documents: StateFlow<List<DocumentEntity>> = repo.documents
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val serverState: StateFlow<LocalServerState> = localServer.state
    val serverSettings: StateFlow<ServerSettingsEntity> = repo.serverSettings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), ServerSettingsEntity())

    val apiKeys: StateFlow<List<ApiKeyEntity>> = repo.apiKeys
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val benchmarks: StateFlow<List<BenchmarkSessionEntity>> = repo.benchmarks
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val recentLogs: StateFlow<List<RuntimeLogEntity>> = repo.recentLogs
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _hardwareSnapshot = MutableStateFlow<HardwareSnapshot?>(null)
    val hardwareSnapshot: StateFlow<HardwareSnapshot?> = _hardwareSnapshot.asStateFlow()

    private val _telemetryHistory = MutableStateFlow<List<TelemetrySample>>(emptyList())
    val telemetryHistory: StateFlow<List<TelemetrySample>> = _telemetryHistory.asStateFlow()

    private val _runtimeInfo = MutableStateFlow(backendRegistry.activeEngine.getRuntimeInfo())
    val runtimeInfo: StateFlow<RuntimeInfo> = _runtimeInfo.asStateFlow()

    private val _allBackends = MutableStateFlow(backendRegistry.allRuntimeInfos())
    val allBackends: StateFlow<List<RuntimeInfo>> = _allBackends.asStateFlow()

    private val _inferenceMetrics = MutableStateFlow(backendRegistry.activeEngine.getPerformanceMetrics())
    val inferenceMetrics: StateFlow<InferenceMetrics> = _inferenceMetrics.asStateFlow()

    val activeEmbeddingModel: StateFlow<ActiveEmbeddingModelInfo?> = ragEngine.activeEmbeddingModel

    val nativeLlamaLoaded: Boolean
        get() = backendRegistry.nativeLlamaLoaded

    val nativeVulkanAvailable: Boolean
        get() = backendRegistry.nativeVulkanAvailable

    private val _modelsStorageBytes = MutableStateFlow(0L)
    val modelsStorageBytes: StateFlow<Long> = _modelsStorageBytes.asStateFlow()

    private val _isModelLoading = MutableStateFlow(false)
    val isModelLoading: StateFlow<Boolean> = _isModelLoading.asStateFlow()

    private val _activeConversationId = MutableStateFlow<String?>(null)
    val activeConversationId: StateFlow<String?> = _activeConversationId.asStateFlow()

    val activeMessages: StateFlow<List<MessageEntity>> = _activeConversationId
        .flatMapLatest { id -> if (id == null) flowOf(emptyList()) else repo.observeMessages(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _chatConfig = MutableStateFlow(ChatRuntimeConfig())
    val chatConfig: StateFlow<ChatRuntimeConfig> = _chatConfig.asStateFlow()

    private val _isGenerating = MutableStateFlow(false)
    val isGenerating: StateFlow<Boolean> = _isGenerating.asStateFlow()

    private val _streamingDraft = MutableStateFlow("")
    val streamingDraft: StateFlow<String> = _streamingDraft.asStateFlow()

    private val _streamingThinking = MutableStateFlow("")
    val streamingThinking: StateFlow<String> = _streamingThinking.asStateFlow()

    private val _selectedCollectionId = MutableStateFlow("default_kb")
    val selectedCollectionId: StateFlow<String> = _selectedCollectionId.asStateFlow()

    private val _ragResults = MutableStateFlow<List<RagHit>>(emptyList())
    val ragResults: StateFlow<List<RagHit>> = _ragResults.asStateFlow()

    private val _ragSearchExecuted = MutableStateFlow(false)
    val ragSearchExecuted: StateFlow<Boolean> = _ragSearchExecuted.asStateFlow()

    private val _lastCreatedKeySecret = MutableStateFlow<String?>(null)
    val lastCreatedKeySecret: StateFlow<String?> = _lastCreatedKeySecret.asStateFlow()

    private val _isBenchmarkRunning = MutableStateFlow(false)
    val isBenchmarkRunning: StateFlow<Boolean> = _isBenchmarkRunning.asStateFlow()

    private val _isGpuDiagRunning = MutableStateFlow(false)
    val isGpuDiagRunning: StateFlow<Boolean> = _isGpuDiagRunning.asStateFlow()

    private val _statusMessage = MutableStateFlow<String?>(null)
    val statusMessage: StateFlow<String?> = _statusMessage.asStateFlow()

    private var generationJob: Job? = null

    init {
        viewModelScope.launch {
            repo.ensureDefaultCollection()
            repo.getServerSettingsOnce()
            refreshModelsStorage()
        }
        viewModelScope.launch {
            var initializedDefaults = false
            settingsStore.preferences.collect { prefs ->
                backendRegistry.selectBackendMode(prefs.preferredBackendMode)
                if (!initializedDefaults) {
                    initializedDefaults = true
                    _chatConfig.value = _chatConfig.value.copy(
                        temperature = prefs.defaultTemperature,
                        topP = prefs.defaultTopP,
                        contextSize = prefs.defaultContextSize,
                        maxTokens = prefs.defaultMaxTokens,
                        cpuThreads = prefs.defaultCpuThreads
                    )
                }
                _runtimeInfo.value = backendRegistry.activeEngine.getRuntimeInfo()
                _allBackends.value = backendRegistry.allRuntimeInfos()
            }
        }
        startHardwarePolling()
    }

    fun clearStatusMessage() {
        _statusMessage.value = null
    }

    private fun postStatus(message: String) {
        _statusMessage.value = message
    }

    private suspend fun sampleCurrentHardware(): HardwareSnapshot = hardwareProvider.sample(
        activeEngineId = backendRegistry.activeEngine.engineId,
        nativeLlamaLoaded = backendRegistry.nativeLlamaLoaded,
        nativeVulkanAvailable = backendRegistry.nativeVulkanAvailable,
        nativeVulkanActive = backendRegistry.nativeVulkanActive,
        offloadedGpuLayers = backendRegistry.actualOffloadedLayers,
        totalModelLayers = backendRegistry.actualTotalLayers,
        gpuInferenceVerified = backendRegistry.actualGpuInferenceVerified,
        nativeGpuDeviceName = backendRegistry.actualGpuDeviceName
    )

    private fun startHardwarePolling() {
        viewModelScope.launch {
            while (isActive) {
                val snap = sampleCurrentHardware()
                _hardwareSnapshot.value = snap
                _runtimeInfo.value = backendRegistry.activeEngine.getRuntimeInfo()
                _allBackends.value = backendRegistry.allRuntimeInfos()
                _inferenceMetrics.value = backendRegistry.activeEngine.getPerformanceMetrics()

                val sample = TelemetrySample(
                    timestampMs = snap.sampledAtMs,
                    ramUsedPercent = snap.ramUsedPercent,
                    processCpuPercent = snap.processCpuPercent,
                    batteryTempC = snap.batteryTempC,
                    tokensPerSec = _inferenceMetrics.value.tokensPerSec
                )
                _telemetryHistory.value = (_telemetryHistory.value + sample).takeLast(45)

                val interval = preferences.value.telemetryIntervalMs.toLong().coerceIn(1000L, 10000L)
                delay(interval)
            }
        }
    }

    fun refreshModelsStorage() {
        _modelsStorageBytes.value = modelFileManager.calculateModelsStorageBytes()
    }

    // --- Model Manager Actions ---
    fun importLocalModel(uri: Uri) {
        viewModelScope.launch {
            val availRam = _hardwareSnapshot.value?.availableRamBytes ?: 0L
            val result = modelFileManager.importLocalGguf(uri, availRam, backendRegistry.nativeLlamaLoaded)
            result.fold(
                onSuccess = { m ->
                    refreshModelsStorage()
                    postStatus("Imported ${m.name} (${m.compatibilityStatus})")
                },
                onFailure = { e -> postStatus("Import failed: ${e.message}") }
            )
        }
    }

    fun startOrResumeDownload(entry: CatalogModelEntry) {
        if (preferences.value.strictOfflineMode) {
            postStatus("Strict Offline Mode is enabled. Disable it in Settings to download from Hugging Face.")
            return
        }
        val availRam = _hardwareSnapshot.value?.availableRamBytes ?: 0L
        downloadManager.startOrResumeDownload(entry, availRam, backendRegistry.nativeLlamaLoaded)
        postStatus("Downloading ${entry.name}...")
    }

    fun pauseDownload(downloadId: String) {
        downloadManager.pauseDownload(downloadId)
        postStatus("Download paused")
    }

    fun cancelDownload(downloadId: String) {
        downloadManager.cancelDownload(downloadId)
        refreshModelsStorage()
        postStatus("Download cancelled")
    }

    fun verifyModelSha256(model: ModelEntity) {
        viewModelScope.launch {
            postStatus("Computing SHA-256 for ${model.name}...")
            val res = modelFileManager.verifySha256(model.id, File(model.filePath), null)
            res.fold(
                onSuccess = { (hash, _) -> postStatus("SHA-256: ${hash.take(16)}...") },
                onFailure = { e -> postStatus("SHA-256 check failed: ${e.message}") }
            )
        }
    }

    fun loadModel(
        model: ModelEntity,
        overrideBackendId: String? = null,
        overrideGpuLayers: Int? = null
    ) {
        viewModelScope.launch {
            _isModelLoading.value = true
            if (overrideBackendId != null) {
                backendRegistry.selectBackendMode(overrideBackendId)
            }
            val cfg = _chatConfig.value
            val prefs = preferences.value
            val effectiveGpuLayers = when {
                backendRegistry.activeEngine.engineId == "LLAMACPP_CPU" ||
                    backendRegistry.activeEngine.engineId == "CPU_KOTLIN" -> 0
                overrideGpuLayers != null -> overrideGpuLayers
                else -> prefs.gpuOffloadLayers
            }
            backendRegistry.clearLastVulkanFallback()
            val result = backendRegistry.activeEngine.loadModel(
                modelId = model.id,
                modelPath = model.filePath,
                config = ModelLoadConfig(
                    contextSize = cfg.contextSize,
                    cpuThreads = cfg.cpuThreads,
                    gpuLayers = effectiveGpuLayers,
                    useMmap = true
                )
            )
            _isModelLoading.value = false
            result.fold(
                onSuccess = { rt ->
                    repo.markModelLoaded(model.id)
                    val activeRt = backendRegistry.activeEngine.getRuntimeInfo().let {
                        if (it.loadedModelId != null) it else rt
                    }
                    _runtimeInfo.value = activeRt
                    _allBackends.value = backendRegistry.allRuntimeInfos()
                    _inferenceMetrics.value = backendRegistry.activeEngine.getPerformanceMetrics()
                    _hardwareSnapshot.value = sampleCurrentHardware()
                    val fallbackErr = backendRegistry.lastVulkanFallbackReason
                    if (fallbackErr != null) {
                        postStatus("Vulkan GPU error — automatically switched to Native CPU (details in Performance Logs)")
                    } else {
                        val offloadSuffix = if (activeRt.totalModelLayers > 0) {
                            " (${activeRt.offloadedGpuLayers}/${activeRt.totalModelLayers} GPU layers)"
                        } else ""
                        repo.log("INFO", "INFERENCE", "Loaded model '${model.name}' on ${activeRt.displayName}$offloadSuffix")
                        postStatus("Loaded ${model.name} on ${activeRt.displayName}$offloadSuffix")
                    }
                },
                onFailure = { e ->
                    repo.log("ERROR", "INFERENCE", "Failed to load '${model.name}': ${e.message}")
                    postStatus("Load failed: ${e.message}")
                }
            )
        }
    }

    fun assignRagEmbeddingModel(model: ModelEntity) {
        viewModelScope.launch {
            _isModelLoading.value = true
            val prefs = preferences.value
            val gpuLayers = if (backendRegistry.nativeVulkanAvailable && prefs.preferredBackendMode != "LLAMACPP_CPU") {
                prefs.gpuOffloadLayers
            } else 0
            val res = ragEngine.assignEmbeddingModel(
                modelId = model.id,
                modelName = model.name,
                modelPath = model.filePath,
                cpuThreads = _chatConfig.value.cpuThreads,
                gpuLayers = gpuLayers
            )
            _isModelLoading.value = false
            res.fold(
                onSuccess = { info ->
                    postStatus("Local RAG Embedder active: ${info.modelName} (${info.dimension}d, ${info.backendLabel})")
                },
                onFailure = { err ->
                    postStatus("RAG embedding load failed: ${err.message}")
                }
            )
        }
    }

    fun clearRagEmbeddingModel() {
        viewModelScope.launch {
            ragEngine.clearEmbeddingModel()
            postStatus("Local RAG reverted to built-in 384d offline embedder")
        }
    }

    fun unloadModel() {
        viewModelScope.launch {
            backendRegistry.activeEngine.unloadModel()
            _runtimeInfo.value = backendRegistry.activeEngine.getRuntimeInfo()
            _allBackends.value = backendRegistry.allRuntimeInfos()
            _hardwareSnapshot.value = sampleCurrentHardware()
            repo.log("INFO", "INFERENCE", "Unloaded active model")
            postStatus("Model unloaded")
        }
    }

    fun deleteModel(model: ModelEntity) {
        viewModelScope.launch {
            if (_runtimeInfo.value.loadedModelId == model.id) {
                backendRegistry.activeEngine.unloadModel()
                _runtimeInfo.value = backendRegistry.activeEngine.getRuntimeInfo()
            }
            if (ragEngine.activeEmbeddingModel.value?.modelId == model.id) {
                ragEngine.clearEmbeddingModel()
            }
            modelFileManager.deleteModelAndFile(model)
            refreshModelsStorage()
            postStatus("Deleted ${model.name}")
        }
    }

    fun selectBackend(engineId: String) {
        selectBackendMode(engineId)
    }

    fun selectBackendMode(mode: String) {
        viewModelScope.launch {
            backendRegistry.selectBackendMode(mode).fold(
                onSuccess = { engine ->
                    settingsStore.updateExecutionBackend(mode)
                    _runtimeInfo.value = engine.getRuntimeInfo()
                    _allBackends.value = backendRegistry.allRuntimeInfos()
                    _hardwareSnapshot.value = sampleCurrentHardware()
                    val label = if (mode.equals("AUTO", ignoreCase = true)) {
                        "Auto (${engine.displayName})"
                    } else {
                        engine.displayName
                    }
                    postStatus("Execution backend: $label (reload model to apply offload changes)")
                },
                onFailure = { e -> postStatus(e.message ?: "Backend unavailable") }
            )
        }
    }

    fun setGpuOffloadLayers(layers: Int) {
        viewModelScope.launch {
            settingsStore.updateGpuOffloadLayers(layers)
        }
    }

    /**
     * Reloads the currently loaded model with the selected backend mode, GPU offload layers
     * (e.g. 0 = Pure Native CPU, 20 = Hybrid, 32 = Full Vulkan GPU), and CPU thread count.
     */
    fun reloadActiveModelWithCurrentSettings(overrideGpuLayers: Int? = null) {
        val activeId = _runtimeInfo.value.loadedModelId
        val activeModel = models.value.firstOrNull { it.id == activeId }
        if (activeModel == null) {
            postStatus("Load a GGUF model first to apply GPU offload changes.")
            return
        }
        viewModelScope.launch {
            if (overrideGpuLayers != null) {
                settingsStore.updateGpuOffloadLayers(overrideGpuLayers)
            }
            val effectiveBackend = preferences.value.preferredBackendMode
            val targetGpuLayers = overrideGpuLayers ?: preferences.value.gpuOffloadLayers
            loadModel(
                model = activeModel,
                overrideBackendId = effectiveBackend,
                overrideGpuLayers = targetGpuLayers
            )
        }
    }

    // --- Chat Actions ---
    fun selectConversation(conversationId: String) {
        _activeConversationId.value = conversationId
    }

    fun createNewConversation(title: String = "New Local Session") {
        viewModelScope.launch {
            val conv = repo.createConversation(
                title = title,
                modelId = _runtimeInfo.value.loadedModelId,
                systemPrompt = preferences.value.defaultSystemPrompt
            )
            _activeConversationId.value = conv.id
        }
    }

    fun renameConversation(id: String, newTitle: String) {
        viewModelScope.launch {
            if (newTitle.isNotBlank()) repo.renameConversation(id, newTitle.trim())
        }
    }

    fun deleteConversation(id: String) {
        viewModelScope.launch {
            repo.deleteConversation(id)
            if (_activeConversationId.value == id) {
                _activeConversationId.value = conversations.value.firstOrNull { it.id != id }?.id
            }
        }
    }

    fun updateConversationSystemPrompt(id: String, prompt: String) {
        viewModelScope.launch { repo.updateConversationSystemPrompt(id, prompt) }
    }

    fun updateConversationCollection(id: String, collectionId: String?) {
        viewModelScope.launch { repo.updateConversationCollection(id, collectionId) }
    }

    fun updateChatConfig(config: ChatRuntimeConfig) {
        _chatConfig.value = config
    }

    fun sendMessage(userText: String) {
        val clean = userText.trim()
        if (clean.isEmpty() || _isGenerating.value) return

        generationJob = viewModelScope.launch {
            val convId = _activeConversationId.value ?: repo.createConversation(
                title = clean.take(36),
                modelId = _runtimeInfo.value.loadedModelId,
                systemPrompt = preferences.value.defaultSystemPrompt
            ).also { _activeConversationId.value = it.id }.id

            val conv = repo.getConversation(convId)
            val userMsg = MessageEntity(
                id = UUID.randomUUID().toString(),
                conversationId = convId,
                role = "user",
                content = clean
            )
            repo.insertMessage(userMsg)

            if (conv != null && conv.title == "New Local Session") {
                repo.renameConversation(convId, clean.take(40))
            }

            runAssistantGeneration(convId, conv?.systemPrompt ?: preferences.value.defaultSystemPrompt, conv?.collectionId)
        }
    }

    fun regenerateLastResponse() {
        val convId = _activeConversationId.value ?: return
        if (_isGenerating.value) return
        generationJob = viewModelScope.launch {
            val msgs = repo.getMessagesOnce(convId)
            val last = msgs.lastOrNull()
            if (last != null && last.role == "assistant") {
                repo.deleteMessage(last.id)
            }
            val conv = repo.getConversation(convId)
            runAssistantGeneration(convId, conv?.systemPrompt ?: preferences.value.defaultSystemPrompt, conv?.collectionId)
        }
    }

    fun stopGeneration() {
        backendRegistry.activeEngine.cancelGeneration()
        generationJob?.cancel()
        _isGenerating.value = false
    }

    suspend fun exportConversationMarkdown(conversationId: String): String {
        val conv = repo.getConversation(conversationId)
        val msgs = repo.getMessagesOnce(conversationId)
        return buildString {
            appendLine("# ${conv?.title ?: "Nexora AI Conversation"}")
            appendLine()
            msgs.forEach { m ->
                appendLine("### ${m.role.uppercase()}")
                appendLine(m.content)
                appendLine()
            }
        }
    }

    private suspend fun runAssistantGeneration(conversationId: String, systemPrompt: String, collectionId: String?) {
        val engine = backendRegistry.activeEngine
        val rt = engine.getRuntimeInfo()
        if (rt.loadedModelId == null) {
            postStatus("No model loaded. Open Models to import or download a GGUF model first.")
            return
        }

        val history = repo.getMessagesOnce(conversationId)
        val lastUserPrompt = history.lastOrNull { it.role == "user" }?.content.orEmpty()

        // Optional local RAG retrieval with strict citation grounding
        var citationsJson: String? = null
        var ragContext = ""
        if (!collectionId.isNullOrBlank() && lastUserPrompt.isNotBlank()) {
            val hits = ragEngine.search(collectionId, lastUserPrompt, topK = 3)
            if (hits.isNotEmpty()) {
                val arr = JSONArray()
                ragContext = buildString {
                    appendLine("Verified local document excerpts:")
                    hits.forEach { hit ->
                        appendLine("[${hit.chunk.documentTitle}, Page ${hit.chunk.pageNumber}] ${hit.chunk.content}")
                        arr.put(
                            JSONObject()
                                .put("document", hit.chunk.documentTitle)
                                .put("page", hit.chunk.pageNumber)
                                .put("score", hit.score)
                        )
                    }
                    appendLine()
                }
                citationsJson = arr.toString()
            }
        }

        val promptBuilder = StringBuilder()
        if (ragContext.isNotEmpty()) promptBuilder.append(ragContext)
        history.takeLast(12).forEach { msg ->
            when (msg.role) {
                "user" -> promptBuilder.append("User: ").append(msg.content).append("\n")
                "assistant" -> promptBuilder.append("Assistant: ").append(msg.content).append("\n")
            }
        }
        promptBuilder.append("Assistant:")

        val cfg = _chatConfig.value
        _isGenerating.value = true
        _streamingDraft.value = ""
        _streamingThinking.value = ""

        val draftText = StringBuilder()
        val draftThink = StringBuilder()
        var finalMetrics: InferenceMetrics? = null
        var errorMsg: String? = null

        engine.streamGenerate(
            GenerationRequest(
                prompt = promptBuilder.toString(),
                systemPrompt = systemPrompt,
                maxTokens = cfg.maxTokens,
                temperature = cfg.temperature,
                topP = cfg.topP,
                enableThinking = cfg.thinkingEnabled && rt.supportsThinking
            )
        ).collect { event ->
            when (event) {
                is GenerationEvent.Token -> {
                    if (event.isThinking) {
                        draftThink.append(event.text)
                        _streamingThinking.value = draftThink.toString()
                    } else {
                        draftText.append(event.text)
                        _streamingDraft.value = draftText.toString()
                    }
                }
                is GenerationEvent.Completed -> {
                    finalMetrics = event.metrics
                    _inferenceMetrics.value = event.metrics
                }
                is GenerationEvent.Error -> errorMsg = event.message
            }
        }

        _isGenerating.value = false
        val finalContent = if (errorMsg != null && draftText.isEmpty()) {
            "Inference error: $errorMsg"
        } else {
            draftText.toString().ifBlank { "[Empty output]" }
        }

        repo.insertMessage(
            MessageEntity(
                id = UUID.randomUUID().toString(),
                conversationId = conversationId,
                role = "assistant",
                content = finalContent,
                thinkingContent = draftThink.toString().takeIf { it.isNotBlank() },
                citationsJson = citationsJson,
                modelName = rt.loadedModelName,
                backendUsed = finalMetrics?.backendLabel ?: rt.displayName,
                tokensGenerated = finalMetrics?.generatedTokens,
                tokensPerSecond = finalMetrics?.tokensPerSec,
                durationMs = finalMetrics?.generationTimeMs
            )
        )
        _streamingDraft.value = ""
        _streamingThinking.value = ""
    }

    // --- Documents & RAG Actions ---
    fun selectCollection(collectionId: String) {
        _selectedCollectionId.value = collectionId
        _ragResults.value = emptyList()
        _ragSearchExecuted.value = false
    }

    fun createCollection(name: String, description: String, chunkSize: Int, overlap: Int) {
        viewModelScope.launch {
            if (name.isBlank()) return@launch
            val col = repo.createCollection(name, description, chunkSize, overlap)
            _selectedCollectionId.value = col.id
            postStatus("Created knowledge collection '${col.name}'")
        }
    }

    fun deleteCollection(collectionId: String) {
        if (collectionId == "default_kb") {
            postStatus("Default collection cannot be deleted")
            return
        }
        viewModelScope.launch {
            repo.deleteCollection(collectionId)
            _selectedCollectionId.value = "default_kb"
        }
    }

    fun importDocumentUri(uri: Uri) {
        viewModelScope.launch {
            val colId = _selectedCollectionId.value
            val res = ragEngine.importAndIndexUri(colId, uri)
            res.fold(
                onSuccess = { doc ->
                    postStatus(
                        if (doc.indexStatus == "INDEXED") {
                            "Indexed '${doc.title}' (${doc.chunkCount} chunks)"
                        } else {
                            doc.errorMessage ?: "Document indexing failed"
                        }
                    )
                },
                onFailure = { e -> postStatus("Import failed: ${e.message}") }
            )
        }
    }

    fun attachDocumentToActiveConversation(uri: Uri) {
        viewModelScope.launch {
            val convId = _activeConversationId.value ?: repo.createConversation(
                title = "New Local Session",
                modelId = _runtimeInfo.value.loadedModelId,
                systemPrompt = preferences.value.defaultSystemPrompt
            ).id.also { _activeConversationId.value = it }

            val existingConv = conversations.value.firstOrNull { it.id == convId }
            val targetColId = existingConv?.collectionId ?: _selectedCollectionId.value.ifBlank { "default_kb" }
            if (existingConv?.collectionId != targetColId) {
                repo.updateConversationCollection(convId, targetColId)
            }

            val res = ragEngine.importAndIndexUri(targetColId, uri)
            res.fold(
                onSuccess = { doc ->
                    postStatus(
                        if (doc.indexStatus == "INDEXED") {
                            "Attached '${doc.title}' (${doc.chunkCount} chunks) to RAG"
                        } else {
                            doc.errorMessage ?: "Document indexing failed"
                        }
                    )
                },
                onFailure = { e -> postStatus("Attach failed: ${e.message}") }
            )
        }
    }

    fun addLocalTextDocument(title: String, body: String) {
        viewModelScope.launch {
            if (title.isBlank() || body.isBlank()) return@launch
            val res = ragEngine.indexPlainTextDocument(_selectedCollectionId.value, title.trim(), body.trim())
            res.fold(
                onSuccess = { doc -> postStatus("Indexed '${doc.title}' (${doc.chunkCount} chunks)") },
                onFailure = { e -> postStatus("Index failed: ${e.message}") }
            )
        }
    }

    fun reindexDocument(documentId: String) {
        viewModelScope.launch {
            ragEngine.reindexDocument(documentId).fold(
                onSuccess = { doc -> postStatus("Re-indexed '${doc.title}' (${doc.chunkCount} chunks)") },
                onFailure = { e -> postStatus("Re-index failed: ${e.message}") }
            )
        }
    }

    fun deleteDocument(doc: DocumentEntity) {
        viewModelScope.launch {
            ragEngine.deleteDocumentAndFile(doc)
            postStatus("Deleted '${doc.title}'")
        }
    }

    fun runRagSearch(query: String) {
        viewModelScope.launch {
            val hits = ragEngine.search(_selectedCollectionId.value, query, topK = 6)
            _ragResults.value = hits
            _ragSearchExecuted.value = true
        }
    }

    // --- Local Server & Security Actions ---
    fun startLocalServer() {
        viewModelScope.launch {
            val keys = repo.getActiveApiKeys()
            if (serverSettings.value.requireAuth && keys.isEmpty()) {
                val created = apiKeyManager.createApiKey("Default Workstation Key")
                _lastCreatedKeySecret.value = created.plaintextKey
            }
            LocalAiServerService.startServer(appContext)
            postStatus("Starting local AI server service...")
        }
    }

    fun stopLocalServer() {
        LocalAiServerService.stopServer(appContext)
        postStatus("Stopping local AI server...")
    }

    fun saveServerSettings(settings: ServerSettingsEntity) {
        viewModelScope.launch {
            val safe = settings.copy(
                port = settings.port.coerceIn(1024, 65535),
                rateLimitRequestsPerMinute = settings.rateLimitRequestsPerMinute.coerceIn(10, 600)
            )
            repo.saveServerSettings(safe)
            postStatus("Server settings saved (restart server to apply bind/port changes)")
        }
    }

    fun createApiKey(label: String) {
        viewModelScope.launch {
            val created = apiKeyManager.createApiKey(label)
            _lastCreatedKeySecret.value = created.plaintextKey
            postStatus("API key '${created.entity.label}' created")
        }
    }

    fun dismissLastCreatedKey() {
        _lastCreatedKeySecret.value = null
    }

    fun revealApiKey(entity: ApiKeyEntity): String? = apiKeyManager.revealKeySecret(entity)

    fun revokeApiKey(id: String) {
        viewModelScope.launch {
            repo.revokeApiKey(id)
            postStatus("API key revoked")
        }
    }

    fun deleteApiKey(id: String) {
        viewModelScope.launch {
            repo.deleteApiKey(id)
        }
    }

    // --- Performance Benchmarks & Logs ---
    fun runLiveBenchmark() {
        if (_isBenchmarkRunning.value) return
        viewModelScope.launch {
            val rt = backendRegistry.activeEngine.getRuntimeInfo()
            if (rt.loadedModelId == null) {
                postStatus("Load a compatible GGUF model first to run a real hardware benchmark.")
                return@launch
            }
            _isBenchmarkRunning.value = true
            val startMs = System.currentTimeMillis()
            val prompt = "Explain in one short paragraph how local on-device transformer inference works on mobile ARM CPUs."
            val res = backendRegistry.activeEngine.generate(
                GenerationRequest(
                    prompt = prompt,
                    maxTokens = 32,
                    temperature = 0.0f,
                    topP = 1.0f
                )
            )
            val durationMs = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
            val hw = sampleCurrentHardware()
            res.fold(
                onSuccess = { gen ->
                    val gpuModeLabel = when {
                        gen.metrics.offloadedGpuLayers <= 0 -> "0/${gen.metrics.totalModelLayers} GPU (Pure Native CPU)"
                        gen.metrics.totalModelLayers > 0 && gen.metrics.offloadedGpuLayers >= gen.metrics.totalModelLayers ->
                            "${gen.metrics.offloadedGpuLayers}/${gen.metrics.totalModelLayers} GPU (Full Vulkan)"
                        else -> "${gen.metrics.offloadedGpuLayers}/${gen.metrics.totalModelLayers} GPU (Hybrid)"
                    }
                    val session = BenchmarkSessionEntity(
                        id = UUID.randomUUID().toString(),
                        modelName = rt.loadedModelName ?: "Unknown",
                        quantization = rt.loadedQuantization ?: "Unknown",
                        contextSize = rt.contextCapacity,
                        backend = gen.metrics.backendLabel,
                        promptTokens = gen.metrics.promptTokens,
                        generatedTokens = gen.metrics.generatedTokens,
                        modelLoadTimeMs = gen.metrics.modelLoadTimeMs,
                        promptEvalTokPerSec = gen.metrics.promptTokensPerSec,
                        timeToFirstTokenMs = gen.metrics.timeToFirstTokenMs,
                        generationTokPerSec = gen.metrics.tokensPerSec ?: 0f,
                        durationMs = durationMs,
                        deviceTempC = hw.batteryTempC,
                        thermalStatus = hw.thermalStatus,
                        status = "COMPLETED",
                        notes = "Greedy decode (temp=0.0, max_tokens=32) • $gpuModeLabel • ${rt.activeThreads}T CPU"
                    )
                    repo.insertBenchmark(session)
                    _inferenceMetrics.value = gen.metrics
                    _hardwareSnapshot.value = sampleCurrentHardware()
                    repo.log("INFO", "HARDWARE", "Benchmark completed: ${String.format("%.2f", session.generationTokPerSec)} tok/s on ${session.backend}")
                    postStatus("Benchmark complete: ${String.format("%.2f", session.generationTokPerSec)} tok/s")
                },
                onFailure = { e ->
                    postStatus("Benchmark failed: ${e.message}")
                }
            )
            _isBenchmarkRunning.value = false
        }
    }

    fun runGpuDiagnosticTest() {
        if (_isGpuDiagRunning.value) return
        viewModelScope.launch {
            _isGpuDiagRunning.value = true
            val report = hardwareProvider.runGpuDiagnosticTest(
                activeEngineId = backendRegistry.activeEngine.engineId,
                nativeLlamaLoaded = backendRegistry.nativeLlamaLoaded,
                nativeVulkanAvailable = backendRegistry.nativeVulkanAvailable,
                nativeVulkanActive = backendRegistry.nativeVulkanActive,
                offloadedGpuLayers = backendRegistry.actualOffloadedLayers,
                totalModelLayers = backendRegistry.actualTotalLayers,
                gpuInferenceVerified = backendRegistry.actualGpuInferenceVerified,
                nativeGpuDeviceName = backendRegistry.actualGpuDeviceName
            )
            // Refresh full hardware snapshot immediately with the validated GPU & NPU report
            val updatedSnap = sampleCurrentHardware()
            _hardwareSnapshot.value = updatedSnap
            val compute = report.computeValidation
            repo.log(
                level = if (compute.state == com.nexora.ai.hardware.GpuDiagnosticState.AVAILABLE) "INFO" else "WARN",
                category = "HARDWARE",
                message = "GPU/NPU diagnostic: compute=${compute.state.label} (${compute.executionBackend}, ${compute.durationMs ?: 0}ms), AI GPU=${report.aiGpuInferenceStatus.state.label}, NPU=${report.npuDiagnostics.state.label}"
            )
            postStatus(
                if (compute.state == com.nexora.ai.hardware.GpuDiagnosticState.AVAILABLE) {
                    "GPU compute verified (${compute.durationMs}ms on ${compute.deviceUsed}). AI GPU: ${report.aiGpuInferenceStatus.state.label} • NPU: ${report.npuDiagnostics.state.label}."
                } else {
                    "Diagnostics completed: Compute ${compute.state.label} • AI GPU ${report.aiGpuInferenceStatus.state.label} • NPU ${report.npuDiagnostics.state.label}"
                }
            )
            _isGpuDiagRunning.value = false
        }
    }

    fun deleteBenchmark(id: String) {
        viewModelScope.launch { repo.deleteBenchmark(id) }
    }

    fun clearLogs() {
        viewModelScope.launch { repo.clearLogs() }
    }

    // --- Workstation Settings ---
    fun setDarkTheme(enabled: Boolean) {
        viewModelScope.launch { settingsStore.updateDarkTheme(enabled) }
    }

    fun setTelemetryInterval(ms: Int) {
        viewModelScope.launch { settingsStore.updateTelemetryInterval(ms) }
    }

    fun setStrictOfflineMode(enabled: Boolean) {
        viewModelScope.launch { settingsStore.updateStrictOfflineMode(enabled) }
    }

    fun saveDefaultInferenceSettings(
        temperature: Float,
        topP: Float,
        contextSize: Int,
        maxTokens: Int,
        cpuThreads: Int,
        systemPrompt: String
    ) {
        viewModelScope.launch {
            settingsStore.updateInferenceDefaults(temperature, topP, contextSize, maxTokens, cpuThreads, systemPrompt)
            _chatConfig.value = _chatConfig.value.copy(
                temperature = temperature,
                topP = topP,
                contextSize = contextSize,
                maxTokens = maxTokens,
                cpuThreads = cpuThreads
            )
            postStatus("Default inference settings updated")
        }
    }

    class Factory(
        private val appContext: Context,
        private val container: NexoraAppContainer
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return NexoraViewModel(appContext, container) as T
        }
    }
}
