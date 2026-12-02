package com.example.nexora.data.repo

import com.example.nexora.data.db.ApiKeyEntity
import com.example.nexora.data.db.BenchmarkSessionEntity
import com.example.nexora.data.db.ConversationEntity
import com.example.nexora.data.db.DocumentChunkEntity
import com.example.nexora.data.db.DocumentEntity
import com.example.nexora.data.db.EmbeddingEntity
import com.example.nexora.data.db.KnowledgeCollectionEntity
import com.example.nexora.data.db.MessageEntity
import com.example.nexora.data.db.ModelDownloadEntity
import com.example.nexora.data.db.ModelEntity
import com.example.nexora.data.db.ModelRuntimeSettingsEntity
import com.example.nexora.data.db.NexoraDatabase
import com.example.nexora.data.db.RuntimeLogEntity
import com.example.nexora.data.db.ServerSettingsEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.util.UUID

class NexoraRepository(private val db: NexoraDatabase) {

    // --- Models ---
    val models: Flow<List<ModelEntity>> = db.modelDao().observeAllModels()
    val downloads: Flow<List<ModelDownloadEntity>> = db.modelDownloadDao().observeDownloads()

    suspend fun getAllModelsOnce(): List<ModelEntity> = db.modelDao().getAllModelsOnce()
    suspend fun getModelById(id: String): ModelEntity? = db.modelDao().getModelById(id)
    suspend fun upsertModel(model: ModelEntity) = db.modelDao().upsertModel(model)
    suspend fun markModelLoaded(id: String) = db.modelDao().markLoaded(id, System.currentTimeMillis())
    suspend fun updateModelSha256(id: String, sha: String, verified: Boolean) =
        db.modelDao().updateSha256(id, sha, verified)
    suspend fun deleteModel(id: String) = db.modelDao().deleteModelById(id)

    suspend fun upsertDownload(download: ModelDownloadEntity) = db.modelDownloadDao().upsert(download)
    suspend fun getDownload(id: String): ModelDownloadEntity? = db.modelDownloadDao().getById(id)
    suspend fun deleteDownload(id: String) = db.modelDownloadDao().deleteById(id)

    fun observeModelRuntimeSettings(modelId: String): Flow<ModelRuntimeSettingsEntity?> =
        db.modelRuntimeSettingsDao().observeSettings(modelId)
    suspend fun getModelRuntimeSettings(modelId: String): ModelRuntimeSettingsEntity? =
        db.modelRuntimeSettingsDao().getSettings(modelId)
    suspend fun saveModelRuntimeSettings(settings: ModelRuntimeSettingsEntity) =
        db.modelRuntimeSettingsDao().upsert(settings)

    // --- Conversations & Messages ---
    val conversations: Flow<List<ConversationEntity>> = db.conversationDao().observeConversations()

    fun observeMessages(conversationId: String): Flow<List<MessageEntity>> =
        db.conversationDao().observeMessages(conversationId)

    suspend fun getMessagesOnce(conversationId: String): List<MessageEntity> =
        db.conversationDao().getMessagesOnce(conversationId)

    suspend fun createConversation(
        title: String,
        modelId: String?,
        systemPrompt: String,
        collectionId: String? = null
    ): ConversationEntity {
        val conv = ConversationEntity(
            id = UUID.randomUUID().toString(),
            title = title.ifBlank { "New Session" },
            modelId = modelId,
            collectionId = collectionId,
            systemPrompt = systemPrompt
        )
        db.conversationDao().upsertConversation(conv)
        return conv
    }

    suspend fun getConversation(id: String): ConversationEntity? = db.conversationDao().getConversation(id)
    suspend fun renameConversation(id: String, title: String) = db.conversationDao().renameConversation(id, title)
    suspend fun updateConversationSystemPrompt(id: String, prompt: String) =
        db.conversationDao().updateSystemPrompt(id, prompt)
    suspend fun updateConversationCollection(id: String, collectionId: String?) =
        db.conversationDao().updateCollection(id, collectionId)
    suspend fun deleteConversation(id: String) = db.conversationDao().deleteConversation(id)

    suspend fun insertMessage(message: MessageEntity) = db.conversationDao().insertMessage(message)
    suspend fun updateMessage(message: MessageEntity) = db.conversationDao().updateMessage(message)
    suspend fun deleteMessage(messageId: String) = db.conversationDao().deleteMessage(messageId)

    // --- Knowledge Collections & RAG Documents ---
    val collections: Flow<List<KnowledgeCollectionEntity>> = db.knowledgeDao().observeCollections()
    val documents: Flow<List<DocumentEntity>> = db.knowledgeDao().observeAllDocuments()

    suspend fun ensureDefaultCollection(): KnowledgeCollectionEntity {
        val existing = db.knowledgeDao().getCollectionsOnce()
        if (existing.isNotEmpty()) return existing.first()
        val defaultCollection = KnowledgeCollectionEntity(
            id = "default_kb",
            name = "Default Knowledge Base",
            description = "Local on-device documents indexed for private RAG queries."
        )
        db.knowledgeDao().upsertCollection(defaultCollection)
        return defaultCollection
    }

    suspend fun createCollection(name: String, description: String, chunkSize: Int, overlap: Int): KnowledgeCollectionEntity {
        val col = KnowledgeCollectionEntity(
            id = UUID.randomUUID().toString(),
            name = name.trim(),
            description = description.trim(),
            chunkSizeChars = chunkSize.coerceIn(200, 4000),
            chunkOverlapChars = overlap.coerceIn(0, 500)
        )
        db.knowledgeDao().upsertCollection(col)
        return col
    }

    suspend fun getCollection(id: String): KnowledgeCollectionEntity? = db.knowledgeDao().getCollection(id)
    suspend fun deleteCollection(id: String) = db.knowledgeDao().deleteCollection(id)

    suspend fun upsertDocument(doc: DocumentEntity) = db.knowledgeDao().upsertDocument(doc)
    suspend fun getDocument(id: String): DocumentEntity? = db.knowledgeDao().getDocument(id)
    suspend fun deleteDocument(id: String) = db.knowledgeDao().deleteDocument(id)

    suspend fun replaceDocumentIndex(
        documentId: String,
        chunks: List<DocumentChunkEntity>,
        embeddings: List<EmbeddingEntity>
    ) {
        db.knowledgeDao().deleteChunksForDocument(documentId)
        if (chunks.isNotEmpty()) db.knowledgeDao().insertChunks(chunks)
        if (embeddings.isNotEmpty()) db.knowledgeDao().insertEmbeddings(embeddings)
    }

    suspend fun getChunksForCollection(collectionId: String): List<DocumentChunkEntity> =
        db.knowledgeDao().getChunksForCollection(collectionId)

    suspend fun getEmbeddingsForCollection(collectionId: String): List<EmbeddingEntity> =
        db.knowledgeDao().getEmbeddingsForCollection(collectionId)

    // --- Server & API Keys ---
    val serverSettings: Flow<ServerSettingsEntity> = db.serverDao().observeServerSettings().map {
        it ?: ServerSettingsEntity()
    }
    val apiKeys: Flow<List<ApiKeyEntity>> = db.serverDao().observeApiKeys()

    suspend fun getServerSettingsOnce(): ServerSettingsEntity =
        db.serverDao().getServerSettingsOnce() ?: ServerSettingsEntity().also {
            db.serverDao().saveServerSettings(it)
        }

    suspend fun saveServerSettings(settings: ServerSettingsEntity) =
        db.serverDao().saveServerSettings(settings)

    suspend fun getActiveApiKeys(): List<ApiKeyEntity> = db.serverDao().getActiveApiKeys()
    suspend fun insertApiKey(key: ApiKeyEntity) = db.serverDao().insertApiKey(key)
    suspend fun revokeApiKey(id: String) = db.serverDao().revokeApiKey(id)
    suspend fun deleteApiKey(id: String) = db.serverDao().deleteApiKey(id)
    suspend fun markApiKeyUsed(id: String) = db.serverDao().markApiKeyUsed(id, System.currentTimeMillis())

    // --- Benchmarks & Runtime Logs ---
    val benchmarks: Flow<List<BenchmarkSessionEntity>> = db.benchmarkAndLogDao().observeBenchmarks()
    val recentLogs: Flow<List<RuntimeLogEntity>> = db.benchmarkAndLogDao().observeRecentLogs(200)

    suspend fun insertBenchmark(session: BenchmarkSessionEntity) =
        db.benchmarkAndLogDao().insertBenchmark(session)

    suspend fun deleteBenchmark(id: String) = db.benchmarkAndLogDao().deleteBenchmark(id)

    suspend fun log(level: String, category: String, message: String) {
        db.benchmarkAndLogDao().insertLog(
            RuntimeLogEntity(level = level, category = category, message = message)
        )
        db.benchmarkAndLogDao().pruneOldLogs()
    }

    suspend fun getRecentLogsOnce(limit: Int = 100): List<RuntimeLogEntity> =
        db.benchmarkAndLogDao().getRecentLogsOnce(limit)

    suspend fun clearLogs() = db.benchmarkAndLogDao().clearLogs()
}
