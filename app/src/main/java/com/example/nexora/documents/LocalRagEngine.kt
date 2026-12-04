package com.example.nexora.documents

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.example.nexora.data.db.DocumentChunkEntity
import com.example.nexora.data.db.DocumentEntity
import com.example.nexora.data.db.EmbeddingEntity
import com.example.nexora.data.repo.NexoraRepository
import com.example.nexora.inference.NativeLlamaBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import kotlin.math.sqrt

data class RagHit(
    val chunk: DocumentChunkEntity,
    val score: Float
)

data class ActiveEmbeddingModelInfo(
    val modelId: String,
    val modelName: String,
    val architecture: String,
    val dimension: Int,
    val offloadedGpuLayers: Int,
    val backendLabel: String
)

/**
 * Local-first RAG pipeline: document import -> page-preserving text extraction ->
 * overlapping chunking -> native llama.cpp GGUF embeddings (when assigned) OR
 * deterministic 384d local feature-hashed L2 embeddings -> SQLite/Room cosine similarity retrieval.
 */
class LocalRagEngine(
    private val context: Context,
    private val repository: NexoraRepository
) {
    companion object {
        const val EMBEDDING_DIM = 384
        const val EMBEDDING_MODEL_ID = "local-hashed-tfidf-384d"
        private const val MIN_RELEVANCE_SCORE = 0.08f
    }

    private val embedMutex = Mutex()
    private var nativeEmbedHandle: Long = 0L

    private val _activeEmbeddingModel = MutableStateFlow<ActiveEmbeddingModelInfo?>(null)
    val activeEmbeddingModel: StateFlow<ActiveEmbeddingModelInfo?> = _activeEmbeddingModel.asStateFlow()

    val docsDir: File
        get() = File(context.filesDir, "documents").apply { mkdirs() }

    /**
     * Loads a local GGUF embedding model (e.g., gemma-embedding, nomic-bert, bert, bge)
     * in llama.cpp embedding mode for local RAG indexing and semantic retrieval.
     */
    suspend fun assignEmbeddingModel(
        modelId: String,
        modelName: String,
        modelPath: String,
        cpuThreads: Int,
        gpuLayers: Int = 0
    ): Result<ActiveEmbeddingModelInfo> = withContext(Dispatchers.IO) {
        embedMutex.withLock {
            runCatching {
                if (!NativeLlamaBridge.isNativeLoaded) {
                    throw IllegalStateException("Native libnexora_llama.so is unavailable in this runtime")
                }
                val file = File(modelPath)
                if (!file.exists()) {
                    throw IllegalArgumentException("Embedding GGUF file not found: ${file.name}")
                }

                if (nativeEmbedHandle != 0L) {
                    NativeLlamaBridge.unloadModel(nativeEmbedHandle)
                    nativeEmbedHandle = 0L
                    _activeEmbeddingModel.value = null
                }

                var fellBackToCpu = false
                var outcome = NativeLlamaBridge.loadModel(
                    modelPath = file.canonicalPath,
                    nCtx = 512,
                    nThreads = cpuThreads.coerceIn(1, 8),
                    nGpuLayers = gpuLayers,
                    useMmap = true,
                    embeddingMode = true
                )
                if ((!outcome.ok || outcome.handle == 0L) && gpuLayers != 0) {
                    val vkErr = outcome.error ?: "Vulkan embedding load failed"
                    repository.log("WARN", "VULKAN", "RAG embedding Vulkan load failed ($vkErr) — retrying on LLAMACPP_CPU")
                    fellBackToCpu = true
                    outcome = NativeLlamaBridge.loadModel(
                        modelPath = file.canonicalPath,
                        nCtx = 512,
                        nThreads = cpuThreads.coerceIn(1, 8),
                        nGpuLayers = 0,
                        useMmap = true,
                        embeddingMode = true
                    )
                }
                if (!outcome.ok || outcome.handle == 0L) {
                    throw IllegalStateException(outcome.error ?: "Failed to initialize llama.cpp embedding model")
                }

                // Quick sanity check that embeddings actually compute cleanly on this GGUF
                var probeVec = NativeLlamaBridge.computeEmbedding(outcome.handle, "nexora embedding check")
                if ((probeVec == null || probeVec.isEmpty()) && outcome.offloadedLayers > 0) {
                    repository.log("WARN", "VULKAN", "RAG embedding Vulkan compute failed on probe — retrying on LLAMACPP_CPU")
                    NativeLlamaBridge.unloadModel(outcome.handle)
                    fellBackToCpu = true
                    outcome = NativeLlamaBridge.loadModel(
                        modelPath = file.canonicalPath,
                        nCtx = 512,
                        nThreads = cpuThreads.coerceIn(1, 8),
                        nGpuLayers = 0,
                        useMmap = true,
                        embeddingMode = true
                    )
                    if (!outcome.ok || outcome.handle == 0L) {
                        throw IllegalStateException(outcome.error ?: "CPU fallback failed for embedding model")
                    }
                    probeVec = NativeLlamaBridge.computeEmbedding(outcome.handle, "nexora embedding check")
                }
                if (probeVec == null || probeVec.isEmpty()) {
                    NativeLlamaBridge.unloadModel(outcome.handle)
                    throw IllegalStateException("Model loaded but did not produce embedding vectors")
                }

                nativeEmbedHandle = outcome.handle
                val effectiveOffloaded = if (fellBackToCpu) 0 else outcome.offloadedLayers
                val backendLabel = when {
                    effectiveOffloaded > 0 -> "llama.cpp Vulkan ($effectiveOffloaded/${outcome.totalLayers} layers)"
                    fellBackToCpu -> "llama.cpp Native CPU (Vulkan fallback)"
                    else -> "llama.cpp Native CPU"
                }
                val info = ActiveEmbeddingModelInfo(
                    modelId = modelId,
                    modelName = modelName,
                    architecture = outcome.architecture,
                    dimension = probeVec.size,
                    offloadedGpuLayers = effectiveOffloaded,
                    backendLabel = backendLabel
                )
                _activeEmbeddingModel.value = info
                repository.log(
                    "INFO",
                    "RAG",
                    "Assigned native GGUF embedding model '${info.modelName}' (${info.architecture}, ${info.dimension}d, ${info.backendLabel})"
                )
                info
            }
        }
    }

    suspend fun clearEmbeddingModel() = withContext(Dispatchers.IO) {
        embedMutex.withLock {
            if (nativeEmbedHandle != 0L) {
                NativeLlamaBridge.unloadModel(nativeEmbedHandle)
                nativeEmbedHandle = 0L
            }
            _activeEmbeddingModel.value = null
            repository.log("INFO", "RAG", "Reverted Local RAG embeddings to built-in 384d offline embedder")
        }
    }

    private suspend fun computeEmbeddingVector(text: String): Pair<String, FloatArray> {
        val active = _activeEmbeddingModel.value
        if (active != null) {
            val vec = embedMutex.withLock {
                if (nativeEmbedHandle != 0L) NativeLlamaBridge.computeEmbedding(nativeEmbedHandle, text) else null
            }
            if (vec != null && vec.isNotEmpty()) {
                return active.modelId to vec
            }
        }
        return EMBEDDING_MODEL_ID to embedLocal(text)
    }

    private fun safeDocFile(rawName: String): File {
        val sanitized = rawName
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .ifBlank { "doc_${System.currentTimeMillis()}.txt" }
        val base = docsDir.canonicalFile
        val target = File(base, "${System.currentTimeMillis()}_$sanitized").canonicalFile
        require(target.path.startsWith(base.path + File.separator)) { "Unsafe document path" }
        return target
    }

    suspend fun importAndIndexUri(
        collectionId: String,
        uri: Uri
    ): Result<DocumentEntity> = withContext(Dispatchers.IO) {
        runCatching {
            val fileName = resolveFileName(uri) ?: "document_${System.currentTimeMillis()}.txt"
            val mimeType = context.contentResolver.getType(uri) ?: "application/octet-stream"
            val destFile = safeDocFile(fileName)

            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(destFile).use { output ->
                    input.copyTo(output, bufferSize = 64 * 1024)
                }
            } ?: throw IllegalStateException("Cannot read selected document")

            indexLocalFile(
                collectionId = collectionId,
                file = destFile,
                title = fileName.substringBeforeLast('.').ifBlank { fileName },
                fileName = fileName,
                mimeType = mimeType
            ).getOrThrow()
        }
    }

    suspend fun indexPlainTextDocument(
        collectionId: String,
        title: String,
        content: String
    ): Result<DocumentEntity> = withContext(Dispatchers.IO) {
        runCatching {
            val safeName = if (title.endsWith(".txt") || title.endsWith(".md")) title else "$title.txt"
            val destFile = safeDocFile(safeName)
            destFile.writeText(content, Charsets.UTF_8)
            indexLocalFile(
                collectionId = collectionId,
                file = destFile,
                title = title,
                fileName = safeName,
                mimeType = "text/plain"
            ).getOrThrow()
        }
    }

    suspend fun reindexDocument(documentId: String): Result<DocumentEntity> = withContext(Dispatchers.IO) {
        runCatching {
            val existing = repository.getDocument(documentId)
                ?: throw IllegalArgumentException("Document not found")
            val file = File(existing.filePath)
            if (!file.exists()) throw IllegalStateException("Original local file missing on disk")
            indexLocalFile(
                collectionId = existing.collectionId,
                file = file,
                title = existing.title,
                fileName = existing.fileName,
                mimeType = existing.mimeType,
                existingDocumentId = existing.id
            ).getOrThrow()
        }
    }

    suspend fun deleteDocumentAndFile(doc: DocumentEntity) = withContext(Dispatchers.IO) {
        val file = File(doc.filePath)
        val base = docsDir.canonicalFile
        if (file.exists() && file.canonicalFile.path.startsWith(base.path + File.separator)) {
            file.delete()
        }
        repository.deleteDocument(doc.id)
        repository.log("INFO", "RAG", "Deleted document '${doc.title}' and cascaded chunks/embeddings")
    }

    suspend fun indexLocalFile(
        collectionId: String,
        file: File,
        title: String,
        fileName: String,
        mimeType: String,
        existingDocumentId: String? = null
    ): Result<DocumentEntity> = withContext(Dispatchers.IO) {
        runCatching {
            val collection = repository.getCollection(collectionId) ?: repository.ensureDefaultCollection()
            val docId = existingDocumentId ?: UUID.randomUUID().toString()

            DocumentExtractor.ensurePdfBoxInitialized(context)
            val extraction = DocumentExtractor.extract(file, mimeType).getOrThrow()
            if (extraction.pages.isEmpty()) {
                val failedDoc = DocumentEntity(
                    id = docId,
                    collectionId = collection.id,
                    title = title,
                    fileName = fileName,
                    mimeType = mimeType,
                    filePath = file.canonicalPath,
                    fileSizeBytes = file.length(),
                    pageCount = extraction.totalPageCount,
                    chunkCount = 0,
                    indexStatus = "FAILED",
                    errorMessage = extraction.warning ?: "No extractable text found",
                    previewText = ""
                )
                repository.upsertDocument(failedDoc)
                repository.log("WARN", "RAG", "Indexed 0 chunks for '$title': ${failedDoc.errorMessage}")
                return@runCatching failedDoc
            }

            val chunks = mutableListOf<DocumentChunkEntity>()
            val embeddings = mutableListOf<EmbeddingEntity>()
            var chunkIndex = 0

            for (page in extraction.pages) {
                val pieces = chunkText(
                    text = page.text,
                    chunkSize = collection.chunkSizeChars,
                    overlap = collection.chunkOverlapChars
                )
                for (piece in pieces) {
                    val chunkId = UUID.randomUUID().toString()
                    chunks.add(
                        DocumentChunkEntity(
                            id = chunkId,
                            documentId = docId,
                            collectionId = collection.id,
                            documentTitle = title,
                            pageNumber = page.pageNumber,
                            chunkIndex = chunkIndex++,
                            content = piece,
                            charCount = piece.length
                        )
                    )
                    val (usedModelId, vec) = computeEmbeddingVector(piece)
                    embeddings.add(
                        EmbeddingEntity(
                            id = UUID.randomUUID().toString(),
                            chunkId = chunkId,
                            collectionId = collection.id,
                            modelId = usedModelId,
                            dimension = vec.size,
                            vectorBytes = encodeFloatVector(vec),
                            norm = 1.0f
                        )
                    )
                }
            }

            val preview = extraction.pages.first().text.take(400)
            val indexedDoc = DocumentEntity(
                id = docId,
                collectionId = collection.id,
                title = title,
                fileName = fileName,
                mimeType = mimeType,
                filePath = file.canonicalPath,
                fileSizeBytes = file.length(),
                pageCount = extraction.totalPageCount,
                chunkCount = chunks.size,
                indexStatus = "INDEXED",
                errorMessage = extraction.warning,
                previewText = preview,
                indexedAt = System.currentTimeMillis()
            )
            repository.upsertDocument(indexedDoc)
            repository.replaceDocumentIndex(docId, chunks, embeddings)
            repository.log("INFO", "RAG", "Indexed '${indexedDoc.title}' (${indexedDoc.pageCount}p, ${chunks.size} chunks)")
            indexedDoc
        }
    }

    suspend fun search(
        collectionId: String,
        query: String,
        topK: Int = 4,
        documentIdFilter: String? = null
    ): List<RagHit> = withContext(Dispatchers.Default) {
        val cleanQuery = query.trim()
        if (cleanQuery.isBlank()) return@withContext emptyList()

        val chunks = repository.getChunksForCollection(collectionId)
            .let { list -> if (documentIdFilter != null) list.filter { it.documentId == documentIdFilter } else list }
        if (chunks.isEmpty()) return@withContext emptyList()

        val chunkById = chunks.associateBy { it.id }
        val embeddings = repository.getEmbeddingsForCollection(collectionId)
        val (activeEmbModelId, primaryQueryVec) = computeEmbeddingVector(cleanQuery)
        val fallbackQueryVec = if (activeEmbModelId == EMBEDDING_MODEL_ID) primaryQueryVec else embedLocal(cleanQuery)
        val queryTerms = tokenizeWords(cleanQuery).toSet()

        val scored = ArrayList<RagHit>(embeddings.size)
        for (emb in embeddings) {
            val chunk = chunkById[emb.chunkId] ?: continue
            val vec = decodeFloatVector(emb.vectorBytes, emb.dimension)
            val cosSim = when {
                emb.modelId == activeEmbModelId && vec.size == primaryQueryVec.size -> dot(primaryQueryVec, vec)
                emb.modelId == EMBEDDING_MODEL_ID && vec.size == fallbackQueryVec.size -> dot(fallbackQueryVec, vec)
                else -> 0f
            }
            // Boost exact keyword overlap cleanly without fabricating matches
            val chunkWords = tokenizeWords(chunk.content).toSet()
            val overlap = if (queryTerms.isNotEmpty()) {
                queryTerms.count { it in chunkWords }.toFloat() / queryTerms.size.toFloat()
            } else 0f
            val hybridScore = (cosSim * 0.7f + overlap * 0.3f).coerceIn(0f, 1f)
            if (hybridScore >= MIN_RELEVANCE_SCORE) {
                scored.add(RagHit(chunk = chunk, score = hybridScore))
            }
        }
        scored.sortedByDescending { it.score }.take(topK)
    }

    fun chunkText(text: String, chunkSize: Int, overlap: Int): List<String> {
        val clean = text.trim()
        if (clean.isEmpty()) return emptyList()
        val safeSize = chunkSize.coerceIn(150, 4000)
        val safeOverlap = overlap.coerceIn(0, safeSize / 2)
        if (clean.length <= safeSize) return listOf(clean)

        val result = mutableListOf<String>()
        var start = 0
        while (start < clean.length) {
            var end = minOf(start + safeSize, clean.length)
            if (end < clean.length) {
                val breakIdx = clean.lastIndexOf(' ', end)
                if (breakIdx > start + safeSize / 2) end = breakIdx
            }
            val piece = clean.substring(start, end).trim()
            if (piece.isNotEmpty()) result.add(piece)
            if (end >= clean.length) break
            start = (end - safeOverlap).coerceAtLeast(start + 1)
        }
        return result
    }

    /**
     * Local deterministic 384-dimensional feature-hashed embedding (signed word unigrams,
     * word bigrams, and character 3-grams) with L2 normalization. Runs 100% offline.
     */
    fun embedLocal(text: String): FloatArray {
        val vec = FloatArray(EMBEDDING_DIM)
        val words = tokenizeWords(text)
        if (words.isEmpty()) return vec

        fun addFeature(feature: String, weight: Float) {
            val h = fnv1a32(feature)
            val idx = (h and 0x7FFFFFFF) % EMBEDDING_DIM
            val sign = if ((h ushr 31) == 0) 1f else -1f
            vec[idx] += sign * weight
        }

        for (i in words.indices) {
            val w = words[i]
            addFeature("w:$w", 1.5f)
            if (i + 1 < words.size) {
                addFeature("b:${w}_${words[i + 1]}", 1.1f)
            }
            if (w.length >= 4) {
                for (c in 0..w.length - 3) {
                    addFeature("c:${w.substring(c, c + 3)}", 0.35f)
                }
            }
        }

        var normSq = 0f
        for (v in vec) normSq += v * v
        val norm = sqrt(normSq)
        if (norm > 1e-6f) {
            for (i in vec.indices) vec[i] /= norm
        }
        return vec
    }

    internal fun tokenizeWords(text: String): List<String> =
        DocumentExtractor.normalizeExtractedUnicode(text)
            .lowercase()
            // Normalize Arabic/Persian Kaf, Yeh, and remove combining diacritics (tashkeel) for Persian/Dari search accuracy
            .replace('\u064A', '\u06CC') // Arabic Yeh -> Persian Yeh
            .replace('\u0649', '\u06CC') // Alef Maksura -> Persian Yeh
            .replace('\u0643', '\u06A9') // Arabic Kaf -> Persian Kaf
            .replace(Regex("[\\u064B-\\u065F\\u0670]"), "")
            .split(Regex("[^\\p{L}\\p{N}\\u200C]+"))
            .map { it.trim('\u200C') }
            .filter { it.length >= 2 }

    private fun fnv1a32(s: String): Int {
        var h = 0x811c9dc5.toInt()
        for (ch in s) {
            h = h xor ch.code
            h *= 0x01000193
        }
        return h
    }

    private fun encodeFloatVector(vec: FloatArray): ByteArray {
        val bb = ByteBuffer.allocate(vec.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (v in vec) bb.putFloat(v)
        return bb.array()
    }

    private fun decodeFloatVector(bytes: ByteArray, dim: Int): FloatArray {
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val count = minOf(dim, bytes.size / 4)
        return FloatArray(count) { bb.float }
    }

    private fun dot(a: FloatArray, b: FloatArray): Float {
        val n = minOf(a.size, b.size)
        var sum = 0f
        for (i in 0 until n) sum += a[i] * b[i]
        return sum
    }

    private fun resolveFileName(uri: Uri): String? {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/')
    }
}
