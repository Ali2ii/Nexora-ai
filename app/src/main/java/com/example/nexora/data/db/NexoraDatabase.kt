package com.example.nexora.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        ModelEntity::class,
        ModelDownloadEntity::class,
        ModelRuntimeSettingsEntity::class,
        ConversationEntity::class,
        MessageEntity::class,
        KnowledgeCollectionEntity::class,
        DocumentEntity::class,
        DocumentChunkEntity::class,
        EmbeddingEntity::class,
        ApiKeyEntity::class,
        ServerSettingsEntity::class,
        BenchmarkSessionEntity::class,
        RuntimeLogEntity::class
    ],
    version = 1,
    exportSchema = false
)
abstract class NexoraDatabase : RoomDatabase() {
    abstract fun modelDao(): ModelDao
    abstract fun modelDownloadDao(): ModelDownloadDao
    abstract fun modelRuntimeSettingsDao(): ModelRuntimeSettingsDao
    abstract fun conversationDao(): ConversationDao
    abstract fun knowledgeDao(): KnowledgeDao
    abstract fun serverDao(): ServerDao
    abstract fun benchmarkAndLogDao(): BenchmarkAndLogDao

    companion object {
        const val DB_NAME = "nexora_workstation.db"

        /**
         * Explicit migrations registry. Add future schema migrations here rather than
         * falling back to destructive migration so local conversations, API keys, and
         * indexed knowledge collections persist across updates.
         */
        val ALL_MIGRATIONS: Array<Migration> = emptyArray()

        fun build(context: Context): NexoraDatabase {
            return Room.databaseBuilder(
                context.applicationContext,
                NexoraDatabase::class.java,
                DB_NAME
            )
                .addMigrations(*ALL_MIGRATIONS)
                .addCallback(object : Callback() {
                    override fun onOpen(db: SupportSQLiteDatabase) {
                        super.onOpen(db)
                        db.execSQL("PRAGMA foreign_keys=ON;")
                    }
                })
                .build()
        }
    }
}
