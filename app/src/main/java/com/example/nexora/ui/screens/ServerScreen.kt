package com.example.nexora.ui.screens

import android.Manifest
import android.os.Build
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
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.QrCode2
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.nexora.ui.BadgeTone
import com.example.nexora.ui.Formatters
import com.example.nexora.ui.KeyValueRow
import com.example.nexora.ui.NexoraViewModel
import com.example.nexora.ui.QrCodeCanvas
import com.example.nexora.ui.SectionHeader
import com.example.nexora.ui.StatusBadge
import com.example.nexora.ui.WorkstationCard
import com.example.ui.theme.MonoCodeStyle
import com.example.ui.theme.StatusCrimson
import com.example.ui.theme.StatusEmerald

@Composable
fun ServerScreen(viewModel: NexoraViewModel) {
    val serverState by viewModel.serverState.collectAsStateWithLifecycle()
    val settings by viewModel.serverSettings.collectAsStateWithLifecycle()
    val apiKeys by viewModel.apiKeys.collectAsStateWithLifecycle()
    val lastCreatedSecret by viewModel.lastCreatedKeySecret.collectAsStateWithLifecycle()

    val clipboard = LocalClipboardManager.current

    var portText by remember(settings.port) { mutableStateOf(settings.port.toString()) }
    var rateLimitText by remember(settings.rateLimitRequestsPerMinute) {
        mutableStateOf(settings.rateLimitRequestsPerMinute.toString())
    }
    var showCreateKeyDialog by remember { mutableStateOf(false) }
    var revealedSecret by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(settings.port) { portText = settings.port.toString() }

    val notifPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
        onResult = { viewModel.startLocalServer() }
    )

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("server_screen"),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Server Lifecycle Control
        item {
            WorkstationCard(accentBorder = if (serverState.isRunning) StatusEmerald else null) {
                SectionHeader(
                    title = "Embedded Local AI Server",
                    subtitle = "OpenAI-compatible REST + SSE + Remote Control Dashboard",
                    icon = Icons.Outlined.Dns,
                    trailing = {
                        StatusBadge(
                            label = if (serverState.isRunning) "RUNNING" else "STOPPED",
                            tone = if (serverState.isRunning) BadgeTone.EMERALD else BadgeTone.NEUTRAL
                        )
                    }
                )
                KeyValueRow("Bind Address", "${serverState.bindHost}:${serverState.port}")
                KeyValueRow("Remote Dashboard URL", serverState.dashboardUrl)
                KeyValueRow("Active Connections", serverState.activeConnections.toString())
                KeyValueRow("Total Requests", serverState.totalRequestsHandled.toString())
                if (!serverState.lastError.isNullOrBlank()) {
                    Text(
                        text = "Last error: ${serverState.lastError}",
                        style = MaterialTheme.typography.bodySmall,
                        color = StatusCrimson
                    )
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (serverState.isRunning) {
                        Button(
                            onClick = { viewModel.stopLocalServer() },
                            colors = ButtonDefaults.buttonColors(containerColor = StatusCrimson),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("stop_server_button")
                        ) {
                            Icon(Icons.Outlined.Stop, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Stop Server")
                        }
                        OutlinedButton(
                            onClick = { clipboard.setText(AnnotatedString(serverState.dashboardUrl)) }
                        ) {
                            Icon(Icons.Outlined.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Copy URL")
                        }
                    } else {
                        Button(
                            onClick = {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                    notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                } else {
                                    viewModel.startLocalServer()
                                }
                            },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("start_server_button")
                        ) {
                            Icon(Icons.Outlined.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Start Local Server")
                        }
                    }
                }
            }
        }

        // Laptop Remote Pairing & QR Code
        if (serverState.isRunning) {
            item {
                WorkstationCard {
                    SectionHeader(
                        title = "Remote Laptop Control Center",
                        subtitle = "Open this URL on Linux Mint over the same Wi-Fi LAN",
                        icon = Icons.Outlined.QrCode2
                    )
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        QrCodeCanvas(content = serverState.dashboardUrl)
                        Text(
                            text = serverState.dashboardUrl,
                            style = MonoCodeStyle,
                            color = MaterialTheme.colorScheme.secondary
                        )
                        Text(
                            text = "API key is intentionally omitted from the QR URL for security. Enter your Nexora API key inside the laptop browser after opening.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        // Network & Security Configuration
        item {
            WorkstationCard {
                SectionHeader(
                    title = "Network & Security Policy",
                    subtitle = "Disabled by default • LAN binding requires explicit opt-in",
                    icon = Icons.Outlined.Security
                )
                SettingToggleRow(
                    title = "Allow Wi-Fi LAN Access (0.0.0.0)",
                    subtitle = "Off = localhost (127.0.0.1) only. Enable to connect from Linux laptop.",
                    checked = settings.allowLanAccess,
                    onCheckedChange = { viewModel.saveServerSettings(settings.copy(allowLanAccess = it)) }
                )
                SettingToggleRow(
                    title = "Require Bearer API Key Authentication",
                    subtitle = "Protects /v1/*, /metrics, /server/status, and all /api/* routes.",
                    checked = settings.requireAuth,
                    onCheckedChange = { viewModel.saveServerSettings(settings.copy(requireAuth = it)) }
                )
                SettingToggleRow(
                    title = "Log Prompt Content",
                    subtitle = "Off by default for local privacy. Only metadata is logged when off.",
                    checked = settings.logPromptContent,
                    onCheckedChange = { viewModel.saveServerSettings(settings.copy(logPromptContent = it)) }
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = portText,
                        onValueChange = { portText = it.filter(Char::isDigit).take(5) },
                        label = { Text("Port (1024-65535)") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = rateLimitText,
                        onValueChange = { rateLimitText = it.filter(Char::isDigit).take(3) },
                        label = { Text("Req / min") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedButton(
                        onClick = {
                            viewModel.saveServerSettings(
                                settings.copy(
                                    port = portText.toIntOrNull() ?: 11435,
                                    rateLimitRequestsPerMinute = rateLimitText.toIntOrNull() ?: 60
                                )
                            )
                        }
                    ) { Text("Save") }
                }
            }
        }

        // API Keys Protected by Android Keystore
        item {
            WorkstationCard {
                SectionHeader(
                    title = "API Key Vault (Android Keystore)",
                    subtitle = "AES-256-GCM encrypted at rest • SHA-256 constant-time check",
                    icon = Icons.Outlined.Key,
                    trailing = {
                        IconButton(
                            onClick = { showCreateKeyDialog = true },
                            modifier = Modifier.testTag("create_api_key_button")
                        ) {
                            Icon(Icons.Outlined.Add, contentDescription = "Create API key")
                        }
                    }
                )
                if (apiKeys.isEmpty()) {
                    Text(
                        text = "No API keys yet. Tap + to generate a key for your Linux laptop, or start the server to auto-generate one.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        items(apiKeys, key = { it.id }) { key ->
            WorkstationCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(text = key.label, style = MaterialTheme.typography.titleSmall)
                        Text(
                            text = "${key.keyPrefix} • Created ${Formatters.dateShort(key.createdAt)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    StatusBadge(
                        label = if (key.isActive) "ACTIVE" else "REVOKED",
                        tone = if (key.isActive) BadgeTone.EMERALD else BadgeTone.CRIMSON
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (key.isActive) {
                        OutlinedButton(onClick = { revealedSecret = viewModel.revealApiKey(key) }) {
                            Icon(Icons.Outlined.Visibility, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Reveal")
                        }
                        OutlinedButton(onClick = { viewModel.revokeApiKey(key.id) }) {
                            Text("Revoke")
                        }
                    }
                    IconButton(onClick = { viewModel.deleteApiKey(key.id) }) {
                        Icon(Icons.Outlined.Delete, contentDescription = "Delete API key", tint = StatusCrimson)
                    }
                }
            }
        }

        // Endpoint Reference
        item {
            WorkstationCard {
                SectionHeader(title = "OpenAI-Compatible Endpoints")
                val endpoints = listOf(
                    "GET  /health" to "Server liveness check",
                    "GET  /v1/models" to "List local GGUF models (Bearer)",
                    "POST /v1/chat/completions" to "Chat completions + SSE streaming (Bearer)",
                    "GET  /metrics" to "Live hardware & inference telemetry (Bearer)",
                    "GET  /server/status" to "Engine, bind IP, and loaded model (Bearer)",
                    "GET  /" to "Local Laptop Control Center Web UI"
                )
                endpoints.forEachIndexed { i, (path, desc) ->
                    if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Column {
                        Text(text = path, style = MonoCodeStyle, color = MaterialTheme.colorScheme.secondary)
                        Text(text = desc, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }

        item { Spacer(Modifier.height(12.dp)) }
    }

    if (showCreateKeyDialog) {
        var label by remember { mutableStateOf("Linux Mint Laptop") }
        AlertDialog(
            onDismissRequest = { showCreateKeyDialog = false },
            title = { Text("Create Local API Key") },
            text = {
                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it },
                    label = { Text("Device / Client Label") },
                    singleLine = true
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.createApiKey(label)
                    showCreateKeyDialog = false
                }) { Text("Generate") }
            },
            dismissButton = {
                TextButton(onClick = { showCreateKeyDialog = false }) { Text("Cancel") }
            }
        )
    }

    val secretToDisplay = lastCreatedSecret ?: revealedSecret
    if (secretToDisplay != null) {
        AlertDialog(
            onDismissRequest = {
                viewModel.dismissLastCreatedKey()
                revealedSecret = null
            },
            title = { Text("Nexora Local API Key") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Use as Authorization: Bearer <key> from your Linux laptop or curl.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text(text = secretToDisplay, style = MonoCodeStyle, color = MaterialTheme.colorScheme.secondary)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    clipboard.setText(AnnotatedString(secretToDisplay))
                    viewModel.dismissLastCreatedKey()
                    revealedSecret = null
                }) { Text("Copy & Close") }
            }
        )
    }
}

@Composable
private fun SettingToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.titleSmall)
            Text(text = subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(8.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
