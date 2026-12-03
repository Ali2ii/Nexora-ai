package com.example.nexora

import com.example.nexora.hardware.GlesComputeValidator
import com.example.nexora.hardware.GlesProbeInfo
import com.example.nexora.hardware.GpuComputeValidationResult
import com.example.nexora.hardware.GpuDiagnosticState
import com.example.nexora.hardware.GpuUtilizationMonitorReport
import com.example.nexora.hardware.GpuUtilizationProbe
import com.example.nexora.hardware.HardwareDiagnosticsProvider
import com.example.nexora.hardware.NativeGpuProbe
import com.example.nexora.hardware.NativeOpenClProbeResult
import com.example.nexora.inference.AdvisorySeverity
import com.example.nexora.inference.GgufParser
import com.example.nexora.inference.NativeLlamaBridge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class GpuDiagnosticsTest {

    @Test
    fun `parses Mali-G615 Vulkan physical device JSON accurately`() {
        val sampleJson = """
            {
              "available": true,
              "loaderVersion": "1.3.268",
              "devices": [
                {
                  "deviceName": "Mali-G615 MC6",
                  "deviceType": "INTEGRATED_GPU",
                  "apiVersion": "1.3.264",
                  "driverVersion": 47001600,
                  "vendorId": 5045,
                  "vendorName": "Arm (Mali)",
                  "deviceId": 2953445376,
                  "hasComputeQueue": true,
                  "hasGraphicsQueue": true,
                  "maxComputeWorkGroupInvocations": 1024,
                  "maxComputeSharedMemoryBytes": 32768,
                  "deviceLocalMemoryBytes": 12884901888,
                  "supportsFp16Int8": true,
                  "supports16BitStorage": true,
                  "supports8BitStorage": true,
                  "supportsCooperativeMatrix": false,
                  "extensionsCount": 94
                }
              ]
            }
        """.trimIndent()

        val parsed = NativeGpuProbe.parseVulkanProbeJson(sampleJson)
        assertTrue(parsed.available)
        assertEquals("1.3.268", parsed.loaderVersion)
        assertEquals(1, parsed.devices.size)
        val dev = parsed.devices.first()
        assertEquals("Mali-G615 MC6", dev.deviceName)
        assertEquals("INTEGRATED_GPU", dev.deviceType)
        assertEquals("1.3.264", dev.apiVersion)
        assertEquals("Arm (Mali)", dev.vendorName)
        assertTrue(dev.hasComputeQueue)
        assertTrue(dev.supportsFp16Int8)
        assertTrue(dev.supports16BitStorage)
        assertEquals(94, dev.extensionsCount)
    }

    @Test
    fun `parses OpenCL linker namespace restriction honestly`() {
        val blockedJson = """
            {
              "accessible": false,
              "detail": "dlopen failed: library \"/vendor/lib64/libOpenCL.so\" is not accessible for the namespace \"clns-4\"",
              "devices": []
            }
        """.trimIndent()

        val parsed = NativeGpuProbe.parseOpenClProbeJson(blockedJson)
        assertFalse(parsed.accessible)
        assertTrue(parsed.devices.isEmpty())
        assertTrue(parsed.detail.contains("not accessible"))
    }

    @Test
    fun `parses NNAPI accelerator and MediaTek NeuroPilot probe JSON accurately`() {
        val npuJson = """
            {
              "nnapiLoaded": true,
              "nnapiError": "",
              "devices": [
                {"name": "mtk-neuron", "version": "1.3", "type": "ACCELERATOR", "featureLevel": 1000008},
                {"name": "nnapi-reference", "version": "1.3", "type": "CPU", "featureLevel": 1000008}
              ],
              "neuroPilotFiles": ["/vendor/lib64/libneuron_adapter.so"],
              "neuroPilotAccessible": [],
              "neuroPilotDetail": "dlopen restricted by vendor namespace"
            }
        """.trimIndent()

        val parsed = NativeGpuProbe.parseNpuProbeJson(npuJson)
        assertTrue(parsed.nnapiLoaded)
        assertEquals(2, parsed.devices.size)
        assertEquals("mtk-neuron", parsed.devices[0].name)
        assertEquals("ACCELERATOR", parsed.devices[0].type)
        assertEquals(1000008L, parsed.devices[0].featureLevel)
        assertEquals(listOf("/vendor/lib64/libneuron_adapter.so"), parsed.neuroPilotFiles)
        assertTrue(parsed.neuroPilotAccessible.isEmpty())
    }

    @Test
    fun `parses native llama capabilities and real GPU offload load outcome JSON`() {
        val capsJson = """
            {
              "libraryLoaded": true,
              "version": "llama.cpp-b12931",
              "compiledWithVulkan": true,
              "supportsGpuOffload": true,
              "supportsMmap": true,
              "vulkanDeviceCount": 1,
              "primaryGpuName": "Mali-G615 MC6",
              "systemInfo": "ARM_NEON DOTPROD FP16_VA I8MM Vulkan",
              "devices": [
                {"name": "Vulkan0", "description": "Mali-G615 MC6", "type": "IGPU", "memoryFreeBytes": 6442450944, "memoryTotalBytes": 12884901888}
              ]
            }
        """.trimIndent()

        val caps = NativeLlamaBridge.parseCapabilitiesJson(capsJson)
        assertTrue(caps.libraryLoaded)
        assertTrue(caps.compiledWithVulkan)
        assertEquals(1, caps.vulkanDeviceCount)
        assertEquals("Mali-G615 MC6", caps.primaryGpuName)

        val loadJson = """
            {
              "ok": true,
              "handle": 987654321,
              "loadTimeMs": 412,
              "architecture": "qwen2",
              "modelName": "Qwen2.5-1.5B-Instruct",
              "quantization": "Q4_K_M",
              "nCtx": 2048,
              "nEmbd": 1536,
              "totalLayers": 29,
              "offloadedLayers": 20,
              "gpuDeviceName": "Mali-G615 MC6",
              "hasEncoder": false,
              "hasDecoder": true,
              "supportsThinking": false,
              "error": ""
            }
        """.trimIndent()

        val outcome = NativeLlamaBridge.parseLoadOutcomeJson(loadJson)
        assertTrue(outcome.ok)
        assertEquals("qwen2", outcome.architecture)
        assertEquals("Q4_K_M", outcome.quantization)
        assertEquals(20, outcome.offloadedLayers)
        assertEquals(29, outcome.totalLayers)
        assertEquals("Mali-G615 MC6", outcome.gpuDeviceName)
    }

    @Test
    fun `evaluates non-blocking hardware advisory and embedding architectures`() {
        // 1. Qwen2 Q4_K_M on 12 GB POCO X6 Pro with Vulkan ready
        val qwenAdv = GgufParser.evaluateHardwareAdvisory(
            architecture = "qwen2",
            quantization = "Q4_K_M",
            fileSizeBytes = 1_120_000_000L,
            totalRamBytes = 12L * 1024 * 1024 * 1024,
            availableRamBytes = 6L * 1024 * 1024 * 1024,
            nativeLlamaLoaded = true,
            nativeVulkanAvailable = true,
            modelName = "Qwen2.5 1.5B"
        )
        assertEquals(AdvisorySeverity.RECOMMENDED, qwenAdv.severity)
        assertEquals("LLAMACPP_VULKAN", qwenAdv.recommendedBackendId)
        assertFalse(qwenAdv.isEmbeddingModel)
        assertTrue(qwenAdv.headline.contains("Vulkan GPU"))

        // 2. Large model close to available RAM triggers non-blocking CAUTION
        val ramWarn = GgufParser.evaluateHardwareAdvisory(
            architecture = "gemma2",
            quantization = "Q5_K_M",
            fileSizeBytes = 5_800_000_000L,
            totalRamBytes = 12L * 1024 * 1024 * 1024,
            availableRamBytes = 6_000_000_000L,
            nativeLlamaLoaded = true,
            nativeVulkanAvailable = true,
            modelName = "Gemma 2 9B"
        )
        assertEquals(AdvisorySeverity.CAUTION, ramWarn.severity)
        assertTrue(ramWarn.headline.contains("Warning"))

        // 3. Embedding GGUF architectures are identified for Local RAG assignment
        assertTrue(GgufParser.isEmbeddingArchitecture("gemma-embedding"))
        assertTrue(GgufParser.isEmbeddingArchitecture("nomic-bert"))
        assertTrue(GgufParser.isEmbeddingArchitecture("bert"))
        assertFalse(GgufParser.isEmbeddingArchitecture("qwen2", "Qwen2.5-1.5B"))

        val embedAdv = GgufParser.evaluateHardwareAdvisory(
            architecture = "gemma-embedding",
            quantization = "Q4_K_M",
            fileSizeBytes = 180_000_000L,
            totalRamBytes = 12L * 1024 * 1024 * 1024,
            availableRamBytes = 6L * 1024 * 1024 * 1024,
            nativeLlamaLoaded = true,
            nativeVulkanAvailable = true,
            modelName = "EmbeddingGemma 300M"
        )
        assertTrue(embedAdv.isEmbeddingModel)
        assertEquals("RAG EMBEDDING", embedAdv.badgeLabel)
    }

    @Test
    fun `parses GPU utilization counter formats safely`() {
        assertEquals(42f, GpuUtilizationProbe.parseUtilizationValue("42", false)!!, 0.01f)
        assertEquals(68.5f, GpuUtilizationProbe.parseUtilizationValue("68.5%", false)!!, 0.01f)
        assertEquals(25f, GpuUtilizationProbe.parseUtilizationValue("250 1000", true)!!, 0.01f)
        assertEquals(null, GpuUtilizationProbe.parseUtilizationValue("0 0", true))
    }

    @Test
    fun `computes deterministic GLES 31 FMA reference output`() {
        val out = GlesComputeValidator.expectedFmaResult(1.0f)
        assertTrue(abs(out - 3.0015f) < 0.01f)
    }

    @Test
    fun `separates GPU detection compute and utilization from AI GPU inference on POCO X6 Pro profile`() {
        val vkProbe = NativeGpuProbe.parseVulkanProbeJson(
            """{"available":true,"loaderVersion":"1.3.268","devices":[{"deviceName":"Mali-G615 MC6","deviceType":"INTEGRATED_GPU","apiVersion":"1.3.264","driverVersion":1,"vendorId":5045,"vendorName":"Arm (Mali)","deviceId":1,"hasComputeQueue":true,"hasGraphicsQueue":true,"maxComputeWorkGroupInvocations":1024,"maxComputeSharedMemoryBytes":32768,"deviceLocalMemoryBytes":8589934592,"supportsFp16Int8":true,"supports16BitStorage":true,"supports8BitStorage":true,"supportsCooperativeMatrix":false,"extensionsCount":88}]}"""
        )
        val clProbe = NativeOpenClProbeResult(
            accessible = false,
            library = null,
            detail = "Namespace restricted on Android 16",
            devices = emptyList()
        )
        val glesInfo = GlesProbeInfo(
            renderer = "Mali-G615 MC6",
            vendor = "ARM",
            glVersion = "OpenGL ES 3.2 v1.r47p0",
            glslVersion = "OpenGL ES GLSL ES 3.20",
            computeShaderSupported = true,
            maxComputeWorkGroupInvocations = 1024,
            maxComputeSharedMemoryBytes = 32768
        )
        val utilBlocked = GpuUtilizationMonitorReport(
            state = GpuDiagnosticState.UNAVAILABLE,
            utilizationPercent = null,
            source = "Android 16 Sandbox",
            explanation = "SELinux blocks sysfs GPU counters; GPU is NOT disabled.",
            checkedCounters = listOf("Mali sysfs utilization: blocked by SELinux")
        )
        val computePassed = GpuComputeValidationResult(
            state = GpuDiagnosticState.AVAILABLE,
            executionBackend = "GLES 3.1 Compute Shader + Vulkan 1.3.264 Compute Queue",
            deviceUsed = "Mali-G615 MC6",
            workloadDescription = "65536 F32 FMA shader + 65536 Vulkan buffer fill",
            elementsProcessed = 131072,
            durationMs = 4L,
            verifiedReadback = true,
            detail = "Verified GPU compute on Mali-G615 MC6",
            testedAtMs = 1700000000000L
        )

        val report = HardwareDiagnosticsProvider.assembleGpuDiagnosticsReport(
            glesInfo = glesInfo,
            glEsVersion = "3.2",
            vkProbe = vkProbe,
            clProbe = clProbe,
            vulkanFeatureSupported = true,
            vulkanFeatureVersion = "Vulkan 1.3.264",
            openClVendorFilePresent = true,
            utilizationReport = utilBlocked,
            computeValidation = computePassed,
            socInfo = "MediaTek MT6897",
            activeEngineId = "CPU_KOTLIN",
            nativeLlamaLoaded = false,
            nativeVulkanActive = false,
            nativeProbeLoaded = true
        )

        // 1. GPU Detection MUST be Available even when Utilization Monitoring is Unavailable
        assertEquals(GpuDiagnosticState.AVAILABLE, report.gpuDetectionStatus.state)
        assertEquals(GpuDiagnosticState.UNAVAILABLE, report.gpuUtilizationStatus.state)
        assertTrue(report.gpuUtilizationStatus.summary.contains("NOT disabled"))

        // 2. Graphics API & GPU Compute are Available after validation
        assertEquals(GpuDiagnosticState.AVAILABLE, report.graphicsApiStatus.state)
        assertEquals(GpuDiagnosticState.AVAILABLE, report.gpuComputeStatus.state)

        // 3. Passing GPU compute MUST NOT falsely claim AI GPU Inference is Active or Available
        assertEquals(GpuDiagnosticState.UNAVAILABLE, report.aiGpuInferenceStatus.state)
        assertFalse(report.aiInference.gpuOffloadActive)
        assertFalse(report.aiInference.actualGpuInferenceVerified)
        assertNotEquals(GpuDiagnosticState.ACTIVE, report.aiGpuInferenceStatus.state)

        // 4. All 4 POCO X6 Pro backends are honestly assessed without false claims
        assertEquals(4, report.aiInference.backendAssessments.size)
        assertTrue(report.aiInference.backendAssessments.none { it.state == GpuDiagnosticState.ACTIVE })

        // 5. When native llama.cpp Vulkan reports real offloaded layers (20/29), status transitions to ACTIVE accurately
        val activeVulkanReport = HardwareDiagnosticsProvider.assembleGpuDiagnosticsReport(
            glesInfo = glesInfo,
            glEsVersion = "3.2",
            vkProbe = vkProbe,
            clProbe = clProbe,
            vulkanFeatureSupported = true,
            vulkanFeatureVersion = "Vulkan 1.3.264",
            openClVendorFilePresent = true,
            utilizationReport = utilBlocked,
            computeValidation = computePassed,
            socInfo = "MediaTek MT6897",
            activeEngineId = "LLAMACPP_VULKAN",
            nativeLlamaLoaded = true,
            nativeVulkanAvailable = true,
            nativeVulkanActive = true,
            nativeProbeLoaded = true,
            offloadedGpuLayers = 20,
            totalModelLayers = 29,
            gpuInferenceVerified = true,
            nativeGpuDeviceName = "Mali-G615 MC6"
        )
        assertEquals(GpuDiagnosticState.ACTIVE, activeVulkanReport.aiGpuInferenceStatus.state)
        assertTrue(activeVulkanReport.aiInference.gpuOffloadActive)
        assertEquals(20, activeVulkanReport.aiInference.offloadedLayers)
        assertEquals(29, activeVulkanReport.aiInference.totalLayers)
        assertTrue(activeVulkanReport.aiGpuInferenceStatus.summary.contains("20/29"))
    }
}
