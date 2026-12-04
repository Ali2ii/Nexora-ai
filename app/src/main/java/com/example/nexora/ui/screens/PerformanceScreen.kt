package com.example.nexora.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.nexora.ui.BadgeTone
import com.example.nexora.ui.ExecutionBackendControlsCard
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
import com.example.ui.theme.MonoCodeStyle
import com.example.ui.theme.StatusAmber
import com.example.ui.theme.StatusCrimson
import com.example.ui.theme.StatusEmerald

@Composable
fun PerformanceScreen(viewModel: NexoraViewModel) {
    val hw by viewModel.hardwareSnapshot.collectAsStateWithLifecycle()
    val history by viewModel.telemetryHistory.collectAsStateWithLifecycle()
    val metrics by viewModel.inferenceMetrics.collectAsStateWithLifecycle()
    val runtime by viewModel.runtimeInfo.collectAsStateWithLifecycle()
    val prefs by viewModel.preferences.collectAsStateWithLifecycle()
    val benchmarks by viewModel.benchmarks.collectAsStateWithLifecycle()
    val logs by viewModel.recentLogs.collectAsStateWithLifecycle()
    val isRunning by viewModel.isBenchmarkRunning.collectAsStateWithLifecycle()
    val isModelLoading by viewModel.isModelLoading.collectAsStateWithLifecycle()
    val isGpuDiagRunning by viewModel.isGpuDiagRunning.collectAsStateWithLifecycle()

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("performance_screen"),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            WorkstationCard {
                SectionHeader(
                    title = "Inference & Hardware Monitor",
                    subtitle = "Measured directly from active engine and Android OS",
                    icon = Icons.Outlined.Speed
                )
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MetricTile(
                        label = "Decode Speed",
                        value = Formatters.tokPerSec(metrics.tokensPerSec),
                        sublabel = "Prompt: ${Formatters.tokPerSec(metrics.promptTokensPerSec)}",
                        accent = ElectricBlue,
                        modifier = Modifier.weight(1f)
                    )
                    MetricTile(
                        label = "TTFT",
                        value = Formatters.millis(metrics.timeToFirstTokenMs),
                        sublabel = "Load: ${Formatters.millis(metrics.modelLoadTimeMs)}",
                        accent = CyanPulse,
                        modifier = Modifier.weight(1f)
                    )
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MetricTile(
                        label = "RAM Used",
                        value = hw?.let { Formatters.bytes(it.usedRamBytes) } ?: Formatters.UNAVAILABLE,
                        sublabel = hw?.let { "Heap: ${Formatters.bytes(it.appHeapUsedBytes)}" } ?: Formatters.UNAVAILABLE,
                        accent = StatusEmerald,
                        modifier = Modifier.weight(1f)
                    )
                    MetricTile(
                        label = "Thermal / Temp",
                        value = hw?.thermalStatus ?: Formatters.UNAVAILABLE,
                        sublabel = Formatters.tempC(hw?.batteryTempC),
                        accent = StatusAmber,
                        modifier = Modifier.weight(1f)
                    )
                }
                RealTimeTelemetryChart(samples = history)
                KeyValueRow(
                    "AI GPU Inference",
                    hw?.gpuDiagnostics?.aiGpuInferenceStatus?.let { status ->
                        if (status.summary.startsWith(status.state.label, ignoreCase = true)) {
                            status.summary
                        } else {
                            "${status.state.label} — ${status.summary}"
                        }
                    } ?: Formatters.UNAVAILABLE
                )
                KeyValueRow(
                    "Loaded Model",
                    runtime.loadedModelName?.let { name ->
                        if (runtime.totalModelLayers > 0) {
                            "$name (${runtime.offloadedGpuLayers}/${runtime.totalModelLayers} GPU • ${runtime.activeThreads}T)"
                        } else "$name (${runtime.activeThreads}T)"
                    } ?: "None"
                )

                Button(
                    onClick = { viewModel.runLiveBenchmark() },
                    enabled = !isRunning && runtime.loadedModelId != null,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("run_benchmark_button")
                ) {
                    if (isRunning) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                        Text("Running Live ${if (runtime.offloadedGpuLayers > 0) "Vulkan GPU" else "Local"} Benchmark...")
                    } else {
                        Icon(Icons.Outlined.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            if (runtime.loadedModelId == null) "Load a Model to Run Benchmark"
                            else "Run 32-Token Deterministic Benchmark"
                        )
                    }
                }
            }
        }

        // Execution Backend & GPU Offload Layer Controls
        item {
            ExecutionBackendControlsCard(
                preferredBackendMode = prefs.preferredBackendMode,
                gpuOffloadLayers = prefs.gpuOffloadLayers,
                runtimeInfo = runtime,
                nativeLlamaLoaded = viewModel.nativeLlamaLoaded,
                nativeVulkanAvailable = viewModel.nativeVulkanAvailable,
                onSelectBackendMode = { viewModel.selectBackendMode(it) },
                onChangeGpuLayers = { viewModel.setGpuOffloadLayers(it) },
                isReloading = isModelLoading,
                onReloadActiveModel = { viewModel.reloadActiveModelWithCurrentSettings() }
            )
        }

        // Dedicated GPU Diagnostics & Compute Validation Panel (expanded by default in Performance screen)
        item {
            com.example.nexora.ui.GpuDiagnosticsPanel(
                report = hw?.gpuDiagnostics,
                isTesting = isGpuDiagRunning,
                onRunDiagnosticTest = { viewModel.runGpuDiagnosticTest() },
                showTechnicalDetailsDefault = true
            )
        }

        // Benchmark History (strictly labeled per model/quant/context/backend)
        item {
            SectionHeader(
                title = "Benchmark History (${benchmarks.size})",
                subtitle = "Compare runs with matching model, quantization, and context size only"
            )
        }

        if (benchmarks.isEmpty()) {
            item {
                WorkstationCard {
                    Text(
                        text = "No benchmark sessions recorded yet.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        } else {
            items(benchmarks, key = { it.id }) { session ->
                WorkstationCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(text = session.modelName, style = MaterialTheme.typography.titleSmall)
                            Text(
                                text = "${session.quantization} • ctx ${session.contextSize} • ${session.backend}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.secondary
                            )
                        }
                        StatusBadge(
                            label = Formatters.tokPerSec(session.generationTokPerSec),
                            tone = BadgeTone.EMERALD
                        )
                    }
                    KeyValueRow("Prompt / TTFT", "${Formatters.tokPerSec(session.promptEvalTokPerSec)} • ${Formatters.millis(session.timeToFirstTokenMs)}")
                    KeyValueRow("Duration / Tokens", "${Formatters.millis(session.durationMs)} • ${session.generatedTokens} tok")
                    KeyValueRow("Temp / Thermal", "${Formatters.tempC(session.deviceTempC)} • ${session.thermalStatus}")
                    session.notes.takeIf { it.isNotBlank() }?.let { note ->
                        KeyValueRow("Run Config", note)
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = Formatters.dateShort(session.createdAt),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        IconButton(onClick = { viewModel.deleteBenchmark(session.id) }) {
                            Icon(Icons.Outlined.Delete, contentDescription = "Delete benchmark", tint = StatusCrimson)
                        }
                    }
                }
            }
        }

        // Runtime Logs
        item {
            WorkstationCard {
                SectionHeader(
                    title = "Sanitized Runtime Logs",
                    subtitle = "No prompt contents logged unless explicitly enabled",
                    icon = Icons.Outlined.Terminal,
                    trailing = {
                        TextButton(onClick = { viewModel.clearLogs() }) { Text("Clear") }
                    }
                )
                if (logs.isEmpty()) {
                    Text(
                        text = "No runtime events recorded yet.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    logs.take(25).forEachIndexed { idx, log ->
                        if (idx > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Text(
                            text = "${Formatters.timeShort(log.timestamp)} [${log.level}][${log.category}] ${log.message}",
                            style = MonoCodeStyle,
                            color = when (log.level) {
                                "ERROR" -> StatusCrimson
                                "WARN" -> StatusAmber
                                else -> MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                    }
                }
            }
        }

        item { Spacer(Modifier.height(12.dp)) }
    }
}
