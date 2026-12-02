package com.example.nexora.hardware

enum class GpuDiagnosticState(val label: String) {
    AVAILABLE("Available"),
    UNAVAILABLE("Unavailable"),
    NOT_SUPPORTED("Not Supported"),
    NOT_TESTED("Not Tested"),
    ACTIVE("Active"),
    FAILED("Failed")
}

data class GpuStatusItem(
    val title: String,
    val state: GpuDiagnosticState,
    val summary: String,
    val detail: String
)

data class VulkanDeviceInfo(
    val deviceName: String,
    val deviceType: String,
    val apiVersion: String,
    val driverVersion: Long,
    val vendorId: Int,
    val vendorName: String,
    val deviceId: Int,
    val hasComputeQueue: Boolean,
    val hasGraphicsQueue: Boolean,
    val maxComputeWorkGroupInvocations: Int,
    val maxComputeSharedMemoryBytes: Int,
    val deviceLocalMemoryBytes: Long,
    val supportsFp16Int8: Boolean,
    val supports16BitStorage: Boolean,
    val supports8BitStorage: Boolean,
    val supportsCooperativeMatrix: Boolean,
    val extensionsCount: Int
)

data class OpenClDeviceInfo(
    val platformName: String,
    val platformVendor: String,
    val deviceName: String,
    val deviceVersion: String,
    val computeUnits: Int,
    val maxWorkGroupSize: Long,
    val globalMemBytes: Long
)

data class GpuIdentificationReport(
    val vendor: String?,
    val renderer: String?,
    val glEsVersion: String,
    val glDriverVersion: String?,
    val glslVersion: String?,
    val glesComputeSupported: Boolean,
    val glesMaxComputeInvocations: Int?,
    val glesMaxComputeSharedMemBytes: Int?,
    val vulkanFeatureSupported: Boolean,
    val vulkanFeatureVersion: String?,
    val vulkanLoaderVersion: String?,
    val vulkanPhysicalDevices: List<VulkanDeviceInfo>,
    val vulkanProbeError: String?,
    val openClVendorFilePresent: Boolean,
    val openClRuntimeAccessible: Boolean,
    val openClDevices: List<OpenClDeviceInfo>,
    val openClProbeDetail: String,
    val nativeProbeLoaded: Boolean
)

data class GpuUtilizationMonitorReport(
    val state: GpuDiagnosticState,
    val utilizationPercent: Float?,
    val source: String,
    val explanation: String,
    val checkedCounters: List<String>
)

data class GpuComputeValidationResult(
    val state: GpuDiagnosticState,
    val executionBackend: String,
    val deviceUsed: String,
    val workloadDescription: String,
    val elementsProcessed: Int,
    val durationMs: Long?,
    val verifiedReadback: Boolean,
    val detail: String,
    val testedAtMs: Long?
)

data class AiGpuBackendAssessment(
    val backendId: String,
    val displayName: String,
    val state: GpuDiagnosticState,
    val hardwareReadiness: String,
    val runtimeStatus: String
)

data class AiGpuInferenceReport(
    val state: GpuDiagnosticState,
    val activeExecutionBackend: String,
    val runtimeInitialized: Boolean,
    val gpuOffloadActive: Boolean,
    val offloadedLayers: Int,
    val actualGpuInferenceVerified: Boolean,
    val explanation: String,
    val backendAssessments: List<AiGpuBackendAssessment>
)

/**
 * Separated GPU diagnostics covering GPU Detection, Graphics API Availability,
 * GPU Compute Availability, AI GPU Inference Status, and GPU Utilization Monitoring.
 */
data class GpuDiagnosticsReport(
    val identification: GpuIdentificationReport,
    val utilizationMonitor: GpuUtilizationMonitorReport,
    val computeValidation: GpuComputeValidationResult,
    val aiInference: AiGpuInferenceReport,
    val gpuDetectionStatus: GpuStatusItem,
    val graphicsApiStatus: GpuStatusItem,
    val gpuComputeStatus: GpuStatusItem,
    val aiGpuInferenceStatus: GpuStatusItem,
    val gpuUtilizationStatus: GpuStatusItem
)
