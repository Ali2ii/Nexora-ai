package com.example.nexora.inference

import kotlinx.coroutines.flow.Flow

data class ModelLoadConfig(
    val contextSize: Int = 2048,
    val cpuThreads: Int = 4,
    val gpuLayers: Int = 0,
    val useMmap: Boolean = true
)

data class GenerationRequest(
    val prompt: String,
    val systemPrompt: String? = null,
    val maxTokens: Int = 256,
    val temperature: Float = 0.7f,
    val topP: Float = 0.9f,
    val stopSequences: List<String> = listOf("</s>", "<|im_end|>", "<|eot_id|>"),
    val enableThinking: Boolean = false
)

sealed interface GenerationEvent {
    data class Token(val text: String, val tokenId: Int, val isThinking: Boolean = false) : GenerationEvent
    data class Completed(val metrics: InferenceMetrics, val finishReason: String) : GenerationEvent
    data class Error(val message: String) : GenerationEvent
}

data class RuntimeInfo(
    val engineId: String,
    val displayName: String,
    val backendType: String, // "CPU", "VULKAN_GPU", "OPENCL_GPU", "NPU"
    val isAvailable: Boolean,
    val availabilityReason: String,
    val loadedModelId: String?,
    val loadedModelName: String?,
    val loadedArchitecture: String?,
    val loadedQuantization: String?,
    val supportsThinking: Boolean,
    val activeThreads: Int,
    val contextCapacity: Int,
    val offloadedGpuLayers: Int = 0,
    val totalModelLayers: Int = 0,
    val gpuDeviceName: String? = null
)

data class InferenceMetrics(
    val modelLoadTimeMs: Long? = null,
    val promptTokens: Int = 0,
    val promptEvalTimeMs: Long = 0L,
    val promptTokensPerSec: Float? = null,
    val timeToFirstTokenMs: Long? = null,
    val generatedTokens: Int = 0,
    val generationTimeMs: Long = 0L,
    val tokensPerSec: Float? = null,
    val contextUsedTokens: Int = 0,
    val contextCapacityTokens: Int = 0,
    val backendLabel: String = "CPU",
    val offloadedGpuLayers: Int = 0,
    val totalModelLayers: Int = 0
)

data class GenerationResult(
    val text: String,
    val thinkingText: String?,
    val metrics: InferenceMetrics,
    val finishReason: String
)

interface InferenceEngine {
    val engineId: String
    val displayName: String

    suspend fun initialize(): Result<Unit>
    suspend fun loadModel(modelId: String, modelPath: String, config: ModelLoadConfig): Result<RuntimeInfo>
    suspend fun unloadModel()
    suspend fun generate(request: GenerationRequest): Result<GenerationResult>
    fun streamGenerate(request: GenerationRequest): Flow<GenerationEvent>
    fun cancelGeneration()
    fun getRuntimeInfo(): RuntimeInfo
    fun getPerformanceMetrics(): InferenceMetrics
    suspend fun shutdown()
}
