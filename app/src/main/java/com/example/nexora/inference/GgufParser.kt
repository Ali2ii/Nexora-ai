package com.example.nexora.inference

import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

enum class GgmlTensorType(val code: Int, val label: String) {
    F32(0, "F32"),
    F16(1, "F16"),
    Q4_0(2, "Q4_0"),
    Q4_1(3, "Q4_1"),
    Q5_0(6, "Q5_0"),
    Q5_1(7, "Q5_1"),
    Q8_0(8, "Q8_0"),
    Q8_1(9, "Q8_1"),
    Q2_K(10, "Q2_K"),
    Q3_K(11, "Q3_K"),
    Q4_K(12, "Q4_K"),
    Q5_K(13, "Q5_K"),
    Q6_K(14, "Q6_K"),
    Q8_K(15, "Q8_K"),
    IQ2_XXS(16, "IQ2_XXS"),
    IQ2_XS(17, "IQ2_XS"),
    IQ3_XXS(18, "IQ3_XXS"),
    IQ1_S(19, "IQ1_S"),
    IQ4_NL(20, "IQ4_NL"),
    IQ3_S(21, "IQ3_S"),
    IQ2_S(22, "IQ2_S"),
    IQ4_XS(23, "IQ4_XS"),
    BF16(30, "BF16"),
    UNKNOWN(-1, "UNKNOWN");

    companion object {
        fun fromCode(code: Int): GgmlTensorType = entries.firstOrNull { it.code == code } ?: UNKNOWN
    }
}

data class GgufTensorInfo(
    val name: String,
    val dimensions: LongArray,
    val type: GgmlTensorType,
    val offset: Long
) {
    val elementCount: Long
        get() = dimensions.fold(1L) { acc, d -> acc * d }
}

data class GgufMetadata(
    val version: Int,
    val tensorCount: Long,
    val kvCount: Long,
    val architecture: String,
    val modelName: String?,
    val quantizationLabel: String,
    val contextLength: Int,
    val embeddingLength: Int,
    val blockCount: Int,
    val feedForwardLength: Int,
    val headCount: Int,
    val headCountKv: Int,
    val rmsNormEps: Float,
    val ropeFreqBase: Float,
    val bosTokenId: Int,
    val eosTokenId: Int,
    val vocabSize: Int,
    val supportsThinking: Boolean,
    val alignment: Long,
    val tensorDataOffset: Long,
    val tensors: List<GgufTensorInfo>,
    val tokens: List<String> = emptyList(),
    val scores: FloatArray = FloatArray(0)
)

data class ModelCompatibilityReport(
    val status: String, // "COMPATIBLE_CPU", "REQUIRES_NATIVE_LLAMACPP", "INCOMPATIBLE"
    val summary: String,
    val canRunOnKotlinCpu: Boolean,
    val estimatedRamBytes: Long
)

object GgufParser {
    private const val GGUF_MAGIC = 0x46554747 // "GGUF" little-endian
    private const val MAX_STRING_BYTES = 16 * 1024 * 1024 // 16 MB safety guard
    private const val MAX_ARRAY_ELEMENTS = 500_000L

    private val SUPPORTED_KOTLIN_TENSOR_TYPES = setOf(
        GgmlTensorType.F32,
        GgmlTensorType.F16,
        GgmlTensorType.Q4_0,
        GgmlTensorType.Q8_0
    )

    fun parse(file: File, includeTokenizerVocab: Boolean = false): Result<GgufMetadata> {
        if (!file.exists() || !file.isFile) {
            return Result.failure(IllegalArgumentException("Model file does not exist: ${file.name}"))
        }
        if (file.length() < 24L) {
            return Result.failure(IllegalArgumentException("File too small to be a valid GGUF model"))
        }

        return runCatching {
            CountingLeReader(BufferedInputStream(FileInputStream(file), 65536)).use { reader ->
                val magic = reader.readIntLe()
                if (magic != GGUF_MAGIC) {
                    throw IllegalArgumentException("Invalid GGUF magic header (expected GGUF)")
                }
                val version = reader.readIntLe()
                if (version !in 2..3) {
                    throw IllegalArgumentException("Unsupported GGUF format version: $version (supported: v2, v3)")
                }
                val tensorCount = reader.readLongLe()
                val kvCount = reader.readLongLe()
                if (tensorCount < 0 || tensorCount > 100_000 || kvCount < 0 || kvCount > 100_000) {
                    throw IllegalArgumentException("GGUF header counts out of safe range (tensors=$tensorCount, kv=$kvCount)")
                }

                val scalarKv = mutableMapOf<String, Any>()
                var vocabTokens: List<String> = emptyList()
                var vocabScores = FloatArray(0)
                var vocabCountDetected = 0
                var hasThinkingToken = false

                for (i in 0 until kvCount) {
                    val key = reader.readString()
                    val valueType = reader.readIntLe()
                    when (key) {
                        "tokenizer.ggml.tokens" -> {
                            val elemType = reader.readIntLe()
                            val count = reader.readLongLe()
                            if (count < 0 || count > MAX_ARRAY_ELEMENTS) {
                                throw IllegalArgumentException("Tokenizer vocab array too large: $count")
                            }
                            vocabCountDetected = count.toInt()
                            if (includeTokenizerVocab && elemType == 8) {
                                val list = ArrayList<String>(count.toInt())
                                for (idx in 0 until count) {
                                    val tok = reader.readString()
                                    if (tok == "<think>" || tok == "</think>") hasThinkingToken = true
                                    list.add(tok)
                                }
                                vocabTokens = list
                            } else if (elemType == 8) {
                                for (idx in 0 until count) {
                                    val tok = reader.readString()
                                    if (tok == "<think>" || tok == "</think>") hasThinkingToken = true
                                }
                            } else {
                                skipArrayElements(reader, elemType, count)
                            }
                        }
                        "tokenizer.ggml.scores" -> {
                            val elemType = reader.readIntLe()
                            val count = reader.readLongLe()
                            if (count < 0 || count > MAX_ARRAY_ELEMENTS) {
                                throw IllegalArgumentException("Tokenizer score array too large: $count")
                            }
                            if (includeTokenizerVocab && elemType == 6) {
                                val arr = FloatArray(count.toInt())
                                for (idx in 0 until count.toInt()) {
                                    arr[idx] = reader.readFloatLe()
                                }
                                vocabScores = arr
                            } else {
                                skipArrayElements(reader, elemType, count)
                            }
                        }
                        else -> {
                            val value = readOrSkipKvValue(reader, valueType)
                            if (value != null) scalarKv[key] = value
                        }
                    }
                }

                val tensors = ArrayList<GgufTensorInfo>(tensorCount.toInt())
                for (i in 0 until tensorCount) {
                    val name = reader.readString()
                    val nDims = reader.readIntLe()
                    if (nDims < 1 || nDims > 8) {
                        throw IllegalArgumentException("Invalid tensor rank $nDims for $name")
                    }
                    val dims = LongArray(nDims) { reader.readLongLe() }
                    val typeCode = reader.readIntLe()
                    val offset = reader.readLongLe()
                    tensors.add(GgufTensorInfo(name, dims, GgmlTensorType.fromCode(typeCode), offset))
                }

                val alignment = (scalarKv["general.alignment"] as? Number)?.toLong()?.coerceAtLeast(1L) ?: 32L
                val pos = reader.bytesRead
                val alignedOffset = ((pos + alignment - 1L) / alignment) * alignment

                val arch = (scalarKv["general.architecture"] as? String)?.lowercase() ?: "unknown"
                val modelName = scalarKv["general.name"] as? String
                val fileTypeCode = (scalarKv["general.file_type"] as? Number)?.toInt()
                val quantization = mapFileTypeToLabel(fileTypeCode)
                    ?: tensors.firstOrNull { it.name.contains("weight") && it.type != GgmlTensorType.F32 }?.type?.label
                    ?: tensors.firstOrNull()?.type?.label
                    ?: "UNKNOWN"

                val contextLength = (scalarKv["$arch.context_length"] as? Number)?.toInt() ?: 2048
                val embeddingLength = (scalarKv["$arch.embedding_length"] as? Number)?.toInt() ?: 0
                val blockCount = (scalarKv["$arch.block_count"] as? Number)?.toInt() ?: 0
                val ffLength = (scalarKv["$arch.feed_forward_length"] as? Number)?.toInt() ?: 0
                val headCount = (scalarKv["$arch.attention.head_count"] as? Number)?.toInt() ?: 0
                val headCountKv = (scalarKv["$arch.attention.head_count_kv"] as? Number)?.toInt() ?: headCount
                val rmsEps = (scalarKv["$arch.attention.layer_norm_rms_epsilon"] as? Number)?.toFloat() ?: 1e-5f
                val ropeFreqBase = (scalarKv["$arch.rope.freq_base"] as? Number)?.toFloat() ?: 10000f
                val bosId = (scalarKv["tokenizer.ggml.bos_token_id"] as? Number)?.toInt() ?: 1
                val eosId = (scalarKv["tokenizer.ggml.eos_token_id"] as? Number)?.toInt() ?: 2
                val chatTemplate = scalarKv["tokenizer.chat_template"] as? String
                val templateHasThink = chatTemplate?.contains("<think>") == true

                GgufMetadata(
                    version = version,
                    tensorCount = tensorCount,
                    kvCount = kvCount,
                    architecture = arch,
                    modelName = modelName,
                    quantizationLabel = quantization,
                    contextLength = contextLength,
                    embeddingLength = embeddingLength,
                    blockCount = blockCount,
                    feedForwardLength = ffLength,
                    headCount = headCount,
                    headCountKv = headCountKv,
                    rmsNormEps = rmsEps,
                    ropeFreqBase = ropeFreqBase,
                    bosTokenId = bosId,
                    eosTokenId = eosId,
                    vocabSize = vocabCountDetected,
                    supportsThinking = hasThinkingToken || templateHasThink,
                    alignment = alignment,
                    tensorDataOffset = alignedOffset,
                    tensors = tensors,
                    tokens = vocabTokens,
                    scores = vocabScores
                )
            }
        }
    }

    fun evaluateCompatibility(
        metadata: GgufMetadata,
        fileSizeBytes: Long,
        availableRamBytes: Long,
        nativeLlamaLoaded: Boolean
    ): ModelCompatibilityReport {
        val estimatedRam = (fileSizeBytes * 1.25).toLong() + 128L * 1024L * 1024L
        if (availableRamBytes > 0L && fileSizeBytes > (availableRamBytes * 0.90).toLong()) {
            return ModelCompatibilityReport(
                status = "INCOMPATIBLE",
                summary = "File (${formatSize(fileSizeBytes)}) exceeds 90% of available RAM (${formatSize(availableRamBytes)}). High OOM risk.",
                canRunOnKotlinCpu = false,
                estimatedRamBytes = estimatedRam
            )
        }

        val tensorTypes = metadata.tensors.map { it.type }.toSet()
        val unsupportedTypes = tensorTypes - SUPPORTED_KOTLIN_TENSOR_TYPES
        val isLlamaArch = metadata.architecture == "llama"
        val hasCoreTensors = metadata.tensors.any { it.name == "token_embd.weight" } &&
            metadata.tensors.any { it.name == "output_norm.weight" } &&
            metadata.blockCount > 0 && metadata.embeddingLength > 0

        if (isLlamaArch && unsupportedTypes.isEmpty() && hasCoreTensors && metadata.vocabSize > 0) {
            return ModelCompatibilityReport(
                status = "COMPATIBLE_CPU",
                summary = "Verified GGUF v${metadata.version} (${metadata.architecture}, ${metadata.quantizationLabel}) — ready for built-in Kotlin CPU Transformer engine.",
                canRunOnKotlinCpu = true,
                estimatedRamBytes = estimatedRam
            )
        }

        if (nativeLlamaLoaded) {
            return ModelCompatibilityReport(
                status = "COMPATIBLE_CPU",
                summary = "GGUF v${metadata.version} (${metadata.architecture}, ${metadata.quantizationLabel}) supported via native llama.cpp backend.",
                canRunOnKotlinCpu = false,
                estimatedRamBytes = estimatedRam
            )
        }

        val reasonParts = mutableListOf<String>()
        if (!isLlamaArch) reasonParts += "architecture '${metadata.architecture}' (built-in CPU engine supports 'llama')"
        if (unsupportedTypes.isNotEmpty()) {
            reasonParts += "quantization ${unsupportedTypes.joinToString { it.label }} (built-in CPU supports F32/F16/Q8_0/Q4_0)"
        }
        if (!hasCoreTensors) reasonParts += "missing standard Llama transformer weight tensors"

        return ModelCompatibilityReport(
            status = "REQUIRES_NATIVE_LLAMACPP",
            summary = "Valid GGUF v${metadata.version}, but requires native llama.cpp NDK build due to: ${reasonParts.joinToString("; ")}.",
            canRunOnKotlinCpu = false,
            estimatedRamBytes = estimatedRam
        )
    }

    private fun mapFileTypeToLabel(code: Int?): String? = when (code) {
        0 -> "F32"
        1 -> "F16"
        2 -> "Q4_0"
        3 -> "Q4_1"
        7 -> "Q8_0"
        8 -> "Q5_0"
        9 -> "Q5_1"
        10 -> "Q2_K"
        11 -> "Q3_K_S"
        12 -> "Q3_K_M"
        13 -> "Q3_K_L"
        14 -> "Q4_K_S"
        15 -> "Q4_K_M"
        16 -> "Q5_K_S"
        17 -> "Q5_K_M"
        18 -> "Q6_K"
        19 -> "IQ2_XXS"
        20 -> "IQ2_XS"
        21 -> "Q2_K_S"
        22 -> "IQ3_XS"
        23 -> "IQ3_XXS"
        24 -> "IQ1_S"
        25 -> "IQ4_NL"
        26 -> "IQ3_S"
        27 -> "IQ3_M"
        28 -> "IQ2_S"
        29 -> "IQ2_M"
        30 -> "IQ4_XS"
        else -> null
    }

    private fun readOrSkipKvValue(reader: CountingLeReader, valueType: Int): Any? = when (valueType) {
        0 -> reader.readUnsignedByte() // UINT8
        1 -> reader.readByte().toInt() // INT8
        2 -> reader.readUnsignedShortLe() // UINT16
        3 -> reader.readShortLe().toInt() // INT16
        4 -> reader.readIntLe().toLong() and 0xFFFFFFFFL // UINT32
        5 -> reader.readIntLe() // INT32
        6 -> reader.readFloatLe() // FLOAT32
        7 -> reader.readByte().toInt() != 0 // BOOL
        8 -> reader.readString() // STRING
        9 -> {
            val elemType = reader.readIntLe()
            val count = reader.readLongLe()
            if (count < 0 || count > MAX_ARRAY_ELEMENTS) {
                throw IllegalArgumentException("GGUF array exceeds safe bound: $count")
            }
            skipArrayElements(reader, elemType, count)
            null
        }
        10 -> reader.readLongLe() // UINT64
        11 -> reader.readLongLe() // INT64
        12 -> reader.readDoubleLe() // FLOAT64
        else -> throw IllegalArgumentException("Unknown GGUF metadata value type: $valueType")
    }

    private fun skipArrayElements(reader: CountingLeReader, elemType: Int, count: Long) {
        val fixedSize = when (elemType) {
            0, 1, 7 -> 1L
            2, 3 -> 2L
            4, 5, 6 -> 4L
            10, 11, 12 -> 8L
            else -> -1L
        }
        if (fixedSize > 0) {
            reader.skipExact(fixedSize * count)
        } else {
            for (i in 0 until count) {
                readOrSkipKvValue(reader, elemType)
            }
        }
    }

    private fun formatSize(bytes: Long): String {
        val gb = bytes / (1024.0 * 1024.0 * 1024.0)
        if (gb >= 1.0) return String.format("%.2f GB", gb)
        val mb = bytes / (1024.0 * 1024.0)
        return String.format("%.1f MB", mb)
    }

    private class CountingLeReader(stream: BufferedInputStream) : AutoCloseable {
        private val input = DataInputStream(stream)
        private val buf8 = ByteArray(8)
        var bytesRead: Long = 0L
            private set

        private fun readBytes(n: Int) {
            input.readFully(buf8, 0, n)
            bytesRead += n
        }

        fun readByte(): Byte {
            readBytes(1)
            return buf8[0]
        }

        fun readUnsignedByte(): Int = readByte().toInt() and 0xFF

        fun readShortLe(): Short {
            readBytes(2)
            return ByteBuffer.wrap(buf8, 0, 2).order(ByteOrder.LITTLE_ENDIAN).short
        }

        fun readUnsignedShortLe(): Int = readShortLe().toInt() and 0xFFFF

        fun readIntLe(): Int {
            readBytes(4)
            return ByteBuffer.wrap(buf8, 0, 4).order(ByteOrder.LITTLE_ENDIAN).int
        }

        fun readLongLe(): Long {
            readBytes(8)
            return ByteBuffer.wrap(buf8, 0, 8).order(ByteOrder.LITTLE_ENDIAN).long
        }

        fun readFloatLe(): Float = java.lang.Float.intBitsToFloat(readIntLe())

        fun readDoubleLe(): Double = java.lang.Double.longBitsToDouble(readLongLe())

        fun readString(): String {
            val len = readLongLe()
            if (len < 0 || len > MAX_STRING_BYTES) {
                throw IllegalArgumentException("Invalid GGUF string length: $len")
            }
            val bytes = ByteArray(len.toInt())
            input.readFully(bytes)
            bytesRead += len
            return String(bytes, Charsets.UTF_8)
        }

        fun skipExact(count: Long) {
            var remaining = count
            while (remaining > 0) {
                val skipped = input.skip(remaining)
                if (skipped <= 0) {
                    if (input.read() == -1) throw EOFException("Unexpected EOF while skipping GGUF array")
                    remaining -= 1
                    bytesRead += 1
                } else {
                    remaining -= skipped
                    bytesRead += skipped
                }
            }
        }

        override fun close() = input.close()
    }
}
