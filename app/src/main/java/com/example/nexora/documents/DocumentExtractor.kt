package com.example.nexora.documents

import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.util.zip.Inflater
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
                "Unsupported document format '.$ext'. Supported locally: TXT, Markdown, DOCX, and selectable-text PDF. Image/scanned OCR (including Persian/Dari) is not yet enabled."
            )
        }
    }

    private fun extractPlainText(file: File): DocumentExtractionResult {
        val raw = file.readText(Charsets.UTF_8)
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
                                                pages.add(ExtractedPage(pageNum++, currentPage.toString().trim()))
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
            pages.add(ExtractedPage(pageNum, currentPage.toString().trim()))
        }
        if (pages.isEmpty()) {
            throw IllegalStateException("No extractable text found in DOCX file.")
        }
        return DocumentExtractionResult(pages = pages, totalPageCount = pages.size)
    }

    /**
     * Native selectable-text PDF extractor supporting uncompressed and FlateDecode (zlib) streams.
     * Uses Android PdfRenderer solely to verify accurate physical page count when available.
     * Never fakes OCR on scanned image-only PDFs.
     */
    private fun extractSelectablePdf(file: File): DocumentExtractionResult {
        val rawBytes = file.readBytes()
        val latin = String(rawBytes, Charsets.ISO_8859_1)

        val physicalPageCount = runCatching {
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer -> renderer.pageCount }
            }
        }.getOrNull()

        val extractedStreams = mutableListOf<String>()
        var searchIdx = 0
        while (true) {
            val streamStart = latin.indexOf("stream", searchIdx)
            if (streamStart < 0) break
            var dataStart = streamStart + 6
            if (dataStart < rawBytes.size && rawBytes[dataStart] == '\r'.code.toByte()) dataStart++
            if (dataStart < rawBytes.size && rawBytes[dataStart] == '\n'.code.toByte()) dataStart++
            val streamEnd = latin.indexOf("endstream", dataStart)
            if (streamEnd < 0) break

            val dictLookback = latin.substring((streamStart - 256).coerceAtLeast(0), streamStart)
            val isFlate = dictLookback.contains("/FlateDecode")
            val slice = rawBytes.copyOfRange(dataStart, streamEnd)

            val contentText = if (isFlate) {
                inflateQuietly(slice)?.let { String(it, Charsets.ISO_8859_1) }
            } else {
                String(slice, Charsets.ISO_8859_1)
            }

            if (!contentText.isNullOrBlank() && (contentText.contains("Tj") || contentText.contains("TJ"))) {
                val parsedText = extractPdfTextOperators(contentText).trim()
                if (parsedText.isNotBlank()) {
                    extractedStreams.add(parsedText)
                }
            }
            searchIdx = streamEnd + 9
        }

        if (extractedStreams.isEmpty()) {
            return DocumentExtractionResult(
                pages = emptyList(),
                totalPageCount = physicalPageCount ?: 1,
                warning = "No selectable text found in PDF. Scanned/image-only PDFs require a verified on-device OCR engine (Persian/Dari OCR not yet integrated)."
            )
        }

        val pages = extractedStreams.mapIndexed { idx, txt ->
            ExtractedPage(pageNumber = idx + 1, text = txt)
        }
        return DocumentExtractionResult(
            pages = pages,
            totalPageCount = physicalPageCount?.coerceAtLeast(pages.size) ?: pages.size
        )
    }

    private fun inflateQuietly(compressed: ByteArray): ByteArray? = runCatching {
        val inflater = Inflater()
        try {
            inflater.setInput(compressed)
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            while (!inflater.finished()) {
                val count = inflater.inflate(buf)
                if (count == 0) {
                    if (inflater.needsInput() || inflater.needsDictionary()) break
                }
                out.write(buf, 0, count)
                if (out.size() > 8 * 1024 * 1024) break // 8 MB safety bound per stream
            }
            out.toByteArray()
        } finally {
            inflater.end()
        }
    }.getOrNull()

    private fun extractPdfTextOperators(stream: String): String {
        val sb = StringBuilder()
        var i = 0
        val len = stream.length
        while (i < len) {
            if (stream[i] == '(') {
                val start = i + 1
                var depth = 1
                var j = start
                val token = StringBuilder()
                while (j < len && depth > 0) {
                    val c = stream[j]
                    if (c == '\\' && j + 1 < len) {
                        val next = stream[j + 1]
                        when (next) {
                            'n' -> token.append('\n')
                            'r' -> token.append('\r')
                            't' -> token.append('\t')
                            '(', ')', '\\' -> token.append(next)
                            else -> token.append(next)
                        }
                        j += 2
                        continue
                    } else if (c == '(') {
                        depth++
                        token.append(c)
                    } else if (c == ')') {
                        depth--
                        if (depth > 0) token.append(c)
                    } else if (c.code in 32..126 || c == '\n' || c == '\t') {
                        token.append(c)
                    }
                    j++
                }
                // Check if followed by Tj or inside TJ array
                val lookahead = stream.substring(j, minOf(len, j + 12))
                if (lookahead.contains("Tj") || lookahead.contains("TJ") || lookahead.contains("]") || lookahead.contains("'")) {
                    if (token.isNotEmpty()) {
                        sb.append(token)
                        if (lookahead.contains("Tj") || lookahead.contains("]")) sb.append(' ')
                    }
                }
                i = j
            } else {
                i++
            }
        }
        return sb.toString().replace(Regex("[ ]{2,}"), " ")
    }
}
