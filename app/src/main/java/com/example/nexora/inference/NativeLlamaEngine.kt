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
    val loadError: String? = null,
    val requiresCoopMatrix: Boolean = false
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
    val error: String?,
    val vulkanError: Boolean = false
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
        return runCatching {
            parseLoadOutcomeJson(
                nativeLoadModel(modelPath, nCtx, nThreads, nGpuLayers, useMmap, embeddingMode)
            )
        }.getOrElse { err ->
            NativeLoadOutcome(
                ok = false, handle = 0L, loadTimeMs = 0L, architecture = "unknown",
                modelName = null, quantization = "UNKNOWN", nCtx = 0, nEmbd = 0,
                totalLayers = 0, offloadedLayers = 0, gpuDeviceName = null,
                hasEncoder = false, hasDecoder = false, supportsThinking = false,
                error = err.message ?: err.javaClass.simpleName,
                vulkanError = nGpuLayers != 0
            )
        }
    }

    fun unloadModel(handle: Long) {
        if (isNativeLoaded && handle != 0L) {
            runCatching { nativeUnloadModel(handle) }
        }
    }

    fun cancel(handle: Long) {
        if (isNativeLoaded && handle != 0L) {
            runCatching { nativeCancel(handle) }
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
            return """{"ok":false,"vulkanError":false,"error":"Native llama session not loaded"}"""
        }
        return runCatching {
            nativeGenerateStream(handle, prompt, systemPrompt, maxTokens, temperature, topP, stopSequences, callback)
        }.getOrElse { err ->
            val msg = (err.message ?: err.javaClass.simpleName).replace("\\", "\\\\").replace("\"", "\\\"")
            """{"ok":false,"vulkanError":true,"error":"$msg"}"""
        }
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
            devices = devices,
            requiresCoopMatrix = obj.bool("requiresCoopMatrix")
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
            error = obj.str("error")?.takeIf { it.isNotBlank() },
            vulkanError = obj.bool("vulkanError")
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
    @Volatile var loadedModelPath: String? = null
    @Volatile var loadedModelName: String? = null
    @Volatile var loadedArchitecture: String? = null
    @Volatile var loadedQuantization: String? = null
    @Volatile var lastLoadConfig: ModelLoadConfig? = null
    @Volatile var supportsThinking: Boolean = false
    @Volatile var activeThreads: Int = 4
    @Volatile var contextCapacity: Int = 2048
    @Volatile var offloadedGpuLayers: Int = 0
    @Volatile var totalModelLayers: Int = 0
    @Volatile var gpuDeviceName: String? = null
    @Volatile var loadTimeMs: Long? = null
    @Volatile var actualGpuInferenceVerified: Boolean = false
    @Volatile var lastVulkanFallbackError: String? = null

    fun releaseLocked() {
        val h = activeHandle.getAndSet(0L)
        if (h != 0L) {
            NativeLlamaBridge.unloadModel(h)
        }
        ownerEngineId = null
        loadedModelId = null
        loadedModelPath = null
        loadedModelName = null
        loadedArchitecture = null
        loadedQuantization = null
        lastLoadConfig = null
        supportsThinking = false
        offloadedGpuLayers = 0
        totalModelLayers = 0
        gpuDeviceName = null
        loadTimeMs = null
        actualGpuInferenceVerified = false
    }
}

/**
 * Pure-Kotlin helper coordinating Vulkan GPU load attempts with automatic CPU fallback
 * so driver/OOM/shader failures on Mali-G615 never crash the app.
 */
internal object VulkanCpuFallbackCoordinator {
    data class LoadWithFallbackResult(
        val outcome: NativeLoadOutcome,
        val fellBackToCpu: Boolean,
        val vulkanError: String?
    )

    fun loadWithOptionalCpuFallback(
        requestedGpuLayers: Int,
        attemptLoad: (gpuLayers: Int) -> NativeLoadOutcome,
        onVulkanFallback: ((stage: String, vulkanError: String) -> Unit)? = null
    ): LoadWithFallbackResult {
        val primary = attemptLoad(requestedGpuLayers)
        if (primary.ok && primary.handle != 0L) {
            return LoadWithFallbackResult(outcome = primary, fellBackToCpu = false, vulkanError = null)
        }
        if (requestedGpuLayers == 0) {
            return LoadWithFallbackResult(outcome = primary, fellBackToCpu = false, vulkanError = null)
        }

        val vkErr = primary.error ?: "Vulkan GPU model load failed (driver/OOM/shader error)"
        onVulkanFallback?.invoke("model_load", vkErr)
        val cpuRetry = attemptLoad(0)
        return LoadWithFallbackResult(
            outcome = cpuRetry,
            fellBackToCpu = cpuRetry.ok && cpuRetry.handle != 0L,
            vulkanError = vkErr
        )
    }
}

/**
 * Pure, testable execution configuration rules for NativeLlamaEngine:
 * - Defaults decode threads to 4 (targeting the 4 Cortex-A715 performance cores on Dimensity 8300 Ultra)
 * - Strictly honors gpuLayers == 0 (Pure Native CPU) without overriding to -1
 */
object NativeLlamaConfigPolicy {
    const val DEFAULT_DECODE_THREADS = 4

    fun resolveDecodeThreads(configuredThreads: Int, availableProcessors: Int): Int {
        val maxCores = availableProcessors.coerceAtLeast(1)
        val requested = if (configuredThreads <= 0) DEFAULT_DECODE_THREADS else configuredThreads
        return requested.coerceIn(1, maxCores)
    }

    fun resolveDefaultActiveThreads(availableProcessors: Int): Int {
        return DEFAULT_DECODE_THREADS.coerceAtMost(availableProcessors.coerceAtLeast(1))
    }

    fun resolveRequestedGpuLayers(
        forceCpuOnly: Boolean,
        configuredGpuLayers: Int,
        vulkanAvailable: Boolean
    ): Int {
        if (forceCpuOnly || !vulkanAvailable) return 0
        return when {
            configuredGpuLayers < 0 -> -1
            configuredGpuLayers == 0 -> 0
            else -> configuredGpuLayers
        }
    }
}

/**
 * Real native ggml-org/llama.cpp InferenceEngine supporting ARM64 NEON/dotprod/i8mm CPU
 * and Vulkan GPU offloading (-DGGML_VULKAN=ON) without requiring VK_KHR_cooperative_matrix,
 * with automatic fallback to LLAMACPP_CPU on Vulkan driver/OOM/shader errors.
 */
class NativeLlamaEngine(
    override val engineId: String,
    override val displayName: String,
    private val forceCpuOnly: Boolean,
    private val onVulkanFallback: ((stage: String, vulkanError: String) -> Unit)? = null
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

                val requestedGpuLayers = NativeLlamaConfigPolicy.resolveRequestedGpuLayers(
                    forceCpuOnly = forceCpuOnly,
                    configuredGpuLayers = config.gpuLayers,
                    vulkanAvailable = caps.vulkanDeviceCount > 0
                )

                val threads = NativeLlamaConfigPolicy.resolveDecodeThreads(
                    configuredThreads = config.cpuThreads,
                    availableProcessors = Runtime.getRuntime().availableProcessors()
                )
                val safeCtx = config.contextSize.coerceIn(256, 32768)
                val loadResult = VulkanCpuFallbackCoordinator.loadWithOptionalCpuFallback(
                    requestedGpuLayers = requestedGpuLayers,
                    attemptLoad = { ngl ->
                        NativeLlamaBridge.loadModel(
                            modelPath = file.canonicalPath,
                            nCtx = safeCtx,
                            nThreads = threads,
                            nGpuLayers = ngl,
                            useMmap = config.useMmap,
                            embeddingMode = false
                        )
                    },
                    onVulkanFallback = onVulkanFallback
                )
                val outcome = loadResult.outcome

                if (!outcome.ok || outcome.handle == 0L) {
                    val errText = if (loadResult.vulkanError != null) {
                        "Vulkan failed (${loadResult.vulkanError}) and CPU fallback failed (${outcome.error ?: "unknown"})"
                    } else {
                        outcome.error ?: "Native llama.cpp failed to load ${file.name}"
                    }
                    throw IllegalStateException(errText)
                }

                val modelLabel = outcome.modelName ?: file.nameWithoutExtension
                val actualOffloaded = if (loadResult.fellBackToCpu) 0 else outcome.offloadedLayers
                val actualGpuName = if (actualOffloaded > 0) outcome.gpuDeviceName else null
                val effectiveOwner = if (loadResult.fellBackToCpu) "LLAMACPP_CPU" else engineId

                SharedNativeSessionSlot.activeHandle.set(outcome.handle)
                SharedNativeSessionSlot.ownerEngineId = effectiveOwner
                SharedNativeSessionSlot.loadedModelId = modelId
                SharedNativeSessionSlot.loadedModelPath = file.canonicalPath
                SharedNativeSessionSlot.loadedModelName = modelLabel
                SharedNativeSessionSlot.loadedArchitecture = outcome.architecture
                SharedNativeSessionSlot.loadedQuantization = outcome.quantization
                SharedNativeSessionSlot.lastLoadConfig = config.copy(gpuLayers = if (loadResult.fellBackToCpu) 0 else requestedGpuLayers)
                SharedNativeSessionSlot.supportsThinking = outcome.supportsThinking
                SharedNativeSessionSlot.activeThreads = threads
                SharedNativeSessionSlot.contextCapacity = outcome.nCtx
                SharedNativeSessionSlot.offloadedGpuLayers = actualOffloaded
                SharedNativeSessionSlot.totalModelLayers = outcome.totalLayers
                SharedNativeSessionSlot.gpuDeviceName = actualGpuName
                SharedNativeSessionSlot.loadTimeMs = outcome.loadTimeMs
                SharedNativeSessionSlot.actualGpuInferenceVerified = false
                SharedNativeSessionSlot.lastVulkanFallbackError = if (loadResult.fellBackToCpu) loadResult.vulkanError else null

                val backendLabel = buildBackendLabel(
                    offloadedLayers = actualOffloaded,
                    totalLayers = outcome.totalLayers,
                    gpuName = actualGpuName,
                    threads = threads,
                    fellBackFromVulkan = loadResult.fellBackToCpu
                )
                lastMetrics = InferenceMetrics(
                    modelLoadTimeMs = outcome.loadTimeMs,
                    contextCapacityTokens = outcome.nCtx,
                    backendLabel = backendLabel,
                    offloadedGpuLayers = actualOffloaded,
                    totalModelLayers = outcome.totalLayers
                )
                if (loadResult.fellBackToCpu) {
                    RuntimeInfo(
                        engineId = "LLAMACPP_CPU",
                        displayName = "llama.cpp Native CPU (Vulkan fallback)",
                        backendType = "CPU",
                        isAvailable = true,
                        availabilityReason = "Automatically fell back to LLAMACPP_CPU after Vulkan error: ${loadResult.vulkanError}",
                        loadedModelId = modelId,
                        loadedModelName = modelLabel,
                        loadedArchitecture = outcome.architecture,
                        loadedQuantization = outcome.quantization,
                        supportsThinking = outcome.supportsThinking,
                        activeThreads = threads,
                        contextCapacity = outcome.nCtx,
                        offloadedGpuLayers = 0,
                        totalModelLayers = outcome.totalLayers,
                        gpuDeviceName = null
                    )
                } else {
                    getRuntimeInfo()
                }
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
        var emittedTokens = 0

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
                emittedTokens++
                trySend(GenerationEvent.Token(text = text, tokenId = tokenId, isThinking = inThinkingBlock))
                return !cancelRequested.get()
            }
        }

        val hadGpuOffload = SharedNativeSessionSlot.offloadedGpuLayers > 0
        var rawJson = NativeLlamaBridge.generateStream(
            handle = handle,
            prompt = request.prompt,
            systemPrompt = request.systemPrompt.orEmpty(),
            maxTokens = request.maxTokens.coerceIn(1, 4096),
            temperature = request.temperature,
            topP = request.topP,
            stopSequences = request.stopSequences.toTypedArray(),
            callback = callback
        )

        var obj = MinimalJson.parseObject(rawJson)
        var fellBackDuringStream = false

        // Safe Vulkan -> LLAMACPP_CPU runtime fallback if GPU decode/shader/OOM fails
        if (!obj.bool("ok") && (hadGpuOffload || obj.bool("vulkanError"))) {
            val vulkanErr = obj.str("error") ?: "Vulkan GPU runtime execution failed"
            onVulkanFallback?.invoke("inference", vulkanErr)

            val savedModelId = SharedNativeSessionSlot.loadedModelId
            val savedModelPath = SharedNativeSessionSlot.loadedModelPath
            val savedCfg = SharedNativeSessionSlot.lastLoadConfig
            if (savedModelId != null && savedModelPath != null && savedCfg != null) {
                val cpuHandle = SharedNativeSessionSlot.mutex.withLock {
                    SharedNativeSessionSlot.releaseLocked()
                    val threads = NativeLlamaConfigPolicy.resolveDecodeThreads(
                        configuredThreads = savedCfg.cpuThreads,
                        availableProcessors = Runtime.getRuntime().availableProcessors()
                    )
                    val cpuOutcome = NativeLlamaBridge.loadModel(
                        modelPath = savedModelPath,
                        nCtx = savedCfg.contextSize.coerceIn(256, 32768),
                        nThreads = threads,
                        nGpuLayers = 0,
                        useMmap = savedCfg.useMmap,
                        embeddingMode = false
                    )
                    if (cpuOutcome.ok && cpuOutcome.handle != 0L) {
                        SharedNativeSessionSlot.activeHandle.set(cpuOutcome.handle)
                        SharedNativeSessionSlot.ownerEngineId = "LLAMACPP_CPU"
                        SharedNativeSessionSlot.loadedModelId = savedModelId
                        SharedNativeSessionSlot.loadedModelPath = savedModelPath
                        SharedNativeSessionSlot.loadedModelName = cpuOutcome.modelName ?: File(savedModelPath).nameWithoutExtension
                        SharedNativeSessionSlot.loadedArchitecture = cpuOutcome.architecture
                        SharedNativeSessionSlot.loadedQuantization = cpuOutcome.quantization
                        SharedNativeSessionSlot.lastLoadConfig = savedCfg.copy(gpuLayers = 0)
                        SharedNativeSessionSlot.supportsThinking = cpuOutcome.supportsThinking
                        SharedNativeSessionSlot.activeThreads = threads
                        SharedNativeSessionSlot.contextCapacity = cpuOutcome.nCtx
                        SharedNativeSessionSlot.offloadedGpuLayers = 0
                        SharedNativeSessionSlot.totalModelLayers = cpuOutcome.totalLayers
                        SharedNativeSessionSlot.gpuDeviceName = null
                        SharedNativeSessionSlot.loadTimeMs = cpuOutcome.loadTimeMs
                        SharedNativeSessionSlot.actualGpuInferenceVerified = false
                        SharedNativeSessionSlot.lastVulkanFallbackError = vulkanErr
                        cpuOutcome.handle
                    } else {
                        0L
                    }
                }

                if (cpuHandle != 0L) {
                    fellBackDuringStream = true
                    if (emittedTokens > 0) {
                        trySend(
                            GenerationEvent.Token(
                                text = "\n\n[Vulkan GPU error — automatically switched to Native CPU]\n",
                                tokenId = -1,
                                isThinking = false
                            )
                        )
                    }
                    inThinkingBlock = false
                    rawJson = NativeLlamaBridge.generateStream(
                        handle = cpuHandle,
                        prompt = request.prompt,
                        systemPrompt = request.systemPrompt.orEmpty(),
                        maxTokens = request.maxTokens.coerceIn(1, 4096),
                        temperature = request.temperature,
                        topP = request.topP,
                        stopSequences = request.stopSequences.toTypedArray(),
                        callback = callback
                    )
                    obj = MinimalJson.parseObject(rawJson)
                }
            }
        }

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
            val offloaded = if (fellBackDuringStream) 0 else (obj.intOrNull("offloadedLayers") ?: SharedNativeSessionSlot.offloadedGpuLayers)
            val totalLayers = obj.intOrNull("totalLayers") ?: SharedNativeSessionSlot.totalModelLayers
            val gpuName = if (offloaded > 0) {
                obj.str("gpuDeviceName")?.takeIf { it.isNotBlank() } ?: SharedNativeSessionSlot.gpuDeviceName
            } else null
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
                backendLabel = buildBackendLabel(
                    offloadedLayers = offloaded,
                    totalLayers = totalLayers,
                    gpuName = gpuName,
                    threads = SharedNativeSessionSlot.activeThreads,
                    fellBackFromVulkan = fellBackDuringStream || SharedNativeSessionSlot.lastVulkanFallbackError != null
                ),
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
                "Native llama.cpp ${caps.version} Vulkan GPU ready (${caps.primaryGpuName ?: "${caps.vulkanDeviceCount} device(s)"}; coopMatrix not required, safe CPU fallback active)"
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
            activeThreads = if (isMine) SharedNativeSessionSlot.activeThreads else NativeLlamaConfigPolicy.resolveDefaultActiveThreads(Runtime.getRuntime().availableProcessors()),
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
        threads: Int,
        fellBackFromVulkan: Boolean = false
    ): String {
        return if (offloadedLayers > 0) {
            val gpuShort = gpuName?.take(24) ?: "Vulkan GPU"
            val modeTag = if (totalLayers > 0 && offloadedLayers >= totalLayers) "Full GPU" else "Hybrid"
            "llama.cpp Vulkan ($gpuShort • $offloadedLayers/$totalLayers $modeTag • ${threads}T)"
        } else if (fellBackFromVulkan) {
            "llama.cpp CPU (${threads}T • Vulkan fallback)"
        } else {
            val layerSuffix = if (totalLayers > 0) " • 0/$totalLayers GPU" else ""
            "llama.cpp CPU (${threads}T$layerSuffix • NEON/i8mm)"
        }
    }
}
