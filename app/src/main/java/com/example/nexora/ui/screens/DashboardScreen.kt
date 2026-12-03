package com.example.nexora.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.DeveloperBoard
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.nexora.ui.BadgeTone
import com.example.nexora.ui.Formatters
import com.example.nexora.ui.KeyValueRow
import com.example.nexora.ui.MetricTile
import com.example.nexora.ui.NexoraViewModel
import com.example.nexora.ui.RealTimeTelemetryChart
import com.example.nexora.ui.SectionHeader
import com.example.nexora.ui.StatusBadge
import com.example.nexora.ui.WorkstationCard
import com.example.ui.theme.CyanPulse
import com.example.ui.theme.ElectricBlue
import com.example.ui.theme.StatusAmber
import com.example.ui.theme.StatusCrimson
import com.example.ui.theme.StatusEmerald

@Composable
fun DashboardScreen(
    viewModel: NexoraViewModel,
    onNavigateToModels: () -> Unit,
    onNavigateToServer: () -> Unit,
    onNavigateToChat: () -> Unit
) {
    val hw by viewModel.hardwareSnapshot.collectAsStateWithLifecycle()
    val history by viewModel.telemetryHistory.collectAsStateWithLifecycle()
    val runtime by viewModel.runtimeInfo.collectAsStateWithLifecycle()
    val infMetrics by viewModel.inferenceMetrics.collectAsStateWithLifecycle()
    val server by viewModel.serverState.collectAsStateWithLifecycle()
    val isGpuDiagRunning by viewModel.isGpuDiagRunning.collectAsStateWithLifecycle()

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("dashboard_screen"),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Brand & Workstation Status Hero
        item {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(MaterialTheme.shapes.large)
                    .background(
                        Brush.linearGradient(
                            colors = listOf(
                                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f),
                                MaterialTheme.colorScheme.surfaceContainer
                            )
                        )
                    )
                    .padding(16.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Image(
                            painter = painterResource(id = R.drawable.ic_nexora_neural_foreground_1796241550549),
                            contentDescription = "Nexora AI neural emblem",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .size(48.dp)
                                .clip(RoundedCornerShape(12.dp))
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.app_name),
                                style = MaterialTheme.typography.headlineMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = stringResource(R.string.app_tagline),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        StatusBadge(
                            label = if (server.isRunning) "SERVER LIVE" else "LOCAL ONLY",
                            tone = if (server.isRunning) BadgeTone.EMERALD else BadgeTone.BLUE
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = onNavigateToModels,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("dash_open_models")
                        ) {
                            Text(if (runtime.loadedModelId == null) "Load Model" else "Models")
                        }
                        OutlinedButton(
                            onClick = onNavigateToServer,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("dash_open_server")
                        ) {
                            Text(if (server.isRunning) "Server Live" else "Start Server")
                        }
                        OutlinedButton(
                            onClick = onNavigateToChat,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("dash_open_chat")
                        ) {
                            Text("Chat")
                        }
                    }
                }
            }
        }

        // Active Runtime & Server Strip
        item {
            WorkstationCard {
                SectionHeader(
                    title = "Active AI Runtime",
                    subtitle = runtime.displayName,
                    icon = Icons.Outlined.Bolt,
                    trailing = {
                        StatusBadge(
                            label = if (runtime.loadedModelId != null) "MODEL READY" else "IDLE",
                            tone = if (runtime.loadedModelId != null) BadgeTone.EMERALD else BadgeTone.AMBER
                        )
                    }
                )
                KeyValueRow("Loaded Model", runtime.loadedModelName ?: "None loaded")
                KeyValueRow("Execution Backend", infMetrics.backendLabel)
                if (runtime.loadedModelId != null && runtime.totalModelLayers > 0) {
                    KeyValueRow(
                        "GPU Offload Layers",
                        "${runtime.offloadedGpuLayers} / ${runtime.totalModelLayers} layers" +
                            (runtime.gpuDeviceName?.let { " ($it)" } ?: "")
                    )
                }
                KeyValueRow(
                    "Local API Server",
                    if (server.isRunning) "${server.dashboardUrl} (${server.activeConnections} conn)" else "Stopped (Disabled by default)"
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MetricTile(
                        label = "Decode",
                        value = Formatters.tokPerSec(infMetrics.tokensPerSec),
                        sublabel = "Prompt: ${Formatters.tokPerSec(infMetrics.promptTokensPerSec)}",
                        accent = ElectricBlue,
                        modifier = Modifier.weight(1f)
                    )
                    MetricTile(
                        label = "TTFT",
                        value = Formatters.millis(infMetrics.timeToFirstTokenMs),
                        sublabel = "Load: ${Formatters.millis(infMetrics.modelLoadTimeMs)}",
                        accent = CyanPulse,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        // Real-Time Hardware Telemetry Chart
        item {
            WorkstationCard {
                SectionHeader(
                    title = "Real-Time Telemetry",
                    subtitle = "Live Android system memory & app process CPU",
                    icon = Icons.Outlined.Speed
                )
                RealTimeTelemetryChart(samples = history)
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MetricTile(
                        label = "RAM Used",
                        value = hw?.let { Formatters.percent(it.ramUsedPercent) } ?: Formatters.UNAVAILABLE,
                        sublabel = hw?.let { "${Formatters.bytes(it.availableRamBytes)} free" } ?: Formatters.UNAVAILABLE,
                        accent = ElectricBlue,
                        modifier = Modifier.weight(1f)
                    )
                    MetricTile(
                        label = "Process CPU",
                        value = Formatters.percent(hw?.processCpuPercent),
                        sublabel = hw?.let { "${it.cpuCores} cores • ${it.cpuArchitecture}" } ?: Formatters.UNAVAILABLE,
                        accent = CyanPulse,
                        modifier = Modifier.weight(1f)
                    )
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val thermalToneColor = when (hw?.thermalStatus) {
                        "Nominal" -> StatusEmerald
                        "Light", "Moderate" -> StatusAmber
                        "Severe", "Critical", "Emergency" -> StatusCrimson
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    }
                    MetricTile(
                        label = "Thermal",
                        value = hw?.thermalStatus ?: Formatters.UNAVAILABLE,
                        sublabel = "Battery: ${Formatters.tempC(hw?.batteryTempC)}",
                        accent = thermalToneColor,
                        modifier = Modifier.weight(1f)
                    )
                    MetricTile(
                        label = "GPU Hardware",
                        value = hw?.gpuDiagnostics?.gpuDetectionStatus?.state?.label ?: Formatters.UNAVAILABLE,
                        sublabel = hw?.gpuRenderer ?: Formatters.UNAVAILABLE,
                        accent = if (hw?.gpuDiagnostics?.gpuDetectionStatus?.state == com.example.nexora.hardware.GpuDiagnosticState.AVAILABLE) StatusEmerald else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        // Separated 5-State GPU Diagnostics Panel
        item {
            com.example.nexora.ui.GpuDiagnosticsPanel(
                report = hw?.gpuDiagnostics,
                isTesting = isGpuDiagRunning,
                onRunDiagnosticTest = { viewModel.runGpuDiagnosticTest() },
                showTechnicalDetailsDefault = false
            )
        }

        // Hardware Diagnostics Spec Table
        item {
            WorkstationCard {
                SectionHeader(
                    title = "Hardware Diagnostics",
                    subtitle = "Verified Android OS & SoC telemetry (never fabricated)",
                    icon = Icons.Outlined.Memory
                )
                val snap = hw
                KeyValueRow("Device", snap?.deviceName ?: Formatters.UNAVAILABLE)
                KeyValueRow("OS", snap?.androidVersion ?: Formatters.UNAVAILABLE)
                KeyValueRow("SoC / Platform", snap?.socInfo ?: Formatters.UNAVAILABLE)
                KeyValueRow(
                    "CPU Architecture",
                    snap?.let {
                        val freq = it.maxCpuFreqMhz?.let { mhz -> " • ${mhz} MHz" } ?: ""
                        "${it.cpuArchitecture} (${it.cpuCores} cores$freq)"
                    } ?: Formatters.UNAVAILABLE
                )
                KeyValueRow(
                    "Memory (RAM)",
                    snap?.let { "${Formatters.bytes(it.availableRamBytes)} avail / ${Formatters.bytes(it.totalRamBytes)} total" }
                        ?: Formatters.UNAVAILABLE
                )
                KeyValueRow(
                    "Storage",
                    snap?.let { "${Formatters.bytes(it.availableStorageBytes)} free / ${Formatters.bytes(it.totalStorageBytes)}" }
                        ?: Formatters.UNAVAILABLE
                )
                KeyValueRow(
                    "GPU / OpenGL ES",
                    snap?.let { "${it.gpuRenderer ?: Formatters.UNAVAILABLE} (GLES ${it.glEsVersion})" }
                        ?: Formatters.UNAVAILABLE
                )
                KeyValueRow(
                    "Vulkan Support",
                    snap?.let { if (it.vulkanSupported) (it.vulkanVersionLabel ?: "Supported") else "Unavailable" }
                        ?: Formatters.UNAVAILABLE
                )
                KeyValueRow(
                    "Battery",
                    snap?.let {
                        val pct = it.batteryLevelPercent?.let { p -> "$p%" } ?: Formatters.UNAVAILABLE
                        val chg = when (it.isCharging) {
                            true -> " (Charging)"
                            false -> " (Discharging)"
                            null -> ""
                        }
                        "$pct$chg • ${Formatters.tempC(it.batteryTempC)}"
                    } ?: Formatters.UNAVAILABLE
                )
            }
        }

        // Accelerator Capability Report
        item {
            WorkstationCard {
                SectionHeader(
                    title = "Accelerator Capability Matrix",
                    subtitle = "Reported strictly from verified runtime probes",
                    icon = Icons.Outlined.DeveloperBoard
                )
                val caps = hw?.accelerators.orEmpty()
                if (caps.isEmpty()) {
                    Text(
                        text = "Probing hardware capabilities...",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    caps.forEachIndexed { idx, cap ->
                        if (idx > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = cap.name,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.weight(1f)
                                )
                                StatusBadge(
                                    label = when {
                                        cap.isActive -> "ACTIVE"
                                        cap.runtimeIntegrated -> "READY"
                                        cap.hardwareDetected -> "HW ONLY"
                                        else -> "UNAVAILABLE"
                                    },
                                    tone = when {
                                        cap.isActive -> BadgeTone.EMERALD
                                        cap.runtimeIntegrated -> BadgeTone.BLUE
                                        cap.hardwareDetected -> BadgeTone.AMBER
                                        else -> BadgeTone.NEUTRAL
                                    }
                                )
                            }
                            Text(
                                text = cap.detail,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }

        item { Spacer(Modifier.height(12.dp)) }
    }
}
