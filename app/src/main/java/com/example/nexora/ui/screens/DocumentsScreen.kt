package com.example.nexora.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.FolderCopy
import androidx.compose.material.icons.outlined.NoteAdd
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.nexora.ui.BadgeTone
import com.example.nexora.ui.Formatters
import com.example.nexora.ui.NexoraViewModel
import com.example.nexora.ui.SectionHeader
import com.example.nexora.ui.StatusBadge
import com.example.nexora.ui.WorkstationCard
import com.example.ui.theme.StatusCrimson

@Composable
fun DocumentsScreen(viewModel: NexoraViewModel) {
    val collections by viewModel.collections.collectAsStateWithLifecycle()
    val allDocs by viewModel.documents.collectAsStateWithLifecycle()
    val selectedColId by viewModel.selectedCollectionId.collectAsStateWithLifecycle()
    val ragResults by viewModel.ragResults.collectAsStateWithLifecycle()
    val ragSearchRan by viewModel.ragSearchExecuted.collectAsStateWithLifecycle()

    var searchQuery by rememberSaveable { mutableStateOf("") }
    var showCreateCollection by remember { mutableStateOf(false) }
    var showAddNote by remember { mutableStateOf(false) }

    val filteredDocs = remember(allDocs, selectedColId) {
        allDocs.filter { it.collectionId == selectedColId }
    }

    val docPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
        onResult = { uri -> uri?.let { viewModel.importDocumentUri(it) } }
    )

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("documents_screen"),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            WorkstationCard {
                SectionHeader(
                    title = "Local Knowledge Collections",
                    subtitle = "100% on-device chunking, embeddings & SQLite vector search",
                    icon = Icons.Outlined.FolderCopy,
                    trailing = {
                        IconButton(
                            onClick = { showCreateCollection = true },
                            modifier = Modifier.testTag("create_collection_button")
                        ) {
                            Icon(Icons.Outlined.Add, contentDescription = "Create collection")
                        }
                    }
                )
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    collections.forEach { col ->
                        FilterChip(
                            selected = col.id == selectedColId,
                            onClick = { viewModel.selectCollection(col.id) },
                            label = { Text(col.name) }
                        )
                    }
                }
                val activeCol = collections.firstOrNull { it.id == selectedColId }
                if (activeCol != null) {
                    Text(
                        text = "Chunk: ${activeCol.chunkSizeChars} chars (overlap ${activeCol.chunkOverlapChars}) • Embedder: ${activeCol.embeddingModel}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = {
                            docPicker.launch(
                                arrayOf(
                                    "application/pdf",
                                    "text/plain",
                                    "text/markdown",
                                    "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                                    "*/*"
                                )
                            )
                        },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("import_document_button")
                    ) {
                        Icon(Icons.Outlined.UploadFile, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Import File")
                    }
                    OutlinedButton(
                        onClick = { showAddNote = true },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("add_local_note_button")
                    ) {
                        Icon(Icons.Outlined.NoteAdd, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Add Text Note")
                    }
                }
                Text(
                    text = "Supported locally: Selectable-text PDF, TXT, Markdown, DOCX. Scanned OCR (including Persian/Dari) is not yet enabled.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // Local RAG Similarity Search
        item {
            WorkstationCard {
                SectionHeader(
                    title = "Local RAG Retrieval Test",
                    subtitle = "Verify exact source citations & page numbers before chat",
                    icon = Icons.Outlined.Search
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        placeholder = { Text("Query local collection...") },
                        singleLine = true,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("rag_search_input")
                    )
                    Button(
                        onClick = { viewModel.runRagSearch(searchQuery) },
                        enabled = searchQuery.isNotBlank(),
                        modifier = Modifier.testTag("rag_search_button")
                    ) {
                        Text("Search")
                    }
                }
                if (ragSearchRan) {
                    if (ragResults.isEmpty()) {
                        Text(
                            text = "No relevant local source found in this collection.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    } else {
                        ragResults.forEachIndexed { idx, hit ->
                            if (idx > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = "${hit.chunk.documentTitle} • Page ${hit.chunk.pageNumber}",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.secondary
                                    )
                                    StatusBadge(
                                        label = String.format("SCORE %.2f", hit.score),
                                        tone = BadgeTone.EMERALD
                                    )
                                }
                                Text(
                                    text = hit.chunk.content,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }
                }
            }
        }

        // Indexed Documents List
        item {
            SectionHeader(
                title = "Documents in Collection (${filteredDocs.size})",
                icon = Icons.Outlined.Description
            )
        }

        if (filteredDocs.isEmpty()) {
            item {
                WorkstationCard {
                    Text(
                        text = "No documents indexed in this collection yet.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        } else {
            items(filteredDocs, key = { it.id }) { doc ->
                WorkstationCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(text = doc.title, style = MaterialTheme.typography.titleMedium)
                            Text(
                                text = "${doc.fileName} • ${Formatters.bytes(doc.fileSizeBytes)} • ${doc.pageCount}p • ${doc.chunkCount} chunks",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        StatusBadge(
                            label = doc.indexStatus,
                            tone = if (doc.indexStatus == "INDEXED") BadgeTone.EMERALD else BadgeTone.CRIMSON
                        )
                    }
                    if (!doc.errorMessage.isNullOrBlank()) {
                        Text(
                            text = doc.errorMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    } else if (doc.previewText.isNotBlank()) {
                        Text(
                            text = doc.previewText.take(180),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { viewModel.reindexDocument(doc.id) }) {
                            Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Re-index")
                        }
                        IconButton(onClick = { viewModel.deleteDocument(doc) }) {
                            Icon(Icons.Outlined.Delete, contentDescription = "Delete document", tint = StatusCrimson)
                        }
                    }
                }
            }
        }

        item { Spacer(Modifier.height(12.dp)) }
    }

    if (showCreateCollection) {
        var name by remember { mutableStateOf("") }
        var desc by remember { mutableStateOf("") }
        var chunkSize by remember { mutableStateOf("600") }
        var overlap by remember { mutableStateOf("100") }
        AlertDialog(
            onDismissRequest = { showCreateCollection = false },
            title = { Text("New Knowledge Collection") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Collection Name") }, singleLine = true)
                    OutlinedTextField(value = desc, onValueChange = { desc = it }, label = { Text("Description") }, singleLine = true)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = chunkSize,
                            onValueChange = { chunkSize = it.filter(Char::isDigit) },
                            label = { Text("Chunk chars") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = overlap,
                            onValueChange = { overlap = it.filter(Char::isDigit) },
                            label = { Text("Overlap") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.createCollection(name, desc, chunkSize.toIntOrNull() ?: 600, overlap.toIntOrNull() ?: 100)
                    showCreateCollection = false
                }) { Text("Create") }
            },
            dismissButton = {
                TextButton(onClick = { showCreateCollection = false }) { Text("Cancel") }
            }
        )
    }

    if (showAddNote) {
        var title by remember { mutableStateOf("") }
        var body by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showAddNote = false },
            title = { Text("Index Local Text Document") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("Title") }, singleLine = true)
                    OutlinedTextField(value = body, onValueChange = { body = it }, label = { Text("Content") }, minLines = 4, maxLines = 8)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.addLocalTextDocument(title, body)
                    showAddNote = false
                }) { Text("Index Locally") }
            },
            dismissButton = {
                TextButton(onClick = { showAddNote = false }) { Text("Cancel") }
            }
        )
    }
}
