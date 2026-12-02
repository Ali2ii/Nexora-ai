package com.example.nexora

import com.example.nexora.inference.GenerationEvent
import com.example.nexora.inference.GenerationRequest
import com.example.nexora.inference.GgufParser
import com.example.nexora.inference.KotlinGgufCpuEngine
import com.example.nexora.inference.ModelLoadConfig
import com.example.nexora.server.QrMatrixGenerator
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class GgufAndCpuEngineTest {

    @Test
    fun `rejects invalid magic bytes honestly`() {
        val temp = File.createTempFile("bad_model", ".gguf")
        try {
            temp.writeBytes("NOT_A_GGUF_FILE_1234567890".toByteArray())
            val res = GgufParser.parse(temp)
            assertTrue(res.isFailure)
        } finally {
            temp.delete()
        }
    }

    @Test
    fun `parses valid GGUF v3 and executes real CPU transformer forward pass`() = runTest {
        val modelFile = createTinyValidGgufV3()
        try {
            val parsed = GgufParser.parse(modelFile, includeTokenizerVocab = true).getOrThrow()
            assertEquals(3, parsed.version)
            assertEquals("llama", parsed.architecture)
            assertEquals("F32", parsed.quantizationLabel)
            assertEquals(8, parsed.embeddingLength)
            assertEquals(1, parsed.blockCount)
            assertEquals(12, parsed.vocabSize)

            val compat = GgufParser.evaluateCompatibility(parsed, modelFile.length(), 4L * 1024 * 1024 * 1024, false)
            assertEquals("COMPATIBLE_CPU", compat.status)
            assertTrue(compat.canRunOnKotlinCpu)

            val engine = KotlinGgufCpuEngine()
            engine.initialize().getOrThrow()

            val rt = engine.loadModel("tiny-test", modelFile.absolutePath, ModelLoadConfig(contextSize = 64, cpuThreads = 2)).getOrThrow()
            assertEquals("tiny-test", rt.loadedModelId)
            assertEquals("llama", rt.loadedArchitecture)

            val events = engine.streamGenerate(
                GenerationRequest(
                    prompt = "hello nexora",
                    maxTokens = 6,
                    temperature = 0.0f,
                    topP = 1.0f
                )
            ).toList()

            val tokens = events.filterIsInstance<GenerationEvent.Token>()
            val completed = events.filterIsInstance<GenerationEvent.Completed>().singleOrNull()
            assertNotNull(completed)
            assertTrue("Expected real tokens generated from CPU transformer", tokens.isNotEmpty())
            assertTrue((completed!!.metrics.modelLoadTimeMs ?: 0L) >= 1L)
            assertTrue((completed.metrics.tokensPerSec ?: 0f) > 0f)

            engine.unloadModel()
            assertNull(engine.getRuntimeInfo().loadedModelId)
        } finally {
            modelFile.delete()
        }
    }

    @Test
    fun `generates scannable QR matrix for LAN URL`() {
        val matrix = QrMatrixGenerator.encode("http://192.168.1.42:11435/")
        assertNotNull(matrix)
        assertEquals(matrix!!.size, matrix[0].size)
        assertTrue(matrix.size in 21..33)
    }

    /**
     * Constructs a minimal valid GGUF v3 file with 1 Llama block (dim=8, hidden=16, vocab=12, F32).
     */
    private fun createTinyValidGgufV3(): File {
        val dim = 8
        val hidden = 16
        val vocab = 12
        val tokens = listOf("<unk>", "<s>", "</s>", "hello", " ", "nexora", "local", "ai", "cpu", "ready", "test", "!")

        data class TensorSpec(val name: String, val dims: LongArray, val data: FloatArray)

        fun filled(size: Int, seed: Float): FloatArray = FloatArray(size) { i -> ((i % 7) - 3) * 0.05f + seed }
        fun ones(size: Int): FloatArray = FloatArray(size) { 1.0f }

        val tensors = listOf(
            TensorSpec("token_embd.weight", longArrayOf(dim.toLong(), vocab.toLong()), filled(vocab * dim, 0.02f)),
            TensorSpec("blk.0.attn_norm.weight", longArrayOf(dim.toLong()), ones(dim)),
            TensorSpec("blk.0.attn_q.weight", longArrayOf(dim.toLong(), dim.toLong()), filled(dim * dim, 0.01f)),
            TensorSpec("blk.0.attn_k.weight", longArrayOf(dim.toLong(), dim.toLong()), filled(dim * dim, 0.01f)),
            TensorSpec("blk.0.attn_v.weight", longArrayOf(dim.toLong(), dim.toLong()), filled(dim * dim, 0.01f)),
            TensorSpec("blk.0.attn_output.weight", longArrayOf(dim.toLong(), dim.toLong()), filled(dim * dim, 0.01f)),
            TensorSpec("blk.0.ffn_norm.weight", longArrayOf(dim.toLong()), ones(dim)),
            TensorSpec("blk.0.ffn_gate.weight", longArrayOf(dim.toLong(), hidden.toLong()), filled(hidden * dim, 0.01f)),
            TensorSpec("blk.0.ffn_up.weight", longArrayOf(dim.toLong(), hidden.toLong()), filled(hidden * dim, 0.01f)),
            TensorSpec("blk.0.ffn_down.weight", longArrayOf(hidden.toLong(), dim.toLong()), filled(dim * hidden, 0.01f)),
            TensorSpec("output_norm.weight", longArrayOf(dim.toLong()), ones(dim))
        )

        val out = ByteArrayOutputStream()
        fun writeIntLe(v: Int) = out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array())
        fun writeLongLe(v: Long) = out.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(v).array())
        fun writeFloatLe(v: Float) = out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putFloat(v).array())
        fun writeStr(s: String) {
            val b = s.toByteArray(Charsets.UTF_8)
            writeLongLe(b.size.toLong())
            out.write(b)
        }
        fun writeKvStr(k: String, v: String) { writeStr(k); writeIntLe(8); writeStr(v) }
        fun writeKvU32(k: String, v: Int) { writeStr(k); writeIntLe(4); writeIntLe(v) }
        fun writeKvF32(k: String, v: Float) { writeStr(k); writeIntLe(6); writeFloatLe(v) }

        // Header: magic, version=3, tensorCount, kvCount=12
        writeIntLe(0x46554747)
        writeIntLe(3)
        writeLongLe(tensors.size.toLong())
        writeLongLe(12L)

        writeKvStr("general.architecture", "llama")
        writeKvStr("general.name", "Nexora Tiny Test Llama")
        writeKvU32("general.file_type", 0) // F32
        writeKvU32("llama.context_length", 64)
        writeKvU32("llama.embedding_length", dim)
        writeKvU32("llama.block_count", 1)
        writeKvU32("llama.feed_forward_length", hidden)
        writeKvU32("llama.attention.head_count", 2)
        writeKvU32("llama.attention.head_count_kv", 2)
        writeKvF32("llama.attention.layer_norm_rms_epsilon", 1e-5f)
        writeKvU32("tokenizer.ggml.bos_token_id", 1)
        // KV #12: tokenizer.ggml.tokens array of strings
        writeStr("tokenizer.ggml.tokens")
        writeIntLe(9) // ARRAY
        writeIntLe(8) // STRING
        writeLongLe(tokens.size.toLong())
        tokens.forEach { writeStr(it) }

        // Tensor infos (offsets relative to aligned tensor data section)
        var offset = 0L
        for (t in tensors) {
            writeStr(t.name)
            writeIntLe(t.dims.size)
            for (d in t.dims) writeLongLe(d)
            writeIntLe(0) // F32
            writeLongLe(offset)
            offset += t.data.size.toLong() * 4L
        }

        // Pad to 32-byte alignment
        val rem = out.size() % 32
        if (rem != 0) out.write(ByteArray(32 - rem))

        // Write tensor data
        for (t in tensors) {
            val bb = ByteBuffer.allocate(t.data.size * 4).order(ByteOrder.LITTLE_ENDIAN)
            for (v in t.data) bb.putFloat(v)
            out.write(bb.array())
        }

        val file = File.createTempFile("nexora_tiny_", ".gguf")
        file.writeBytes(out.toByteArray())
        return file
    }
}
