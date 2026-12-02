package com.example.nexora.hardware

data class AcceleratorCapability(
    val id: String,
    val name: String,
    val hardwareDetected: Boolean,
    val runtimeIntegrated: Boolean,
    val isActive: Boolean,
    val detail: String
)

data class TelemetrySample(
    val timestampMs: Long,
    val ramUsedPercent: Float,
    val processCpuPercent: Float?,
    val batteryTempC: Float?,
    val tokensPerSec: Float?
)

data class HardwareSnapshot(
    val deviceName: String,
    val manufacturer: String,
    val model: String,
    val androidVersion: String,
    val apiLevel: Int,
    val socInfo: String,
    val cpuArchitecture: String,
    val supportedAbis: List<String>,
    val cpuCores: Int,
    val maxCpuFreqMhz: Int?,
    val totalRamBytes: Long,
    val availableRamBytes: Long,
    val lowMemory: Boolean,
    val appHeapUsedBytes: Long,
    val appHeapMaxBytes: Long,
    val totalStorageBytes: Long,
    val availableStorageBytes: Long,
    val gpuRenderer: String?,
    val gpuVendor: String?,
    val glEsVersion: String,
    val vulkanSupported: Boolean,
    val vulkanVersionLabel: String?,
    val openClLibraryDetected: Boolean,
    val gpuDiagnostics: GpuDiagnosticsReport,
    val batteryLevelPercent: Int?,
    val batteryTempC: Float?,
    val isCharging: Boolean?,
    val thermalStatus: String,
    val thermalHeadroom: Float?,
    val processCpuPercent: Float?,
    val gpuActivityPercent: Float? = null, // Populated only when GpuUtilizationProbe reads a real counter
    val accelerators: List<AcceleratorCapability>,
    val sampledAtMs: Long = System.currentTimeMillis()
) {
    val usedRamBytes: Long get() = (totalRamBytes - availableRamBytes).coerceAtLeast(0L)
    val ramUsedPercent: Float
        get() = if (totalRamBytes > 0L) (usedRamBytes.toFloat() / totalRamBytes.toFloat()) * 100f else 0f
}
