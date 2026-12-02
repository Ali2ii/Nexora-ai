package com.example.nexora.models

import com.example.nexora.data.db.ModelDownloadEntity
import com.example.nexora.data.repo.NexoraRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

class ModelDownloadManager(
    private val repository: NexoraRepository,
    private val fileManager: ModelFileManager,
    private val scope: CoroutineScope
) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val activeJobs = ConcurrentHashMap<String, Job>()

    fun startOrResumeDownload(
        entry: CatalogModelEntry,
        availableRamBytes: Long,
        nativeLlamaLoaded: Boolean
    ) {
        if (activeJobs[entry.id]?.isActive == true) return

        val targetFile = fileManager.safeModelFile(entry.fileName)
        val partFile = File(targetFile.parentFile, "${targetFile.name}.part")

        val job = scope.launch(Dispatchers.IO) {
            try {
                val existingBytes = if (partFile.exists()) partFile.length() else 0L
                val initial = ModelDownloadEntity(
                    id = entry.id,
                    catalogId = entry.id,
                    modelName = entry.name,
                    downloadUrl = entry.downloadUrl,
                    targetFilePath = targetFile.canonicalPath,
                    expectedSha256 = entry.expectedSha256,
                    downloadedBytes = existingBytes,
                    totalBytes = entry.approxSizeBytes,
                    status = "DOWNLOADING"
                )
                repository.upsertDownload(initial)
                repository.log("INFO", "MODELS", "Downloading ${entry.name} (resume offset=$existingBytes bytes)")

                val reqBuilder = Request.Builder().url(entry.downloadUrl)
                if (existingBytes > 0L) {
                    reqBuilder.addHeader("Range", "bytes=$existingBytes-")
                }

                client.newCall(reqBuilder.build()).execute().use { response ->
                    if (!response.isSuccessful && response.code != 206) {
                        throw IllegalStateException("HTTP ${response.code}: ${response.message}")
                    }

                    val body = response.body ?: throw IllegalStateException("Empty HTTP response body")
                    val append = response.code == 206 && existingBytes > 0L
                    val contentLen = body.contentLength()
                    val totalBytes = when {
                        contentLen > 0L && append -> existingBytes + contentLen
                        contentLen > 0L -> contentLen
                        else -> entry.approxSizeBytes
                    }

                    var downloaded = if (append) existingBytes else 0L
                    var lastReportMs = 0L

                    FileOutputStream(partFile, append).use { fos ->
                        body.byteStream().use { input ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                val read = input.read(buf)
                                if (read <= 0) break
                                fos.write(buf, 0, read)
                                downloaded += read
                                val now = System.currentTimeMillis()
                                if (now - lastReportMs >= 400L) {
                                    lastReportMs = now
                                    repository.upsertDownload(
                                        initial.copy(
                                            downloadedBytes = downloaded,
                                            totalBytes = totalBytes,
                                            status = "DOWNLOADING",
                                            updatedAt = now
                                        )
                                    )
                                }
                            }
                        }
                    }

                    repository.upsertDownload(
                        initial.copy(
                            downloadedBytes = downloaded,
                            totalBytes = downloaded,
                            status = "VERIFYING",
                            updatedAt = System.currentTimeMillis()
                        )
                    )

                    if (targetFile.exists()) targetFile.delete()
                    if (!partFile.renameTo(targetFile)) {
                        partFile.copyTo(targetFile, overwrite = true)
                        partFile.delete()
                    }

                    fileManager.registerModelFile(
                        file = targetFile,
                        displayTitle = entry.name,
                        sourceUrl = entry.downloadUrl,
                        expectedSha256 = entry.expectedSha256,
                        availableRamBytes = availableRamBytes,
                        nativeLlamaLoaded = nativeLlamaLoaded
                    ).getOrThrow()

                    repository.upsertDownload(
                        initial.copy(
                            downloadedBytes = targetFile.length(),
                            totalBytes = targetFile.length(),
                            status = "COMPLETED",
                            updatedAt = System.currentTimeMillis()
                        )
                    )
                }
            } catch (ce: CancellationException) {
                // Status updated by pauseDownload or cancelDownload
                throw ce
            } catch (t: Throwable) {
                val currentBytes = if (partFile.exists()) partFile.length() else 0L
                repository.upsertDownload(
                    ModelDownloadEntity(
                        id = entry.id,
                        catalogId = entry.id,
                        modelName = entry.name,
                        downloadUrl = entry.downloadUrl,
                        targetFilePath = targetFile.canonicalPath,
                        expectedSha256 = entry.expectedSha256,
                        downloadedBytes = currentBytes,
                        totalBytes = entry.approxSizeBytes,
                        status = "FAILED",
                        errorMessage = t.message ?: "Download failed",
                        updatedAt = System.currentTimeMillis()
                    )
                )
                repository.log("ERROR", "MODELS", "Download failed for ${entry.name}: ${t.message}")
            } finally {
                activeJobs.remove(entry.id)
            }
        }
        activeJobs[entry.id] = job
    }

    fun pauseDownload(downloadId: String) {
        activeJobs.remove(downloadId)?.cancel()
        scope.launch(Dispatchers.IO) {
            val existing = repository.getDownload(downloadId) ?: return@launch
            repository.upsertDownload(existing.copy(status = "PAUSED", updatedAt = System.currentTimeMillis()))
            repository.log("INFO", "MODELS", "Paused download ${existing.modelName}")
        }
    }

    fun cancelDownload(downloadId: String) {
        activeJobs.remove(downloadId)?.cancel()
        scope.launch(Dispatchers.IO) {
            val existing = repository.getDownload(downloadId)
            if (existing != null) {
                File("${existing.targetFilePath}.part").delete()
                repository.deleteDownload(downloadId)
                repository.log("INFO", "MODELS", "Cancelled download ${existing.modelName}")
            }
        }
    }
}
