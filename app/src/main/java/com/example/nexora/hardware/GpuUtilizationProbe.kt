package com.example.nexora.hardware

import android.os.Build
import java.io.File

/**
 * Probes read-only GPU utilization counters when exposed by the kernel/driver.
 * On Android 14–16 (including POCO X6 Pro / MediaTek MT6897), SELinux restricts
 * untrusted apps from reading Mali/GED sysfs counters and Android provides no public
 * universal GPU utilization API. Reports Unavailable with an explicit explanation
 * without ever reporting the GPU as disabled.
 */
object GpuUtilizationProbe {

    private data class CounterCandidate(val label: String, val path: String, val isRatioPair: Boolean = false)

    private val CANDIDATES = listOf(
        CounterCandidate("Mali sysfs utilization", "/sys/class/misc/mali0/device/utilization"),
        CounterCandidate("MediaTek GED gpu_loading", "/sys/module/ged/parameters/gpu_loading"),
        CounterCandidate("MediaTek GED hal utilization", "/sys/kernel/ged/hal/gpu_utilization"),
        CounterCandidate("Mali dvfs utilization", "/sys/devices/platform/13000000.mali/utilization"),
        CounterCandidate("Adreno kgsl gpubusy", "/sys/class/kgsl/kgsl-3d0/gpubusy", isRatioPair = true)
    )

    fun probe(): GpuUtilizationMonitorReport {
        val checked = mutableListOf<String>()

        for (candidate in CANDIDATES) {
            val file = File(candidate.path)
            val canRead = runCatching { file.exists() && file.canRead() }.getOrDefault(false)
            if (canRead) {
                val parsed = runCatching {
                    val raw = file.readText().trim()
                    parseUtilizationValue(raw, candidate.isRatioPair)
                }.getOrNull()
                if (parsed != null) {
                    return GpuUtilizationMonitorReport(
                        state = GpuDiagnosticState.AVAILABLE,
                        utilizationPercent = parsed,
                        source = "${candidate.label} (${candidate.path})",
                        explanation = "Live GPU utilization counter read from ${candidate.path}.",
                        checkedCounters = checked + "${candidate.label}: readable"
                    )
                }
                checked.add("${candidate.label}: unreadable format")
            } else {
                val exists = runCatching { file.exists() }.getOrDefault(false)
                checked.add("${candidate.label}: ${if (exists) "blocked by SELinux" else "not exposed"}")
            }
        }

        return GpuUtilizationMonitorReport(
            state = GpuDiagnosticState.UNAVAILABLE,
            utilizationPercent = null,
            source = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) Sandbox",
            explanation = "Android does not expose a public universal GPU utilization % API, and SELinux blocks standard apps from reading Mali/MediaTek kernel counters. This only affects live utilization telemetry — it does NOT mean the GPU is unavailable or disabled.",
            checkedCounters = checked
        )
    }

    internal fun parseUtilizationValue(raw: String, isRatioPair: Boolean): Float? {
        if (raw.isBlank()) return null
        if (isRatioPair) {
            val parts = raw.split(Regex("\\s+")).mapNotNull { it.toLongOrNull() }
            if (parts.size >= 2 && parts[1] > 0L) {
                return ((parts[0].toFloat() / parts[1].toFloat()) * 100f).coerceIn(0f, 100f)
            }
            return null
        }
        val firstNum = Regex("""\d+(\.\d+)?""").find(raw)?.value?.toFloatOrNull() ?: return null
        return firstNum.coerceIn(0f, 100f)
    }
}
