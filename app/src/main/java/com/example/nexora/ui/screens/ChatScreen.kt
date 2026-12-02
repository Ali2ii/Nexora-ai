package com.example.nexora.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.IosShare
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.nexora.data.db.MessageEntity
import com.example.nexora.ui.BadgeTone
import com.example.nexora.ui.ChatRuntimeConfig
import com.example.nexora.ui.FormattedAssistantText
import com.example.nexora.ui.Formatters
import com.example.nexora.ui.NexoraViewModel
import com.example.nexora.ui.StatusBadge
import com.example.nexora.ui.WorkstationCard
import com.example.ui.theme.CyanPulse
import com.example.ui.theme.StatusCrimson
import kotlinx.coroutines.launch
import org.json.JSONArray

@Composable
fun ChatScreen(
    viewModel: NexoraViewModel,
    onNavigateToModels: () -> Unit
) {
    val conversations by viewModel.conversations.collectAsStateWithLifecycle()
    val activeConvId by viewModel.activeConversationId.collectAsStateWithLifecycle()
    val messages by viewModel.activeMessages.collectAsStateWithLifecycle()
    val runtime by viewModel.runtimeInfo.collectAsStateWithLifecycle()
    val metrics by viewModel.inferenceMetrics.collectAsStateWithLifecycle()
    val isGenerating by viewModel.isGenerating.collectAsStateWithLifecycle()
    val streamingDraft by viewModel.streamingDraft.collectAsStateWithLifecycle()
    val streamingThinking by viewModel.streamingThinking.collectAsStateWithLifecycle()
    val chatConfig by viewModel.chatConfig.collectAsStateWithLifecycle()
    val collections by viewModel.collections.collectAsStateWithLifecycle()

    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()

    var inputText by rememberSaveable { mutableStateOf("") }
    var showParamsDialog by remember { mutableStateOf(false) }
    var showRenameDialog by remember { mutableStateOf(false) }
    var renameText by remember { mutableStateOf("") }

    val activeConversation = conversations.firstOrNull { it.id == activeConvId }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .testTag("chat_screen")
    ) {
        // Conversation switcher & toolbar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            IconButton(
                onClick = { viewModel.createNewConversation() },
                modifier = Modifier.testTag("chat_new_conversation")
            ) {
                Icon(Icons.Outlined.Add, contentDescription = "New conversation")
            }
            Row(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                conversations.forEach { conv ->
                    FilterChip(
                        selected = conv.id == activeConvId,
                        onClick = { viewModel.selectConversation(conv.id) },
                        label = { Text(conv.title.take(18)) }
                    )
                }
            }
            if (activeConversation != null) {
                IconButton(onClick = {
                    renameText = activeConversation.title
                    showRenameDialog = true
                }) {
                    Icon(Icons.Outlined.Edit, contentDescription = "Rename conversation")
                }
                IconButton(onClick = {
                    scope.launch {
                        val md = viewModel.exportConversationMarkdown(activeConversation.id)
                        clipboard.setText(AnnotatedString(md))
                    }
                }) {
                    Icon(Icons.Outlined.IosShare, contentDescription = "Copy Markdown export")
                }
                IconButton(onClick = { viewModel.deleteConversation(activeConversation.id) }) {
                    Icon(Icons.Outlined.Delete, contentDescription = "Delete conversation", tint = StatusCrimson)
                }
            }
            IconButton(
                onClick = { showParamsDialog = true },
                modifier = Modifier.testTag("chat_settings_button")
            ) {
                Icon(Icons.Outlined.Tune, contentDescription = "Inference settings")
            }
        }

        // Runtime & Telemetry status bar
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp),
            shape = MaterialTheme.shapes.small,
            color = MaterialTheme.colorScheme.surfaceContainer,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = runtime.loadedModelName ?: "No local model loaded",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "${metrics.backendLabel} • ${Formatters.tokPerSec(metrics.tokensPerSec)} • Ctx ${metrics.contextUsedTokens}/${runtime.contextCapacity}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (runtime.loadedModelId == null) {
                    TextButton(onClick = onNavigateToModels) { Text("Load Model") }
                } else {
                    StatusBadge(
                        label = if (activeConversation?.collectionId != null) "RAG ON" else "LOCAL",
                        tone = if (activeConversation?.collectionId != null) BadgeTone.EMERALD else BadgeTone.BLUE
                    )
                }
            }
        }

        // Messages list
        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (messages.isEmpty() && !isGenerating) {
                item {
                    WorkstationCard {
                        Text(
                            text = "Private Local Inference Session",
                            style = MaterialTheme.typography.titleMedium
                        )
                        Text(
                            text = "Prompts, system instructions, and RAG context never leave this device. Load a compatible GGUF model in Models to start local streaming generation.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            items(messages, key = { it.id }) { msg ->
                ChatMessageBubble(
                    message = msg,
                    onCopy = { clipboard.setText(AnnotatedString(msg.content)) },
                    onRegenerate = if (msg.role == "assistant" && msg.id == messages.lastOrNull()?.id && !isGenerating) {
                        { viewModel.regenerateLastResponse() }
                    } else null
                )
            }

            if (isGenerating) {
                item {
                    WorkstationCard(accentBorder = CyanPulse) {
                        Text(
                            text = "GENERATING ON ${runtime.backendType}...",
                            style = MaterialTheme.typography.labelSmall,
                            color = CyanPulse
                        )
                        if (streamingThinking.isNotBlank()) {
                            Text(
                                text = "Thinking: $streamingThinking",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        FormattedAssistantText(streamingDraft.ifBlank { "..." })
                    }
                }
            }
        }

        // Composer
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainer,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = inputText,
                    onValueChange = { inputText = it },
                    placeholder = { Text("Prompt local model...") },
                    maxLines = 4,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("chat_prompt_input")
                )
                if (isGenerating) {
                    IconButton(
                        onClick = { viewModel.stopGeneration() },
                        modifier = Modifier.testTag("chat_stop_button")
                    ) {
                        Icon(Icons.Outlined.Stop, contentDescription = "Stop generation", tint = StatusCrimson)
                    }
                } else {
                    IconButton(
                        onClick = {
                            val prompt = inputText
                            inputText = ""
                            viewModel.sendMessage(prompt)
                        },
                        enabled = inputText.isNotBlank(),
                        modifier = Modifier.testTag("chat_send_button")
                    ) {
                        Icon(Icons.AutoMirrored.Outlined.Send, contentDescription = "Send prompt")
                    }
                }
            }
        }
    }

    if (showRenameDialog && activeConversation != null) {
        AlertDialog(
            onDismissRequest = { showRenameDialog = false },
            title = { Text("Rename Conversation") },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    singleLine = true,
                    label = { Text("Title") }
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.renameConversation(activeConversation.id, renameText)
                    showRenameDialog = false
                }) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { showRenameDialog = false }) { Text("Cancel") }
            }
        )
    }

    if (showParamsDialog) {
        ChatParamsDialog(
            config = chatConfig,
            systemPrompt = activeConversation?.systemPrompt ?: viewModel.preferences.value.defaultSystemPrompt,
            supportsThinking = runtime.supportsThinking,
            collections = collections.map { it.id to it.name },
            activeCollectionId = activeConversation?.collectionId,
            onDismiss = { showParamsDialog = false },
            onSave = { newCfg, newSys, newCol ->
                viewModel.updateChatConfig(newCfg)
                activeConversation?.let {
                    viewModel.updateConversationSystemPrompt(it.id, newSys)
                    viewModel.updateConversationCollection(it.id, newCol)
                }
                showParamsDialog = false
            }
        )
    }
}

@Composable
private fun ChatMessageBubble(
    message: MessageEntity,
    onCopy: () -> Unit,
    onRegenerate: (() -> Unit)?
) {
    val isUser = message.role == "user"
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = if (isUser) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
        else MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(
            1.dp,
            if (isUser) MaterialTheme.colorScheme.primary.copy(alpha = 0.4f)
            else MaterialTheme.colorScheme.outlineVariant
        )
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (isUser) "USER" else (message.modelName ?: "ASSISTANT").uppercase(),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (isUser) MaterialTheme.colorScheme.onPrimaryContainer else CyanPulse
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (onRegenerate != null) {
                        IconButton(onClick = onRegenerate, modifier = Modifier.size(32.dp)) {
                            Icon(Icons.Outlined.Refresh, contentDescription = "Regenerate response", modifier = Modifier.size(16.dp))
                        }
                    }
                    IconButton(onClick = onCopy, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Outlined.ContentCopy, contentDescription = "Copy response", modifier = Modifier.size(16.dp))
                    }
                }
            }

            if (!message.thinkingContent.isNullOrBlank()) {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.surfaceContainerLow
                ) {
                    Text(
                        text = "Thinking:\n${message.thinkingContent}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(8.dp)
                    )
                }
            }

            if (isUser) {
                Text(text = message.content, style = MaterialTheme.typography.bodyMedium)
            } else {
                FormattedAssistantText(message.content)
            }

            // Verified local RAG citations (only shown when actually retrieved)
            if (!message.citationsJson.isNullOrBlank()) {
                val citations = remember(message.citationsJson) {
                    runCatching {
                        val arr = JSONArray(message.citationsJson)
                        (0 until arr.length()).map { idx ->
                            val o = arr.getJSONObject(idx)
                            "${o.optString("document")} (p.${o.optInt("page")})"
                        }
                    }.getOrDefault(emptyList())
                }
                if (citations.isNotEmpty()) {
                    Text(
                        text = "Sources: ${citations.joinToString(" • ")}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.tertiary
                    )
                }
            }

            if (!isUser && message.tokensPerSecond != null) {
                Text(
                    text = "${message.backendUsed ?: "CPU"} • ${Formatters.tokPerSec(message.tokensPerSecond)} • ${Formatters.millis(message.durationMs)} • ${message.tokensGenerated ?: 0} tok",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun ChatParamsDialog(
    config: ChatRuntimeConfig,
    systemPrompt: String,
    supportsThinking: Boolean,
    collections: List<Pair<String, String>>,
    activeCollectionId: String?,
    onDismiss: () -> Unit,
    onSave: (ChatRuntimeConfig, String, String?) -> Unit
) {
    var sys by remember { mutableStateOf(systemPrompt) }
    var temp by remember { mutableStateOf(config.temperature) }
    var topP by remember { mutableStateOf(config.topP) }
    var ctxText by remember { mutableStateOf(config.contextSize.toString()) }
    var maxTokText by remember { mutableStateOf(config.maxTokens.toString()) }
    var thinking by remember { mutableStateOf(config.thinkingEnabled && supportsThinking) }
    var selectedCol by remember { mutableStateOf(activeCollectionId) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Inference & RAG Settings") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = sys,
                    onValueChange = { sys = it },
                    label = { Text("System Prompt") },
                    maxLines = 3
                )
                Text("Temperature: ${String.format("%.2f", temp)}", style = MaterialTheme.typography.labelMedium)
                Slider(value = temp, onValueChange = { temp = it }, valueRange = 0f..1.5f)
                Text("Top-P: ${String.format("%.2f", topP)}", style = MaterialTheme.typography.labelMedium)
                Slider(value = topP, onValueChange = { topP = it }, valueRange = 0.1f..1f)

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = ctxText,
                        onValueChange = { ctxText = it.filter(Char::isDigit) },
                        label = { Text("Context") },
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

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Thinking Mode", style = MaterialTheme.typography.titleSmall)
                        Text(
                            text = if (supportsThinking) "Supported by loaded model" else "Unsupported by current model/runtime",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(checked = thinking, onCheckedChange = { thinking = it }, enabled = supportsThinking)
                }

                Text("RAG Knowledge Base", style = MaterialTheme.typography.titleSmall)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    FilterChip(
                        selected = selectedCol == null,
                        onClick = { selectedCol = null },
                        label = { Text("Off") }
                    )
                    collections.forEach { (id, name) ->
                        FilterChip(
                            selected = selectedCol == id,
                            onClick = { selectedCol = id },
                            label = { Text(name.take(18)) }
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onSave(
                    config.copy(
                        temperature = temp,
                        topP = topP,
                        contextSize = (ctxText.toIntOrNull() ?: config.contextSize).coerceIn(128, 32768),
                        maxTokens = (maxTokText.toIntOrNull() ?: config.maxTokens).coerceIn(16, 4096),
                        thinkingEnabled = thinking && supportsThinking
                    ),
                    sys,
                    selectedCol
                )
            }) { Text("Apply") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}
