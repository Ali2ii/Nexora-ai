package com.example.nexora

import com.example.nexora.documents.DocumentExtractor
import com.example.nexora.inference.BackendRegistry
import com.example.nexora.inference.GgmlTensorType
import com.example.nexora.inference.GgufMetadata
import com.example.nexora.inference.GgufParser
import com.example.nexora.inference.GgufTensorInfo
import com.example.nexora.security.KeystoreCrypto
import com.example.nexora.server.QrMatrixGenerator
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class NexoraCoreLogicTest {

    @Test
    fun `document extractor preserves form-feed page numbers in plain text`() {
        val file = File.createTempFile("nexora_doc_", ".txt")
        try {
            file.writeText("Dimensity 8300 Ultra ARM64 notes\u000CMali-G615 Vulkan compute details")
            val res = DocumentExtractor.extract(file, "text/plain").getOrThrow()
            assertEquals(2, res.totalPageCount)
            assertEquals(1, res.pages[0].pageNumber)
            assertTrue(res.pages[0].text.contains("Dimensity"))
            assertEquals(2, res.pages[1].pageNumber)
            assertTrue(res.pages[1].text.contains("Mali-G615"))
        } finally {
            file.delete()
        }
    }

    @Test
    fun `document extractor extracts selectable text from valid PDF via PDFBox`() {
        val file = File.createTempFile("nexora_pdf_", ".pdf")
        try {
            PDDocument().use { doc ->
                val page = PDPage()
                doc.addPage(page)
                PDPageContentStream(doc, page).use { cs ->
                    cs.beginText()
                    cs.setFont(PDType1Font.HELVETICA, 12f)
                    cs.newLineAtOffset(40f, 700f)
                    cs.showText("Nexora Local PDF Text")
                    cs.endText()
                }
                doc.save(file)
            }
            val res = DocumentExtractor.extract(file, "application/pdf").getOrThrow()
            assertEquals(1, res.pages.size)
            assertEquals(1, res.pages[0].pageNumber)
            assertTrue(res.pages[0].text.contains("Nexora Local PDF Text"))
        } finally {
            file.delete()
        }
    }

    @Test
    fun `document extractor honestly reports scanned image-only PDF without faking OCR`() {
        val file = File.createTempFile("nexora_scanned_", ".pdf")
        try {
            PDDocument().use { doc ->
                val page = PDPage()
                doc.addPage(page)
                // Vector/image-only page with no text operators
                PDPageContentStream(doc, page).use { cs ->
                    cs.addRect(0f, 0f, 100f, 100f)
                    cs.stroke()
                }
                doc.save(file)
            }
            val res = DocumentExtractor.extract(file, "application/pdf").getOrThrow()
            assertTrue(res.pages.isEmpty())
            assertEquals(1, res.totalPageCount)
            assertNotNull(res.warning)
            assertTrue(res.warning!!.contains("OCR", ignoreCase = true))
        } finally {
            file.delete()
        }
    }

    @Test
    fun `backend registry honestly reports GPU and NPU adapters unavailable without simulation`() {
        val registry = BackendRegistry()
        val all = registry.allRuntimeInfos()
        val cpu = all.first { it.engineId == "CPU_KOTLIN" }
        val vulkan = all.first { it.engineId == "LLAMACPP_VULKAN" }
        val openCl = all.first { it.engineId == "MLC_OPENCL" }
        val npu = all.first { it.engineId == "MEDIATEK_NPU" }

        assertTrue(cpu.isAvailable)
        assertFalse(vulkan.isAvailable)
        assertFalse(openCl.isAvailable)
        assertFalse(npu.isAvailable)
        assertTrue(registry.selectEngine("MEDIATEK_NPU").isFailure)
    }

    @Test
    fun `compatibility checker flags Q4_K_M as requiring native llama cpp`() {
        val meta = GgufMetadata(
            version = 3,
            tensorCount = 2,
            kvCount = 10,
            architecture = "qwen2",
            modelName = "Qwen2.5-1.5B",
            quantizationLabel = "Q4_K_M",
            contextLength = 32768,
            embeddingLength = 1536,
            blockCount = 28,
            feedForwardLength = 8960,
            headCount = 12,
            headCountKv = 2,
            rmsNormEps = 1e-6f,
            ropeFreqBase = 1000000f,
            bosTokenId = 1,
            eosTokenId = 2,
            vocabSize = 151936,
            supportsThinking = false,
            alignment = 32L,
            tensorDataOffset = 1024L,
            tensors = listOf(
                GgufTensorInfo("token_embd.weight", longArrayOf(1536, 151936), GgmlTensorType.Q4_K, 0L),
                GgufTensorInfo("output_norm.weight", longArrayOf(1536), GgmlTensorType.F32, 1024L)
            )
        )
        val report = GgufParser.evaluateCompatibility(meta, 1_100_000_000L, 8_000_000_000L, false)
        assertEquals("REQUIRES_NATIVE_LLAMACPP", report.status)
        assertFalse(report.canRunOnKotlinCpu)
    }

    @Test
    fun `sha256 and constant time comparison verify API tokens safely`() {
        val hash1 = KeystoreCrypto.sha256Hex("nxr_test_secret_token_123")
        val hash2 = KeystoreCrypto.sha256Hex("nxr_test_secret_token_123")
        val hashOther = KeystoreCrypto.sha256Hex("nxr_different_token_456")

        assertEquals(64, hash1.length)
        assertTrue(KeystoreCrypto.constantTimeEquals(hash1, hash2))
        assertFalse(KeystoreCrypto.constantTimeEquals(hash1, hashOther))
    }

    @Test
    fun `QR code generator rejects oversize payload cleanly`() {
        val ok = QrMatrixGenerator.encode("http://192.168.0.105:11435/")
        assertNotNull(ok)
        val tooLong = QrMatrixGenerator.encode("http://example.local/" + "a".repeat(120))
        org.junit.Assert.assertNull(tooLong)
    }
}
