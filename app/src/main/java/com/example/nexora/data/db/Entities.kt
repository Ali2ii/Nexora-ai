package com.example.nexora.data.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "models",
    indices = [Index(value = ["filePath"], unique = true)]
)
data class ModelEntity(
    @PrimaryKey val id: String,
    val name: String,
    val fileName: String,
    val filePath: String,
    val format: String, // e.g., "GGUF"
    val architecture: String, // e.g., "llama", "qwen2", "gemma", "unknown"
    val quantization: String, // e.g., "Q4_0", "Q8_0", "Q4_K_M", "F16", "F32"
    val parameterCount: String, // e.g., "1.1B", "3B", "Unknown"
    val contextLength: Int,
    val fileSizeBytes: Long,
    val sha256: String?,
    val sha256Verified: Boolean = false,
    val compatibilityStatus: String, // "COMPATIBLE_CPU", "REQUIRES_NATIVE_LLAMACPP", "INCOMPATIBLE"
    val compatibilityDetail: String,
    val supportsThinking: Boolean = false,
    val sourceUrl: String? = null,
    val addedAt: Long = System.currentTimeMillis(),
    val lastLoadedAt: Long? = null
)

@Entity(
    tableName = "model_downloads",
    indices = [Index(value = ["catalogId"])]
)
data class ModelDownloadEntity(
    @PrimaryKey val id: String,
    val catalogId: String,
    val modelName: String,
    val downloadUrl: String,
    val targetFilePath: String,
    val expectedSha256: String?,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val status: String, // "QUEUED", "DOWNLOADING", "PAUSED", "VERIFYING", "COMPLETED", "FAILED", "CANCELLED"
    val errorMessage: String? = null,
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "model_runtime_settings",
    foreignKeys = [
        ForeignKey(
            entity = ModelEntity::class,
            parentColumns = ["id"],
            childColumns = ["modelId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index(value = ["modelId"], unique = true)]
)
data class ModelRuntimeSettingsEntity(
    @PrimaryKey val modelId: String,
    val preferredBackend: String = "CPU_KOTLIN", // "CPU_KOTLIN", "LLAMACPP_CPU", "LLAMACPP_VULKAN", "MLC_OPENCL"
    val contextSize: Int = 2048,
    val maxTokens: Int = 512,
    val temperature: Float = 0.7f,
    val topP: Float = 0.9f,
    val cpuThreads: Int = 4,
    val gpuLayers: Int = 0,
    val systemPrompt: String = "You are Nexora AI, a concise, accurate local assistant running directly on this Android device.",
    val thinkingEnabled: Boolean = false,
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "conversations")
data class ConversationEntity(
    @PrimaryKey val id: String,
    val title: String,
    val modelId: String?,
    val collectionId: String? = null,
    val systemPrompt: String = "You are Nexora AI, a concise, accurate local assistant running directly on this Android device.",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "messages",
    foreignKeys = [
        ForeignKey(
            entity = ConversationEntity::class,
            parentColumns = ["id"],
            childColumns = ["conversationId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index(value = ["conversationId"])]
)
data class MessageEntity(
    @PrimaryKey val id: String,
    val conversationId: String,
    val role: String, // "user", "assistant", "system"
    val content: String,
    val thinkingContent: String? = null,
    val citationsJson: String? = null, // JSON array of verified source citations
    val modelName: String? = null,
    val backendUsed: String? = null,
    val tokensGenerated: Int? = null,
    val tokensPerSecond: Float? = null,
    val durationMs: Long? = null,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "knowledge_collections")
data class KnowledgeCollectionEntity(
    @PrimaryKey val id: String,
    val name: String,
    val description: String,
    val chunkSizeChars: Int = 600,
    val chunkOverlapChars: Int = 100,
    val embeddingModel: String = "local-hashed-tfidf-384d",
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "documents",
    foreignKeys = [
        ForeignKey(
            entity = KnowledgeCollectionEntity::class,
            parentColumns = ["id"],
            childColumns = ["collectionId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index(value = ["collectionId"])]
)
data class DocumentEntity(
    @PrimaryKey val id: String,
    val collectionId: String,
    val title: String,
    val fileName: String,
    val mimeType: String,
    val filePath: String,
    val fileSizeBytes: Long,
    val pageCount: Int,
    val chunkCount: Int,
    val indexStatus: String, // "PENDING", "INDEXING", "INDEXED", "FAILED"
    val errorMessage: String? = null,
    val previewText: String = "",
    val importedAt: Long = System.currentTimeMillis(),
    val indexedAt: Long? = null
)

@Entity(
    tableName = "document_chunks",
    foreignKeys = [
        ForeignKey(
            entity = DocumentEntity::class,
            parentColumns = ["id"],
            childColumns = ["documentId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index(value = ["documentId"]), Index(value = ["collectionId"])]
)
data class DocumentChunkEntity(
    @PrimaryKey val id: String,
    val documentId: String,
    val collectionId: String,
    val documentTitle: String,
    val pageNumber: Int,
    val chunkIndex: Int,
    val content: String,
    val charCount: Int
)

@Entity(
    tableName = "embeddings",
    foreignKeys = [
        ForeignKey(
            entity = DocumentChunkEntity::class,
            parentColumns = ["id"],
            childColumns = ["chunkId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index(value = ["chunkId"], unique = true), Index(value = ["collectionId"])]
)
data class EmbeddingEntity(
    @PrimaryKey val id: String,
    val chunkId: String,
    val collectionId: String,
    val modelId: String,
    val dimension: Int,
    val vectorBytes: ByteArray,
    val norm: Float
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is EmbeddingEntity) return false
        return id == other.id && chunkId == other.chunkId && dimension == other.dimension
    }

    override fun hashCode(): Int = id.hashCode()
}

@Entity(
    tableName = "api_keys",
    indices = [Index(value = ["keyHashSha256"], unique = true)]
)
data class ApiKeyEntity(
    @PrimaryKey val id: String,
    val label: String,
    val keyPrefix: String, // e.g., "nxr_8a1f..."
    val keyHashSha256: String,
    val encryptedSecretB64: String,
    val isActive: Boolean = true,
    val createdAt: Long = System.currentTimeMillis(),
    val lastUsedAt: Long? = null
)

@Entity(tableName = "server_settings")
data class ServerSettingsEntity(
    @PrimaryKey val id: Int = 1,
    val port: Int = 11435,
    val allowLanAccess: Boolean = false, // localhost-only by default
    val requireAuth: Boolean = true,
    val logPromptContent: Boolean = false, // privacy-first default
    val rateLimitRequestsPerMinute: Int = 60,
    val autoStartWithApp: Boolean = false // disabled by default
)

@Entity(tableName = "benchmark_sessions")
data class BenchmarkSessionEntity(
    @PrimaryKey val id: String,
    val modelName: String,
    val quantization: String,
    val contextSize: Int,
    val backend: String,
    val promptTokens: Int,
    val generatedTokens: Int,
    val modelLoadTimeMs: Long?,
    val promptEvalTokPerSec: Float?,
    val timeToFirstTokenMs: Long?,
    val generationTokPerSec: Float,
    val durationMs: Long,
    val deviceTempC: Float?,
    val thermalStatus: String,
    val status: String, // "COMPLETED", "FAILED", "CANCELLED"
    val notes: String = "",
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "runtime_logs",
    indices = [Index(value = ["timestamp"]), Index(value = ["category"])]
)
data class RuntimeLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val timestamp: Long = System.currentTimeMillis(),
    val level: String, // "INFO", "WARN", "ERROR"
    val category: String, // "SERVER", "INFERENCE", "MODELS", "RAG", "HARDWARE"
    val message: String
)
