package com.example.nexora.inference

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Pure-Kotlin Llama-architecture CPU Transformer inference engine reading real GGUF v2/v3 files.
 *
 * Supports F32, F16, Q8_0, and Q4_0 tensor weights on ARM64 / JVM CPU without requiring external
 * cloud APIs. Uses genuine RMSNorm, RoPE, Grouped-Query Attention with KV cache, SwiGLU FFN,
 * and temperature + top-p sampling.
 */
class KotlinGgufCpuEngine : InferenceEngine {
    override val engineId: String = "CPU_KOTLIN"
    override val displayName: String = "Nexora CPU Engine (Kotlin GGUF)"

    private val loadMutex = Mutex()
    private val cancelFlag = AtomicBoolean(false)

    @Volatile
    private var loadedModel: LoadedLlamaModel? = null

    @Volatile
    private var lastMetrics: InferenceMetrics = InferenceMetrics(backendLabel = "CPU (Kotlin GGUF)")

    override suspend fun initialize(): Result<Unit> = Result.success(Unit)

    override suspend fun loadModel(
        modelId: String,
        modelPath: String,
        config: ModelLoadConfig
    ): Result<RuntimeInfo> = loadMutex.withLock {
        withContext(Dispatchers.IO) {
            runCatching {
                val startMs = System.currentTimeMillis()
                val file = File(modelPath)
                val meta = GgufParser.parse(file, includeTokenizerVocab = true).getOrThrow()

                val report = GgufParser.evaluateCompatibility(
                    metadata = meta,
                    fileSizeBytes = file.length(),
                    availableRamBytes = 0L,
                    nativeLlamaLoaded = false
                )
                if (!report.canRunOnKotlinCpu) {
                    throw IllegalStateException(report.summary)
                }

                // Close any previously loaded model cleanly
                loadedModel?.close()
                loadedModel = null

                val raf = RandomAccessFile(file, "r")
                val tensorMap = meta.tensors.associateBy { it.name }
                val effectiveCtx = config.contextSize.coerceIn(64, meta.contextLength.coerceAtLeast(64))

                val model = LoadedLlamaModel(
                    modelId = modelId,
                    modelName = meta.modelName ?: file.nameWithoutExtension,
                    meta = meta,
                    raf = raf,
                    tensorMap = tensorMap,
                    contextCapacity = effectiveCtx,
                    cpuThreads = config.cpuThreads.coerceIn(1, Runtime.getRuntime().availableProcessors().coerceAtLeast(1))
                )
                model.validateRequiredTensors()
                loadedModel = model

                val loadTimeMs = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
                lastMetrics = InferenceMetrics(
                    modelLoadTimeMs = loadTimeMs,
                    contextCapacityTokens = effectiveCtx,
                    backendLabel = "CPU (Kotlin GGUF • ${model.cpuThreads}T)"
                )
                getRuntimeInfo()
            }
        }
    }

    override suspend fun unloadModel() {
        cancelGeneration()
        loadMutex.withLock {
            loadedModel?.close()
            loadedModel = null
        }
    }

    override suspend fun generate(request: GenerationRequest): Result<GenerationResult> {
        val sb = StringBuilder()
        val thinkSb = StringBuilder()
        var finalMetrics = lastMetrics
        var finishReason = "stop"
        var errorMessage: String? = null

        streamGenerate(request).collect { event ->
            when (event) {
                is GenerationEvent.Token -> {
                    if (event.isThinking) thinkSb.append(event.text) else sb.append(event.text)
                }
                is GenerationEvent.Completed -> {
                    finalMetrics = event.metrics
                    finishReason = event.finishReason
                }
                is GenerationEvent.Error -> errorMessage = event.message
            }
        }
        return if (errorMessage != null) {
            Result.failure(IllegalStateException(errorMessage))
        } else {
            Result.success(
                GenerationResult(
                    text = sb.toString(),
                    thinkingText = thinkSb.toString().takeIf { it.isNotBlank() },
                    metrics = finalMetrics,
                    finishReason = finishReason
                )
            )
        }
    }

    override fun streamGenerate(request: GenerationRequest): Flow<GenerationEvent> = flow {
        val model = loadedModel
        if (model == null) {
            emit(GenerationEvent.Error("No local model is loaded. Open Models to import or download a GGUF file."))
            return@flow
        }

        cancelFlag.set(false)
        val genStartMs = System.currentTimeMillis()

        try {
            val fullPrompt = buildString {
                if (!request.systemPrompt.isNullOrBlank()) {
                    append(request.systemPrompt.trim())
                    append("\n\n")
                }
                append(request.prompt)
            }

            val promptTokens = model.encode(fullPrompt)
            val maxCtx = model.contextCapacity
            val safePromptTokens = if (promptTokens.size >= maxCtx - 1) {
                promptTokens.takeLast((maxCtx - 16).coerceAtLeast(1))
            } else {
                promptTokens
            }

            val state = TransformerRunState(model.meta, maxCtx)
            val promptEvalStart = System.currentTimeMillis()
            var nextToken = model.meta.bosTokenId

            // Prefill prompt tokens through all transformer layers
            for (pos in safePromptTokens.indices) {
                currentCoroutineContext().ensureActive()
                if (cancelFlag.get()) {
                    emit(GenerationEvent.Completed(lastMetrics, "cancelled"))
                    return@flow
                }
                model.forward(safePromptTokens[pos], pos, state)
                nextToken = if (pos + 1 < safePromptTokens.size) {
                    safePromptTokens[pos + 1]
                } else {
                    sampleToken(state.logits, request.temperature, request.topP)
                }
            }
            val promptEvalEnd = System.currentTimeMillis()
            val promptEvalMs = (promptEvalEnd - promptEvalStart).coerceAtLeast(1L)
            val promptTokPerSec = (safePromptTokens.size * 1000f) / promptEvalMs.toFloat()

            var pos = safePromptTokens.size
            val maxNewTokens = request.maxTokens.coerceIn(1, (maxCtx - pos).coerceAtLeast(1))
            var generatedCount = 0
            var ttftMs: Long? = null
            var inThinkingBlock = false
            val rollingWindow = StringBuilder()
            val decodeStartMs = System.currentTimeMillis()
            var finishReason = "length"

            while (generatedCount < maxNewTokens && pos < maxCtx) {
                currentCoroutineContext().ensureActive()
                if (cancelFlag.get()) {
                    finishReason = "cancelled"
                    break
                }
                if (nextToken == model.meta.eosTokenId) {
                    finishReason = "stop"
                    break
                }

                val piece = model.decodeToken(nextToken)
                if (ttftMs == null) {
                    ttftMs = (System.currentTimeMillis() - genStartMs).coerceAtLeast(1L)
                }

                if (model.meta.supportsThinking && request.enableThinking) {
                    if (piece == "<think>") {
                        inThinkingBlock = true
                    } else if (piece == "</think>") {
                        inThinkingBlock = false
                    } else {
                        emit(GenerationEvent.Token(piece, nextToken, isThinking = inThinkingBlock))
                    }
                } else {
                    emit(GenerationEvent.Token(piece, nextToken, isThinking = false))
                }

                generatedCount++
                rollingWindow.append(piece)
                if (rollingWindow.length > 64) {
                    rollingWindow.delete(0, rollingWindow.length - 64)
                }
                if (request.stopSequences.any { it.isNotEmpty() && rollingWindow.endsWith(it) }) {
                    finishReason = "stop"
                    break
                }

                model.forward(nextToken, pos, state)
                nextToken = sampleToken(state.logits, request.temperature, request.topP)
                pos++
            }

            val decodeMs = (System.currentTimeMillis() - decodeStartMs).coerceAtLeast(1L)
            val tokPerSec = if (generatedCount > 0) (generatedCount * 1000f) / decodeMs.toFloat() else 0f

            val metrics = InferenceMetrics(
                modelLoadTimeMs = lastMetrics.modelLoadTimeMs,
                promptTokens = safePromptTokens.size,
                promptEvalTimeMs = promptEvalMs,
                promptTokensPerSec = promptTokPerSec,
                timeToFirstTokenMs = ttftMs,
                generatedTokens = generatedCount,
                generationTimeMs = decodeMs,
                tokensPerSec = tokPerSec,
                contextUsedTokens = pos,
                contextCapacityTokens = maxCtx,
                backendLabel = "CPU (Kotlin GGUF • ${model.cpuThreads}T)"
            )
            lastMetrics = metrics
            emit(GenerationEvent.Completed(metrics, finishReason))
        } catch (t: Throwable) {
            emit(GenerationEvent.Error(t.message ?: "CPU inference failed"))
        }
    }.flowOn(Dispatchers.Default)

    override fun cancelGeneration() {
        cancelFlag.set(true)
    }

    override fun getRuntimeInfo(): RuntimeInfo {
        val m = loadedModel
        return RuntimeInfo(
            engineId = engineId,
            displayName = displayName,
            backendType = "CPU",
            isAvailable = true,
            availabilityReason = "Active — Pure-Kotlin GGUF CPU Transformer (F32/F16/Q8_0/Q4_0)",
            loadedModelId = m?.modelId,
            loadedModelName = m?.modelName,
            loadedArchitecture = m?.meta?.architecture,
            loadedQuantization = m?.meta?.quantizationLabel,
            supportsThinking = m?.meta?.supportsThinking == true,
            activeThreads = m?.cpuThreads ?: 4.coerceAtMost(Runtime.getRuntime().availableProcessors().coerceAtLeast(1)),
            contextCapacity = m?.contextCapacity ?: 2048
        )
    }

    override fun getPerformanceMetrics(): InferenceMetrics = lastMetrics

    override suspend fun shutdown() {
        unloadModel()
    }

    private fun sampleToken(logits: FloatArray, temperature: Float, topP: Float): Int {
        if (logits.isEmpty()) return 0
        if (temperature <= 0.01f) {
            var bestIdx = 0
            var bestVal = logits[0]
            for (i in 1 until logits.size) {
                if (logits[i] > bestVal) {
                    bestVal = logits[i]
                    bestIdx = i
                }
            }
            return bestIdx
        }

        // Softmax with temperature
        var maxLogit = Float.NEGATIVE_INFINITY
        for (v in logits) if (v > maxLogit) maxLogit = v
        val probs = FloatArray(logits.size)
        var sum = 0f
        for (i in logits.indices) {
            val p = exp(((logits[i] - maxLogit) / temperature).toDouble()).toFloat()
            probs[i] = p
            sum += p
        }
        if (sum <= 0f || sum.isNaN()) return 0
        for (i in probs.indices) probs[i] /= sum

        // Top-p nucleus sampling over top candidates
        val indices = probs.indices.sortedByDescending { probs[it] }
        val cutoffP = topP.coerceIn(0.05f, 1f)
        var cumulative = 0f
        val candidates = ArrayList<Int>(64)
        for (idx in indices) {
            candidates.add(idx)
            cumulative += probs[idx]
            if (cumulative >= cutoffP || candidates.size >= 128) break
        }
        val r = Random.nextFloat() * cumulative
        var acc = 0f
        for (idx in candidates) {
            acc += probs[idx]
            if (acc >= r) return idx
        }
        return candidates.last()
    }

    private class TransformerRunState(meta: GgufMetadata, maxCtx: Int) {
        val dim = meta.embeddingLength
        val hiddenDim = meta.feedForwardLength.takeIf { it > 0 } ?: (dim * 4)
        val nHeads = meta.headCount.coerceAtLeast(1)
        val nKvHeads = meta.headCountKv.coerceAtLeast(1)
        val headSize = (dim / nHeads).coerceAtLeast(1)
        val kvDim = nKvHeads * headSize

        val x = FloatArray(dim)
        val xb = FloatArray(dim)
        val xb2 = FloatArray(dim)
        val hb = FloatArray(hiddenDim)
        val hb2 = FloatArray(hiddenDim)
        val q = FloatArray(dim)
        val k = FloatArray(kvDim)
        val v = FloatArray(kvDim)
        val att = FloatArray(nHeads * maxCtx)
        val logits = FloatArray(meta.vocabSize.coerceAtLeast(1))
        val keyCache = FloatArray(meta.blockCount * maxCtx * kvDim)
        val valueCache = FloatArray(meta.blockCount * maxCtx * kvDim)
    }

    private class LoadedLlamaModel(
        val modelId: String,
        val modelName: String,
        val meta: GgufMetadata,
        private val raf: RandomAccessFile,
        private val tensorMap: Map<String, GgufTensorInfo>,
        val contextCapacity: Int,
        val cpuThreads: Int
    ) {
        private val tokenToId: Map<String, Int> = meta.tokens.withIndex().associate { (i, t) -> t to i }
        private val maxTokenLen: Int = meta.tokens.maxOfOrNull { it.length }?.coerceAtMost(32) ?: 1

        // Cache small 1D norm vectors in RAM; stream large 2D weight matrices directly from GGUF file
        private val cached1d = mutableMapOf<String, FloatArray>()

        fun validateRequiredTensors() {
            require(tensorMap.containsKey("token_embd.weight")) { "Missing token_embd.weight tensor" }
            require(tensorMap.containsKey("output_norm.weight")) { "Missing output_norm.weight tensor" }
            for (l in 0 until meta.blockCount) {
                require(tensorMap.containsKey("blk.$l.attn_norm.weight")) { "Missing blk.$l.attn_norm.weight" }
                require(tensorMap.containsKey("blk.$l.attn_q.weight")) { "Missing blk.$l.attn_q.weight" }
                require(tensorMap.containsKey("blk.$l.attn_k.weight")) { "Missing blk.$l.attn_k.weight" }
                require(tensorMap.containsKey("blk.$l.attn_v.weight")) { "Missing blk.$l.attn_v.weight" }
                require(tensorMap.containsKey("blk.$l.attn_output.weight")) { "Missing blk.$l.attn_output.weight" }
                require(tensorMap.containsKey("blk.$l.ffn_norm.weight")) { "Missing blk.$l.ffn_norm.weight" }
                require(tensorMap.containsKey("blk.$l.ffn_gate.weight")) { "Missing blk.$l.ffn_gate.weight" }
                require(tensorMap.containsKey("blk.$l.ffn_up.weight")) { "Missing blk.$l.ffn_up.weight" }
                require(tensorMap.containsKey("blk.$l.ffn_down.weight")) { "Missing blk.$l.ffn_down.weight" }
            }
        }

        fun encode(text: String): List<Int> {
            val result = ArrayList<Int>(text.length / 2 + 4)
            if (meta.bosTokenId in 0 until meta.vocabSize) {
                result.add(meta.bosTokenId)
            }
            if (text.isEmpty()) return result

            // Normalize space prefix for SentencePiece-style vocabs if present
            val normalized = if (tokenToId.containsKey("\u2581")) {
                text.replace(" ", "\u2581")
            } else {
                text
            }

            var i = 0
            while (i < normalized.length) {
                var matchedId: Int? = null
                var matchedLen = 0
                val maxTry = minOf(maxTokenLen, normalized.length - i)
                for (len in maxTry downTo 1) {
                    val sub = normalized.substring(i, i + len)
                    val id = tokenToId[sub]
                    if (id != null) {
                        matchedId = id
                        matchedLen = len
                        break
                    }
                }
                if (matchedId != null) {
                    result.add(matchedId)
                    i += matchedLen
                } else {
                    // Byte fallback (<0xXX>) or unknown token 0
                    val byteVal = normalized[i].code and 0xFF
                    val hexKey = String.format("<0x%02X>", byteVal)
                    result.add(tokenToId[hexKey] ?: 0)
                    i++
                }
            }
            return result
        }

        fun decodeToken(tokenId: Int): String {
            if (tokenId !in meta.tokens.indices) return ""
            val raw = meta.tokens[tokenId]
            return raw.replace("\u2581", " ").replace("\u0120", " ").replace("\u010A", "\n")
        }

        fun forward(tokenId: Int, pos: Int, s: TransformerRunState) {
            val dim = s.dim
            val kvDim = s.kvDim
            val kvMul = (s.nHeads / s.nKvHeads).coerceAtLeast(1)
            val headSize = s.headSize

            // 1. Copy token embedding row into s.x
            readMatrixRow("token_embd.weight", tokenId.coerceIn(0, meta.vocabSize - 1), dim, s.x)

            // 2. Forward through each transformer block
            for (l in 0 until meta.blockCount) {
                rmsNorm(s.xb, s.x, readVector1d("blk.$l.attn_norm.weight", dim), meta.rmsNormEps)

                matVecMul(s.q, s.xb, "blk.$l.attn_q.weight", dim, dim)
                matVecMul(s.k, s.xb, "blk.$l.attn_k.weight", dim, kvDim)
                matVecMul(s.v, s.xb, "blk.$l.attn_v.weight", dim, kvDim)

                // RoPE positional encoding
                for (i in 0 until dim step 2) {
                    val headDim = i % headSize
                    val freq = 1.0f / meta.ropeFreqBase.pow(headDim.toFloat() / headSize.toFloat())
                    val angle = pos * freq
                    val fcr = cos(angle.toDouble()).toFloat()
                    val fci = sin(angle.toDouble()).toFloat()
                    val q0 = s.q[i]
                    val q1 = s.q[i + 1]
                    s.q[i] = q0 * fcr - q1 * fci
                    s.q[i + 1] = q0 * fci + q1 * fcr
                    if (i < kvDim) {
                        val k0 = s.k[i]
                        val k1 = s.k[i + 1]
                        s.k[i] = k0 * fcr - k1 * fci
                        s.k[i + 1] = k0 * fci + k1 * fcr
                    }
                }

                // Store K/V into cache
                val layerOffset = l * contextCapacity * kvDim
                val cacheOffset = layerOffset + pos * kvDim
                System.arraycopy(s.k, 0, s.keyCache, cacheOffset, kvDim)
                System.arraycopy(s.v, 0, s.valueCache, cacheOffset, kvDim)

                // Multi-head / Grouped-query attention
                s.xb.fill(0f)
                val invSqrtHead = 1f / sqrt(headSize.toFloat())
                for (h in 0 until s.nHeads) {
                    val qOff = h * headSize
                    val attOff = h * contextCapacity
                    val kvHead = h / kvMul
                    val kvHeadOff = kvHead * headSize

                    var maxScore = Float.NEGATIVE_INFINITY
                    for (t in 0..pos) {
                        val kOff = layerOffset + t * kvDim + kvHeadOff
                        var score = 0f
                        for (i in 0 until headSize) {
                            score += s.q[qOff + i] * s.keyCache[kOff + i]
                        }
                        score *= invSqrtHead
                        s.att[attOff + t] = score
                        if (score > maxScore) maxScore = score
                    }

                    // Softmax over 0..pos
                    var sumExp = 0f
                    for (t in 0..pos) {
                        val e = exp((s.att[attOff + t] - maxScore).toDouble()).toFloat()
                        s.att[attOff + t] = e
                        sumExp += e
                    }
                    val invSum = if (sumExp > 0f) 1f / sumExp else 0f
                    for (t in 0..pos) {
                        val a = s.att[attOff + t] * invSum
                        val vOff = layerOffset + t * kvDim + kvHeadOff
                        for (i in 0 until headSize) {
                            s.xb[qOff + i] += a * s.valueCache[vOff + i]
                        }
                    }
                }

                // Attention output projection + residual
                matVecMul(s.xb2, s.xb, "blk.$l.attn_output.weight", dim, dim)
                for (i in 0 until dim) s.x[i] += s.xb2[i]

                // FFN RMSNorm + SwiGLU
                rmsNorm(s.xb, s.x, readVector1d("blk.$l.ffn_norm.weight", dim), meta.rmsNormEps)
                matVecMul(s.hb, s.xb, "blk.$l.ffn_gate.weight", dim, s.hiddenDim)
                matVecMul(s.hb2, s.xb, "blk.$l.ffn_up.weight", dim, s.hiddenDim)

                for (i in 0 until s.hiddenDim) {
                    val vGate = s.hb[i]
                    val silu = vGate / (1f + exp((-vGate).toDouble()).toFloat())
                    s.hb[i] = silu * s.hb2[i]
                }

                matVecMul(s.xb, s.hb, "blk.$l.ffn_down.weight", s.hiddenDim, dim)
                for (i in 0 until dim) s.x[i] += s.xb[i]
            }

            // 3. Final RMSNorm + output classifier projection (or tied embedding weights)
            rmsNorm(s.x, s.x, readVector1d("output_norm.weight", dim), meta.rmsNormEps)
            val outputTensor = if (tensorMap.containsKey("output.weight")) "output.weight" else "token_embd.weight"
            matVecMul(s.logits, s.x, outputTensor, dim, meta.vocabSize)
        }

        private fun rmsNorm(out: FloatArray, x: FloatArray, weight: FloatArray, eps: Float) {
            var ss = 0f
            for (v in x) ss += v * v
            ss = ss / x.size + eps
            val inv = 1f / sqrt(ss)
            for (i in x.indices) {
                out[i] = weight[i] * (inv * x[i])
            }
        }

        private fun readVector1d(name: String, expectedLen: Int): FloatArray {
            return cached1d.getOrPut(name) {
                val out = FloatArray(expectedLen)
                readMatrixRow(name, 0, expectedLen, out)
                out
            }
        }

        private fun matVecMul(out: FloatArray, x: FloatArray, tensorName: String, cols: Int, rows: Int) {
            val tensor = tensorMap[tensorName]
                ?: throw IllegalStateException("Tensor not found: $tensorName")
            val rowBytes = bytesPerRow(tensor.type, cols)
            val baseOffset = meta.tensorDataOffset + tensor.offset
            val rowBuf = ByteArray(rowBytes)
            val bb = ByteBuffer.wrap(rowBuf).order(ByteOrder.LITTLE_ENDIAN)

            synchronized(raf) {
                raf.seek(baseOffset)
                for (r in 0 until rows) {
                    raf.readFully(rowBuf)
                    bb.rewind()
                    out[r] = dotRow(tensor.type, bb, rowBuf, x, cols)
                }
            }
        }

        private fun readMatrixRow(tensorName: String, row: Int, cols: Int, dest: FloatArray) {
            val tensor = tensorMap[tensorName]
                ?: throw IllegalStateException("Tensor not found: $tensorName")
            val rowBytes = bytesPerRow(tensor.type, cols)
            val offset = meta.tensorDataOffset + tensor.offset + row.toLong() * rowBytes.toLong()
            val rowBuf = ByteArray(rowBytes)
            synchronized(raf) {
                raf.seek(offset)
                raf.readFully(rowBuf)
            }
            val bb = ByteBuffer.wrap(rowBuf).order(ByteOrder.LITTLE_ENDIAN)
            dequantizeRow(tensor.type, bb, rowBuf, dest, cols)
        }

        private fun bytesPerRow(type: GgmlTensorType, cols: Int): Int = when (type) {
            GgmlTensorType.F32 -> cols * 4
            GgmlTensorType.F16 -> cols * 2
            GgmlTensorType.Q8_0 -> ((cols + 31) / 32) * 34 // 2-byte fp16 scale + 32 int8 weights
            GgmlTensorType.Q4_0 -> ((cols + 31) / 32) * 18 // 2-byte fp16 scale + 16 packed bytes (32 nibbles)
            else -> throw UnsupportedOperationException("Unsupported tensor type for Kotlin CPU: ${type.label}")
        }

        private fun dotRow(type: GgmlTensorType, bb: ByteBuffer, raw: ByteArray, x: FloatArray, cols: Int): Float {
            return when (type) {
                GgmlTensorType.F32 -> {
                    var sum = 0f
                    for (i in 0 until cols) sum += bb.float * x[i]
                    sum
                }
                GgmlTensorType.F16 -> {
                    var sum = 0f
                    for (i in 0 until cols) sum += fp16ToFloat(bb.short) * x[i]
                    sum
                }
                GgmlTensorType.Q8_0 -> {
                    var sum = 0f
                    var pos = 0
                    var col = 0
                    while (col < cols) {
                        val scale = fp16ToFloatLe(raw[pos], raw[pos + 1])
                        pos += 2
                        var blockSum = 0f
                        val limit = minOf(32, cols - col)
                        for (j in 0 until limit) {
                            blockSum += raw[pos + j].toInt() * x[col + j]
                        }
                        sum += blockSum * scale
                        pos += 32
                        col += 32
                    }
                    sum
                }
                GgmlTensorType.Q4_0 -> {
                    var sum = 0f
                    var pos = 0
                    var col = 0
                    while (col < cols) {
                        val scale = fp16ToFloatLe(raw[pos], raw[pos + 1])
                        pos += 2
                        var blockSum = 0f
                        for (j in 0 until 16) {
                            val b = raw[pos + j].toInt() and 0xFF
                            val lo = (b and 0x0F) - 8
                            val hi = ((b ushr 4) and 0x0F) - 8
                            if (col + j < cols) blockSum += lo * x[col + j]
                            if (col + j + 16 < cols) blockSum += hi * x[col + j + 16]
                        }
                        sum += blockSum * scale
                        pos += 16
                        col += 32
                    }
                    sum
                }
                else -> throw UnsupportedOperationException("Unsupported tensor type: ${type.label}")
            }
        }

        private fun dequantizeRow(type: GgmlTensorType, bb: ByteBuffer, raw: ByteArray, dest: FloatArray, cols: Int) {
            when (type) {
                GgmlTensorType.F32 -> for (i in 0 until cols) dest[i] = bb.float
                GgmlTensorType.F16 -> for (i in 0 until cols) dest[i] = fp16ToFloat(bb.short)
                GgmlTensorType.Q8_0 -> {
                    var pos = 0
                    var col = 0
                    while (col < cols) {
                        val scale = fp16ToFloatLe(raw[pos], raw[pos + 1])
                        pos += 2
                        val limit = minOf(32, cols - col)
                        for (j in 0 until limit) {
                            dest[col + j] = raw[pos + j].toInt() * scale
                        }
                        pos += 32
                        col += 32
                    }
                }
                GgmlTensorType.Q4_0 -> {
                    var pos = 0
                    var col = 0
                    while (col < cols) {
                        val scale = fp16ToFloatLe(raw[pos], raw[pos + 1])
                        pos += 2
                        for (j in 0 until 16) {
                            val b = raw[pos + j].toInt() and 0xFF
                            val lo = (b and 0x0F) - 8
                            val hi = ((b ushr 4) and 0x0F) - 8
                            if (col + j < cols) dest[col + j] = lo * scale
                            if (col + j + 16 < cols) dest[col + j + 16] = hi * scale
                        }
                        pos += 16
                        col += 32
                    }
                }
                else -> throw UnsupportedOperationException("Unsupported tensor type: ${type.label}")
            }
        }

        private fun fp16ToFloatLe(lo: Byte, hi: Byte): Float {
            val bits = (lo.toInt() and 0xFF) or ((hi.toInt() and 0xFF) shl 8)
            return fp16ToFloat(bits.toShort())
        }

        private fun fp16ToFloat(half: Short): Float {
            val h = half.toInt() and 0xFFFF
            val sign = (h and 0x8000) shl 16
            var exp = (h ushr 10) and 0x1F
            var mant = h and 0x03FF
            val bits = when (exp) {
                0 -> {
                    if (mant == 0) {
                        sign
                    } else {
                        exp = 127 - 14
                        while ((mant and 0x0400) == 0) {
                            mant = mant shl 1
                            exp--
                        }
                        mant = mant and 0x03FF
                        sign or (exp shl 23) or (mant shl 13)
                    }
                }
                31 -> sign or 0x7F800000 or (mant shl 13)
                else -> sign or ((exp + (127 - 15)) shl 23) or (mant shl 13)
            }
            return java.lang.Float.intBitsToFloat(bits)
        }

        fun close() {
            runCatching { raf.close() }
        }
    }
}
