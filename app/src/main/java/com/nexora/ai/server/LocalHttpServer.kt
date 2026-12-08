package com.nexora.ai.server

import android.content.Context
import com.nexora.ai.data.db.ServerSettingsEntity
import com.nexora.ai.data.repo.NexoraRepository
import com.nexora.ai.documents.LocalRagEngine
import com.nexora.ai.hardware.HardwareDiagnosticsProvider
import com.nexora.ai.inference.BackendRegistry
import com.nexora.ai.inference.GenerationEvent
import com.nexora.ai.inference.GenerationRequest
import com.nexora.ai.inference.ModelLoadConfig
import com.nexora.ai.security.ApiKeyManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

data class LocalServerState(
    val isRunning: Boolean = false,
    val bindHost: String = "127.0.0.1",
    val displayIp: String = "127.0.0.1",
    val port: Int = 11435,
    val allowLan: Boolean = false,
    val activeConnections: Int = 0,
    val totalRequestsHandled: Long = 0L,
    val lastError: String? = null,
    val startedAtMs: Long? = null
) {
    val dashboardUrl: String
        get() = "http://$displayIp:$port/"
}

/**
 * Embedded local-first OpenAI-compatible HTTP/1.1 + SSE server and Web Dashboard host.
 * Disabled by default. Requires explicit user activation and API key authentication.
 */
class LocalHttpServer(
    private val context: Context,
    private val repository: NexoraRepository,
    private val backendRegistry: BackendRegistry,
    private val hardwareProvider: HardwareDiagnosticsProvider,
    private val apiKeyManager: ApiKeyManager,
    private val ragEngine: LocalRagEngine
) {
    companion object {
        private const val MAX_BODY_BYTES = 2 * 1024 * 1024 // 2 MB guard
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var acceptJob: Job? = null

    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var currentSettings: ServerSettingsEntity = ServerSettingsEntity()

    private val requestCounter = AtomicLong(0L)
    private val activeConnMap = ConcurrentHashMap<String, Socket>()
    private val rateWindowMap = ConcurrentHashMap<String, ArrayDeque<Long>>()

    private val _state = MutableStateFlow(LocalServerState())
    val state: StateFlow<LocalServerState> = _state.asStateFlow()

    suspend fun start(settings: ServerSettingsEntity): Result<LocalServerState> {
        if (_state.value.isRunning) return Result.success(_state.value)
        currentSettings = settings

        val safePort = settings.port.coerceIn(1024, 65535)
        val bindHost = if (settings.allowLanAccess) "0.0.0.0" else "127.0.0.1"
        val lanIp = if (settings.allowLanAccess) resolveLanIpv4() ?: "127.0.0.1" else "127.0.0.1"

        return runCatching {
            val bindAddr = InetAddress.getByName(bindHost)
            val ss = ServerSocket(safePort, 32, bindAddr)
            serverSocket = ss

            val runningState = LocalServerState(
                isRunning = true,
                bindHost = bindHost,
                displayIp = lanIp,
                port = safePort,
                allowLan = settings.allowLanAccess,
                activeConnections = 0,
                totalRequestsHandled = requestCounter.get(),
                lastError = null,
                startedAtMs = System.currentTimeMillis()
            )
            _state.value = runningState
            repository.log("INFO", "SERVER", "Local AI server started on $bindHost:$safePort (LAN=${settings.allowLanAccess}, auth=${settings.requireAuth})")

            acceptJob = scope.launch {
                while (!ss.isClosed) {
                    val client = try {
                        ss.accept()
                    } catch (_: Throwable) {
                        break
                    }
                    val connId = UUID.randomUUID().toString()
                    activeConnMap[connId] = client
                    updateConnectionCount()
                    launch {
                        try {
                            handleClient(client)
                        } catch (_: CancellationException) {
                            // Server shutting down
                        } catch (_: Throwable) {
                            // Connection closed by peer
                        } finally {
                            activeConnMap.remove(connId)
                            runCatching { client.close() }
                            updateConnectionCount()
                        }
                    }
                }
            }
            runningState
        }.onFailure { err ->
            _state.value = _state.value.copy(isRunning = false, lastError = err.message)
            repository.log("ERROR", "SERVER", "Failed to start local server: ${err.message}")
        }
    }

    fun stop() {
        acceptJob?.cancel()
        acceptJob = null
        runCatching { serverSocket?.close() }
        serverSocket = null
        activeConnMap.values.forEach { runCatching { it.close() } }
        activeConnMap.clear()
        val prev = _state.value
        if (prev.isRunning) {
            _state.value = prev.copy(
                isRunning = false,
                activeConnections = 0,
                startedAtMs = null
            )
            scope.launch {
                repository.log("INFO", "SERVER", "Local AI server stopped")
            }
        }
    }

    fun resolveLanIpv4(): String? {
        return runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching null
            var fallback: String? = null
            for (iface in interfaces) {
                if (!iface.isUp || iface.isLoopback) continue
                for (addr in iface.inetAddresses) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val ip = addr.hostAddress ?: continue
                        if (iface.name.startsWith("wlan") || iface.name.startsWith("eth")) {
                            return@runCatching ip
                        }
                        if (fallback == null) fallback = ip
                    }
                }
            }
            fallback
        }.getOrNull()
    }

    private fun updateConnectionCount() {
        _state.value = _state.value.copy(
            activeConnections = activeConnMap.size,
            totalRequestsHandled = requestCounter.get()
        )
    }

    private suspend fun handleClient(socket: Socket) {
        // Bound slow-loris style connections on the LAN: request line + headers must arrive
        // within 15 seconds, and the same timeout applies while reading the body.
        socket.soTimeout = 15_000
        val input = BufferedInputStream(socket.getInputStream())
        val output = socket.getOutputStream()
        val remoteIp = socket.inetAddress?.hostAddress ?: "unknown"

        val requestLine = readAsciiLine(input) ?: return
        val parts = requestLine.split(" ")
        if (parts.size < 2) {
            writeJson(output, 400, "Bad Request", JSONObject().put("error", "Malformed HTTP request"))
            return
        }
        val method = parts[0].uppercase()
        val rawPath = parts[1].substringBefore("?")

        val headers = mutableMapOf<String, String>()
        while (true) {
            val line = readAsciiLine(input) ?: break
            if (line.isEmpty()) break
            val colon = line.indexOf(':')
            if (colon > 0) {
                headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
            }
        }

        // Rate limiting per remote IP
        if (!allowRequest(remoteIp, currentSettings.rateLimitRequestsPerMinute)) {
            writeJson(output, 429, "Too Many Requests", JSONObject().put("error", "Rate limit exceeded"))
            return
        }

        val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
        if (contentLength < 0 || contentLength > MAX_BODY_BYTES) {
            writeJson(output, 413, "Payload Too Large", JSONObject().put("error", "Request body exceeds 2 MB limit"))
            return
        }

        val bodyBytes = if (contentLength > 0) {
            ByteArray(contentLength).also { buf ->
                var readTotal = 0
                while (readTotal < contentLength) {
                    val n = input.read(buf, readTotal, contentLength - readTotal)
                    if (n <= 0) break
                    readTotal += n
                }
            }
        } else {
            ByteArray(0)
        }

        val count = requestCounter.incrementAndGet()
        _state.value = _state.value.copy(totalRequestsHandled = count)

        // Public unauthenticated routes: static dashboard HTML and minimal /health
        if (method == "GET" && (rawPath == "/" || rawPath == "/dashboard")) {
            val html = loadDashboardHtml()
            writeRaw(output, 200, "OK", "text/html; charset=utf-8", html.toByteArray(Charsets.UTF_8))
            return
        }
        if (method == "GET" && rawPath == "/health") {
            writeJson(
                output,
                200,
                "OK",
                JSONObject()
                    .put("status", "ok")
                    .put("service", "nexora-ai")
                    .put("uptime_ms", _state.value.startedAtMs?.let { System.currentTimeMillis() - it } ?: 0L)
            )
            return
        }

        // Enforce API key authentication on all functional & admin endpoints
        val requiresAuth = currentSettings.requireAuth || rawPath.startsWith("/api/")
        if (requiresAuth) {
            val authHeader = headers["authorization"].orEmpty()
            val bearer = if (authHeader.startsWith("Bearer ", ignoreCase = true)) {
                authHeader.substring(7).trim()
            } else {
                headers["x-api-key"]?.trim()
            }
            val matchedKey = apiKeyManager.verifyBearerToken(bearer)
            if (matchedKey == null) {
                repository.log("WARN", "SERVER", "Unauthorized $method $rawPath from $remoteIp")
                writeJson(
                    output,
                    401,
                    "Unauthorized",
                    JSONObject().put("error", JSONObject().put("message", "Missing or invalid Nexora API key").put("type", "authentication_error"))
                )
                return
            }
        }

        repository.log("INFO", "SERVER", "$method $rawPath from $remoteIp")

        try {
            when {
                method == "GET" && rawPath == "/v1/models" -> handleListModels(output)
                method == "POST" && rawPath == "/v1/chat/completions" -> handleChatCompletions(output, String(bodyBytes, Charsets.UTF_8))
                method == "GET" && rawPath == "/metrics" -> handleMetrics(output)
                method == "GET" && rawPath == "/server/status" -> handleServerStatus(output)
                method == "POST" && rawPath == "/api/models/load" -> handleLoadModel(output, String(bodyBytes, Charsets.UTF_8))
                method == "POST" && rawPath == "/api/models/unload" -> handleUnloadModel(output)
                method == "GET" && rawPath == "/api/collections" -> handleListCollections(output)
                method == "POST" && rawPath == "/api/documents/upload" -> handleDocumentUpload(output, String(bodyBytes, Charsets.UTF_8))
                method == "POST" && rawPath == "/api/rag/query" -> handleRagQuery(output, String(bodyBytes, Charsets.UTF_8))
                method == "GET" && rawPath == "/api/logs" -> handleRecentLogs(output)
                else -> writeJson(output, 404, "Not Found", JSONObject().put("error", "Endpoint not found: $rawPath"))
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (err: Throwable) {
            repository.log(
                "ERROR",
                "SERVER",
                "Unhandled error for $method $rawPath from $remoteIp: ${err.javaClass.simpleName}: ${err.message.orEmpty()}"
            )
            runCatching {
                writeJson(
                    output,
                    500,
                    "Internal Server Error",
                    JSONObject().put("error", "Internal server error")
                )
            }
        }
    }

    private suspend fun handleListModels(output: OutputStream) {
        val runtime = backendRegistry.activeEngine.getRuntimeInfo()
        val models = repository.getAllModelsOnce()
        val dataArr = JSONArray()
        models.forEach { m ->
            dataArr.put(
                JSONObject()
                    .put("id", m.id)
                    .put("object", "model")
                    .put("name", m.name)
                    .put("owned_by", "local")
                    .put("architecture", m.architecture)
                    .put("quantization", m.quantization)
                    .put("compatibility", m.compatibilityStatus)
                    .put("file_size_bytes", m.fileSizeBytes)
                    .put("loaded", runtime.loadedModelId == m.id)
            )
        }
        writeJson(output, 200, "OK", JSONObject().put("object", "list").put("data", dataArr))
    }

    private suspend fun handleChatCompletions(output: OutputStream, bodyText: String) {
        val json = runCatching { JSONObject(bodyText) }.getOrElse {
            writeJson(output, 400, "Bad Request", JSONObject().put("error", "Invalid JSON payload"))
            return
        }
        val messages = json.optJSONArray("messages")
        if (messages == null || messages.length() == 0) {
            writeJson(output, 400, "Bad Request", JSONObject().put("error", "messages array is required"))
            return
        }

        val stream = json.optBoolean("stream", false)
        val temperature = json.optDouble("temperature", 0.7).toFloat().coerceIn(0f, 2f)
        val topP = json.optDouble("top_p", 0.9).toFloat().coerceIn(0.05f, 1f)
        val maxTokens = json.optInt("max_tokens", 256).coerceIn(1, 2048)
        val collectionId = json.optString("collection_id", "").takeIf { it.isNotBlank() }

        var systemPrompt: String? = null
        val promptBuilder = StringBuilder()
        var lastUserQuery = ""
        for (i in 0 until messages.length()) {
            val msg = messages.optJSONObject(i) ?: continue
            val role = msg.optString("role", "user")
            val content = msg.optString("content", "")
            when (role) {
                "system" -> systemPrompt = content
                "user" -> {
                    lastUserQuery = content
                    promptBuilder.append("User: ").append(content).append("\n")
                }
                "assistant" -> promptBuilder.append("Assistant: ").append(content).append("\n")
            }
        }
        promptBuilder.append("Assistant:")

        var ragAugmentedPrompt = promptBuilder.toString()
        val citationsArray = JSONArray()
        if (collectionId != null && lastUserQuery.isNotBlank()) {
            val hits = ragEngine.search(collectionId, lastUserQuery, topK = 3)
            if (hits.isNotEmpty()) {
                val ctxBlock = hits.joinToString("\n\n") { hit ->
                    "[Source: ${hit.chunk.documentTitle}, Page ${hit.chunk.pageNumber}]\n${hit.chunk.content}"
                }
                ragAugmentedPrompt = "Use the verified local excerpts below when answering:\n$ctxBlock\n\n$ragAugmentedPrompt"
                hits.forEach { hit ->
                    citationsArray.put(
                        JSONObject()
                            .put("document", hit.chunk.documentTitle)
                            .put("page", hit.chunk.pageNumber)
                            .put("score", hit.score)
                            .put("excerpt", hit.chunk.content.take(180))
                    )
                }
            }
        }

        if (currentSettings.logPromptContent) {
            repository.log("INFO", "SERVER", "Prompt received (${lastUserQuery.take(80)})")
        }

        val engine = backendRegistry.activeEngine
        val runtime = engine.getRuntimeInfo()
        if (runtime.loadedModelId == null) {
            writeJson(
                output,
                409,
                "Conflict",
                JSONObject().put("error", JSONObject().put("message", "No local model is currently loaded on the Android device."))
            )
            return
        }

        val req = GenerationRequest(
            prompt = ragAugmentedPrompt,
            systemPrompt = systemPrompt,
            maxTokens = maxTokens,
            temperature = temperature,
            topP = topP
        )

        val completionId = "chatcmpl-${UUID.randomUUID().toString().take(12)}"
        val createdSec = System.currentTimeMillis() / 1000L
        val modelLabel = runtime.loadedModelName ?: runtime.loadedModelId

        if (stream) {
            val headersOut = buildString {
                append("HTTP/1.1 200 OK\r\n")
                append("Content-Type: text/event-stream; charset=utf-8\r\n")
                append("Cache-Control: no-cache\r\n")
                append("Connection: close\r\n\r\n")
            }
            output.write(headersOut.toByteArray(Charsets.UTF_8))
            output.flush()

            try {
                engine.streamGenerate(req).collect { event ->
                    when (event) {
                        is GenerationEvent.Token -> {
                            val chunkJson = JSONObject()
                                .put("id", completionId)
                                .put("object", "chat.completion.chunk")
                                .put("created", createdSec)
                                .put("model", modelLabel)
                                .put(
                                    "choices",
                                    JSONArray().put(
                                        JSONObject()
                                            .put("index", 0)
                                            .put("delta", JSONObject().put("content", event.text))
                                            .put("finish_reason", JSONObject.NULL)
                                    )
                                )
                            output.write("data: $chunkJson\n\n".toByteArray(Charsets.UTF_8))
                            output.flush()
                        }
                        is GenerationEvent.Completed -> {
                            val doneChunk = JSONObject()
                                .put("id", completionId)
                                .put("object", "chat.completion.chunk")
                                .put("created", createdSec)
                                .put("model", modelLabel)
                                .put(
                                    "choices",
                                    JSONArray().put(
                                        JSONObject()
                                            .put("index", 0)
                                            .put("delta", JSONObject())
                                            .put("finish_reason", event.finishReason)
                                    )
                                )
                                .put("nexora_citations", citationsArray)
                            output.write("data: $doneChunk\n\n".toByteArray(Charsets.UTF_8))
                            output.write("data: [DONE]\n\n".toByteArray(Charsets.UTF_8))
                            output.flush()
                        }
                        is GenerationEvent.Error -> {
                            val errChunk = JSONObject().put("error", event.message)
                            output.write("data: $errChunk\n\n".toByteArray(Charsets.UTF_8))
                            output.flush()
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                engine.cancelGeneration()
                throw cancelled
            } catch (err: Throwable) {
                repository.log("WARN", "SERVER", "SSE stream ended: ${err.javaClass.simpleName}: ${err.message.orEmpty()}")
                engine.cancelGeneration()
            }
        } else {
            val result = engine.generate(req)
            result.fold(
                onSuccess = { gen ->
                    val payload = JSONObject()
                        .put("id", completionId)
                        .put("object", "chat.completion")
                        .put("created", createdSec)
                        .put("model", modelLabel)
                        .put(
                            "choices",
                            JSONArray().put(
                                JSONObject()
                                    .put("index", 0)
                                    .put("message", JSONObject().put("role", "assistant").put("content", gen.text))
                                    .put("finish_reason", gen.finishReason)
                            )
                        )
                        .put(
                            "usage",
                            JSONObject()
                                .put("prompt_tokens", gen.metrics.promptTokens)
                                .put("completion_tokens", gen.metrics.generatedTokens)
                                .put("total_tokens", gen.metrics.promptTokens + gen.metrics.generatedTokens)
                        )
                        .put("nexora_citations", citationsArray)
                    writeJson(output, 200, "OK", payload)
                },
                onFailure = { err ->
                    repository.log("ERROR", "SERVER", "Chat completion failed: ${err.message.orEmpty()}")
                    writeJson(output, 500, "Internal Server Error", JSONObject().put("error", "Inference failed"))
                }
            )
        }
    }

    private suspend fun handleMetrics(output: OutputStream) {
        val hw = hardwareProvider.sample(
            activeEngineId = backendRegistry.activeEngine.engineId,
            nativeLlamaLoaded = backendRegistry.nativeLlamaLoaded,
            nativeVulkanAvailable = backendRegistry.nativeVulkanAvailable,
            nativeVulkanActive = backendRegistry.nativeVulkanActive,
            offloadedGpuLayers = backendRegistry.actualOffloadedLayers,
            totalModelLayers = backendRegistry.actualTotalLayers,
            gpuInferenceVerified = backendRegistry.actualGpuInferenceVerified,
            nativeGpuDeviceName = backendRegistry.actualGpuDeviceName
        )
        val inf = backendRegistry.activeEngine.getPerformanceMetrics()
        val json = JSONObject()
            .put("device", hw.deviceName)
            .put("soc", hw.socInfo)
            .put("ram_used_bytes", hw.usedRamBytes)
            .put("ram_total_bytes", hw.totalRamBytes)
            .put("ram_used_percent", hw.ramUsedPercent)
            .put("process_cpu_percent", hw.processCpuPercent ?: JSONObject.NULL)
            .put("battery_level_percent", hw.batteryLevelPercent ?: JSONObject.NULL)
            .put("battery_temp_c", hw.batteryTempC ?: JSONObject.NULL)
            .put("thermal_status", hw.thermalStatus)
            .put("gpu_renderer", hw.gpuRenderer ?: "Unavailable")
            .put("gpu_detection_state", hw.gpuDiagnostics.gpuDetectionStatus.state.label)
            .put("graphics_api_state", hw.gpuDiagnostics.graphicsApiStatus.state.label)
            .put("gpu_compute_state", hw.gpuDiagnostics.gpuComputeStatus.state.label)
            .put("ai_gpu_inference_state", hw.gpuDiagnostics.aiGpuInferenceStatus.state.label)
            .put("gpu_utilization_state", hw.gpuDiagnostics.gpuUtilizationStatus.state.label)
            .put("npu_nnapi_state", hw.gpuDiagnostics.npuDiagnostics.state.label)
            .put("offloaded_gpu_layers", backendRegistry.actualOffloadedLayers)
            .put("total_model_layers", backendRegistry.actualTotalLayers)
            .put("gpu_activity_percent", hw.gpuActivityPercent ?: JSONObject.NULL)
            .put("tokens_per_sec", inf.tokensPerSec ?: JSONObject.NULL)
            .put("prompt_tokens_per_sec", inf.promptTokensPerSec ?: JSONObject.NULL)
            .put("ttft_ms", inf.timeToFirstTokenMs ?: JSONObject.NULL)
            .put("model_load_ms", inf.modelLoadTimeMs ?: JSONObject.NULL)
            .put("backend", inf.backendLabel)
        writeJson(output, 200, "OK", json)
    }

    private suspend fun handleServerStatus(output: OutputStream) {
        val st = _state.value
        val rt = backendRegistry.activeEngine.getRuntimeInfo()
        val json = JSONObject()
            .put("running", st.isRunning)
            .put("bind_host", st.bindHost)
            .put("ip", st.displayIp)
            .put("port", st.port)
            .put("allow_lan", st.allowLan)
            .put("active_connections", st.activeConnections)
            .put("total_requests", st.totalRequestsHandled)
            .put("engine_id", rt.engineId)
            .put("engine_name", rt.displayName)
            .put("backend_type", rt.backendType)
            .put("loaded_model_id", rt.loadedModelId ?: JSONObject.NULL)
            .put("loaded_model_name", rt.loadedModelName ?: JSONObject.NULL)
            .put("offloaded_gpu_layers", rt.offloadedGpuLayers)
            .put("total_model_layers", rt.totalModelLayers)
            .put("supports_thinking", rt.supportsThinking)
        writeJson(output, 200, "OK", json)
    }

    private suspend fun handleLoadModel(output: OutputStream, bodyText: String) {
        val json = runCatching { JSONObject(bodyText) }.getOrNull()
        val modelId = json?.optString("model_id").orEmpty()
        val model = repository.getModelById(modelId)
        if (model == null) {
            writeJson(output, 404, "Not Found", JSONObject().put("error", "Model not found"))
            return
        }
        val settings = repository.getModelRuntimeSettings(model.id)
        val requestedGpuLayers = if (json != null && json.has("n_gpu_layers")) {
            json.optInt("n_gpu_layers", -1)
        } else {
            settings?.gpuLayers ?: if (backendRegistry.nativeVulkanAvailable) -1 else 0
        }
        val res = backendRegistry.activeEngine.loadModel(
            modelId = model.id,
            modelPath = model.filePath,
            config = ModelLoadConfig(
                contextSize = settings?.contextSize ?: 2048,
                cpuThreads = settings?.cpuThreads ?: 4,
                gpuLayers = requestedGpuLayers,
                useMmap = true
            )
        )
        res.fold(
            onSuccess = { rt ->
                repository.markModelLoaded(model.id)
                writeJson(
                    output,
                    200,
                    "OK",
                    JSONObject()
                        .put("status", "loaded")
                        .put("model", rt.loadedModelName)
                        .put("backend", rt.displayName)
                        .put("offloaded_gpu_layers", rt.offloadedGpuLayers)
                        .put("total_model_layers", rt.totalModelLayers)
                )
            },
            onFailure = { err ->
                repository.log("ERROR", "SERVER", "Model load failed: ${err.message.orEmpty()}")
                writeJson(output, 422, "Unprocessable Entity", JSONObject().put("error", "Model load failed"))
            }
        )
    }

    private suspend fun handleUnloadModel(output: OutputStream) {
        backendRegistry.activeEngine.unloadModel()
        writeJson(output, 200, "OK", JSONObject().put("status", "unloaded"))
    }

    private suspend fun handleListCollections(output: OutputStream) {
        val defaultCol = repository.ensureDefaultCollection()
        val arr = JSONArray().put(
            JSONObject()
                .put("id", defaultCol.id)
                .put("name", defaultCol.name)
                .put("embedding_model", defaultCol.embeddingModel)
        )
        writeJson(output, 200, "OK", JSONObject().put("collections", arr))
    }

    private suspend fun handleDocumentUpload(output: OutputStream, bodyText: String) {
        val json = runCatching { JSONObject(bodyText) }.getOrNull()
        val title = json?.optString("title", "")?.trim().orEmpty()
        val text = json?.optString("content", "")?.trim().orEmpty()
        val colId = json?.optString("collection_id", "")?.takeIf { it.isNotBlank() }
            ?: repository.ensureDefaultCollection().id
        if (title.isBlank() || text.isBlank()) {
            writeJson(output, 400, "Bad Request", JSONObject().put("error", "title and content are required"))
            return
        }
        val result = ragEngine.indexPlainTextDocument(colId, title, text)
        result.fold(
            onSuccess = { doc ->
                writeJson(
                    output,
                    201,
                    "Created",
                    JSONObject()
                        .put("id", doc.id)
                        .put("title", doc.title)
                        .put("chunks", doc.chunkCount)
                        .put("status", doc.indexStatus)
                )
            },
            onFailure = { err ->
                repository.log("ERROR", "SERVER", "Document indexing failed: ${err.message.orEmpty()}")
                writeJson(output, 500, "Internal Server Error", JSONObject().put("error", "Document indexing failed"))
            }
        )
    }

    private suspend fun handleRagQuery(output: OutputStream, bodyText: String) {
        val json = runCatching { JSONObject(bodyText) }.getOrNull()
        val query = json?.optString("query", "")?.trim().orEmpty()
        val colId = json?.optString("collection_id", "")?.takeIf { it.isNotBlank() }
            ?: repository.ensureDefaultCollection().id
        if (query.isBlank()) {
            writeJson(output, 400, "Bad Request", JSONObject().put("error", "query is required"))
            return
        }
        val hits = ragEngine.search(colId, query, topK = 5)
        val arr = JSONArray()
        hits.forEach { hit ->
            arr.put(
                JSONObject()
                    .put("document", hit.chunk.documentTitle)
                    .put("page", hit.chunk.pageNumber)
                    .put("score", hit.score)
                    .put("content", hit.chunk.content)
            )
        }
        writeJson(
            output,
            200,
            "OK",
            JSONObject()
                .put("query", query)
                .put("found", hits.isNotEmpty())
                .put("results", arr)
        )
    }

    private suspend fun handleRecentLogs(output: OutputStream) {
        val logs = repository.getRecentLogsOnce(80)
        val arr = JSONArray()
        logs.forEach { log ->
            arr.put(
                JSONObject()
                    .put("timestamp", log.timestamp)
                    .put("level", log.level)
                    .put("category", log.category)
                    .put("message", log.message)
            )
        }
        writeJson(output, 200, "OK", JSONObject().put("logs", arr))
    }

    private fun allowRequest(ip: String, maxPerMinute: Int): Boolean {
        val limit = maxPerMinute.coerceIn(10, 600)
        val now = System.currentTimeMillis()
        val deque = rateWindowMap.computeIfAbsent(ip) { ArrayDeque() }
        synchronized(deque) {
            while (deque.isNotEmpty() && now - deque.first() > 60_000L) {
                deque.removeFirst()
            }
            if (deque.size >= limit) return false
            deque.addLast(now)
            return true
        }
    }

    private fun loadDashboardHtml(): String {
        return runCatching {
            context.assets.open("dashboard/index.html").bufferedReader().use { it.readText() }
        }.getOrElse {
            "<!doctype html><html><body style='background:#070B14;color:#F1F5F9;font-family:sans-serif;padding:24px'><h1>Nexora AI Local Server</h1><p>Dashboard asset unavailable.</p></body></html>"
        }
    }

    private fun readAsciiLine(input: BufferedInputStream): String? {
        val baos = ByteArrayOutputStream(128)
        while (true) {
            val b = input.read()
            if (b == -1) return if (baos.size() == 0) null else baos.toString("ISO-8859-1")
            if (b == '\n'.code) break
            if (b != '\r'.code) baos.write(b)
            if (baos.size() > 8192) break
        }
        return baos.toString("ISO-8859-1")
    }

    private fun writeJson(output: OutputStream, status: Int, reason: String, body: JSONObject) {
        writeRaw(output, status, reason, "application/json; charset=utf-8", body.toString().toByteArray(Charsets.UTF_8))
    }

    private fun writeRaw(output: OutputStream, status: Int, reason: String, contentType: String, body: ByteArray) {
        val header = buildString {
            append("HTTP/1.1 $status $reason\r\n")
            append("Content-Type: $contentType\r\n")
            append("Content-Length: ${body.size}\r\n")
            append("X-Content-Type-Options: nosniff\r\n")
            append("Connection: close\r\n\r\n")
        }
        output.write(header.toByteArray(Charsets.UTF_8))
        output.write(body)
        output.flush()
    }
}
