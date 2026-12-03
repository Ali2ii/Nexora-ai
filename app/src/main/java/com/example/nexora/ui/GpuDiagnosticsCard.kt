package com.example.nexora.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.nexora.hardware.GpuDiagnosticState
import com.example.nexora.hardware.GpuDiagnosticsReport
import com.example.nexora.hardware.GpuStatusItem

fun GpuDiagnosticState.toBadgeTone(): BadgeTone = when (this) {
    GpuDiagnosticState.ACTIVE, GpuDiagnosticState.AVAILABLE -> BadgeTone.EMERALD
    GpuDiagnosticState.NOT_TESTED -> BadgeTone.BLUE
    GpuDiagnosticState.UNAVAILABLE -> BadgeTone.AMBER
    GpuDiagnosticState.NOT_SUPPORTED -> BadgeTone.NEUTRAL
    GpuDiagnosticState.FAILED -> BadgeTone.CRIMSON
}

@Composable
fun GpuDiagnosticsPanel(
    report: GpuDiagnosticsReport?,
    isTesting: Boolean,
    onRunDiagnosticTest: () -> Unit,
    showTechnicalDetailsDefault: Boolean = false
) {
    var showDetails by rememberSaveable { mutableStateOf(showTechnicalDetailsDefault) }

    WorkstationCard(modifier = Modifier.testTag("gpu_diagnostics_card")) {
        SectionHeader(
            title = "GPU Diagnostics",
            subtitle = "Separated hardware detection, APIs, compute, AI inference & telemetry",
            icon = Icons.Outlined.Memory
        )

        if (report == null) {
            Text(
                text = "Probing GPU hardware and graphics APIs...",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            return@WorkstationCard
        }

        val npuStatusItem = GpuStatusItem(
            title = "NPU / NNAPI & LiteRT Readiness",
            state = report.npuDiagnostics.state,
            summary = report.npuDiagnostics.summary,
            detail = report.npuDiagnostics.litertNote
        )

        val items = listOf(
            report.gpuDetectionStatus,
            report.graphicsApiStatus,
            report.gpuComputeStatus,
            report.aiGpuInferenceStatus,
            report.gpuUtilizationStatus,
            npuStatusItem
        )

        items.forEachIndexed { idx, item ->
            if (idx > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            GpuStatusRow(item)
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        // Real GPU Diagnostic Validation Action + Last Run Summary
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Button(
                onClick = onRunDiagnosticTest,
                enabled = !isTesting,
                modifier = Modifier
                    .weight(1f)
                    .testTag("run_gpu_diagnostic_test")
            ) {
                if (isTesting) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                    Text("Validating GPU...")
                } else {
                    Icon(Icons.Outlined.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Run GPU Diagnostic Test")
                }
            }
            OutlinedButton(
                onClick = { showDetails = !showDetails },
                modifier = Modifier.testTag("toggle_gpu_details")
            ) {
                Icon(
                    imageVector = if (showDetails) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                    contentDescription = if (showDetails) "Hide GPU technical details" else "Show GPU technical details",
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(4.dp))
                Text(if (showDetails) "Less" else "Details")
            }
        }

        val validation = report.computeValidation
        if (validation.testedAtMs != null) {
            KeyValueRow("Last Compute Backend", validation.executionBackend)
            KeyValueRow("Device / Readback", "${validation.deviceUsed} • ${if (validation.verifiedReadback) "Verified" else "Unverified"}")
            KeyValueRow(
                "Workload / Duration",
                "${validation.elementsProcessed} elems • ${Formatters.millis(validation.durationMs)}"
            )
        }

        AnimatedVisibility(visible = showDetails) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Text(
                    text = "A. GPU Identification & Graphics APIs",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary
                )
                val id = report.identification
                KeyValueRow("Vendor / Renderer", "${id.vendor ?: Formatters.UNAVAILABLE} • ${id.renderer ?: Formatters.UNAVAILABLE}")
                KeyValueRow("OpenGL ES Driver", id.glDriverVersion ?: "GLES ${id.glEsVersion}")
                KeyValueRow("GLSL Version", id.glslVersion ?: Formatters.UNAVAILABLE)
                KeyValueRow(
                    "GLES 3.1 Compute",
                    if (id.glesComputeSupported) {
                        "Supported (max ${id.glesMaxComputeInvocations ?: 0} inv, ${Formatters.bytes(id.glesMaxComputeSharedMemBytes?.toLong())} shared)"
                    } else "Not Supported"
                )
                KeyValueRow(
                    "Vulkan Loader / OS",
                    listOfNotNull(
                        id.vulkanLoaderVersion?.let { "Loader $it" },
                        id.vulkanFeatureVersion
                    ).joinToString(" • ").ifBlank { if (id.vulkanFeatureSupported) "Supported" else "Not Supported" }
                )

                if (id.vulkanPhysicalDevices.isEmpty()) {
                    KeyValueRow(
                        "Vulkan Physical Devices",
                        id.vulkanProbeError ?: "None enumerated"
                    )
                } else {
                    id.vulkanPhysicalDevices.forEachIndexed { idx, dev ->
                        KeyValueRow(
                            "Vulkan Device #$idx",
                            "${dev.deviceName} (${dev.deviceType}, API ${dev.apiVersion}, ${dev.vendorName})"
                        )
                        KeyValueRow(
                            "Vulkan Compute & Memory",
                            "computeQueue=${dev.hasComputeQueue}, localMem=${Formatters.bytes(dev.deviceLocalMemoryBytes)}, maxWg=${dev.maxComputeWorkGroupInvocations}"
                        )
                        KeyValueRow(
                            "Vulkan AI Extensions",
                            "fp16/int8=${dev.supportsFp16Int8}, 16bit=${dev.supports16BitStorage}, 8bit=${dev.supports8BitStorage}, coopMat=${dev.supportsCooperativeMatrix} (${dev.extensionsCount} exts)"
                        )
                    }
                }

                KeyValueRow(
                    "OpenCL Runtime",
                    when {
                        id.openClDevices.isNotEmpty() -> id.openClDevices.joinToString { "${it.deviceName} (${it.computeUnits} CUs)" }
                        id.openClVendorFilePresent -> "Vendor file exists; app access blocked (${id.openClProbeDetail})"
                        else -> "Unavailable (${id.openClProbeDetail})"
                    }
                )

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Text(
                    text = "B. GPU Utilization Monitoring Probe",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary
                )
                KeyValueRow("Telemetry Source", report.utilizationMonitor.source)
                KeyValueRow("Checked Counters", report.utilizationMonitor.checkedCounters.joinToString(" • "))

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Text(
                    text = "C. AI GPU Backend Compatibility",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary
                )
                KeyValueRow("Active AI Backend", report.aiInference.activeExecutionBackend)
                KeyValueRow(
                    "GPU Offload Layers",
                    if (report.aiInference.totalLayers > 0) {
                        "${report.aiInference.offloadedLayers} / ${report.aiInference.totalLayers} layers"
                    } else {
                        "${report.aiInference.offloadedLayers} layers (no model loaded)"
                    }
                )
                KeyValueRow(
                    "Init vs Verified GPU",
                    "initialized=${report.aiInference.runtimeInitialized} • gpuInferenceVerified=${report.aiInference.actualGpuInferenceVerified}"
                )
                report.aiInference.backendAssessments.forEach { b ->
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = b.displayName,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f)
                            )
                            StatusBadge(label = b.state.label.uppercase(), tone = b.state.toBadgeTone())
                        }
                        Text(
                            text = "HW: ${b.hardwareReadiness}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = "Runtime: ${b.runtimeStatus}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Text(
                    text = "D. NPU / NNAPI & LiteRT Readiness",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary
                )
                val npu = report.npuDiagnostics
                KeyValueRow("NNAPI Runtime", if (npu.nnapiLibraryLoaded) "libneuralnetworks.so loaded" else "Unavailable")
                KeyValueRow(
                    "NNAPI Accelerators",
                    if (npu.acceleratorDeviceNames.isNotEmpty()) {
                        npu.acceleratorDeviceNames.joinToString("; ")
                    } else if (npu.nnapiDevices.isNotEmpty()) {
                        npu.nnapiDevices.joinToString("; ") { "${it.name} (${it.type})" }
                    } else {
                        "None enumerated"
                    }
                )
                KeyValueRow(
                    "MediaTek NeuroPilot",
                    "onDisk=${npu.neuroPilotVendorFiles.size} • appAccessible=${npu.neuroPilotAccessibleLibs.size}"
                )
                Text(
                    text = npu.detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun GpuStatusRow(item: GpuStatusItem) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = item.title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f)
            )
            StatusBadge(
                label = item.state.label.uppercase(),
                tone = item.state.toBadgeTone()
            )
        }
        Text(
            text = item.summary,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.secondary
        )
        Text(
            text = item.detail,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
