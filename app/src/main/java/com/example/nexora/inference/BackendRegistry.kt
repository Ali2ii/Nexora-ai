package com.example.nexora.inference

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/**
 * Honest backend registry managing replaceable InferenceEngine adapters.
 * Never reports GPU or NPU acceleration as active unless the native runtime confirms it.
 */
class BackendRegistry {
    val kotlinCpuEngine = KotlinGgufCpuEngine()

    val nativeLlamaLoaded: Boolean = runCatching {
        System.loadLibrary("nexora_llama")
        true
    }.getOrDefault(false)

    val nativeVulkanActive: Boolean = false

    val unavailableAdapters: List<InferenceEngine> = listOf(
        UnavailableBackendAdapter(
            engineId = "LLAMACPP_CPU",
            displayName = "llama.cpp Native CPU (NDK JNI)",
            backendType = "CPU",
            reason = "Native libnexora_llama.so is not bundled in this build. Compile ggml-org/llama.cpp with Android NDK (ARM64 NEON/i8mm) for K-quant and multi-architecture support."
        ),
        UnavailableBackendAdapter(
            engineId = "LLAMACPP_VULKAN",
            displayName = "llama.cpp Vulkan GPU (Mali-G615)",
            backendType = "VULKAN_GPU",
            reason = "Requires native llama.cpp compiled with -DGGML_VULKAN=ON and physical Mali-G615 driver validation. Never simulated."
        ),
        UnavailableBackendAdapter(
            engineId = "MLC_OPENCL",
            displayName = "MLC LLM OpenCL Runtime",
            backendType = "OPENCL_GPU",
            reason = "Requires TVM-compiled MLC model artifacts and libOpenCL.so vendor access verification on physical hardware."
        ),
        UnavailableBackendAdapter(
            engineId = "MEDIATEK_NPU",
            displayName = "LiteRT / MediaTek NeuroPilot NPU",
            backendType = "NPU",
            reason = "MediaTek Dimensity 8300 Ultra NeuroPilot NPU delegate is disabled until verified on physical POCO X6 Pro hardware."
        )
    )

    @Volatile
    var activeEngine: InferenceEngine = kotlinCpuEngine
        private set

    fun allRuntimeInfos(): List<RuntimeInfo> =
        listOf(kotlinCpuEngine.getRuntimeInfo()) + unavailableAdapters.map { it.getRuntimeInfo() }

    fun selectEngine(engineId: String): Result<InferenceEngine> {
        if (engineId == kotlinCpuEngine.engineId) {
            activeEngine = kotlinCpuEngine
            return Result.success(kotlinCpuEngine)
        }
        val adapter = unavailableAdapters.firstOrNull { it.engineId == engineId }
            ?: return Result.failure(IllegalArgumentException("Unknown engine: $engineId"))
        return Result.failure(IllegalStateException(adapter.getRuntimeInfo().availabilityReason))
    }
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
