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
        // Construct HardwareDiagnosticsProvider safely using a dummy test proxy? We only call buildGpuDiagnosticsReport via a lightweight test double
        // Instead verify all 5 status invariants via direct report assembly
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

        // Use Kotlin reflection-free direct helper via dummy null-safe construction? HardwareDiagnosticsProvider takes Context.
        // We can invoke buildGpuDiagnosticsReport via a small helper or make buildGpuDiagnosticsReport a companion/object function.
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
    }
}
