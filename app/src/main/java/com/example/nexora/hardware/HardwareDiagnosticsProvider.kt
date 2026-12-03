package com.example.nexora.hardware

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.Process
import android.os.StatFs
import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

class HardwareDiagnosticsProvider(private val context: Context) {

    @Volatile
    private var cachedGlesInfo: GlesProbeInfo? = null

    @Volatile
    private var cachedVulkanProbe: NativeVulkanProbeResult? = null

    @Volatile
    private var cachedOpenClProbe: NativeOpenClProbeResult? = null

    @Volatile
    private var cachedNpuProbe: NativeNpuProbeResult? = null

    @Volatile
    private var lastComputeValidation: GpuComputeValidationResult = GpuComputeValidationResult(
        state = GpuDiagnosticState.NOT_TESTED,
        executionBackend = "Not run yet",
        deviceUsed = "Unavailable",
        workloadDescription = "Run GPU Diagnostic Test to execute a verified GPU compute workload",
        elementsProcessed = 0,
        durationMs = null,
        verifiedReadback = false,
        detail = "GPU compute hardware has not been tested in this session yet.",
        testedAtMs = null
    )

    private var lastWallTimeMs: Long = 0L
    private var lastProcessCpuMs: Long = 0L

    /**
     * Runs a real GPU & NPU diagnostic validation:
     * 1. Re-enumerates OpenGL ES 3.1+, Vulkan physical devices, OpenCL runtime, and NNAPI/NPU accelerators.
     * 2. Executes a real GPU compute workload (GLES 3.1 Compute Shader SSBO FMA + Vulkan compute queue when available).
     * 3. Measures true completion time and verifies output readback.
     * 4. Separately reports GPU utilization monitoring availability, AI GPU inference status, and NPU LiteRT readiness.
     */
    suspend fun runGpuDiagnosticTest(
        activeEngineId: String,
        nativeLlamaLoaded: Boolean,
        nativeVulkanAvailable: Boolean = false,
        nativeVulkanActive: Boolean = false,
        offloadedGpuLayers: Int = 0,
        totalModelLayers: Int = 0,
        gpuInferenceVerified: Boolean = false,
        nativeGpuDeviceName: String? = null
    ): GpuDiagnosticsReport = withContext(Dispatchers.Default) {
        // 1. Fresh graphics API, physical GPU, and NNAPI/NPU enumeration
        val glesInfo = GlesComputeValidator.probeCapabilities().also { cachedGlesInfo = it }
        val vkProbe = NativeGpuProbe.probeVulkan().also { cachedVulkanProbe = it }
        val clProbe = NativeGpuProbe.probeOpenCl().also { cachedOpenClProbe = it }
        val npuProbe = NativeGpuProbe.probeNpuNnapi().also { cachedNpuProbe = it }

        // 2. Run real GPU compute workload (GLES 3.1 Compute Shader SSBO FMA + optional Vulkan compute queue check)
        val glesResult = GlesComputeValidator.runComputeShaderWorkload(elementCount = 65_536)
        val vkComputeSupported = vkProbe.devices.any { it.hasComputeQueue }
        val vkTest = if (vkProbe.available && vkComputeSupported) {
            NativeGpuProbe.runVulkanComputeQueueTest()
        } else {
            null
        }

        val combinedComputeResult = when {
            glesResult.state == GpuDiagnosticState.AVAILABLE && vkTest?.ok == true -> {
                val totalMs = (glesResult.durationMs ?: 0L) + (vkTest.durationMs ?: 0L)
                GpuComputeValidationResult(
                    state = GpuDiagnosticState.AVAILABLE,
                    executionBackend = "GLES 3.1 Compute Shader + Vulkan ${vkTest.apiVersion ?: ""} Compute Queue (q#${vkTest.queueFamily ?: 0})".trim(),
                    deviceUsed = vkTest.deviceName ?: glesResult.deviceUsed,
                    workloadDescription = "${glesResult.elementsProcessed} F32 FMA shader + ${vkTest.elements} Vulkan compute-queue buffer fill",
                    elementsProcessed = glesResult.elementsProcessed + vkTest.elements,
                    durationMs = totalMs.coerceAtLeast(1L),
                    verifiedReadback = true,
                    detail = "Verified real GPU compute on ${vkTest.deviceName ?: glesResult.deviceUsed}: " +
                        "GLES 3.1 SSBO FMA (${glesResult.durationMs}ms) and Vulkan compute-queue execution (${vkTest.durationMs}ms), both with verified host readback. " +
                        "This confirms GPU compute capability, NOT AI LLM GPU layer offloading.",
                    testedAtMs = System.currentTimeMillis()
                )
            }
            vkTest?.ok == true -> {
                GpuComputeValidationResult(
                    state = GpuDiagnosticState.AVAILABLE,
                    executionBackend = "Vulkan ${vkTest.apiVersion ?: ""} Compute Queue (q#${vkTest.queueFamily ?: 0})".trim(),
                    deviceUsed = vkTest.deviceName ?: glesInfo.renderer ?: "Vulkan GPU",
                    workloadDescription = "${vkTest.elements} U32 Vulkan compute-queue buffer execution",
                    elementsProcessed = vkTest.elements,
                    durationMs = vkTest.durationMs,
                    verifiedReadback = true,
                    detail = "Verified real Vulkan compute-queue command submission & readback on ${vkTest.deviceName} in ${vkTest.durationMs}ms. " +
                        "GLES 3.1 shader test status: ${glesResult.detail}. Note: proves GPU compute works, not AI LLM offloading.",
                    testedAtMs = System.currentTimeMillis()
                )
            }
            glesResult.state == GpuDiagnosticState.AVAILABLE -> {
                val vkNote = if (vkTest != null && !vkTest.ok) {
                    " Vulkan compute queue check failed: ${vkTest.error ?: "unknown"}."
                } else ""
                glesResult.copy(detail = glesResult.detail + vkNote)
            }
            vkTest != null && !vkTest.ok -> {
                GpuComputeValidationResult(
                    state = GpuDiagnosticState.FAILED,
                    executionBackend = "GLES 3.1 Compute / Vulkan Compute",
                    deviceUsed = vkTest.deviceName ?: glesInfo.renderer ?: "Unavailable",
                    workloadDescription = "GPU compute shader & Vulkan compute queue validation",
                    elementsProcessed = 0,
                    durationMs = null,
                    verifiedReadback = false,
                    detail = "GLES 3.1: ${glesResult.detail} | Vulkan: ${vkTest.error ?: "failed"}",
                    testedAtMs = System.currentTimeMillis()
                )
            }
            else -> glesResult
        }

        lastComputeValidation = combinedComputeResult

        val pm = context.packageManager
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val glEsVersion = activityManager?.deviceConfigurationInfo?.glEsVersion ?: "Unavailable"
        val socInfo = readSocInfo()

        buildGpuDiagnosticsReport(
            glesInfo = glesInfo,
            glEsVersion = glEsVersion,
            vkProbe = vkProbe,
            clProbe = clProbe,
            npuProbe = npuProbe,
            vulkanFeatureSupported = pm.hasSystemFeature(PackageManager.FEATURE_VULKAN_HARDWARE_LEVEL),
            vulkanFeatureVersion = probeVulkanVersion(pm),
            openClVendorFilePresent = probeOpenClLibraryFile(),
            utilizationReport = GpuUtilizationProbe.probe(),
            computeValidation = combinedComputeResult,
            socInfo = socInfo,
            activeEngineId = activeEngineId,
            nativeLlamaLoaded = nativeLlamaLoaded,
            nativeVulkanAvailable = nativeVulkanAvailable,
            nativeVulkanActive = nativeVulkanActive,
            offloadedGpuLayers = offloadedGpuLayers,
            totalModelLayers = totalModelLayers,
            gpuInferenceVerified = gpuInferenceVerified,
            nativeGpuDeviceName = nativeGpuDeviceName
        )
    }

    suspend fun sample(
        activeEngineId: String,
        nativeLlamaLoaded: Boolean,
        nativeVulkanAvailable: Boolean = false,
        nativeVulkanActive: Boolean = false,
        offloadedGpuLayers: Int = 0,
        totalModelLayers: Int = 0,
        gpuInferenceVerified: Boolean = false,
        nativeGpuDeviceName: String? = null
    ): HardwareSnapshot = withContext(Dispatchers.IO) {
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        activityManager?.getMemoryInfo(memInfo)

        val runtime = Runtime.getRuntime()
        val heapUsed = (runtime.totalMemory() - runtime.freeMemory()).coerceAtLeast(0L)
        val heapMax = runtime.maxMemory()

        val statFs = runCatching { StatFs(context.filesDir.absolutePath) }.getOrNull()
        val totalStorage = statFs?.totalBytes ?: 0L
        val availStorage = statFs?.availableBytes ?: 0L

        val batteryIntent = runCatching {
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull()
        val batteryLevel = batteryIntent?.let { intent ->
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
            if (level >= 0 && scale > 0) ((level * 100f) / scale).toInt().coerceIn(0, 100) else null
        }
        val batteryTempC = batteryIntent?.let { intent ->
            val tenths = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
            if (tenths != Int.MIN_VALUE && tenths > -500 && tenths < 1500) tenths / 10f else null
        }
        val isCharging = batteryIntent?.let { intent ->
            val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            if (status == -1) null else (status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL)
        }

        val thermalPair = readThermalInfo()
        val glEsVersion = activityManager?.deviceConfigurationInfo?.glEsVersion ?: "Unavailable"
        val glesInfo = cachedGlesInfo ?: GlesComputeValidator.probeCapabilities().also { cachedGlesInfo = it }
        val vkProbe = cachedVulkanProbe ?: NativeGpuProbe.probeVulkan().also { cachedVulkanProbe = it }
        val clProbe = cachedOpenClProbe ?: NativeGpuProbe.probeOpenCl().also { cachedOpenClProbe = it }
        val npuProbe = cachedNpuProbe ?: NativeGpuProbe.probeNpuNnapi().also { cachedNpuProbe = it }
        val utilizationReport = GpuUtilizationProbe.probe()

        val pm = context.packageManager
        val vulkanSupported = pm.hasSystemFeature(PackageManager.FEATURE_VULKAN_HARDWARE_LEVEL) || vkProbe.devices.isNotEmpty()
        val vulkanVersionLabel = vkProbe.devices.firstOrNull()?.apiVersion?.let { "Vulkan $it" }
            ?: probeVulkanVersion(pm)
        val openClFilePresent = probeOpenClLibraryFile()

        val socInfo = readSocInfo()
        val abis = Build.SUPPORTED_ABIS?.toList().orEmpty()
        val primaryArch = abis.firstOrNull() ?: System.getProperty("os.arch") ?: "Unavailable"
        val cores = runtime.availableProcessors().coerceAtLeast(1)
        val maxFreqMhz = readMaxCpuFreqMhz()
        val processCpuPercent = sampleProcessCpuPercent(cores)

        val gpuReport = buildGpuDiagnosticsReport(
            glesInfo = glesInfo,
            glEsVersion = glEsVersion,
            vkProbe = vkProbe,
            clProbe = clProbe,
            npuProbe = npuProbe,
            vulkanFeatureSupported = vulkanSupported,
            vulkanFeatureVersion = vulkanVersionLabel,
            openClVendorFilePresent = openClFilePresent,
            utilizationReport = utilizationReport,
            computeValidation = lastComputeValidation,
            socInfo = socInfo,
            activeEngineId = activeEngineId,
            nativeLlamaLoaded = nativeLlamaLoaded,
            nativeVulkanAvailable = nativeVulkanAvailable,
            nativeVulkanActive = nativeVulkanActive,
            offloadedGpuLayers = offloadedGpuLayers,
            totalModelLayers = totalModelLayers,
            gpuInferenceVerified = gpuInferenceVerified,
            nativeGpuDeviceName = nativeGpuDeviceName
        )

        val isMediaTek = isMediaTekSoc(socInfo)
        val hasNnapiAccel = npuProbe.devices.any { it.type == "ACCELERATOR" }
        val accelerators = listOf(
            AcceleratorCapability(
                id = "LLAMACPP_VULKAN",
                name = "llama.cpp Vulkan GPU Offload",
                hardwareDetected = vkProbe.devices.any { it.hasComputeQueue } || vulkanSupported,
                runtimeIntegrated = nativeLlamaLoaded && nativeVulkanAvailable,
                isActive = activeEngineId == "LLAMACPP_VULKAN" && nativeLlamaLoaded && (nativeVulkanActive || offloadedGpuLayers > 0),
                detail = gpuReport.aiInference.backendAssessments
                    .firstOrNull { it.backendId == "LLAMACPP_VULKAN" }
                    ?.let { "${it.hardwareReadiness} • ${it.runtimeStatus}" }
                    ?: "Inactive — requires native Vulkan backend"
            ),
            AcceleratorCapability(
                id = "LLAMACPP_CPU",
                name = "llama.cpp Native CPU (ARM64 NEON/i8mm)",
                hardwareDetected = abis.any { it.contains("arm64") || it.contains("x86_64") },
                runtimeIntegrated = nativeLlamaLoaded,
                isActive = activeEngineId == "LLAMACPP_CPU" && nativeLlamaLoaded,
                detail = if (nativeLlamaLoaded) {
                    "Native libnexora_llama.so loaded ($primaryArch • $cores cores • all GGUF quantizations)"
                } else {
                    "Native libnexora_llama.so unavailable in current runtime"
                }
            ),
            AcceleratorCapability(
                id = "CPU_KOTLIN",
                name = "CPU Fallback (Kotlin GGUF Transformer)",
                hardwareDetected = true,
                runtimeIntegrated = true,
                isActive = activeEngineId == "CPU_KOTLIN",
                detail = "Last-resort JVM fallback • F32/F16/Q8_0/Q4_0 Llama GGUF"
            ),
            AcceleratorCapability(
                id = "MLC_OPENCL",
                name = "MLC LLM / Mali OpenCL",
                hardwareDetected = clProbe.devices.isNotEmpty() || openClFilePresent,
                runtimeIntegrated = false,
                isActive = false,
                detail = gpuReport.aiInference.backendAssessments
                    .firstOrNull { it.backendId == "MLC_OPENCL" }
                    ?.let { "${it.hardwareReadiness} • ${it.runtimeStatus}" }
                    ?: "Inactive — MLC OpenCL runtime not integrated"
            ),
            AcceleratorCapability(
                id = "MEDIATEK_NPU",
                name = "NNAPI / MediaTek NeuroPilot NPU (LiteRT)",
                hardwareDetected = hasNnapiAccel || isMediaTek || npuProbe.neuroPilotFiles.isNotEmpty(),
                runtimeIntegrated = false,
                isActive = false,
                detail = "${gpuReport.npuDiagnostics.summary} • ${gpuReport.npuDiagnostics.litertNote}"
            )
        )

        val cleanManufacturer = Build.MANUFACTURER.orEmpty().replaceFirstChar { it.uppercase() }
        val cleanModel = Build.MODEL.orEmpty()
        val displayDevice = if (cleanModel.startsWith(cleanManufacturer, ignoreCase = true)) {
            cleanModel
        } else {
            "$cleanManufacturer $cleanModel".trim()
        }.ifBlank { "Android Device" }

        HardwareSnapshot(
            deviceName = displayDevice,
            manufacturer = cleanManufacturer.ifBlank { "Unavailable" },
            model = cleanModel.ifBlank { "Unavailable" },
            androidVersion = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
            apiLevel = Build.VERSION.SDK_INT,
            socInfo = socInfo,
            cpuArchitecture = primaryArch,
            supportedAbis = abis,
            cpuCores = cores,
            maxCpuFreqMhz = maxFreqMhz,
            totalRamBytes = memInfo.totalMem,
            availableRamBytes = memInfo.availMem,
            lowMemory = memInfo.lowMemory,
            appHeapUsedBytes = heapUsed,
            appHeapMaxBytes = heapMax,
            totalStorageBytes = totalStorage,
            availableStorageBytes = availStorage,
            gpuRenderer = glesInfo.renderer ?: vkProbe.devices.firstOrNull()?.deviceName,
            gpuVendor = glesInfo.vendor ?: vkProbe.devices.firstOrNull()?.vendorName,
            glEsVersion = glEsVersion,
            vulkanSupported = vulkanSupported,
            vulkanVersionLabel = vulkanVersionLabel,
            openClLibraryDetected = clProbe.accessible || openClFilePresent,
            gpuDiagnostics = gpuReport,
            batteryLevelPercent = batteryLevel,
            batteryTempC = batteryTempC,
            isCharging = isCharging,
            thermalStatus = thermalPair.first,
            thermalHeadroom = thermalPair.second,
            processCpuPercent = processCpuPercent,
            gpuActivityPercent = utilizationReport.utilizationPercent,
            accelerators = accelerators
        )
    }

    internal fun buildGpuDiagnosticsReport(
        glesInfo: GlesProbeInfo,
        glEsVersion: String,
        vkProbe: NativeVulkanProbeResult,
        clProbe: NativeOpenClProbeResult,
        npuProbe: NativeNpuProbeResult? = null,
        vulkanFeatureSupported: Boolean,
        vulkanFeatureVersion: String?,
        openClVendorFilePresent: Boolean,
        utilizationReport: GpuUtilizationMonitorReport,
        computeValidation: GpuComputeValidationResult,
        socInfo: String,
        activeEngineId: String,
        nativeLlamaLoaded: Boolean,
        nativeVulkanAvailable: Boolean = false,
        nativeVulkanActive: Boolean = false,
        offloadedGpuLayers: Int = 0,
        totalModelLayers: Int = 0,
        gpuInferenceVerified: Boolean = false,
        nativeGpuDeviceName: String? = null
    ): GpuDiagnosticsReport = assembleGpuDiagnosticsReport(
        glesInfo = glesInfo,
        glEsVersion = glEsVersion,
        vkProbe = vkProbe,
        clProbe = clProbe,
        vulkanFeatureSupported = vulkanFeatureSupported,
        vulkanFeatureVersion = vulkanFeatureVersion,
        openClVendorFilePresent = openClVendorFilePresent,
        utilizationReport = utilizationReport,
        computeValidation = computeValidation,
        socInfo = socInfo,
        activeEngineId = activeEngineId,
        nativeLlamaLoaded = nativeLlamaLoaded,
        nativeVulkanActive = nativeVulkanActive,
        nativeProbeLoaded = NativeGpuProbe.isNativeLoaded,
        npuProbe = npuProbe,
        nativeVulkanAvailable = nativeVulkanAvailable,
        offloadedGpuLayers = offloadedGpuLayers,
        totalModelLayers = totalModelLayers,
        gpuInferenceVerified = gpuInferenceVerified,
        nativeGpuDeviceName = nativeGpuDeviceName
    )

    companion object {
        fun assembleGpuDiagnosticsReport(
            glesInfo: GlesProbeInfo,
            glEsVersion: String,
            vkProbe: NativeVulkanProbeResult,
            clProbe: NativeOpenClProbeResult,
            vulkanFeatureSupported: Boolean,
            vulkanFeatureVersion: String?,
            openClVendorFilePresent: Boolean,
            utilizationReport: GpuUtilizationMonitorReport,
            computeValidation: GpuComputeValidationResult,
            socInfo: String,
            activeEngineId: String,
            nativeLlamaLoaded: Boolean,
            nativeVulkanActive: Boolean,
            nativeProbeLoaded: Boolean,
            npuProbe: NativeNpuProbeResult? = null,
            nativeVulkanAvailable: Boolean = nativeVulkanActive,
            offloadedGpuLayers: Int = 0,
            totalModelLayers: Int = 0,
            gpuInferenceVerified: Boolean = false,
            nativeGpuDeviceName: String? = null
        ): GpuDiagnosticsReport {
        val primaryVk = vkProbe.devices.firstOrNull()
        val renderer = glesInfo.renderer ?: primaryVk?.deviceName
        val vendor = glesInfo.vendor ?: primaryVk?.vendorName
        val gpuDetected = !renderer.isNullOrBlank() || vkProbe.devices.isNotEmpty()

        val identification = GpuIdentificationReport(
            vendor = vendor,
            renderer = renderer,
            glEsVersion = glEsVersion,
            glDriverVersion = glesInfo.glVersion,
            glslVersion = glesInfo.glslVersion,
            glesComputeSupported = glesInfo.computeShaderSupported,
            glesMaxComputeInvocations = glesInfo.maxComputeWorkGroupInvocations,
            glesMaxComputeSharedMemBytes = glesInfo.maxComputeSharedMemoryBytes,
            vulkanFeatureSupported = vulkanFeatureSupported || vkProbe.available,
            vulkanFeatureVersion = vulkanFeatureVersion,
            vulkanLoaderVersion = vkProbe.loaderVersion,
            vulkanPhysicalDevices = vkProbe.devices,
            vulkanProbeError = vkProbe.error,
            openClVendorFilePresent = openClVendorFilePresent,
            openClRuntimeAccessible = clProbe.accessible,
            openClDevices = clProbe.devices,
            openClProbeDetail = clProbe.detail,
            nativeProbeLoaded = nativeProbeLoaded
        )

        // 1. GPU Detection status
        val gpuDetectionStatus = if (gpuDetected) {
            GpuStatusItem(
                title = "GPU Detection",
                state = GpuDiagnosticState.AVAILABLE,
                summary = listOfNotNull(vendor, renderer).distinct().joinToString(" • "),
                detail = buildString {
                    append("Detected GPU hardware: ${renderer ?: "Unknown"}. ")
                    if (primaryVk != null) {
                        append("Vulkan physical device: ${primaryVk.deviceName} (${primaryVk.deviceType}, vendor ${primaryVk.vendorName}).")
                    } else {
                        append("Detected via EGL/OpenGL ES (${glesInfo.glVersion ?: glEsVersion}).")
                    }
                }
            )
        } else {
            GpuStatusItem(
                title = "GPU Detection",
                state = GpuDiagnosticState.UNAVAILABLE,
                summary = "No GPU renderer or Vulkan device enumerated",
                detail = "Both EGL renderer query and Vulkan physical device enumeration returned no GPU in this execution environment."
            )
        }

        // 2. Graphics API Availability status
        val apiList = mutableListOf<String>()
        if (glesInfo.glVersion != null || glEsVersion != "Unavailable") {
            apiList += "GLES $glEsVersion"
        }
        if (primaryVk != null) {
            apiList += "Vulkan ${primaryVk.apiVersion}"
        } else if (vulkanFeatureSupported) {
            apiList += vulkanFeatureVersion ?: "Vulkan"
        }
        if (clProbe.devices.isNotEmpty()) {
            apiList += "OpenCL (${clProbe.devices.size} dev)"
        }
        val graphicsApiStatus = if (apiList.isNotEmpty()) {
            GpuStatusItem(
                title = "Graphics API Availability",
                state = GpuDiagnosticState.AVAILABLE,
                summary = apiList.joinToString(" • "),
                detail = buildString {
                    append("OpenGL ES: ${glesInfo.glVersion ?: glEsVersion}. ")
                    append(
                        when {
                            primaryVk != null -> "Vulkan: ${primaryVk.apiVersion} (${vkProbe.devices.size} device, ${primaryVk.extensionsCount} exts, computeQueue=${primaryVk.hasComputeQueue}). "
                            vulkanFeatureSupported -> "Vulkan: OS reports ${vulkanFeatureVersion ?: "supported"} (${vkProbe.error ?: "native enum pending"}). "
                            else -> "Vulkan: Not Supported. "
                        }
                    )
                    append(
                        when {
                            clProbe.devices.isNotEmpty() -> "OpenCL: Accessible (${clProbe.devices.first().deviceName})."
                            openClVendorFilePresent -> "OpenCL: Vendor library exists on disk, but Android linker namespace restricts app access (${clProbe.detail})."
                            else -> "OpenCL: Not accessible (${clProbe.detail})."
                        }
                    )
                }
            )
        } else {
            GpuStatusItem(
                title = "Graphics API Availability",
                state = GpuDiagnosticState.UNAVAILABLE,
                summary = "Graphics APIs could not be queried",
                detail = vkProbe.error ?: "EGL and Vulkan APIs unavailable."
            )
        }

        // 3. GPU Compute Availability status
        val hasComputeCap = glesInfo.computeShaderSupported || (primaryVk?.hasComputeQueue == true) || clProbe.devices.isNotEmpty()
        val gpuComputeStatus = when (computeValidation.state) {
            GpuDiagnosticState.AVAILABLE -> GpuStatusItem(
                title = "GPU Compute Availability",
                state = GpuDiagnosticState.AVAILABLE,
                summary = "${computeValidation.executionBackend} (${computeValidation.durationMs ?: 0}ms verified)",
                detail = computeValidation.detail
            )
            GpuDiagnosticState.FAILED -> GpuStatusItem(
                title = "GPU Compute Availability",
                state = GpuDiagnosticState.FAILED,
                summary = "GPU compute diagnostic failed",
                detail = computeValidation.detail
            )
            GpuDiagnosticState.NOT_SUPPORTED -> GpuStatusItem(
                title = "GPU Compute Availability",
                state = GpuDiagnosticState.NOT_SUPPORTED,
                summary = "Compute shaders/queues not supported",
                detail = computeValidation.detail
            )
            else -> GpuStatusItem(
                title = "GPU Compute Availability",
                state = if (hasComputeCap) GpuDiagnosticState.NOT_TESTED else GpuDiagnosticState.UNAVAILABLE,
                summary = if (hasComputeCap) "Hardware capable — run GPU Diagnostic Test" else "No compute queue or GLES 3.1 compute detected",
                detail = if (hasComputeCap) {
                    buildString {
                        append("Detected compute capabilities: ")
                        val parts = mutableListOf<String>()
                        if (primaryVk?.hasComputeQueue == true) parts += "Vulkan Compute Queue (max ${primaryVk.maxComputeWorkGroupInvocations} threads)"
                        if (glesInfo.computeShaderSupported) parts += "GLES 3.1 Compute Shader (max ${glesInfo.maxComputeWorkGroupInvocations ?: 0} threads)"
                        if (clProbe.devices.isNotEmpty()) parts += "OpenCL (${clProbe.devices.first().computeUnits} CUs)"
                        append(parts.joinToString(", "))
                        append(". Tap 'Run GPU Diagnostic Test' to execute and verify a live GPU compute workload.")
                    }
                } else {
                    "Neither Vulkan VK_QUEUE_COMPUTE_BIT, OpenGL ES 3.1 compute shaders, nor accessible OpenCL devices were detected."
                }
            )
        }

        // 4. AI GPU Inference Status (strictly separated from graphics/compute validation)
        val isMali = renderer?.contains("Mali", ignoreCase = true) == true || primaryVk?.vendorId == 0x13B5
        val isMediaTek = isMediaTekSoc(socInfo)
        val vkLlamaCandidate = primaryVk != null && primaryVk.hasComputeQueue && primaryVk.supports16BitStorage && primaryVk.supportsFp16Int8
        val gpuOffloadActuallyActive = nativeLlamaLoaded && (nativeVulkanActive || offloadedGpuLayers > 0)
        val effectiveGpuName = nativeGpuDeviceName ?: primaryVk?.deviceName ?: renderer

        // Build NPU / NNAPI & LiteRT Readiness report honestly from real JNI probe
        val nnapiDevices = npuProbe?.devices.orEmpty()
        val acceleratorNames = nnapiDevices
            .filter { it.type == "ACCELERATOR" }
            .map { "${it.name} (${it.version}, FL ${it.featureLevel})" }
        val neuroPilotFiles = npuProbe?.neuroPilotFiles.orEmpty()
        val neuroPilotAccessible = npuProbe?.neuroPilotAccessible.orEmpty()
        val litertNote = "NPU acceleration applies to .tflite (LiteRT) models; .gguf models execute on CPU or Vulkan GPU."

        val npuState = when {
            acceleratorNames.isNotEmpty() -> GpuDiagnosticState.AVAILABLE
            npuProbe?.nnapiLoaded == true && nnapiDevices.isNotEmpty() -> GpuDiagnosticState.AVAILABLE
            neuroPilotAccessible.isNotEmpty() -> GpuDiagnosticState.AVAILABLE
            isMediaTek || neuroPilotFiles.isNotEmpty() -> GpuDiagnosticState.UNAVAILABLE
            npuProbe == null -> GpuDiagnosticState.NOT_TESTED
            else -> GpuDiagnosticState.NOT_SUPPORTED
        }

        val npuSummary = when {
            acceleratorNames.isNotEmpty() ->
                "NNAPI NPU detected (${acceleratorNames.size} accelerator${if (acceleratorNames.size == 1) "" else "s"}): ${nnapiDevices.first { it.type == "ACCELERATOR" }.name}"
            npuProbe?.nnapiLoaded == true && nnapiDevices.isNotEmpty() ->
                "NNAPI available (${nnapiDevices.size} devices: ${nnapiDevices.joinToString { "${it.name}/${it.type}" }})"
            neuroPilotAccessible.isNotEmpty() ->
                "MediaTek Neuron/NeuroPilot library accessible (${neuroPilotAccessible.first()})"
            neuroPilotFiles.isNotEmpty() ->
                "MediaTek NeuroPilot vendor libs present on disk, restricted by Android sandbox"
            isMediaTek ->
                "MediaTek SoC ($socInfo) — NNAPI accelerator not exposed to app sandbox"
            npuProbe == null ->
                "NNAPI / NPU probe pending"
            else ->
                npuProbe.nnapiError ?: "No NNAPI NPU accelerator enumerated"
        }

        val npuDetail = buildString {
            append(litertNote)
            append(" ")
            when {
                acceleratorNames.isNotEmpty() -> {
                    append("Android NNAPI enumerated dedicated accelerator(s): ${acceleratorNames.joinToString("; ")}. ")
                    append("LiteRT (.tflite) delegate is hardware-ready; GGUF models use native llama.cpp CPU/Vulkan instead.")
                }
                npuProbe?.nnapiLoaded == true -> {
                    append("libneuralnetworks.so loaded with ${nnapiDevices.size} device(s) (no dedicated ACCELERATOR type exposed). ")
                }
                else -> {
                    append("NNAPI probe: ${npuProbe?.nnapiError ?: "not executed"}. ")
                }
            }
            if (neuroPilotFiles.isNotEmpty() || neuroPilotAccessible.isNotEmpty()) {
                append("NeuroPilot vendor files=${neuroPilotFiles.size}, app-accessible=${neuroPilotAccessible.size}.")
            }
        }

        val npuDiagnostics = NpuDiagnosticReport(
            state = npuState,
            nnapiLibraryLoaded = npuProbe?.nnapiLoaded == true,
            nnapiDevices = nnapiDevices,
            acceleratorDeviceNames = acceleratorNames,
            neuroPilotVendorFiles = neuroPilotFiles,
            neuroPilotAccessibleLibs = neuroPilotAccessible,
            litertNote = litertNote,
            summary = npuSummary,
            detail = npuDetail
        )

        val assessments = listOf(
            AiGpuBackendAssessment(
                backendId = "LLAMACPP_VULKAN",
                displayName = "llama.cpp Vulkan Backend",
                state = when {
                    gpuOffloadActuallyActive -> GpuDiagnosticState.ACTIVE
                    nativeLlamaLoaded && nativeVulkanAvailable -> GpuDiagnosticState.AVAILABLE
                    vkLlamaCandidate || vulkanFeatureSupported -> GpuDiagnosticState.UNAVAILABLE
                    else -> GpuDiagnosticState.NOT_SUPPORTED
                },
                hardwareReadiness = when {
                    primaryVk != null -> "Vulkan ${primaryVk.apiVersion} on ${primaryVk.deviceName}: computeQueue=${primaryVk.hasComputeQueue}, 16bitStorage=${primaryVk.supports16BitStorage}, fp16/int8=${primaryVk.supportsFp16Int8}, coopMatrix=${primaryVk.supportsCooperativeMatrix}"
                    vulkanFeatureSupported -> "OS reports ${vulkanFeatureVersion ?: "Vulkan"}; physical extensions require on-device native Vulkan probe"
                    else -> "Device does not expose Vulkan hardware support"
                },
                runtimeStatus = when {
                    gpuOffloadActuallyActive && totalModelLayers > 0 ->
                        "Active — offloaded $offloadedGpuLayers/$totalModelLayers layers to ${effectiveGpuName ?: "Vulkan GPU"} (verifiedInference=$gpuInferenceVerified)"
                    gpuOffloadActuallyActive ->
                        "Active — native llama.cpp Vulkan initialized on ${effectiveGpuName ?: "Vulkan GPU"} (verifiedInference=$gpuInferenceVerified)"
                    nativeLlamaLoaded && nativeVulkanAvailable ->
                        "Ready — native libnexora_llama.so compiled with GGML_VULKAN=ON; load a GGUF model with Vulkan GPU backend to offload layers"
                    nativeLlamaLoaded ->
                        "libnexora_llama.so loaded (CPU only) — no Vulkan compute device reported by ggml-vulkan"
                    else ->
                        "Native libnexora_llama.so not loaded in this runtime"
                }
            ),
            AiGpuBackendAssessment(
                backendId = "MLC_OPENCL",
                displayName = "MLC LLM Android (OpenCL / Mali)",
                state = when {
                    !clProbe.accessible -> GpuDiagnosticState.UNAVAILABLE
                    else -> GpuDiagnosticState.NOT_TESTED
                },
                hardwareReadiness = when {
                    clProbe.devices.isNotEmpty() -> "OpenCL device accessible: ${clProbe.devices.first().deviceName} (${clProbe.devices.first().deviceVersion})"
                    openClVendorFilePresent -> "Vendor Mali/OpenCL library exists on disk, but Android 16 app linker namespace blocks dlopen (${clProbe.detail})"
                    else -> "No accessible OpenCL runtime found (${clProbe.detail})"
                },
                runtimeStatus = "MLC TVM runtime & compiled Mali OpenCL model libraries are not integrated in this APK"
            ),
            AiGpuBackendAssessment(
                backendId = "MALI_OPENCL",
                displayName = "Mali OpenCL Direct Compute",
                state = if (clProbe.devices.isNotEmpty()) GpuDiagnosticState.NOT_TESTED else GpuDiagnosticState.UNAVAILABLE,
                hardwareReadiness = if (isMali) {
                    if (clProbe.devices.isNotEmpty()) "Arm Mali OpenCL ICD loaded (${clProbe.devices.first().deviceName})"
                    else "Arm Mali GPU detected ($renderer), but public OpenCL ICD is not exposed to standard Android 16 apps without vendor public.libraries entry"
                } else {
                    "Non-Mali GPU (${renderer ?: "Unknown"}) or OpenCL inaccessible"
                },
                runtimeStatus = "Not used for AI inference; Vulkan is the primary standard Android GPU compute path on Mali-G615"
            ),
            AiGpuBackendAssessment(
                backendId = "MEDIATEK_NPU",
                displayName = "NNAPI / MediaTek NeuroPilot NPU (LiteRT)",
                state = npuState,
                hardwareReadiness = npuSummary,
                runtimeStatus = "LiteRT (.tflite) NPU delegate readiness only — .gguf models execute on llama.cpp CPU or Vulkan GPU, never simulated on NPU"
            )
        )

        val activeBackendLabel = when {
            gpuOffloadActuallyActive -> "llama.cpp Vulkan GPU (${effectiveGpuName ?: "Vulkan"})"
            activeEngineId == "LLAMACPP_CPU" && nativeLlamaLoaded -> "llama.cpp Native CPU (ARM64 NEON/i8mm)"
            activeEngineId == "LLAMACPP_VULKAN" && nativeLlamaLoaded && nativeVulkanAvailable -> "llama.cpp Vulkan GPU (Ready — no model offloaded yet)"
            nativeLlamaLoaded -> "llama.cpp Native CPU (ARM64 NEON/i8mm)"
            else -> "CPU Fallback (Kotlin GGUF Transformer)"
        }

        val aiInferenceState = when {
            gpuOffloadActuallyActive -> GpuDiagnosticState.ACTIVE
            nativeLlamaLoaded && nativeVulkanAvailable -> GpuDiagnosticState.AVAILABLE
            else -> GpuDiagnosticState.UNAVAILABLE
        }

        val aiExplanation = when {
            gpuOffloadActuallyActive && gpuInferenceVerified ->
                "Verified native llama.cpp Vulkan GPU inference on ${effectiveGpuName ?: "Vulkan GPU"} with $offloadedGpuLayers/${totalModelLayers.coerceAtLeast(offloadedGpuLayers)} layers offloaded."
            gpuOffloadActuallyActive ->
                "Native llama.cpp Vulkan initialized with $offloadedGpuLayers/${totalModelLayers.coerceAtLeast(offloadedGpuLayers)} layers offloaded to ${effectiveGpuName ?: "Vulkan GPU"}; send a prompt to verify live GPU token decode."
            nativeLlamaLoaded && nativeVulkanAvailable ->
                "Native llama.cpp Vulkan backend is ready on ${effectiveGpuName ?: "Vulkan GPU"}, but no model currently has layers offloaded to GPU. Select Vulkan GPU and load a GGUF model to activate GPU offload."
            nativeLlamaLoaded ->
                "Native llama.cpp CPU backend is loaded, but ggml-vulkan reported no usable Vulkan compute device. Inference runs on native ARM64 CPU."
            else ->
                "Native libnexora_llama.so is unavailable in this environment; AI inference falls back to the Kotlin CPU engine."
        }

        val aiInference = AiGpuInferenceReport(
            state = aiInferenceState,
            activeExecutionBackend = activeBackendLabel,
            runtimeInitialized = nativeLlamaLoaded && nativeVulkanAvailable,
            gpuOffloadActive = gpuOffloadActuallyActive,
            offloadedLayers = offloadedGpuLayers,
            totalLayers = totalModelLayers,
            gpuDeviceName = effectiveGpuName,
            actualGpuInferenceVerified = gpuInferenceVerified,
            explanation = aiExplanation,
            backendAssessments = assessments
        )

        val aiGpuInferenceStatus = GpuStatusItem(
            title = "AI GPU Inference Status",
            state = aiInference.state,
            summary = when {
                gpuOffloadActuallyActive && totalModelLayers > 0 ->
                    "Active (${effectiveGpuName ?: "Vulkan"}, $offloadedGpuLayers/$totalModelLayers layers${if (gpuInferenceVerified) " • Verified" else " • Loaded"})"
                gpuOffloadActuallyActive ->
                    "Active (${aiInference.activeExecutionBackend})"
                nativeLlamaLoaded && nativeVulkanAvailable ->
                    "Vulkan Ready — load a GGUF model with GPU offload enabled"
                nativeLlamaLoaded ->
                    "Native llama.cpp CPU active • Vulkan GPU device not available"
                else ->
                    "CPU fallback active • native Vulkan runtime unavailable"
            },
            detail = aiInference.explanation
        )

        // 5. GPU Utilization Monitoring status (explicitly separated from GPU availability)
        val gpuUtilizationStatus = GpuStatusItem(
            title = "GPU Utilization Monitoring",
            state = utilizationReport.state,
            summary = utilizationReport.utilizationPercent?.let {
                String.format("%.1f%% (%s)", it, utilizationReport.source)
            } ?: "Telemetry blocked by Android sandbox (GPU itself is NOT disabled)",
            detail = utilizationReport.explanation
        )

        return GpuDiagnosticsReport(
            identification = identification,
            utilizationMonitor = utilizationReport,
            computeValidation = computeValidation,
            aiInference = aiInference,
            gpuDetectionStatus = gpuDetectionStatus,
            graphicsApiStatus = graphicsApiStatus,
            gpuComputeStatus = gpuComputeStatus,
            aiGpuInferenceStatus = aiGpuInferenceStatus,
            gpuUtilizationStatus = gpuUtilizationStatus,
            npuDiagnostics = npuDiagnostics
        )
        }

        fun isMediaTekSoc(socInfo: String): Boolean {
            return socInfo.contains("MediaTek", ignoreCase = true) ||
                socInfo.contains("Dimensity", ignoreCase = true) ||
                socInfo.contains("MT6", ignoreCase = true) ||
                (Build.HARDWARE?.startsWith("mt", ignoreCase = true) == true)
        }
    }

    private fun readSocInfo(): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val mfg = Build.SOC_MANUFACTURER.orEmpty().trim()
            val model = Build.SOC_MODEL.orEmpty().trim()
            val combined = listOf(mfg, model)
                .filter { it.isNotBlank() && !it.equals("unknown", ignoreCase = true) }
                .joinToString(" ")
            if (combined.isNotBlank()) return combined
        }
        val cpuInfoHardware = runCatching {
            File("/proc/cpuinfo").takeIf { it.canRead() }?.useLines { lines ->
                lines.firstOrNull { it.startsWith("Hardware", ignoreCase = true) }
                    ?.substringAfter(":")?.trim()
            }
        }.getOrNull()
        if (!cpuInfoHardware.isNullOrBlank()) return cpuInfoHardware
        return listOf(Build.HARDWARE, Build.BOARD)
            .filter { !it.isNullOrBlank() && !it.equals("unknown", ignoreCase = true) }
            .distinct()
            .joinToString(" / ")
            .ifBlank { "Unavailable" }
    }

    private fun readMaxCpuFreqMhz(): Int? {
        return runCatching {
            val file = File("/sys/devices/system/cpu/cpu0/cpufreq/cpuinfo_max_freq")
            if (!file.canRead()) return@runCatching null
            val khz = file.readText().trim().toLongOrNull() ?: return@runCatching null
            if (khz > 0) (khz / 1000L).toInt() else null
        }.getOrNull()
    }

    private fun readThermalInfo(): Pair<String, Float?> {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            ?: return "Unavailable" to null
        val status = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            when (pm.currentThermalStatus) {
                PowerManager.THERMAL_STATUS_NONE -> "Nominal"
                PowerManager.THERMAL_STATUS_LIGHT -> "Light"
                PowerManager.THERMAL_STATUS_MODERATE -> "Moderate"
                PowerManager.THERMAL_STATUS_SEVERE -> "Severe"
                PowerManager.THERMAL_STATUS_CRITICAL -> "Critical"
                PowerManager.THERMAL_STATUS_EMERGENCY -> "Emergency"
                PowerManager.THERMAL_STATUS_SHUTDOWN -> "Shutdown"
                else -> "Unavailable"
            }
        } else {
            "Unavailable"
        }
        val headroom = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching {
                val value = pm.getThermalHeadroom(10)
                if (value.isNaN() || value < 0f) null else value
            }.getOrNull()
        } else {
            null
        }
        return status to headroom
    }

    private fun sampleProcessCpuPercent(cores: Int): Float? {
        val nowWall = SystemClock.elapsedRealtime()
        val nowCpu = runCatching { Process.getElapsedCpuTime() }.getOrNull() ?: return null
        if (lastWallTimeMs == 0L || nowWall <= lastWallTimeMs) {
            lastWallTimeMs = nowWall
            lastProcessCpuMs = nowCpu
            return null
        }
        val wallDelta = (nowWall - lastWallTimeMs).coerceAtLeast(1L)
        val cpuDelta = (nowCpu - lastProcessCpuMs).coerceAtLeast(0L)
        lastWallTimeMs = nowWall
        lastProcessCpuMs = nowCpu
        return ((cpuDelta.toFloat() / (wallDelta.toFloat() * cores.toFloat())) * 100f)
            .coerceIn(0f, 100f)
    }

    private fun probeVulkanVersion(pm: PackageManager): String? {
        return runCatching {
            val feature = pm.systemAvailableFeatures
                ?.firstOrNull { it.name == PackageManager.FEATURE_VULKAN_HARDWARE_VERSION }
                ?: return@runCatching null
            val v = feature.version
            val major = (v shr 22) and 0x3FF
            val minor = (v shr 12) and 0x3FF
            val patch = v and 0xFFF
            "Vulkan $major.$minor.$patch"
        }.getOrNull()
    }

    private fun probeOpenClLibraryFile(): Boolean {
        val paths = listOf(
            "/vendor/lib64/libOpenCL.so",
            "/system/vendor/lib64/libOpenCL.so",
            "/vendor/lib64/egl/libGLES_mali.so"
        )
        return paths.any { runCatching { File(it).exists() }.getOrDefault(false) }
    }
}
