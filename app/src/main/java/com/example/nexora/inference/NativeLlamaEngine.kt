package com.example.nexora.inference

import com.example.nexora.hardware.MinimalJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

data class NativeLlamaDevice(
    val name: String,
    val description: String,
    val type: String, // "CPU", "GPU", "IGPU", "ACCEL"
    val memoryFreeBytes: Long,
    val memoryTotalBytes: Long
)

data class NativeLlamaCapabilities(
    val libraryLoaded: Boolean,
    val version: String,
    val compiledWithVulkan: Boolean,
    val supportsGpuOffload: Boolean,
    val supportsMmap: Boolean,
    val vulkanDeviceCount: Int,
    val primaryGpuName: String?,
    val systemInfo: String,
    val devices: List<NativeLlamaDevice>,
    val loadError: String? = null
)

data class NativeLoadOutcome(
    val ok: Boolean,
    val handle: Long,
    val loadTimeMs: Long,
    val architecture: String,
    val modelName: String?,
    val quantization: String,
    val nCtx: Int,
    val nEmbd: Int,
    val totalLayers: Int,
    val offloadedLayers: Int,
    val gpuDeviceName: String?,
    val hasEncoder: Boolean,
    val hasDecoder: Boolean,
    val supportsThinking: Boolean,
    val error: String?
)

/**
 * Callback interface invoked directly from C++ JNI for real token-by-token streaming.
 */
interface NativeTokenCallback {
    fun onToken(text: String, tokenId: Int): Boolean
}

/**
 * Direct JNI bridge to libnexora_llama.so (real ggml-org/llama.cpp with ARM64 NEON/dotprod/i8mm + Vulkan GPU).
 */
object NativeLlamaBridge {
    private var loadErr: String? = null

    val isNativeLoaded: Boolean = try {
        System.loadLibrary("nexora_llama")
        true
    } catch (t: Throwable) {
        loadErr = t.message ?: t.javaClass.simpleName
        false
    }

    private external fun nativeGetCapabilities(): String
    private external fun nativeLoadModel(
        modelPath: String,
        nCtx: Int,
        nThreads: Int,
        nGpuLayers: Int,
        useMmap: Boolean,
        embeddingMode: Boolean
    ): String

    private external fun nativeUnloadModel(handle: Long)
    private external fun nativeCancel(handle: Long)
    private external fun nativeGenerateStream(
        handle: Long,
        prompt: String,
        systemPrompt: String,
        maxTokens: Int,
        temperature: Float,
        topP: Float,
        stopSequences: Array<String>,
        callback: NativeTokenCallback
    ): String

    private external fun nativeComputeEmbedding(handle: Long, text: String): FloatArray?

    @Volatile
    private var cachedCaps: NativeLlamaCapabilities? = null

    fun getCapabilities(): NativeLlamaCapabilities {
        cachedCaps?.let { return it }
        if (!isNativeLoaded) {
            return NativeLlamaCapabilities(
                libraryLoaded = false,
                version = "unloaded",
                compiledWithVulkan = false,
                supportsGpuOffload = false,
                supportsMmap = false,
                vulkanDeviceCount = 0,
                primaryGpuName = null,
                systemInfo = "",
                devices = emptyList(),
                loadError = loadErr ?: "libnexora_llama.so not loaded"
            ).also { cachedCaps = it }
        }
        return runCatching {
            parseCapabilitiesJson(nativeGetCapabilities())
        }.getOrElse { err ->
            NativeLlamaCapabilities(
                libraryLoaded = false,
                version = "error",
                compiledWithVulkan = false,
                supportsGpuOffload = false,
                supportsMmap = false,
                vulkanDeviceCount = 0,
                primaryGpuName = null,
                systemInfo = "",
                devices = emptyList(),
                loadError = err.message ?: "nativeGetCapabilities failed"
            )
        }.also { cachedCaps = it }
    }

    fun loadModel(
        modelPath: String,
        nCtx: Int,
        nThreads: Int,
        nGpuLayers: Int,
        useMmap: Boolean,
        embeddingMode: Boolean = false
    ): NativeLoadOutcome {
        if (!isNativeLoaded) {
            return NativeLoadOutcome(
                ok = false, handle = 0L, loadTimeMs = 0L, architecture = "unknown",
                modelName = null, quantization = "UNKNOWN", nCtx = 0, nEmbd = 0,
                totalLayers = 0, offloadedLayers = 0, gpuDeviceName = null,
                hasEncoder = false, hasDecoder = false, supportsThinking = false,
                error = loadErr ?: "Native libnexora_llama.so is unavailable"
            )
        }
        return parseLoadOutcomeJson(
            nativeLoadModel(modelPath, nCtx, nThreads, nGpuLayers, useMmap, embeddingMode)
        )
    }

    fun unloadModel(handle: Long) {
        if (isNativeLoaded && handle != 0L) {
            nativeUnloadModel(handle)
        }
    }

    fun cancel(handle: Long) {
        if (isNativeLoaded && handle != 0L) {
            nativeCancel(handle)
        }
    }

    fun generateStream(
        handle: Long,
        prompt: String,
        systemPrompt: String,
        maxTokens: Int,
        temperature: Float,
        topP: Float,
        stopSequences: Array<String>,
        callback: NativeTokenCallback
    ): String {
        if (!isNativeLoaded || handle == 0L) {
            return """{"ok":false,"error":"Native llama session not loaded"}"""
        }
        return nativeGenerateStream(handle, prompt, systemPrompt, maxTokens, temperature, topP, stopSequences, callback)
    }

    fun computeEmbedding(handle: Long, text: String): FloatArray? {
        if (!isNativeLoaded || handle == 0L || text.isBlank()) return null
        return runCatching { nativeComputeEmbedding(handle, text) }.getOrNull()
    }

    internal fun parseCapabilitiesJson(raw: String): NativeLlamaCapabilities {
        val obj = MinimalJson.parseObject(raw)
        val devices = obj.objectArray("devices").map { d ->
            NativeLlamaDevice(
                name = d.str("name") ?: "unknown",
                description = d.str("description") ?: "",
                type = d.str("type") ?: "CPU",
                memoryFreeBytes = d.longOrNull("memoryFreeBytes") ?: 0L,
                memoryTotalBytes = d.longOrNull("memoryTotalBytes") ?: 0L
            )
        }
        return NativeLlamaCapabilities(
            libraryLoaded = true,
            version = obj.str("version") ?: "unknown",
            compiledWithVulkan = obj.bool("compiledWithVulkan"),
            supportsGpuOffload = obj.bool("supportsGpuOffload"),
            supportsMmap = obj.bool("supportsMmap"),
            vulkanDeviceCount = obj.intOrNull("vulkanDeviceCount") ?: 0,
            primaryGpuName = obj.str("primaryGpuName")?.takeIf { it.isNotBlank() },
            systemInfo = obj.str("systemInfo") ?: "",
            devices = devices
        )
    }

    internal fun parseLoadOutcomeJson(raw: String): NativeLoadOutcome {
        val obj = MinimalJson.parseObject(raw)
        return NativeLoadOutcome(
            ok = obj.bool("ok"),
            handle = obj.longOrNull("handle") ?: 0L,
            loadTimeMs = obj.longOrNull("loadTimeMs") ?: 0L,
            architecture = obj.str("architecture") ?: "unknown",
            modelName = obj.str("modelName")?.takeIf { it.isNotBlank() },
            quantization = obj.str("quantization") ?: "UNKNOWN",
            nCtx = obj.intOrNull("nCtx") ?: 0,
            nEmbd = obj.intOrNull("nEmbd") ?: 0,
            totalLayers = obj.intOrNull("totalLayers") ?: 0,
            offloadedLayers = obj.intOrNull("offloadedLayers") ?: 0,
            gpuDeviceName = obj.str("gpuDeviceName")?.takeIf { it.isNotBlank() },
            hasEncoder = obj.bool("hasEncoder"),
            hasDecoder = obj.bool("hasDecoder"),
            supportsThinking = obj.bool("supportsThinking"),
            error = obj.str("error")?.takeIf { it.isNotBlank() }
        )
    }
}

/**
 * Shared native model slot so switching between LLAMACPP_CPU and LLAMACPP_VULKAN
 * cleanly releases prior memory and never double-allocates large GGUF weights.
 */
internal object SharedNativeSessionSlot {
    val mutex = Mutex()
    val activeHandle = AtomicLong(0L)
    @Volatile var ownerEngineId: String? = null
    @Volatile var loadedModelId: String? = null
    @Volatile var loadedModelName: String? = null
    @Volatile var loadedArchitecture: String? = null
    @Volatile var loadedQuantization: String? = null
    @Volatile var supportsThinking: Boolean = false
    @Volatile var activeThreads: Int = 4
    @Volatile var contextCapacity: Int = 2048
    @Volatile var offloadedGpuLayers: Int = 0
    @Volatile var totalModelLayers: Int = 0
    @Volatile var gpuDeviceName: String? = null
    @Volatile var loadTimeMs: Long? = null
    @Volatile var actualGpuInferenceVerified: Boolean = false

    fun releaseLocked() {
        val h = activeHandle.getAndSet(0L)
        if (h != 0L) {
            NativeLlamaBridge.unloadModel(h)
        }
        ownerEngineId = null
        loadedModelId = null
        loadedModelName = null
        loadedArchitecture = null
        loadedQuantization = null
        supportsThinking = false
        offloadedGpuLayers = 0
        totalModelLayers = 0
        gpuDeviceName = null
        loadTimeMs = null
        actualGpuInferenceVerified = false
    }
}

/**
 * Real native ggml-org/llama.cpp InferenceEngine supporting ARM64 NEON/dotprod/i8mm CPU
 * and Vulkan GPU offloading (-DGGML_VULKAN=ON).
 */
class NativeLlamaEngine(
    override val engineId: String,
    override val displayName: String,
    private val forceCpuOnly: Boolean
) : InferenceEngine {

    private val cancelRequested = AtomicBoolean(false)

    @Volatile
    private var lastMetrics: InferenceMetrics = InferenceMetrics(
        backendLabel = if (forceCpuOnly) "llama.cpp CPU (ARM64 NEON/i8mm)" else "llama.cpp Vulkan GPU"
    )

    override suspend fun initialize(): Result<Unit> {
        val caps = NativeLlamaBridge.getCapabilities()
        if (!caps.libraryLoaded) {
            return Result.failure(IllegalStateException(caps.loadError ?: "libnexora_llama.so failed to load"))
        }
        if (!forceCpuOnly && (!caps.compiledWithVulkan || caps.vulkanDeviceCount <= 0)) {
            return Result.failure(
                IllegalStateException("llama.cpp Vulkan backend detected 0 Vulkan GPU devices on this runtime.")
            )
        }
        return Result.success(Unit)
    }

    override suspend fun loadModel(
        modelId: String,
        modelPath: String,
        config: ModelLoadConfig
    ): Result<RuntimeInfo> = SharedNativeSessionSlot.mutex.withLock {
        withContext(Dispatchers.IO) {
            runCatching {
                val file = File(modelPath)
                if (!file.exists() || !file.isFile) {
                    throw IllegalArgumentException("Model file not found: $modelPath")
                }

                // Release any previously loaded native model first
                SharedNativeSessionSlot.releaseLocked()

                val caps = NativeLlamaBridge.getCapabilities()
                if (!caps.libraryLoaded) {
                    throw IllegalStateException(caps.loadError ?: "Native libnexora_llama.so not loaded")
                }

                val requestedGpuLayers = if (forceCpuOnly) {
                    0
                } else {
                    // -1 = offload all layers, 0 = CPU only, >0 = exact layer count
                    if (config.gpuLayers == 0 && caps.vulkanDeviceCount > 0) -1 else config.gpuLayers
                }

                val threads = config.cpuThreads.coerceIn(1, Runtime.getRuntime().availableProcessors().coerceAtLeast(1))
                val outcome = NativeLlamaBridge.loadModel(
                    modelPath = file.canonicalPath,
                    nCtx = config.contextSize.coerceIn(256, 32768),
                    nThreads = threads,
                    nGpuLayers = requestedGpuLayers,
                    useMmap = config.useMmap,
                    embeddingMode = false
                )

                if (!outcome.ok || outcome.handle == 0L) {
                    throw IllegalStateException(outcome.error ?: "Native llama.cpp failed to load ${file.name}")
                }

                val modelLabel = outcome.modelName ?: file.nameWithoutExtension
                val actualOffloaded = outcome.offloadedLayers
                val actualGpuName = outcome.gpuDeviceName

                SharedNativeSessionSlot.activeHandle.set(outcome.handle)
                SharedNativeSessionSlot.ownerEngineId = engineId
                SharedNativeSessionSlot.loadedModelId = modelId
                SharedNativeSessionSlot.loadedModelName = modelLabel
                SharedNativeSessionSlot.loadedArchitecture = outcome.architecture
                SharedNativeSessionSlot.loadedQuantization = outcome.quantization
                SharedNativeSessionSlot.supportsThinking = outcome.supportsThinking
                SharedNativeSessionSlot.activeThreads = threads
                SharedNativeSessionSlot.contextCapacity = outcome.nCtx
                SharedNativeSessionSlot.offloadedGpuLayers = actualOffloaded
                SharedNativeSessionSlot.totalModelLayers = outcome.totalLayers
                SharedNativeSessionSlot.gpuDeviceName = actualGpuName
                SharedNativeSessionSlot.loadTimeMs = outcome.loadTimeMs
                SharedNativeSessionSlot.actualGpuInferenceVerified = false

                val backendLabel = buildBackendLabel(actualOffloaded, outcome.totalLayers, actualGpuName, threads)
                lastMetrics = InferenceMetrics(
                    modelLoadTimeMs = outcome.loadTimeMs,
                    contextCapacityTokens = outcome.nCtx,
                    backendLabel = backendLabel,
                    offloadedGpuLayers = actualOffloaded,
                    totalModelLayers = outcome.totalLayers
                )
                getRuntimeInfo()
            }
        }
    }

    override suspend fun unloadModel() {
        cancelGeneration()
        SharedNativeSessionSlot.mutex.withLock {
            SharedNativeSessionSlot.releaseLocked()
        }
    }

    override suspend fun generate(request: GenerationRequest): Result<GenerationResult> {
        val sb = StringBuilder()
        val thinkSb = StringBuilder()
        var finalMetrics = lastMetrics
        var finishReason = "stop"
        var errorMessage: String? = null

        streamGenerate(request).collect { event ->
            when (event) {
                is GenerationEvent.Token -> {
                    if (event.isThinking) thinkSb.append(event.text) else sb.append(event.text)
                }
                is GenerationEvent.Completed -> {
                    finalMetrics = event.metrics
                    finishReason = event.finishReason
                }
                is GenerationEvent.Error -> errorMessage = event.message
            }
        }
        return if (errorMessage != null) {
            Result.failure(IllegalStateException(errorMessage))
        } else {
            Result.success(
                GenerationResult(
                    text = sb.toString(),
                    thinkingText = thinkSb.toString().takeIf { it.isNotBlank() },
                    metrics = finalMetrics,
                    finishReason = finishReason
                )
            )
        }
    }

    override fun streamGenerate(request: GenerationRequest): Flow<GenerationEvent> = callbackFlow {
        val handle = SharedNativeSessionSlot.activeHandle.get()
        if (handle == 0L) {
            trySend(GenerationEvent.Error("No local model loaded. Open Models to load a GGUF file."))
            close()
            return@callbackFlow
        }

        cancelRequested.set(false)
        var inThinkingBlock = false
        val thinkEnabled = request.enableThinking && SharedNativeSessionSlot.supportsThinking

        val callback = object : NativeTokenCallback {
            override fun onToken(text: String, tokenId: Int): Boolean {
                if (cancelRequested.get() || isClosedForSend) return false
                if (thinkEnabled) {
                    if (text == "<think>") {
                        inThinkingBlock = true
                        return true
                    } else if (text == "</think>") {
                        inThinkingBlock = false
                        return true
                    }
                }
                trySend(GenerationEvent.Token(text = text, tokenId = tokenId, isThinking = inThinkingBlock))
                return !cancelRequested.get()
            }
        }

        val rawJson = NativeLlamaBridge.generateStream(
            handle = handle,
            prompt = request.prompt,
            systemPrompt = request.systemPrompt.orEmpty(),
            maxTokens = request.maxTokens.coerceIn(1, 4096),
            temperature = request.temperature,
            topP = request.topP,
            stopSequences = request.stopSequences.toTypedArray(),
            callback = callback
        )

        val obj = MinimalJson.parseObject(rawJson)
        if (!obj.bool("ok")) {
            trySend(GenerationEvent.Error(obj.str("error") ?: "Native llama.cpp generation error"))
        } else {
            val promptTokens = obj.intOrNull("promptTokens") ?: 0
            val genTokens = obj.intOrNull("generatedTokens") ?: 0
            val promptEvalMs = (obj.longOrNull("promptEvalMs") ?: 1L).coerceAtLeast(1L)
            val genMs = (obj.longOrNull("generationMs") ?: 1L).coerceAtLeast(1L)
            val ttftMs = (obj.longOrNull("ttftMs") ?: promptEvalMs).coerceAtLeast(1L)
            val ctxUsed = obj.intOrNull("contextUsed") ?: 0
            val ctxCap = obj.intOrNull("contextCapacity") ?: SharedNativeSessionSlot.contextCapacity
            val offloaded = obj.intOrNull("offloadedLayers") ?: SharedNativeSessionSlot.offloadedGpuLayers
            val totalLayers = obj.intOrNull("totalLayers") ?: SharedNativeSessionSlot.totalModelLayers
            val gpuName = obj.str("gpuDeviceName")?.takeIf { it.isNotBlank() } ?: SharedNativeSessionSlot.gpuDeviceName
            val finishReason = obj.str("finishReason") ?: "stop"

            if (offloaded > 0 && genTokens > 0) {
                SharedNativeSessionSlot.actualGpuInferenceVerified = true
            }

            val promptTokPerSec = if (promptTokens > 0) (promptTokens * 1000f) / promptEvalMs.toFloat() else null
            val decodeTokPerSec = if (genTokens > 0) (genTokens * 1000f) / genMs.toFloat() else 0f

            val metrics = InferenceMetrics(
                modelLoadTimeMs = SharedNativeSessionSlot.loadTimeMs,
                promptTokens = promptTokens,
                promptEvalTimeMs = promptEvalMs,
                promptTokensPerSec = promptTokPerSec,
                timeToFirstTokenMs = ttftMs,
                generatedTokens = genTokens,
                generationTimeMs = genMs,
                tokensPerSec = decodeTokPerSec,
                contextUsedTokens = ctxUsed,
                contextCapacityTokens = ctxCap,
                backendLabel = buildBackendLabel(offloaded, totalLayers, gpuName, SharedNativeSessionSlot.activeThreads),
                offloadedGpuLayers = offloaded,
                totalModelLayers = totalLayers
            )
            lastMetrics = metrics
            trySend(GenerationEvent.Completed(metrics = metrics, finishReason = finishReason))
        }

        close()
        awaitClose {
            cancelGeneration()
        }
    }.flowOn(Dispatchers.Default)

    override fun cancelGeneration() {
        cancelRequested.set(true)
        val h = SharedNativeSessionSlot.activeHandle.get()
        if (h != 0L) {
            NativeLlamaBridge.cancel(h)
        }
    }

    override fun getRuntimeInfo(): RuntimeInfo {
        val caps = NativeLlamaBridge.getCapabilities()
        val isMine = SharedNativeSessionSlot.activeHandle.get() != 0L &&
            SharedNativeSessionSlot.ownerEngineId == engineId
        val available = if (forceCpuOnly) {
            caps.libraryLoaded
        } else {
            caps.libraryLoaded && caps.compiledWithVulkan && caps.vulkanDeviceCount > 0
        }
        val reason = when {
            !caps.libraryLoaded -> caps.loadError ?: "libnexora_llama.so not loaded on this ABI"
            forceCpuOnly -> "Native llama.cpp ${caps.version} CPU ready (ARM64 NEON/dotprod/i8mm, all GGUF quants & archs)"
            caps.compiledWithVulkan && caps.vulkanDeviceCount > 0 ->
                "Native llama.cpp ${caps.version} Vulkan GPU ready (${caps.primaryGpuName ?: "${caps.vulkanDeviceCount} device(s)"})"
            else -> "llama.cpp compiled without active Vulkan GPU device on this runtime (${caps.vulkanDeviceCount} Vulkan devices)"
        }
        return RuntimeInfo(
            engineId = engineId,
            displayName = displayName,
            backendType = if (forceCpuOnly) "CPU" else "VULKAN_GPU",
            isAvailable = available,
            availabilityReason = reason,
            loadedModelId = if (isMine) SharedNativeSessionSlot.loadedModelId else null,
            loadedModelName = if (isMine) SharedNativeSessionSlot.loadedModelName else null,
            loadedArchitecture = if (isMine) SharedNativeSessionSlot.loadedArchitecture else null,
            loadedQuantization = if (isMine) SharedNativeSessionSlot.loadedQuantization else null,
            supportsThinking = if (isMine) SharedNativeSessionSlot.supportsThinking else false,
            activeThreads = if (isMine) SharedNativeSessionSlot.activeThreads else Runtime.getRuntime().availableProcessors().coerceIn(2, 6),
            contextCapacity = if (isMine) SharedNativeSessionSlot.contextCapacity else 2048,
            offloadedGpuLayers = if (isMine) SharedNativeSessionSlot.offloadedGpuLayers else 0,
            totalModelLayers = if (isMine) SharedNativeSessionSlot.totalModelLayers else 0,
            gpuDeviceName = if (isMine) SharedNativeSessionSlot.gpuDeviceName else caps.primaryGpuName
        )
    }

    override fun getPerformanceMetrics(): InferenceMetrics = lastMetrics

    override suspend fun shutdown() {
        unloadModel()
    }

    private fun buildBackendLabel(
        offloadedLayers: Int,
        totalLayers: Int,
        gpuName: String?,
        threads: Int
    ): String {
        return if (offloadedLayers > 0) {
            val gpuShort = gpuName?.take(24) ?: "Vulkan GPU"
            "llama.cpp Vulkan ($gpuShort • $offloadedLayers/$totalLayers layers)"
        } else {
            "llama.cpp CPU (${threads}T • NEON/i8mm)"
        }
    }
}
