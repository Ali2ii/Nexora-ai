package com.example.nexora.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.nexora.data.db.ModelDownloadEntity
import com.example.nexora.data.db.ModelEntity
import com.example.nexora.inference.AdvisorySeverity
import com.example.nexora.inference.GgufParser
import com.example.nexora.inference.ModelHardwareAdvisory
import com.example.nexora.models.CatalogModelEntry
import com.example.nexora.ui.BadgeTone
import com.example.nexora.ui.ExecutionBackendControlsCard
import com.example.nexora.ui.Formatters
import com.example.nexora.ui.KeyValueRow
import com.example.nexora.ui.NexoraViewModel
import com.example.nexora.ui.SectionHeader
import com.example.nexora.ui.StatusBadge
import com.example.nexora.ui.WorkstationCard
import com.example.ui.theme.CyanPulse
import com.example.ui.theme.StatusAmber
import com.example.ui.theme.StatusCrimson
import com.example.ui.theme.StatusEmerald

@Composable
fun ModelsScreen(viewModel: NexoraViewModel) {
    val models by viewModel.models.collectAsStateWithLifecycle()
    val downloads by viewModel.downloads.collectAsStateWithLifecycle()
    val runtime by viewModel.runtimeInfo.collectAsStateWithLifecycle()
    val prefs by viewModel.preferences.collectAsStateWithLifecycle()
    val storageBytes by viewModel.modelsStorageBytes.collectAsStateWithLifecycle()
    val isModelLoading by viewModel.isModelLoading.collectAsStateWithLifecycle()
    val hw by viewModel.hardwareSnapshot.collectAsStateWithLifecycle()
    val activeEmbedder by viewModel.activeEmbeddingModel.collectAsStateWithLifecycle()

    var selectedTab by rememberSaveable { mutableIntStateOf(0) }

    val ggufPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
        onResult = { uri -> uri?.let { viewModel.importLocalModel(it) } }
    )

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("models_screen"),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            WorkstationCard {
                SectionHeader(
                    title = "Local Model Storage",
                    subtitle = "Import any GGUF via SAF or download from Hugging Face",
                    icon = Icons.Outlined.FolderOpen
                )
                KeyValueRow("Models Disk Usage", Formatters.bytes(storageBytes))
                KeyValueRow("Free Device Storage", Formatters.bytes(hw?.availableStorageBytes))
                KeyValueRow(
                    "Loaded Chat Model",
                    runtime.loadedModelName?.let { name ->
                        if (runtime.totalModelLayers > 0) {
                            "$name (${runtime.offloadedGpuLayers}/${runtime.totalModelLayers} GPU layers)"
                        } else name
                    } ?: "None"
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "RAG Embedder: ${activeEmbedder?.let { "${it.modelName} (${it.dimension}d)" } ?: "Built-in 384d offline"}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.weight(1f)
                    )
                    if (activeEmbedder != null) {
                        TextButton(onClick = { viewModel.clearRagEmbeddingModel() }) {
                            Text("Reset")
                        }
                    }
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { ggufPicker.launch(arrayOf("*/*")) },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("import_gguf_button")
                    ) {
                        Icon(Icons.Outlined.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Import .gguf")
                    }
                    if (runtime.loadedModelId != null) {
                        OutlinedButton(
                            onClick = { viewModel.unloadModel() },
                            modifier = Modifier.testTag("unload_active_model_button")
                        ) {
                            Text("Unload Active")
                        }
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
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                SegmentedButton(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                    modifier = Modifier.testTag("models_tab_installed")
                ) {
                    Text("Installed (${models.size})")
                }
                SegmentedButton(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                    modifier = Modifier.testTag("models_tab_catalog")
                ) {
                    Text("HF Catalog (${viewModel.catalogEntries.size})")
                }
            }
        }

        if (selectedTab == 0) {
            if (models.isEmpty()) {
                item {
                    WorkstationCard {
                        Text(
                            text = "No local models installed yet",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "Tap 'Import .gguf' to load any llama.cpp-supported GGUF model (Llama, Qwen2/2.5, Gemma/Gemma2, Phi3, BERT/Embedding, Q2_K..Q8_0, IQ*, F16/BF16), or switch to HF Catalog to download directly.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                items(models, key = { it.id }) { model ->
                    val advisory = GgufParser.evaluateHardwareAdvisory(
                        architecture = model.architecture,
                        quantization = model.quantization,
                        fileSizeBytes = model.fileSizeBytes,
                        totalRamBytes = hw?.totalRamBytes ?: 0L,
                        availableRamBytes = hw?.availableRamBytes ?: 0L,
                        nativeLlamaLoaded = viewModel.nativeLlamaLoaded,
                        nativeVulkanAvailable = viewModel.nativeVulkanAvailable,
                        modelName = model.name
                    )
                    InstalledModelCard(
                        model = model,
                        advisory = advisory,
                        isLoaded = runtime.loadedModelId == model.id,
                        isActiveEmbedder = activeEmbedder?.modelId == model.id,
                        isLoading = isModelLoading,
                        nativeLlamaLoaded = viewModel.nativeLlamaLoaded,
                        onLoad = { viewModel.loadModel(model) },
                        onUnload = { viewModel.unloadModel() },
                        onAssignRagEmbedder = { viewModel.assignRagEmbeddingModel(model) },
                        onClearRagEmbedder = { viewModel.clearRagEmbeddingModel() },
                        onVerifySha = { viewModel.verifyModelSha256(model) },
                        onDelete = { viewModel.deleteModel(model) }
                    )
                }
            }
        } else {
            val dlMap = downloads.associateBy { it.catalogId }
            items(viewModel.catalogEntries, key = { it.id }) { entry ->
                CatalogModelCard(
                    entry = entry,
                    download = dlMap[entry.id],
                    nativeLlamaLoaded = viewModel.nativeLlamaLoaded,
                    nativeVulkanAvailable = viewModel.nativeVulkanAvailable,
                    onStartResume = { viewModel.startOrResumeDownload(entry) },
                    onPause = { viewModel.pauseDownload(entry.id) },
                    onCancel = { viewModel.cancelDownload(entry.id) }
                )
            }
        }

        item { Spacer(Modifier.height(12.dp)) }
    }
}

@Composable
private fun InstalledModelCard(
    model: ModelEntity,
    advisory: ModelHardwareAdvisory,
    isLoaded: Boolean,
    isActiveEmbedder: Boolean,
    isLoading: Boolean,
    nativeLlamaLoaded: Boolean,
    onLoad: () -> Unit,
    onUnload: () -> Unit,
    onAssignRagEmbedder: () -> Unit,
    onClearRagEmbedder: () -> Unit,
    onVerifySha: () -> Unit,
    onDelete: () -> Unit
) {
    val isValidGguf = model.format.startsWith("GGUF", ignoreCase = true)
    // NEVER hard-block a valid GGUF file when native llama.cpp is available.
    val canAttemptLoad = isValidGguf && (nativeLlamaLoaded || model.compatibilityStatus == "COMPATIBLE_CPU")

    val badgeTone = when {
        isLoaded || isActiveEmbedder -> BadgeTone.EMERALD
        !isValidGguf -> BadgeTone.CRIMSON
        advisory.severity == AdvisorySeverity.RECOMMENDED -> BadgeTone.EMERALD
        advisory.severity == AdvisorySeverity.INFO -> BadgeTone.BLUE
        advisory.severity == AdvisorySeverity.CAUTION -> BadgeTone.AMBER
        else -> BadgeTone.BLUE
    }

    val bannerAccent = when {
        !isValidGguf -> StatusCrimson
        advisory.severity == AdvisorySeverity.CAUTION -> StatusAmber
        advisory.severity == AdvisorySeverity.INFO -> CyanPulse
        else -> StatusEmerald
    }

    WorkstationCard(
        accentBorder = when {
            isLoaded -> StatusEmerald
            isActiveEmbedder -> CyanPulse
            else -> null
        }
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(text = model.name, style = MaterialTheme.typography.titleMedium)
                Text(
                    text = "${model.format} • ${model.architecture} • ${model.quantization} • ${Formatters.bytes(model.fileSizeBytes)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            StatusBadge(
                label = when {
                    isLoaded -> "LOADED"
                    isActiveEmbedder -> "RAG ACTIVE"
                    !isValidGguf -> "INVALID FILE"
                    else -> advisory.badgeLabel
                },
                tone = badgeTone
            )
        }

        // Non-blocking Hardware-Aware Recommendation & Warning Banner
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(MaterialTheme.shapes.small)
                .background(bannerAccent.copy(alpha = 0.12f))
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = if (isValidGguf) advisory.headline else "Invalid GGUF file header",
                style = MaterialTheme.typography.labelMedium,
                color = bannerAccent
            )
            Text(
                text = if (isValidGguf) advisory.detail else model.compatibilityDetail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        if (!model.sha256.isNullOrBlank()) {
            Text(
                text = "SHA-256: ${model.sha256.take(24)}... (${if (model.sha256Verified) "Verified" else "Computed"})",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.secondary
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (advisory.isEmbeddingModel && isValidGguf) {
                if (isActiveEmbedder) {
                    OutlinedButton(
                        onClick = onClearRagEmbedder,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("clear_rag_embedder_${model.id}")
                    ) {
                        Text("Unload RAG Embedder")
                    }
                } else {
                    Button(
                        onClick = onAssignRagEmbedder,
                        enabled = !isLoading && nativeLlamaLoaded,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("assign_rag_embedder_${model.id}")
                    ) {
                        if (isLoading) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Outlined.Hub, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Use for RAG Embeddings")
                        }
                    }
                }
            } else if (isLoaded) {
                OutlinedButton(
                    onClick = onUnload,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("unload_model_${model.id}")
                ) {
                    Text("Unload")
                }
            } else {
                Button(
                    onClick = onLoad,
                    enabled = !isLoading && canAttemptLoad,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("load_model_${model.id}")
                ) {
                    if (isLoading) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Text(
                            if (advisory.severity == AdvisorySeverity.CAUTION && nativeLlamaLoaded) {
                                "Load Model Anyway"
                            } else {
                                "Load Model"
                            }
                        )
                    }
                }
            }
            IconButton(onClick = onVerifySha) {
                Icon(Icons.Outlined.VerifiedUser, contentDescription = "Verify SHA-256")
            }
            IconButton(onClick = onDelete) {
                Icon(Icons.Outlined.Delete, contentDescription = "Delete model", tint = StatusCrimson)
            }
        }
    }
}

@Composable
private fun CatalogModelCard(
    entry: CatalogModelEntry,
    download: ModelDownloadEntity?,
    nativeLlamaLoaded: Boolean,
    nativeVulkanAvailable: Boolean,
    onStartResume: () -> Unit,
    onPause: () -> Unit,
    onCancel: () -> Unit
) {
    val isEmbed = GgufParser.isEmbeddingArchitecture(entry.architecture, entry.name)
    val badgeLabel = when {
        isEmbed -> "RAG EMBEDDING"
        nativeVulkanAvailable -> "VULKAN / CPU"
        nativeLlamaLoaded -> "NATIVE CPU"
        entry.kotlinCpuCompatible -> "CPU READY"
        else -> "ARM64 NATIVE"
    }
    val badgeTone = when {
        isEmbed -> BadgeTone.BLUE
        nativeLlamaLoaded || entry.kotlinCpuCompatible -> BadgeTone.EMERALD
        else -> BadgeTone.AMBER
    }

    WorkstationCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(text = entry.name, style = MaterialTheme.typography.titleMedium)
                Text(
                    text = "${entry.repoId} • ${entry.parameterCount} • ~${Formatters.bytes(entry.approxSizeBytes)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            StatusBadge(label = badgeLabel, tone = badgeTone)
        }

        Text(
            text = entry.notes,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        if (download != null && download.status != "COMPLETED") {
            val progress = if (download.totalBytes > 0L) {
                (download.downloadedBytes.toFloat() / download.totalBytes.toFloat()).coerceIn(0f, 1f)
            } else 0f
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier.fillMaxWidth()
            )
            Text(
                text = "${download.status}: ${Formatters.bytes(download.downloadedBytes)} / ${Formatters.bytes(download.totalBytes)}" +
                    (download.errorMessage?.let { " • $it" } ?: ""),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            when (download?.status) {
                "DOWNLOADING", "VERIFYING" -> {
                    OutlinedButton(onClick = onPause, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Outlined.Pause, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Pause")
                    }
                    OutlinedButton(onClick = onCancel) {
                        Icon(Icons.Outlined.Stop, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Cancel")
                    }
                }
                "PAUSED", "FAILED" -> {
                    Button(onClick = onStartResume, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Outlined.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Resume")
                    }
                    OutlinedButton(onClick = onCancel) {
                        Text("Cancel")
                    }
                }
                "COMPLETED" -> {
                    StatusBadge(label = "DOWNLOADED & REGISTERED", tone = BadgeTone.EMERALD)
                }
                else -> {
                    Button(
                        onClick = onStartResume,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("download_${entry.id}")
                    ) {
                        Icon(Icons.Outlined.CloudDownload, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Download from Hugging Face")
                    }
                }
            }
        }
    }
}
