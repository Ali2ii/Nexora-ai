package com.example.nexora.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeveloperBoard
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.nexora.ui.BadgeTone
import com.example.nexora.ui.ExecutionBackendControlsCard
import com.example.nexora.ui.NexoraViewModel
import com.example.nexora.ui.SectionHeader
import com.example.nexora.ui.StatusBadge
import com.example.nexora.ui.WorkstationCard

@Composable
fun SettingsScreen(viewModel: NexoraViewModel) {
    val prefs by viewModel.preferences.collectAsStateWithLifecycle()
    val backends by viewModel.allBackends.collectAsStateWithLifecycle()
    val runtime by viewModel.runtimeInfo.collectAsStateWithLifecycle()
    val isModelLoading by viewModel.isModelLoading.collectAsStateWithLifecycle()

    var tempText by remember { mutableStateOf(prefs.defaultTemperature.toString()) }
    var topPText by remember { mutableStateOf(prefs.defaultTopP.toString()) }
    var ctxText by remember { mutableStateOf(prefs.defaultContextSize.toString()) }
    var maxTokText by remember { mutableStateOf(prefs.defaultMaxTokens.toString()) }
    var threadsText by remember { mutableStateOf(prefs.defaultCpuThreads.toString()) }
    var sysPrompt by remember { mutableStateOf(prefs.defaultSystemPrompt) }

    LaunchedEffect(prefs) {
        tempText = prefs.defaultTemperature.toString()
        topPText = prefs.defaultTopP.toString()
        ctxText = prefs.defaultContextSize.toString()
        maxTokText = prefs.defaultMaxTokens.toString()
        threadsText = prefs.defaultCpuThreads.toString()
        sysPrompt = prefs.defaultSystemPrompt
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("settings_screen"),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            WorkstationCard {
                SectionHeader(
                    title = "Privacy & Local-First Controls",
                    subtitle = "No cloud inference • No mandatory account • No Firebase",
                    icon = Icons.Outlined.Lock
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Strict Offline Mode", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "Blocks all outbound Hugging Face downloads while keeping local inference & LAN server available.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Switch(
                        checked = prefs.strictOfflineMode,
                        onCheckedChange = { viewModel.setStrictOfflineMode(it) },
                        modifier = Modifier.testTag("strict_offline_switch")
                    )
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Dark Workstation Theme", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "Deep navy & charcoal dark-first interface",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = prefs.darkTheme,
                        onCheckedChange = { viewModel.setDarkTheme(it) },
                        modifier = Modifier.testTag("dark_theme_switch")
                    )
                }
            }
        }

        item {
            WorkstationCard {
                SectionHeader(
                    title = "Hardware Telemetry Polling",
                    subtitle = "Adjust dashboard refresh rate to balance responsiveness and battery",
                    icon = Icons.Outlined.Settings
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(1000 to "1s", 2000 to "2s", 5000 to "5s").forEach { (ms, label) ->
                        FilterChip(
                            selected = prefs.telemetryIntervalMs == ms,
                            onClick = { viewModel.setTelemetryInterval(ms) },
                            label = { Text(label) }
                        )
                    }
                }
            }
        }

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

        item {
            WorkstationCard {
                SectionHeader(
                    title = "Default Inference Parameters",
                    subtitle = "Applied to new chat sessions and model loads",
                    icon = Icons.Outlined.Tune
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = tempText,
                        onValueChange = { tempText = it },
                        label = { Text("Temp") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = topPText,
                        onValueChange = { topPText = it },
                        label = { Text("Top-P") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = threadsText,
                        onValueChange = { threadsText = it.filter(Char::isDigit) },
                        label = { Text("Threads") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = ctxText,
                        onValueChange = { ctxText = it.filter(Char::isDigit) },
                        label = { Text("Context Size") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = maxTokText,
                        onValueChange = { maxTokText = it.filter(Char::isDigit) },
                        label = { Text("Max Tokens") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }
                OutlinedTextField(
                    value = sysPrompt,
                    onValueChange = { sysPrompt = it },
                    label = { Text("Default System Prompt") },
                    minLines = 2,
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth()
                )
                Button(
                    onClick = {
                        viewModel.saveDefaultInferenceSettings(
                            temperature = tempText.toFloatOrNull() ?: prefs.defaultTemperature,
                            topP = topPText.toFloatOrNull() ?: prefs.defaultTopP,
                            contextSize = ctxText.toIntOrNull() ?: prefs.defaultContextSize,
                            maxTokens = maxTokText.toIntOrNull() ?: prefs.defaultMaxTokens,
                            cpuThreads = threadsText.toIntOrNull() ?: prefs.defaultCpuThreads,
                            systemPrompt = sysPrompt
                        )
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("save_inference_defaults_button")
                ) {
                    Text("Save Defaults")
                }
            }
        }

        item {
            WorkstationCard {
                SectionHeader(
                    title = "Inference Engine Backends",
                    subtitle = "Replaceable engine architecture & hardware validation status",
                    icon = Icons.Outlined.DeveloperBoard
                )
                backends.forEachIndexed { idx, rt ->
                    if (idx > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = rt.displayName,
                                style = MaterialTheme.typography.titleSmall,
                                modifier = Modifier.weight(1f)
                            )
                            StatusBadge(
                                label = if (rt.isAvailable) "AVAILABLE" else "UNAVAILABLE",
                                tone = if (rt.isAvailable) BadgeTone.EMERALD else BadgeTone.NEUTRAL
                            )
                        }
                        Text(
                            text = rt.availabilityReason,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        item { Spacer(Modifier.height(12.dp)) }
    }
}
