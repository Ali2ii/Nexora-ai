package com.nexora.ai.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.IosShare
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nexora.ai.data.db.MessageEntity
import com.nexora.ai.ui.BadgeTone
import com.nexora.ai.ui.ChatRuntimeConfig
import com.nexora.ai.ui.FormattedAssistantText
import com.nexora.ai.ui.Formatters
import com.nexora.ai.ui.NexoraViewModel
import com.nexora.ai.ui.StatusBadge
import com.nexora.ai.ui.WorkstationCard
import com.nexora.ai.ui.theme.CyanPulse
import com.nexora.ai.ui.theme.StatusCrimson
import kotlinx.coroutines.launch
import org.json.JSONArray

private val CLOSED_THINK_REGEX = Regex("<think>(.*?)</think>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
private val OPEN_THINK_REGEX = Regex("<think>(.*)$", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))

internal fun parseThinkingAndContent(
    rawContent: String,
    storedThinking: String? = null
): Pair<String?, String> {
    val extractedParts = mutableListOf<String>()
    var cleaned = CLOSED_THINK_REGEX.replace(rawContent) { match ->
        val inner = match.groupValues[1].trim()
        if (inner.isNotEmpty()) extractedParts.add(inner)
        ""
    }
    val openMatch = OPEN_THINK_REGEX.find(cleaned)
    if (openMatch != null) {
        val inner = openMatch.groupValues[1].trim()
        if (inner.isNotEmpty()) extractedParts.add(inner)
        cleaned = cleaned.substring(0, openMatch.range.first)
    }

    val storedTrimmed = storedThinking?.trim().orEmpty()
    val extractedCombined = extractedParts.joinToString("\n\n").trim()
    val finalThinking = when {
        storedTrimmed.isNotEmpty() && extractedCombined.isNotEmpty() -> {
            if (storedTrimmed.contains(extractedCombined) || extractedCombined.contains(storedTrimmed)) {
                if (storedTrimmed.length >= extractedCombined.length) storedTrimmed else extractedCombined
            } else {
                "$storedTrimmed\n\n$extractedCombined"
            }
        }
        storedTrimmed.isNotEmpty() -> storedTrimmed
        extractedCombined.isNotEmpty() -> extractedCombined
        else -> null
    }
    return finalThinking to cleaned.trim()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    viewModel: NexoraViewModel,
    onNavigateToModels: () -> Unit
) {
    val conversations by viewModel.conversations.collectAsStateWithLifecycle()
    val activeConvId by viewModel.activeConversationId.collectAsStateWithLifecycle()
    val messages by viewModel.activeMessages.collectAsStateWithLifecycle()
    val models by viewModel.models.collectAsStateWithLifecycle()
    val isModelLoading by viewModel.isModelLoading.collectAsStateWithLifecycle()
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
    var showHistorySheet by remember { mutableStateOf(false) }
    var showModelMenu by remember { mutableStateOf(false) }
    var renameTargetId by remember { mutableStateOf<String?>(null) }
    var renameText by remember { mutableStateOf("") }

    val attachDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
        onResult = { uri -> uri?.let { viewModel.attachDocumentToActiveConversation(it) } }
    )

    val activeConversation = conversations.firstOrNull { it.id == activeConvId }
    val activeCollection = collections.firstOrNull { it.id == activeConversation?.collectionId }
    val thinkingActive = chatConfig.thinkingEnabled && runtime.supportsThinking

    Column(
        modifier = Modifier
            .fillMaxSize()
            .testTag("chat_screen")
    ) {
        // Compact Chat top bar: History, Model Selector Pill, New Chat, Settings
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            IconButton(
                onClick = { showHistorySheet = true },
                modifier = Modifier.testTag("chat_history_button")
            ) {
                Icon(Icons.Outlined.History, contentDescription = "Conversation history")
            }

            Box(modifier = Modifier.weight(1f)) {
                Surface(
                    onClick = { showModelMenu = true },
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    border = BorderStroke(
                        1.dp,
                        if (runtime.loadedModelId != null) CyanPulse.copy(alpha = 0.45f)
                        else MaterialTheme.colorScheme.outlineVariant
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("chat_model_selector")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Memory,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                            tint = if (runtime.loadedModelId != null) CyanPulse else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = when {
                                isModelLoading -> "Loading model..."
                                runtime.loadedModelName != null -> runtime.loadedModelName!!
                                else -> "Select Model"
                            },
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Icon(
                            imageVector = Icons.Outlined.ExpandMore,
                            contentDescription = "Switch model",
                            modifier = Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                DropdownMenu(
                    expanded = showModelMenu,
                    onDismissRequest = { showModelMenu = false }
                ) {
                    if (models.isEmpty()) {
                        DropdownMenuItem(
                            text = { Text("No downloaded models") },
                            onClick = {},
                            enabled = false
                        )
                    } else {
                        models.forEach { model ->
                            val isLoaded = model.id == runtime.loadedModelId
                            DropdownMenuItem(
                                text = {
                                    Column {
                                        Text(
                                            text = model.name,
                                            style = MaterialTheme.typography.bodyMedium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = "${model.quantization} • ${Formatters.bytes(model.fileSizeBytes)}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                },
                                trailingIcon = if (isLoaded) {
                                    { Icon(Icons.Outlined.Check, contentDescription = "Loaded", tint = CyanPulse) }
                                } else null,
                                onClick = {
                                    showModelMenu = false
                                    if (!isLoaded) {
                                        viewModel.loadModel(model)
                                    }
                                }
                            )
                        }
                    }
                    HorizontalDivider()
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = "Download / Add Models →",
                                color = MaterialTheme.colorScheme.primary
                            )
                        },
                        onClick = {
                            showModelMenu = false
                            onNavigateToModels()
                        }
                    )
                }
            }

            IconButton(
                onClick = { viewModel.createNewConversation() },
                modifier = Modifier.testTag("chat_new_conversation")
            ) {
                Icon(Icons.Outlined.Add, contentDescription = "New chat")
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
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "${metrics.backendLabel} • ${Formatters.tokPerSec(metrics.tokensPerSec)} • Ctx ${metrics.contextUsedTokens}/${runtime.contextCapacity}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(8.dp))
                StatusBadge(
                    label = if (activeConversation?.collectionId != null) "RAG ON" else "LOCAL",
                    tone = if (activeConversation?.collectionId != null) BadgeTone.EMERALD else BadgeTone.BLUE
                )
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
                            text = "Prompts, system instructions, and RAG context never leave this device. Select or download a GGUF model above to start local streaming generation.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            items(messages, key = { it.id }) { msg ->
                ChatMessageBubble(
                    message = msg,
                    onCopy = {
                        val (_, cleanBody) = parseThinkingAndContent(msg.content, msg.thinkingContent)
                        clipboard.setText(AnnotatedString(cleanBody.ifBlank { msg.content }))
                    },
                    onRegenerate = if (msg.role == "assistant" && msg.id == messages.lastOrNull()?.id && !isGenerating) {
                        { viewModel.regenerateLastResponse() }
                    } else null
                )
            }

            if (isGenerating) {
                item {
                    val (parsedThinking, parsedDraft) = parseThinkingAndContent(
                        rawContent = streamingDraft,
                        storedThinking = streamingThinking
                    )
                    WorkstationCard(accentBorder = CyanPulse) {
                        Text(
                            text = "GENERATING ON ${runtime.backendType}...",
                            style = MaterialTheme.typography.labelSmall,
                            color = CyanPulse
                        )
                        if (!parsedThinking.isNullOrBlank()) {
                            CollapsibleThinkingCard(
                                thinkingText = parsedThinking,
                                defaultExpanded = false
                            )
                        }
                        FormattedAssistantText(parsedDraft.ifBlank { "..." })
                    }
                }
            }
        }

        // Composer
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainer,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                if (activeCollection != null || activeConversation?.collectionId != null) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 12.dp, end = 8.dp, top = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        StatusBadge(
                            label = "RAG: ${activeCollection?.name ?: activeConversation?.collectionId}",
                            tone = BadgeTone.EMERALD
                        )
                        activeConversation?.let { conv ->
                            IconButton(
                                onClick = { viewModel.updateConversationCollection(conv.id, null) },
                                modifier = Modifier.size(24.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Close,
                                    contentDescription = "Disable RAG for conversation",
                                    modifier = Modifier.size(14.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    IconButton(
                        onClick = {
                            attachDocumentLauncher.launch(
                                arrayOf("application/pdf", "text/plain", "text/markdown")
                            )
                        },
                        modifier = Modifier.testTag("chat_attach_document")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.AttachFile,
                            contentDescription = "Attach document for RAG",
                            tint = if (activeConversation?.collectionId != null) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                    }

                    IconButton(
                        onClick = {
                            viewModel.updateChatConfig(
                                chatConfig.copy(thinkingEnabled = !chatConfig.thinkingEnabled)
                            )
                        },
                        enabled = runtime.supportsThinking,
                        colors = IconButtonDefaults.iconButtonColors(
                            containerColor = if (thinkingActive) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceContainer
                            },
                            contentColor = if (thinkingActive) {
                                CyanPulse
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        ),
                        modifier = Modifier.testTag("chat_thinking_toggle")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Psychology,
                            contentDescription = if (thinkingActive) "Thinking mode on" else "Thinking mode off"
                        )
                    }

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
    }

    if (showHistorySheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showHistorySheet = false },
            sheetState = sheetState
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Conversations",
                        style = MaterialTheme.typography.titleMedium
                    )
                    TextButton(onClick = {
                        viewModel.createNewConversation()
                        showHistorySheet = false
                    }) {
                        Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("New Chat")
                    }
                }

                if (conversations.isEmpty()) {
                    Text(
                        text = "No conversations yet.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 16.dp)
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        contentPadding = PaddingValues(bottom = 24.dp)
                    ) {
                        items(conversations, key = { it.id }) { conv ->
                            val isActive = conv.id == activeConvId
                            Surface(
                                shape = MaterialTheme.shapes.medium,
                                color = if (isActive) {
                                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainerLow
                                },
                                border = BorderStroke(
                                    1.dp,
                                    if (isActive) CyanPulse.copy(alpha = 0.6f)
                                    else MaterialTheme.colorScheme.outlineVariant
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        viewModel.selectConversation(conv.id)
                                        showHistorySheet = false
                                    }
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = conv.title,
                                            style = MaterialTheme.typography.bodyMedium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        if (conv.collectionId != null) {
                                            Text(
                                                text = "RAG enabled",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.primary
                                            )
                                        }
                                    }
                                    IconButton(onClick = {
                                        renameTargetId = conv.id
                                        renameText = conv.title
                                    }) {
                                        Icon(Icons.Outlined.Edit, contentDescription = "Rename conversation")
                                    }
                                    IconButton(onClick = {
                                        scope.launch {
                                            val md = viewModel.exportConversationMarkdown(conv.id)
                                            clipboard.setText(AnnotatedString(md))
                                        }
                                    }) {
                                        Icon(Icons.Outlined.IosShare, contentDescription = "Export Markdown")
                                    }
                                    IconButton(onClick = { viewModel.deleteConversation(conv.id) }) {
                                        Icon(
                                            Icons.Outlined.Delete,
                                            contentDescription = "Delete conversation",
                                            tint = StatusCrimson
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    val targetRenameId = renameTargetId
    if (targetRenameId != null) {
        AlertDialog(
            onDismissRequest = { renameTargetId = null },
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
                    viewModel.renameConversation(targetRenameId, renameText)
                    renameTargetId = null
                }) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { renameTargetId = null }) { Text("Cancel") }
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
private fun CollapsibleThinkingCard(
    thinkingText: String,
    defaultExpanded: Boolean = false
) {
    var expanded by rememberSaveable(thinkingText.hashCode()) { mutableStateOf(defaultExpanded) }
    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Psychology,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "Thought process",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Icon(
                    imageVector = if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                    contentDescription = if (expanded) "Collapse thought process" else "Expand thought process",
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            AnimatedVisibility(visible = expanded) {
                Text(
                    text = thinkingText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 10.dp, end = 10.dp, bottom = 10.dp)
                )
            }
        }
    }
}

@Composable
private fun ChatMessageBubble(
    message: MessageEntity,
    onCopy: () -> Unit,
    onRegenerate: (() -> Unit)?
) {
    val isUser = message.role == "user"
    val (parsedThinking, finalAnswer) = remember(message.id, message.content, message.thinkingContent) {
        if (isUser) null to message.content
        else parseThinkingAndContent(message.content, message.thinkingContent)
    }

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

            if (!parsedThinking.isNullOrBlank()) {
                CollapsibleThinkingCard(
                    thinkingText = parsedThinking,
                    defaultExpanded = false
                )
            }

            if (isUser) {
                Text(text = message.content, style = MaterialTheme.typography.bodyMedium)
            } else {
                FormattedAssistantText(finalAnswer.ifBlank { if (!parsedThinking.isNullOrBlank()) "" else "[Empty output]" })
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
