package com.example.nexora.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.FolderOpen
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.nexora.data.db.ModelDownloadEntity
import com.example.nexora.data.db.ModelEntity
import com.example.nexora.models.CatalogModelEntry
import com.example.nexora.ui.BadgeTone
import com.example.nexora.ui.Formatters
import com.example.nexora.ui.KeyValueRow
import com.example.nexora.ui.NexoraViewModel
import com.example.nexora.ui.SectionHeader
import com.example.nexora.ui.StatusBadge
import com.example.nexora.ui.WorkstationCard
import com.example.ui.theme.StatusCrimson
import com.example.ui.theme.StatusEmerald

@Composable
fun ModelsScreen(viewModel: NexoraViewModel) {
    val models by viewModel.models.collectAsStateWithLifecycle()
    val downloads by viewModel.downloads.collectAsStateWithLifecycle()
    val runtime by viewModel.runtimeInfo.collectAsStateWithLifecycle()
    val storageBytes by viewModel.modelsStorageBytes.collectAsStateWithLifecycle()
    val isModelLoading by viewModel.isModelLoading.collectAsStateWithLifecycle()
    val hw by viewModel.hardwareSnapshot.collectAsStateWithLifecycle()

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
                    subtitle = "Import GGUF via SAF or download from Hugging Face",
                    icon = Icons.Outlined.FolderOpen
                )
                KeyValueRow("Models Disk Usage", Formatters.bytes(storageBytes))
                KeyValueRow("Free Device Storage", Formatters.bytes(hw?.availableStorageBytes))
                KeyValueRow("Loaded Model", runtime.loadedModelName ?: "None")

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
                            text = "Tap 'Import .gguf' to select a local GGUF model from device storage, or switch to HF Catalog to download a compact Llama-architecture model like SmolLM2 135M (Q8_0) or TinyLlama 1.1B (Q4_0).",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                items(models, key = { it.id }) { model ->
                    InstalledModelCard(
                        model = model,
                        isLoaded = runtime.loadedModelId == model.id,
                        isLoading = isModelLoading,
                        onLoad = { viewModel.loadModel(model) },
                        onUnload = { viewModel.unloadModel() },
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
    isLoaded: Boolean,
    isLoading: Boolean,
    onLoad: () -> Unit,
    onUnload: () -> Unit,
    onVerifySha: () -> Unit,
    onDelete: () -> Unit
) {
    val badgeTone = when (model.compatibilityStatus) {
        "COMPATIBLE_CPU" -> BadgeTone.EMERALD
        "REQUIRES_NATIVE_LLAMACPP" -> BadgeTone.AMBER
        else -> BadgeTone.CRIMSON
    }
    WorkstationCard(accentBorder = if (isLoaded) StatusEmerald else null) {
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
                label = if (isLoaded) "LOADED" else model.compatibilityStatus.replace("_", " "),
                tone = if (isLoaded) BadgeTone.EMERALD else badgeTone
            )
        }

        Text(
            text = model.compatibilityDetail,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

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
            if (isLoaded) {
                OutlinedButton(onClick = onUnload, modifier = Modifier.weight(1f)) {
                    Text("Unload")
                }
            } else {
                Button(
                    onClick = onLoad,
                    enabled = !isLoading && model.compatibilityStatus == "COMPATIBLE_CPU",
                    modifier = Modifier.weight(1f)
                ) {
                    if (isLoading) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Text("Load CPU")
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
    onStartResume: () -> Unit,
    onPause: () -> Unit,
    onCancel: () -> Unit
) {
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
            StatusBadge(
                label = if (entry.kotlinCpuCompatible) "CPU READY" else "NDK ONLY",
                tone = if (entry.kotlinCpuCompatible) BadgeTone.EMERALD else BadgeTone.AMBER
            )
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
