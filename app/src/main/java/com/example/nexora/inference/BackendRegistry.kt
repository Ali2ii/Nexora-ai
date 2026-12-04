package com.example.nexora.inference

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/**
 * Honest backend registry managing replaceable InferenceEngine adapters.
 * Wires LLAMACPP_CPU and LLAMACPP_VULKAN to real native libnexora_llama.so whenever loaded,
 * keeping KotlinGgufCpuEngine as a last-resort fallback.
 * Never reports GPU or NPU acceleration as active unless the native runtime confirms it.
 */
class BackendRegistry(
    private val onRuntimeLog: ((level: String, category: String, message: String) -> Unit)? = null
) {
    val kotlinCpuEngine = KotlinGgufCpuEngine()

    val nativeCapabilities: NativeLlamaCapabilities
        get() = NativeLlamaBridge.getCapabilities()

    val nativeLlamaLoaded: Boolean
        get() = NativeLlamaBridge.isNativeLoaded && nativeCapabilities.libraryLoaded

    val nativeVulkanAvailable: Boolean
        get() = nativeLlamaLoaded && nativeCapabilities.compiledWithVulkan && nativeCapabilities.vulkanDeviceCount > 0

    @Volatile
    var lastVulkanFallbackReason: String? = null
        private set

    val nativeLlamaCpuEngine: InferenceEngine = if (NativeLlamaBridge.isNativeLoaded) {
        NativeLlamaEngine(
            engineId = "LLAMACPP_CPU",
            displayName = "llama.cpp Native CPU (ARM64 NEON/i8mm)",
            forceCpuOnly = true
        )
    } else {
        UnavailableBackendAdapter(
            engineId = "LLAMACPP_CPU",
            displayName = "llama.cpp Native CPU (NDK JNI)",
            backendType = "CPU",
            reason = "libnexora_llama.so could not load on this ABI (${nativeCapabilities.loadError ?: "unsupported ABI"})."
        )
    }

    val nativeLlamaVulkanEngine: InferenceEngine = if (NativeLlamaBridge.isNativeLoaded) {
        NativeLlamaEngine(
            engineId = "LLAMACPP_VULKAN",
            displayName = "llama.cpp Vulkan GPU",
            forceCpuOnly = false,
            onVulkanFallback = { stage, vulkanError ->
                handleVulkanFallback(stage, vulkanError)
            }
        )
    } else {
        UnavailableBackendAdapter(
            engineId = "LLAMACPP_VULKAN",
            displayName = "llama.cpp Vulkan GPU",
            backendType = "VULKAN_GPU",
            reason = "libnexora_llama.so could not load on this ABI (${nativeCapabilities.loadError ?: "unsupported ABI"})."
        )
    }

    val experimentalAdapters: List<InferenceEngine> = listOf(
        UnavailableBackendAdapter(
            engineId = "MLC_OPENCL",
            displayName = "MLC LLM OpenCL Runtime",
            backendType = "OPENCL_GPU",
            reason = "Blocked by Android 16 linker policy (use Vulkan GPU instead)"
        ),
        UnavailableBackendAdapter(
            engineId = "MEDIATEK_NPU",
            displayName = "LiteRT / MediaTek NeuroPilot NPU",
            backendType = "NPU",
            reason = "NPU/NNAPI acceleration applies to .tflite (LiteRT) models. .gguf LLMs execute on CPU (NEON/i8mm) or Vulkan GPU."
        )
    )

    @Volatile
    var preferredMode: String = "AUTO"
        private set

    @Volatile
    var activeEngine: InferenceEngine = resolveAutoEngine()
        private set

    /**
     * True only when native llama.cpp Vulkan is compiled, detected a real Vulkan device,
     * and either is active or has confirmed >0 offloaded GPU layers.
     */
    val nativeVulkanActive: Boolean
        get() = nativeVulkanAvailable && (activeEngine.engineId == "LLAMACPP_VULKAN" || actualOffloadedLayers > 0)

    val actualOffloadedLayers: Int
        get() = SharedNativeSessionSlot.offloadedGpuLayers

    val actualTotalLayers: Int
        get() = SharedNativeSessionSlot.totalModelLayers

    val actualGpuInferenceVerified: Boolean
        get() = SharedNativeSessionSlot.actualGpuInferenceVerified

    val actualGpuDeviceName: String?
        get() = SharedNativeSessionSlot.gpuDeviceName ?: nativeCapabilities.primaryGpuName

    internal fun handleVulkanFallback(stage: String, vulkanError: String) {
        lastVulkanFallbackReason = vulkanError
        if (nativeLlamaLoaded) {
            activeEngine = nativeLlamaCpuEngine
        }
        onRuntimeLog?.invoke(
            "WARN",
            "VULKAN",
            "Vulkan GPU $stage failed: $vulkanError — automatically retrying on LLAMACPP_CPU"
        )
    }

    fun clearLastVulkanFallback() {
        lastVulkanFallbackReason = null
    }

    private fun resolveAutoEngine(): InferenceEngine = when {
        nativeVulkanAvailable -> nativeLlamaVulkanEngine
        nativeLlamaLoaded -> nativeLlamaCpuEngine
        else -> kotlinCpuEngine
    }

    fun allRuntimeInfos(): List<RuntimeInfo> = listOf(
        nativeLlamaVulkanEngine.getRuntimeInfo(),
        nativeLlamaCpuEngine.getRuntimeInfo(),
        kotlinCpuEngine.getRuntimeInfo()
    ) + experimentalAdapters.map { it.getRuntimeInfo() }

    fun selectBackendMode(mode: String): Result<InferenceEngine> {
        val normalized = mode.uppercase()
        preferredMode = normalized
        return when (normalized) {
            "AUTO" -> {
                val chosen = resolveAutoEngine()
                activeEngine = chosen
                Result.success(chosen)
            }
            "LLAMACPP_VULKAN" -> {
                if (nativeVulkanAvailable) {
                    activeEngine = nativeLlamaVulkanEngine
                    Result.success(nativeLlamaVulkanEngine)
                } else {
                    Result.failure(IllegalStateException(nativeLlamaVulkanEngine.getRuntimeInfo().availabilityReason))
                }
            }
            "LLAMACPP_CPU" -> {
                if (nativeLlamaLoaded) {
                    activeEngine = nativeLlamaCpuEngine
                    Result.success(nativeLlamaCpuEngine)
                } else {
                    Result.failure(IllegalStateException(nativeLlamaCpuEngine.getRuntimeInfo().availabilityReason))
                }
            }
            "CPU_KOTLIN" -> {
                activeEngine = kotlinCpuEngine
                Result.success(kotlinCpuEngine)
            }
            else -> {
                val adapter = experimentalAdapters.firstOrNull { it.engineId == normalized }
                    ?: return Result.failure(IllegalArgumentException("Unknown engine: $mode"))
                Result.failure(IllegalStateException(adapter.getRuntimeInfo().availabilityReason))
            }
        }
    }

    fun selectEngine(engineId: String): Result<InferenceEngine> = selectBackendMode(engineId)
}

private class UnavailableBackendAdapter(
    override val engineId: String,
    override val displayName: String,
    private val backendType: String,
    private val reason: String
) : InferenceEngine {
    override suspend fun initialize(): Result<Unit> = Result.failure(IllegalStateException(reason))
    override suspend fun loadModel(modelId: String, modelPath: String, config: ModelLoadConfig): Result<RuntimeInfo> =
        Result.failure(IllegalStateException(reason))
    override suspend fun unloadModel() {}
    override suspend fun generate(request: GenerationRequest): Result<GenerationResult> =
        Result.failure(IllegalStateException(reason))
    override fun streamGenerate(request: GenerationRequest): Flow<GenerationEvent> =
        flowOf(GenerationEvent.Error(reason))
    override fun cancelGeneration() {}
    override fun getRuntimeInfo(): RuntimeInfo = RuntimeInfo(
        engineId = engineId,
        displayName = displayName,
        backendType = backendType,
        isAvailable = false,
        availabilityReason = reason,
        loadedModelId = null,
        loadedModelName = null,
        loadedArchitecture = null,
        loadedQuantization = null,
        supportsThinking = false,
        activeThreads = 0,
        contextCapacity = 0
    )
    override fun getPerformanceMetrics(): InferenceMetrics = InferenceMetrics(backendLabel = displayName)
    override suspend fun shutdown() {}
}
