package com.example.nexora.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.nexora.inference.RuntimeInfo
import kotlin.math.roundToInt

/**
 * Reusable Execution Backend & GPU Offload Layer (n_gpu_layers) control card
 * shared across Models, Performance, and Settings screens.
 */
@Composable
fun ExecutionBackendControlsCard(
    preferredBackendMode: String,
    gpuOffloadLayers: Int,
    runtimeInfo: RuntimeInfo,
    nativeLlamaLoaded: Boolean,
    nativeVulkanAvailable: Boolean,
    onSelectBackendMode: (String) -> Unit,
    onChangeGpuLayers: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val options = listOf(
        "AUTO" to "Auto",
        "LLAMACPP_VULKAN" to "Vulkan GPU",
        "LLAMACPP_CPU" to "Native CPU"
    )
    val selectedMode = preferredBackendMode.uppercase()
    val vulkanSliderEnabled = nativeVulkanAvailable && selectedMode != "LLAMACPP_CPU"

    // Map -1 ("All layers") to slider position 65f for smooth UX
    val sliderPos = if (gpuOffloadLayers < 0) 65f else gpuOffloadLayers.coerceIn(0, 64).toFloat()
    val layersLabel = when {
        !vulkanSliderEnabled -> "0 (CPU only)"
        gpuOffloadLayers < 0 -> "All (-1)"
        gpuOffloadLayers == 0 -> "0 (CPU only)"
        else -> "$gpuOffloadLayers layers"
    }

    WorkstationCard(modifier = modifier.testTag("execution_backend_controls_card")) {
        SectionHeader(
            title = "Execution Backend & GPU Offload",
            subtitle = when {
                nativeVulkanAvailable -> "Native llama.cpp ready (ARM64 NEON/i8mm + Vulkan GPU)"
                nativeLlamaLoaded -> "Native llama.cpp CPU ready (Vulkan GPU device not exposed)"
                else -> "Kotlin CPU fallback active (native arm64-v8a library unavailable)"
            },
            icon = Icons.Outlined.Memory,
            trailing = {
                StatusBadge(
                    label = when {
                        runtimeInfo.offloadedGpuLayers > 0 -> "VULKAN ACTIVE"
                        nativeVulkanAvailable -> "VULKAN READY"
                        nativeLlamaLoaded -> "CPU READY"
                        else -> "FALLBACK"
                    },
                    tone = when {
                        runtimeInfo.offloadedGpuLayers > 0 -> BadgeTone.EMERALD
                        nativeVulkanAvailable || nativeLlamaLoaded -> BadgeTone.BLUE
                        else -> BadgeTone.AMBER
                    }
                )
            }
        )

        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
            options.forEachIndexed { idx, (modeId, label) ->
                val isEnabled = when (modeId) {
                    "AUTO" -> true
                    "LLAMACPP_VULKAN" -> nativeVulkanAvailable
                    "LLAMACPP_CPU" -> nativeLlamaLoaded
                    else -> true
                }
                SegmentedButton(
                    selected = selectedMode == modeId,
                    onClick = { onSelectBackendMode(modeId) },
                    enabled = isEnabled,
                    shape = SegmentedButtonDefaults.itemShape(index = idx, count = options.size),
                    modifier = Modifier.testTag("backend_mode_${modeId.lowercase()}")
                ) {
                    Text(label, maxLines = 1)
                }
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "GPU Offload Layers (n_gpu_layers)",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = layersLabel,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (vulkanSliderEnabled && gpuOffloadLayers != 0) {
                        MaterialTheme.colorScheme.secondary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
            }

            Slider(
                value = if (vulkanSliderEnabled) sliderPos else 0f,
                onValueChange = { raw ->
                    val v = raw.roundToInt()
                    onChangeGpuLayers(if (v >= 65) -1 else v.coerceIn(0, 64))
                },
                valueRange = 0f..65f,
                enabled = vulkanSliderEnabled,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("gpu_layers_slider")
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                listOf(0 to "CPU (0)", 20 to "Partial (20)", -1 to "All (-1)").forEach { (layers, chipLabel) ->
                    FilterChip(
                        selected = vulkanSliderEnabled && gpuOffloadLayers == layers || (!vulkanSliderEnabled && layers == 0),
                        onClick = { onChangeGpuLayers(layers) },
                        enabled = vulkanSliderEnabled || layers == 0,
                        label = { Text(chipLabel) },
                        modifier = Modifier.testTag("gpu_layers_preset_${if (layers < 0) "all" else layers}")
                    )
                }
            }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        KeyValueRow("Active Engine", runtimeInfo.displayName)
        KeyValueRow(
            "Actual GPU Offload",
            if (runtimeInfo.loadedModelId != null && runtimeInfo.totalModelLayers > 0) {
                "${runtimeInfo.offloadedGpuLayers} / ${runtimeInfo.totalModelLayers} layers" +
                    (runtimeInfo.gpuDeviceName?.let { " • $it" } ?: "")
            } else {
                "No model loaded yet (applied on next Load Model)"
            }
        )
    }
}
