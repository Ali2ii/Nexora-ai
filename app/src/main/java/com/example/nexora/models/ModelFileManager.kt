package com.example.nexora.models

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.example.nexora.data.db.ModelEntity
import com.example.nexora.data.repo.NexoraRepository
import com.example.nexora.inference.GgufParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID

class ModelFileManager(
    private val context: Context,
    private val repository: NexoraRepository
) {
    val modelsDir: File
        get() = File(context.filesDir, "models").apply { mkdirs() }

    fun safeModelFile(rawFileName: String): File {
        val sanitized = rawFileName
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .ifBlank { "model_${System.currentTimeMillis()}.gguf" }
        val base = modelsDir.canonicalFile
        val target = File(base, sanitized).canonicalFile
        require(target.path.startsWith(base.path + File.separator)) {
            "Unsafe model filename rejected"
        }
        return target
    }

    suspend fun importLocalGguf(
        uri: Uri,
        availableRamBytes: Long,
        nativeLlamaLoaded: Boolean
    ): Result<ModelEntity> = withContext(Dispatchers.IO) {
        runCatching {
            val displayName = resolveDisplayName(uri) ?: "imported_${System.currentTimeMillis()}.gguf"
            val destFile = safeModelFile(displayName)

            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(destFile).use { output ->
                    val buffer = ByteArray(128 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                    }
                }
            } ?: throw IllegalStateException("Unable to read selected file URI")

            registerModelFile(
                file = destFile,
                displayTitle = null,
                sourceUrl = null,
                expectedSha256 = null,
                availableRamBytes = availableRamBytes,
                nativeLlamaLoaded = nativeLlamaLoaded
            ).getOrThrow()
        }
    }

    suspend fun registerModelFile(
        file: File,
        displayTitle: String?,
        sourceUrl: String?,
        expectedSha256: String?,
        availableRamBytes: Long,
        nativeLlamaLoaded: Boolean
    ): Result<ModelEntity> = withContext(Dispatchers.IO) {
        runCatching {
            val parsed = GgufParser.parse(file, includeTokenizerVocab = false).getOrElse { err ->
                // Keep file diagnostics honest: register as INCOMPATIBLE if user imported a non-GGUF file
                val entity = ModelEntity(
                    id = UUID.randomUUID().toString(),
                    name = displayTitle ?: file.nameWithoutExtension,
                    fileName = file.name,
                    filePath = file.canonicalPath,
                    format = file.extension.uppercase().ifBlank { "UNKNOWN" },
                    architecture = "unknown",
                    quantization = "Unknown",
                    parameterCount = "Unknown",
                    contextLength = 0,
                    fileSizeBytes = file.length(),
                    sha256 = null,
                    sha256Verified = false,
                    compatibilityStatus = "INCOMPATIBLE",
                    compatibilityDetail = "GGUF validation failed: ${err.message}",
                    supportsThinking = false,
                    sourceUrl = sourceUrl
                )
                repository.upsertModel(entity)
                repository.log("WARN", "MODELS", "Imported incompatible file ${file.name}: ${err.message}")
                return@runCatching entity
            }

            val compat = GgufParser.evaluateCompatibility(
                metadata = parsed,
                fileSizeBytes = file.length(),
                availableRamBytes = availableRamBytes,
                nativeLlamaLoaded = nativeLlamaLoaded
            )

            val entity = ModelEntity(
                id = UUID.randomUUID().toString(),
                name = displayTitle ?: parsed.modelName ?: file.nameWithoutExtension,
                fileName = file.name,
                filePath = file.canonicalPath,
                format = "GGUF v${parsed.version}",
                architecture = parsed.architecture,
                quantization = parsed.quantizationLabel,
                parameterCount = estimateParamLabel(parsed.tensors.sumOf { it.elementCount }),
                contextLength = parsed.contextLength,
                fileSizeBytes = file.length(),
                sha256 = null,
                sha256Verified = false,
                compatibilityStatus = compat.status,
                compatibilityDetail = compat.summary,
                supportsThinking = parsed.supportsThinking,
                sourceUrl = sourceUrl
            )
            repository.upsertModel(entity)
            repository.log("INFO", "MODELS", "Registered model ${entity.name} (${entity.architecture}/${entity.quantization}, ${entity.compatibilityStatus})")

            if (!expectedSha256.isNullOrBlank()) {
                verifySha256(entity.id, file, expectedSha256)
            }
            entity
        }
    }

    suspend fun verifySha256(
        modelId: String,
        file: File,
        expectedSha256: String? = null
    ): Result<Pair<String, Boolean>> = withContext(Dispatchers.IO) {
        runCatching {
            val digest = MessageDigest.getInstance("SHA-256")
            FileInputStream(file).use { fis ->
                val buf = ByteArray(128 * 1024)
                while (true) {
                    val r = fis.read(buf)
                    if (r <= 0) break
                    digest.update(buf, 0, r)
                }
            }
            val actualHex = digest.digest().joinToString("") { "%02x".format(it) }
            val verified = expectedSha256.isNullOrBlank() || actualHex.equals(expectedSha256.trim(), ignoreCase = true)
            repository.updateModelSha256(modelId, actualHex, verified)
            repository.log("INFO", "MODELS", "SHA-256 computed for model $modelId: ${actualHex.take(16)}... (verified=$verified)")
            actualHex to verified
        }
    }

    suspend fun deleteModelAndFile(model: ModelEntity) = withContext(Dispatchers.IO) {
        val file = File(model.filePath)
        val base = modelsDir.canonicalFile
        if (file.exists() && file.canonicalFile.path.startsWith(base.path + File.separator)) {
            file.delete()
        }
        repository.deleteModel(model.id)
        repository.log("INFO", "MODELS", "Deleted model ${model.name}")
    }

    fun calculateModelsStorageBytes(): Long {
        return modelsDir.listFiles()?.filter { it.isFile }?.sumOf { it.length() } ?: 0L
    }

    private fun resolveDisplayName(uri: Uri): String? {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/')
    }

    private fun estimateParamLabel(elements: Long): String = when {
        elements >= 1_000_000_000L -> String.format("%.2fB", elements / 1_000_000_000.0)
        elements >= 1_000_000L -> String.format("%.0fM", elements / 1_000_000.0)
        elements >= 1_000L -> String.format("%.1fK", elements / 1_000.0)
        else -> "$elements"
    }
}
