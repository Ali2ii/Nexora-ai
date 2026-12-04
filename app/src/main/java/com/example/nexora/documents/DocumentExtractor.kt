package com.example.nexora.documents

import android.content.Context
import android.util.Xml
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.text.PDFTextStripper
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.FileInputStream
import java.text.Normalizer
import java.util.zip.ZipInputStream

data class ExtractedPage(
    val pageNumber: Int,
    val text: String
)

data class DocumentExtractionResult(
    val pages: List<ExtractedPage>,
    val totalPageCount: Int,
    val warning: String? = null
)

object DocumentExtractor {

    private const val ZWNJ = '\u200C'
    private const val ZWNJ_PLACEHOLDER = '\uE001'

    fun ensurePdfBoxInitialized(context: Context) {
        if (!PDFBoxResourceLoader.isReady()) {
            runCatching { PDFBoxResourceLoader.init(context.applicationContext) }
        }
    }

    fun extract(file: File, mimeType: String): Result<DocumentExtractionResult> = runCatching {
        val ext = file.extension.lowercase()
        when {
            ext == "txt" || ext == "md" || ext == "markdown" || ext == "csv" || ext == "json" ||
                mimeType.startsWith("text/") -> extractPlainText(file)
            ext == "docx" || mimeType == "application/vnd.openxmlformats-officedocument.wordprocessingml.document" ->
                extractDocx(file)
            ext == "pdf" || mimeType == "application/pdf" ->
                extractSelectablePdf(file)
            else -> throw UnsupportedOperationException(
                "Unsupported document format '.$ext'. Supported locally: TXT, Markdown, DOCX, and selectable-text PDF (UTF-8 / Persian / Dari / Arabic). Scanned image OCR is not yet enabled."
            )
        }
    }

    private fun extractPlainText(file: File): DocumentExtractionResult {
        val raw = normalizeExtractedUnicode(file.readText(Charsets.UTF_8))
        val sections = raw.split("\u000C").filter { it.isNotBlank() }
        val pages = if (sections.size > 1) {
            sections.mapIndexed { idx, s -> ExtractedPage(idx + 1, s.trim()) }
        } else {
            listOf(ExtractedPage(1, raw.trim()))
        }
        return DocumentExtractionResult(pages = pages, totalPageCount = pages.size.coerceAtLeast(1))
    }

    private fun extractDocx(file: File): DocumentExtractionResult {
        val pages = mutableListOf<ExtractedPage>()
        val currentPage = StringBuilder()
        var pageNum = 1

        ZipInputStream(FileInputStream(file)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (entry.name == "word/document.xml") {
                    val parser = Xml.newPullParser()
                    parser.setInput(zis, "UTF-8")
                    var event = parser.eventType
                    while (event != XmlPullParser.END_DOCUMENT) {
                        when (event) {
                            XmlPullParser.START_TAG -> {
                                when (parser.name) {
                                    "t" -> {
                                        val txt = parser.nextText()
                                        currentPage.append(txt)
                                    }
                                    "br" -> {
                                        val type = parser.getAttributeValue(null, "type")
                                            ?: parser.getAttributeValue("http://schemas.openxmlformats.org/wordprocessingml/2006/main", "type")
                                        if (type == "page") {
                                            if (currentPage.isNotBlank()) {
                                                pages.add(
                                                    ExtractedPage(
                                                        pageNum++,
                                                        normalizeExtractedUnicode(currentPage.toString())
                                                    )
                                                )
                                                currentPage.clear()
                                            }
                                        } else {
                                            currentPage.append('\n')
                                        }
                                    }
                                }
                            }
                            XmlPullParser.END_TAG -> {
                                if (parser.name == "p") currentPage.append('\n')
                            }
                        }
                        event = parser.next()
                    }
                    break
                }
                entry = zis.nextEntry
            }
        }

        if (currentPage.isNotBlank()) {
            pages.add(ExtractedPage(pageNum, normalizeExtractedUnicode(currentPage.toString())))
        }
        if (pages.isEmpty()) {
            throw IllegalStateException("No extractable text found in DOCX file.")
        }
        return DocumentExtractionResult(pages = pages, totalPageCount = pages.size)
    }

    /**
     * Unicode/CMap-capable selectable-text PDF extractor backed by Apache PDFBox Android.
     * Supports ToUnicode CMaps, CIDFont/Type0 UTF-16BE glyphs, embedded Unicode TrueType fonts,
     * and RTL Persian/Dari/Arabic text extraction while preserving accurate 1-based page numbers.
     * Never fakes OCR on scanned image-only PDFs.
     */
    private fun extractSelectablePdf(file: File): DocumentExtractionResult {
        val document = try {
            PDDocument.load(file)
        } catch (_: InvalidPasswordException) {
            return DocumentExtractionResult(
                pages = emptyList(),
                totalPageCount = 0,
                warning = "PDF is password-protected and cannot be decrypted automatically."
            )
        }

        document.use { pdf ->
            val totalPages = pdf.numberOfPages
            if (totalPages <= 0) {
                return DocumentExtractionResult(
                    pages = emptyList(),
                    totalPageCount = 0,
                    warning = "PDF contains 0 pages."
                )
            }

            val stripper = PDFTextStripper().apply {
                sortByPosition = true
                lineSeparator = "\n"
                wordSeparator = " "
            }

            val extractedPages = mutableListOf<ExtractedPage>()
            for (pageNum in 1..totalPages) {
                stripper.startPage = pageNum
                stripper.endPage = pageNum
                val rawPageText = runCatching { stripper.getText(pdf) }.getOrNull().orEmpty()
                val normalized = normalizeExtractedUnicode(rawPageText)
                if (normalized.isNotBlank()) {
                    extractedPages.add(ExtractedPage(pageNumber = pageNum, text = normalized))
                }
            }

            if (extractedPages.isEmpty()) {
                return DocumentExtractionResult(
                    pages = emptyList(),
                    totalPageCount = totalPages,
                    warning = "No selectable text found across $totalPages PDF page(s). Scanned/image-only PDFs require a verified on-device OCR engine (Persian/Dari OCR not yet integrated)."
                )
            }

            val warning = if (extractedPages.size < totalPages) {
                "Extracted selectable text from ${extractedPages.size} of $totalPages pages (remaining pages appear image-only or blank)."
            } else null

            return DocumentExtractionResult(
                pages = extractedPages,
                totalPageCount = totalPages,
                warning = warning
            )
        }
    }

    /**
     * Normalizes Unicode presentation forms (such as Arabic Presentation Forms-A/B emitted by
     * legacy Persian/Dari/Arabic PDF generators) back into standard Unicode characters while
     * preserving Zero-Width Non-Joiner (U+200C) essential for Persian/Dari orthography.
     */
    internal fun normalizeExtractedUnicode(raw: String): String {
        if (raw.isEmpty()) return ""
        // Preserve ZWNJ across NFKC normalization
        val protected = raw.replace(ZWNJ, ZWNJ_PLACEHOLDER)
        val nfkc = Normalizer.normalize(protected, Normalizer.Form.NFKC)
            .replace(ZWNJ_PLACEHOLDER, ZWNJ)
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .replace('\u00A0', ' ')
            .replace(Regex("[\\u200E\\u200F\\u202A-\\u202E\\u2066-\\u2069]"), "")
            .replace(Regex("[ \\t]{2,}"), " ")
            .replace(Regex("\n{3,}"), "\n\n")
        return nfkc.trim()
    }
}
