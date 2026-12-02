package com.example.nexora.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface ModelDao {
    @Query("SELECT * FROM models ORDER BY addedAt DESC")
    fun observeAllModels(): Flow<List<ModelEntity>>

    @Query("SELECT * FROM models ORDER BY addedAt DESC")
    suspend fun getAllModelsOnce(): List<ModelEntity>

    @Query("SELECT * FROM models WHERE id = :id LIMIT 1")
    suspend fun getModelById(id: String): ModelEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertModel(model: ModelEntity)

    @Query("UPDATE models SET lastLoadedAt = :timestamp WHERE id = :id")
    suspend fun markLoaded(id: String, timestamp: Long)

    @Query("UPDATE models SET sha256 = :sha256, sha256Verified = :verified WHERE id = :id")
    suspend fun updateSha256(id: String, sha256: String, verified: Boolean)

    @Query("DELETE FROM models WHERE id = :id")
    suspend fun deleteModelById(id: String)
}

@Dao
interface ModelDownloadDao {
    @Query("SELECT * FROM model_downloads ORDER BY updatedAt DESC")
    fun observeDownloads(): Flow<List<ModelDownloadEntity>>

    @Query("SELECT * FROM model_downloads WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): ModelDownloadEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(download: ModelDownloadEntity)

    @Query("DELETE FROM model_downloads WHERE id = :id")
    suspend fun deleteById(id: String)
}

@Dao
interface ModelRuntimeSettingsDao {
    @Query("SELECT * FROM model_runtime_settings WHERE modelId = :modelId LIMIT 1")
    fun observeSettings(modelId: String): Flow<ModelRuntimeSettingsEntity?>

    @Query("SELECT * FROM model_runtime_settings WHERE modelId = :modelId LIMIT 1")
    suspend fun getSettings(modelId: String): ModelRuntimeSettingsEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(settings: ModelRuntimeSettingsEntity)
}

@Dao
interface ConversationDao {
    @Query("SELECT * FROM conversations ORDER BY updatedAt DESC")
    fun observeConversations(): Flow<List<ConversationEntity>>

    @Query("SELECT * FROM conversations WHERE id = :id LIMIT 1")
    suspend fun getConversation(id: String): ConversationEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertConversation(conversation: ConversationEntity)

    @Query("UPDATE conversations SET title = :title, updatedAt = :updatedAt WHERE id = :id")
    suspend fun renameConversation(id: String, title: String, updatedAt: Long = System.currentTimeMillis())

    @Query("UPDATE conversations SET systemPrompt = :prompt, updatedAt = :updatedAt WHERE id = :id")
    suspend fun updateSystemPrompt(id: String, prompt: String, updatedAt: Long = System.currentTimeMillis())

    @Query("UPDATE conversations SET collectionId = :collectionId, updatedAt = :updatedAt WHERE id = :id")
    suspend fun updateCollection(id: String, collectionId: String?, updatedAt: Long = System.currentTimeMillis())

    @Query("DELETE FROM conversations WHERE id = :id")
    suspend fun deleteConversation(id: String)

    @Query("SELECT * FROM messages WHERE conversationId = :conversationId ORDER BY createdAt ASC")
    fun observeMessages(conversationId: String): Flow<List<MessageEntity>>

    @Query("SELECT * FROM messages WHERE conversationId = :conversationId ORDER BY createdAt ASC")
    suspend fun getMessagesOnce(conversationId: String): List<MessageEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMessage(message: MessageEntity)

    @Update
    suspend fun updateMessage(message: MessageEntity)

    @Query("DELETE FROM messages WHERE id = :messageId")
    suspend fun deleteMessage(messageId: String)
}

@Dao
interface KnowledgeDao {
    @Query("SELECT * FROM knowledge_collections ORDER BY createdAt DESC")
    fun observeCollections(): Flow<List<KnowledgeCollectionEntity>>

    @Query("SELECT * FROM knowledge_collections ORDER BY createdAt DESC")
    suspend fun getCollectionsOnce(): List<KnowledgeCollectionEntity>

    @Query("SELECT * FROM knowledge_collections WHERE id = :id LIMIT 1")
    suspend fun getCollection(id: String): KnowledgeCollectionEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCollection(collection: KnowledgeCollectionEntity)

    @Query("DELETE FROM knowledge_collections WHERE id = :id")
    suspend fun deleteCollection(id: String)

    @Query("SELECT * FROM documents ORDER BY importedAt DESC")
    fun observeAllDocuments(): Flow<List<DocumentEntity>>

    @Query("SELECT * FROM documents WHERE collectionId = :collectionId ORDER BY importedAt DESC")
    fun observeDocumentsByCollection(collectionId: String): Flow<List<DocumentEntity>>

    @Query("SELECT * FROM documents WHERE id = :id LIMIT 1")
    suspend fun getDocument(id: String): DocumentEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertDocument(document: DocumentEntity)

    @Query("DELETE FROM documents WHERE id = :id")
    suspend fun deleteDocument(id: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertChunks(chunks: List<DocumentChunkEntity>)

    @Query("DELETE FROM document_chunks WHERE documentId = :documentId")
    suspend fun deleteChunksForDocument(documentId: String)

    @Query("SELECT * FROM document_chunks WHERE collectionId = :collectionId")
    suspend fun getChunksForCollection(collectionId: String): List<DocumentChunkEntity>

    @Query("SELECT * FROM document_chunks WHERE documentId = :documentId ORDER BY chunkIndex ASC")
    suspend fun getChunksForDocument(documentId: String): List<DocumentChunkEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertEmbeddings(embeddings: List<EmbeddingEntity>)

    @Query("SELECT * FROM embeddings WHERE collectionId = :collectionId")
    suspend fun getEmbeddingsForCollection(collectionId: String): List<EmbeddingEntity>
}

@Dao
interface ServerDao {
    @Query("SELECT * FROM server_settings WHERE id = 1 LIMIT 1")
    fun observeServerSettings(): Flow<ServerSettingsEntity?>

    @Query("SELECT * FROM server_settings WHERE id = 1 LIMIT 1")
    suspend fun getServerSettingsOnce(): ServerSettingsEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun saveServerSettings(settings: ServerSettingsEntity)

    @Query("SELECT * FROM api_keys ORDER BY createdAt DESC")
    fun observeApiKeys(): Flow<List<ApiKeyEntity>>

    @Query("SELECT * FROM api_keys WHERE isActive = 1")
    suspend fun getActiveApiKeys(): List<ApiKeyEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertApiKey(apiKey: ApiKeyEntity)

    @Query("UPDATE api_keys SET isActive = 0 WHERE id = :id")
    suspend fun revokeApiKey(id: String)

    @Query("DELETE FROM api_keys WHERE id = :id")
    suspend fun deleteApiKey(id: String)

    @Query("UPDATE api_keys SET lastUsedAt = :timestamp WHERE id = :id")
    suspend fun markApiKeyUsed(id: String, timestamp: Long)
}

@Dao
interface BenchmarkAndLogDao {
    @Query("SELECT * FROM benchmark_sessions ORDER BY createdAt DESC")
    fun observeBenchmarks(): Flow<List<BenchmarkSessionEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertBenchmark(session: BenchmarkSessionEntity)

    @Query("DELETE FROM benchmark_sessions WHERE id = :id")
    suspend fun deleteBenchmark(id: String)

    @Query("SELECT * FROM runtime_logs ORDER BY timestamp DESC LIMIT :limit")
    fun observeRecentLogs(limit: Int = 200): Flow<List<RuntimeLogEntity>>

    @Query("SELECT * FROM runtime_logs ORDER BY timestamp DESC LIMIT :limit")
    suspend fun getRecentLogsOnce(limit: Int = 100): List<RuntimeLogEntity>

    @Insert
    suspend fun insertLog(log: RuntimeLogEntity)

    @Query("DELETE FROM runtime_logs")
    suspend fun clearLogs()

    @Query("DELETE FROM runtime_logs WHERE id NOT IN (SELECT id FROM runtime_logs ORDER BY timestamp DESC LIMIT 500)")
    suspend fun pruneOldLogs()
}
