package com.example.data.ticket

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.util.Log
import androidx.annotation.VisibleForTesting
import com.example.data.model.ExtractedTicket
import com.example.data.model.FieldExtractionConfidence
import com.example.data.model.TicketExtractionMethod
import com.example.engine.TicketParser
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Locale
import java.util.zip.DataFormatException
import java.util.zip.Inflater
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.min

enum class TicketImportSourceType {
    PDF,
    IMAGE
}

data class StagedTicketFile(
    val file: File,
    val sourceType: TicketImportSourceType,
    val resolvedMime: String?,
    val byteCount: Long
)

sealed class TicketImportResult {
    data class Success(val ticket: ExtractedTicket) : TicketImportResult()
    data class Failure(val message: String) : TicketImportResult()
}

private sealed class OcrExecutionResult {
    data class Success(val text: String) : OcrExecutionResult()
    data class EngineFailure(val reason: String) : OcrExecutionResult()
}

internal interface PdfRenderSession : AutoCloseable {
    val pageCount: Int
    fun renderPage(pageIndex: Int, maxDimensionPx: Int): Bitmap
}

private class AndroidPdfRenderSession(file: File) : PdfRenderSession {
    private val pfd: ParcelFileDescriptor =
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    private val renderer: PdfRenderer = try {
        PdfRenderer(pfd)
    } catch (e: Exception) {
        runCatching { pfd.close() }
        throw e
    }

    override val pageCount: Int
        get() = renderer.pageCount

    override fun renderPage(pageIndex: Int, maxDimensionPx: Int): Bitmap {
        var page: PdfRenderer.Page? = null
        var bitmap: Bitmap? = null
        try {
            page = renderer.openPage(pageIndex)
            val maxDim = maxOf(page.width, page.height).coerceAtLeast(1)
            val scale = min(maxDimensionPx.toFloat() / maxDim.toFloat(), 3.0f).coerceAtLeast(0.5f)
            val renderW = (page.width * scale).toInt().coerceIn(64, maxDimensionPx)
            val renderH = (page.height * scale).toInt().coerceIn(64, maxDimensionPx)
            bitmap = TicketImportManager.createWhiteBackedPageBitmap(renderW, renderH)
            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            return bitmap
        } catch (t: Throwable) {
            bitmap?.recycle()
            throw t
        } finally {
            runCatching { page?.close() }
        }
    }

    override fun close() {
        runCatching { renderer.close() }
        runCatching { pfd.close() }
    }
}

internal data class NativePdfExtraction(
    val text: String,
    val streamCount: Int,
    val flateStreamCount: Int,
    val readableLineCount: Int,
    val isEncrypted: Boolean
)

object TicketImportManager {
    private const val TAG = "NocturneTicketImport"
    const val MAX_IMPORT_FILE_BYTES: Long = 15L * 1024L * 1024L // 15 MB safety guard
    const val PARSING_TIMEOUT_MS: Long = 15_000L
    private const val MAX_RENDER_DIMENSION_PX = 2400
    private const val MAX_OCR_PAGES = 4
    private const val MAX_STREAM_DECOMPRESSED_BYTES = 512 * 1024
    private const val MAX_TOTAL_NATIVE_TEXT_CHARS = 24_000

    @VisibleForTesting
    internal var parsingTimeoutMsForTest: Long = PARSING_TIMEOUT_MS

    @VisibleForTesting
    internal var ocrProcessorForTest: (suspend (Bitmap) -> String)? = null

    @VisibleForTesting
    internal var pdfSessionFactoryForTest: ((File) -> PdfRenderSession)? = null

    fun tryTakePersistableReadPermission(context: Context, uri: Uri) {
        runCatching {
            context.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        }
    }

    /**
     * Stages a picked or shared content/file URI into a single local cache file before any
     * PDF rendering or bitmap decoding starts, preventing transient provider permission loss or
     * double-open stream failures on PickVisualMedia / GetContent / OpenDocument.
     */
    fun prepareStagedTicketFile(
        context: Context,
        uri: Uri,
        expectedType: TicketImportSourceType? = null,
        mimeHint: String? = null
    ): Result<StagedTicketFile> {
        tryTakePersistableReadPermission(context, uri)
        val appContext = context.applicationContext
        var tempFile: File? = null
        try {
            val contentMime = runCatching { appContext.contentResolver.getType(uri) }.getOrNull()
                ?.takeIf { it.isNotBlank() }
            val resolvedMime = contentMime ?: mimeHint?.takeIf { it.isNotBlank() }

            if (expectedType == TicketImportSourceType.PDF &&
                resolvedMime != null &&
                !resolvedMime.contains("pdf", ignoreCase = true) &&
                !resolvedMime.equals("application/octet-stream", ignoreCase = true) &&
                !resolvedMime.equals("*/*", ignoreCase = true)
            ) {
                return Result.failure(
                    IllegalArgumentException("Unsupported file type ($resolvedMime). Please choose a PDF ticket.")
                )
            }
            if (expectedType == TicketImportSourceType.IMAGE &&
                resolvedMime != null &&
                !resolvedMime.startsWith("image/", ignoreCase = true) &&
                !resolvedMime.equals("application/octet-stream", ignoreCase = true) &&
                !resolvedMime.equals("*/*", ignoreCase = true)
            ) {
                return Result.failure(
                    IllegalArgumentException("Unsupported file type ($resolvedMime). Please choose a PNG, JPG, or screenshot image.")
                )
            }

            val declaredSize = queryContentSizeBytes(appContext, uri)
            if (declaredSize != null && declaredSize > MAX_IMPORT_FILE_BYTES) {
                return Result.failure(
                    IllegalArgumentException(
                        if (expectedType == TicketImportSourceType.IMAGE) {
                            "Image exceeds the 15 MB limit. Please crop or compress the screenshot."
                        } else {
                            "PDF exceeds the 15 MB limit. Try taking a cropped screenshot of the ticket instead."
                        }
                    )
                )
            }
            if (declaredSize == 0L) {
                return Result.failure(
                    IllegalArgumentException(
                        if (expectedType == TicketImportSourceType.IMAGE) {
                            "Selected image file is empty."
                        } else {
                            "Selected PDF file is empty."
                        }
                    )
                )
            }

            val suffix = when (expectedType) {
                TicketImportSourceType.PDF -> ".pdf"
                TicketImportSourceType.IMAGE -> ".img"
                null -> if (resolvedMime?.contains("pdf", ignoreCase = true) == true ||
                    uri.toString().endsWith(".pdf", ignoreCase = true)
                ) ".pdf" else ".bin"
            }
            tempFile = File.createTempFile("ticket_staged_", suffix, appContext.cacheDir)

            var totalBytes = 0L
            val header = ByteArray(16)
            var headerLen = 0
            val opened = appContext.contentResolver.openInputStream(uri)
                ?: run {
                    tempFile.delete()
                    return Result.failure(
                        IllegalStateException(
                            if (expectedType == TicketImportSourceType.IMAGE) {
                                "Unable to open selected image."
                            } else {
                                "Unable to open the selected PDF file."
                            }
                        )
                    )
                }

            opened.use { input ->
                FileOutputStream(tempFile).use { output ->
                    val buf = ByteArray(8192)
                    while (true) {
                        val read = input.read(buf)
                        if (read <= 0) break
                        if (headerLen < header.size) {
                            val toCopy = min(header.size - headerLen, read)
                            System.arraycopy(buf, 0, header, headerLen, toCopy)
                            headerLen += toCopy
                        }
                        totalBytes += read
                        if (totalBytes > MAX_IMPORT_FILE_BYTES) {
                            tempFile.delete()
                            return Result.failure(
                                IllegalArgumentException(
                                    if (expectedType == TicketImportSourceType.IMAGE) {
                                        "Image exceeds the 15 MB limit. Please crop or compress the screenshot."
                                    } else {
                                        "PDF exceeds the 15 MB limit. Try a smaller file or screenshot."
                                    }
                                )
                            )
                        }
                        output.write(buf, 0, read)
                    }
                    output.flush()
                }
            }

            if (totalBytes <= 0L) {
                tempFile.delete()
                return Result.failure(
                    IllegalArgumentException(
                        if (expectedType == TicketImportSourceType.IMAGE) {
                            "Selected image file is empty."
                        } else {
                            "Selected PDF file is empty."
                        }
                    )
                )
            }

            val startsWithPdfHeader = headerLen >= 5 &&
                String(header, 0, 5, Charsets.US_ASCII).startsWith("%PDF-")
            val effectiveType = when {
                expectedType != null -> expectedType
                startsWithPdfHeader -> TicketImportSourceType.PDF
                resolvedMime?.contains("pdf", ignoreCase = true) == true -> TicketImportSourceType.PDF
                else -> TicketImportSourceType.IMAGE
            }

            if (effectiveType == TicketImportSourceType.PDF && (totalBytes < 8L || !startsWithPdfHeader)) {
                tempFile.delete()
                return Result.failure(
                    IllegalArgumentException(
                        "Invalid or corrupted PDF file. Ensure the document starts with a valid PDF header."
                    )
                )
            }

            return Result.success(
                StagedTicketFile(
                    file = tempFile,
                    sourceType = effectiveType,
                    resolvedMime = resolvedMime,
                    byteCount = totalBytes
                )
            )
        } catch (se: SecurityException) {
            tempFile?.delete()
            Log.e(TAG, "stage_security_error type=${expectedType ?: "AUTO"}")
            return Result.failure(
                SecurityException(
                    if (expectedType == TicketImportSourceType.IMAGE) {
                        "Permission to read the selected image expired or was denied."
                    } else {
                        "Permission to read the selected PDF expired or was denied."
                    },
                    se
                )
            )
        } catch (t: Throwable) {
            tempFile?.delete()
            Log.e(TAG, "stage_io_error type=${expectedType ?: "AUTO"} err=${t::class.java.simpleName}")
            return Result.failure(
                IllegalStateException(
                    "Could not prepare selected ticket file (${t.message ?: t::class.java.simpleName}).",
                    t
                )
            )
        }
    }

    internal fun createWhiteBackedPageBitmap(width: Int, height: Int): Bitmap {
        return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
            // PdfRenderer composites onto existing pixels; transparent black destroys dark-text OCR contrast.
            eraseColor(Color.WHITE)
        }
    }

    suspend fun extractFromStagedFileResult(context: Context, staged: StagedTicketFile): TicketImportResult =
        withContext(Dispatchers.IO) {
            try {
                withTimeoutOrNull(parsingTimeoutMsForTest) {
                    when (staged.sourceType) {
                        TicketImportSourceType.PDF -> extractFromStagedPdfInternal(staged.file)
                        TicketImportSourceType.IMAGE -> extractFromStagedImageInternal(staged.file)
                    }
                } ?: TicketImportResult.Failure(
                    if (staged.sourceType == TicketImportSourceType.PDF) {
                        "PDF ticket extraction timed out. Try a smaller file or paste the booking SMS."
                    } else {
                        "Ticket image OCR timed out. Try a cropped screenshot or paste the booking SMS."
                    }
                )
            } finally {
                runCatching { staged.file.delete() }
            }
        }

    /**
     * Validates and extracts ticket metadata from a PDF URI using a hybrid pipeline:
     * Stage A: Decompress /FlateDecode content streams and parse PDF text operators.
     * Stage B/C: Render white-backed pages via PdfRenderer + offline ML Kit OCR if native text
     *            is empty, unreadable, CID-encoded, or lacks key ticket structure.
     */
    suspend fun extractFromPdfResult(context: Context, pdfUri: Uri): TicketImportResult = withContext(Dispatchers.IO) {
        val stagedResult = prepareStagedTicketFile(
            context = context,
            uri = pdfUri,
            expectedType = TicketImportSourceType.PDF
        )
        val staged = stagedResult.getOrElse { err ->
            return@withContext TicketImportResult.Failure(
                err.message ?: "Unable to open the selected PDF file."
            )
        }
        extractFromStagedFileResult(context, staged)
    }

    private suspend fun extractFromStagedPdfInternal(tempFile: File): TicketImportResult {
        var session: PdfRenderSession? = null

        try {
            coroutineContext.ensureActive()

            // Stage A: Native PDF text extraction (/FlateDecode + uncompressed text operators)
            val pdfBytes = tempFile.readBytes()
            val nativeExtraction = extractNativePdfText(pdfBytes)
            val nativeText = nativeExtraction.text
            val nativeTicket = if (nativeText.isNotBlank()) {
                TicketParser.parse(nativeText, TicketExtractionMethod.PDF_NATIVE_TEXT)
            } else {
                null
            }

            val shouldRunOcr = shouldTriggerPdfOcr(nativeExtraction, nativeTicket)
            val ocrBuilder = StringBuilder()
            var pageCount = 0
            var pagesRendered = 0
            var ocrEngineError: String? = null

            if (shouldRunOcr) {
                coroutineContext.ensureActive()
                session = try {
                    pdfSessionFactoryForTest?.invoke(tempFile) ?: AndroidPdfRenderSession(tempFile)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (sec: SecurityException) {
                    if (nativeExtraction.isEncrypted && nativeText.isBlank()) {
                        return TicketImportResult.Failure(
                            "This PDF appears password-protected or locked. Export an unlocked PDF or take a screenshot."
                        )
                    }
                    throw sec
                } catch (e: Exception) {
                    if (nativeText.isBlank()) {
                        return TicketImportResult.Failure(
                            if (nativeExtraction.isEncrypted) {
                                "This PDF appears password-protected or locked. Export an unlocked PDF or take a screenshot."
                            } else {
                                "Could not render PDF pages (${e.message ?: "unrecognized PDF structure"})."
                            }
                        )
                    }
                    null
                }

                if (session != null) {
                    pageCount = session.pageCount
                    if (pageCount <= 0 && nativeText.isBlank()) {
                        return TicketImportResult.Failure("This PDF contains no readable pages.")
                    }
                    val pagesToScan = min(pageCount, MAX_OCR_PAGES)
                    for (pageIndex in 0 until pagesToScan) {
                        coroutineContext.ensureActive()
                        var bitmap: Bitmap? = null
                        try {
                            bitmap = session.renderPage(pageIndex, MAX_RENDER_DIMENSION_PX)
                            pagesRendered++
                            when (val ocrOutcome = runMlKitOcrOutcome(bitmap)) {
                                is OcrExecutionResult.Success -> {
                                    if (ocrOutcome.text.isNotBlank()) {
                                        if (pagesToScan > 1) {
                                            ocrBuilder.append("\n--- PAGE ").append(pageIndex + 1).append(" ---\n")
                                        }
                                        ocrBuilder.append(ocrOutcome.text).append("\n")
                                    }
                                }
                                is OcrExecutionResult.EngineFailure -> {
                                    if (ocrEngineError == null) {
                                        ocrEngineError = ocrOutcome.reason
                                    }
                                }
                            }
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (oom: OutOfMemoryError) {
                            if (pageIndex == 0 && nativeText.isBlank() && ocrBuilder.isEmpty()) {
                                return TicketImportResult.Failure("PDF page resolution is too large for device memory.")
                            }
                            break
                        } finally {
                            bitmap?.recycle()
                        }
                    }
                }
            }

            val ocrText = ocrBuilder.toString().trim()
            val merged = mergeExtractedTexts(nativeText, ocrText)
            val method = when {
                nativeText.isNotBlank() && ocrText.isNotBlank() -> TicketExtractionMethod.PDF_HYBRID
                ocrText.isNotBlank() -> TicketExtractionMethod.PDF_OCR
                else -> TicketExtractionMethod.PDF_NATIVE_TEXT
            }

            if (merged.isBlank()) {
                logDiagnosticsSafe(
                    method = method,
                    pageCount = pageCount,
                    pagesRendered = pagesRendered,
                    nativeChars = nativeText.length,
                    ocrChars = ocrText.length,
                    ticket = null
                )
                return TicketImportResult.Failure(
                    if (ocrEngineError != null) {
                        "On-device PDF OCR could not initialize or run ($ocrEngineError). Ensure Google Play Services OCR is ready or paste the booking SMS."
                    } else {
                        "No readable ticket text found in this PDF. Try a clearer file, screenshot, or paste the booking SMS."
                    }
                )
            }

            val parsed = TicketParser.parse(merged, method)
            logDiagnosticsSafe(
                method = method,
                pageCount = pageCount,
                pagesRendered = pagesRendered,
                nativeChars = nativeText.length,
                ocrChars = ocrText.length,
                ticket = parsed
            )
            return TicketImportResult.Success(parsed)
        } catch (ce: CancellationException) {
            throw ce
        } catch (oom: OutOfMemoryError) {
            return TicketImportResult.Failure("PDF page resolution is too large for device memory.")
        } catch (se: SecurityException) {
            return TicketImportResult.Failure("Permission to read the selected PDF expired or was denied.")
        } catch (e: Exception) {
            return TicketImportResult.Failure(
                "Could not read PDF ticket (${e.message ?: "unrecognized format"})."
            )
        } finally {
            runCatching { session?.close() }
        }
    }

    private fun shouldTriggerPdfOcr(
        nativeExtraction: NativePdfExtraction,
        nativeTicket: ExtractedTicket?
    ): Boolean {
        val text = nativeExtraction.text
        if (text.isBlank()) return true
        val wordCount = text.split(Regex("\\s+")).count { it.length >= 2 && it.any(Char::isLetterOrDigit) }
        if (wordCount < 6 || nativeExtraction.readableLineCount < 2) return true
        if (nativeTicket == null) return true
        // If any core journey anchor is missing/uncertain, or both boarding point and PNR are absent,
        // run OCR so image banners (e.g. edited header date, operator logo, or CID fonts) are recovered.
        val missingCriticalAnchor = nativeTicket.destination.isNullOrBlank() ||
            nativeTicket.origin.isNullOrBlank() ||
            nativeTicket.journeyDateStr.isNullOrBlank() ||
            nativeTicket.departureTimeStr.isNullOrBlank()
        val missingSecondaryAnchors = nativeTicket.boardingPoint.isNullOrBlank() && nativeTicket.pnr.isNullOrBlank()
        val hasUncertainCriticalField = listOf("origin", "destination", "journeyDate", "departureTime").any { key ->
            val conf = nativeTicket.fieldConfidence[key]
            conf != null && conf != FieldExtractionConfidence.HIGH
        }
        return missingCriticalAnchor ||
            missingSecondaryAnchors ||
            hasUncertainCriticalField ||
            nativeTicket.confidenceScore < 0.80f
    }

    internal fun extractNativePdfText(pdfBytes: ByteArray): NativePdfExtraction {
        val rawLatin = String(pdfBytes, Charsets.ISO_8859_1)
        val isEncrypted = rawLatin.contains("/Encrypt")

        val streamRegex = Regex("(?s)(.{0,450}?)\\bstream\\r?\\n(.*?)\\r?\\n?endstream")
        val decodedLines = LinkedHashSet<String>()
        var streamCount = 0
        var flateCount = 0
        var totalChars = 0

        for (match in streamRegex.findAll(rawLatin)) {
            if (totalChars >= MAX_TOTAL_NATIVE_TEXT_CHARS) break
            streamCount++
            val headerLookback = match.groupValues[1]
            val bodyStr = match.groupValues[2]

            // Skip embedded image / non-text binary streams
            if (headerLookback.contains("/Subtype /Image") ||
                headerLookback.contains("/Subtype/Image") ||
                headerLookback.contains("/DCTDecode") ||
                headerLookback.contains("/JPXDecode") ||
                headerLookback.contains("/CCITTFaxDecode") ||
                headerLookback.contains("/JBIG2Decode")
            ) {
                continue
            }

            val isFlate = headerLookback.contains("/FlateDecode") || headerLookback.contains("/Fl ")
            val contentText: String? = if (isFlate) {
                flateCount++
                val startOffset = match.groups[2]?.range?.first ?: continue
                val endOffset = (match.groups[2]?.range?.last ?: continue) + 1
                if (endOffset <= startOffset) continue
                inflateStreamBytes(pdfBytes, startOffset, endOffset - startOffset)
            } else {
                bodyStr
            }

            if (!contentText.isNullOrBlank()) {
                val lines = extractPdfOperatorsText(contentText)
                for (line in lines) {
                    if (isReadableTicketLine(line) && decodedLines.add(line)) {
                        totalChars += line.length + 1
                        if (totalChars >= MAX_TOTAL_NATIVE_TEXT_CHARS) break
                    }
                }
            }
        }

        // Handle minimal uncompressed PDFs with direct Tj/TJ outside stream blocks (e.g. synthetic fixtures)
        if (decodedLines.isEmpty()) {
            val withoutStreams = rawLatin.replace(streamRegex, "\n")
            val directLines = extractPdfOperatorsText(withoutStreams, requireBtOrOperator = true)
            for (line in directLines) {
                if (isReadableTicketLine(line) && decodedLines.add(line)) {
                    totalChars += line.length + 1
                    if (totalChars >= MAX_TOTAL_NATIVE_TEXT_CHARS) break
                }
            }
        }

        // Also inspect free-text / PDF annotation /Contents strings (sometimes used when users manually annotate dates)
        val annotRegex = Regex("(?s)/Contents\\s*\\(([^()\\\\]*(?:\\\\.[^()\\\\]*)*)\\)")
        val annotLines = mutableListOf<String>()
        for (match in annotRegex.findAll(rawLatin)) {
            val decoded = unescapePdfLiteral(match.groupValues[1]).trim()
            if (isReadableTicketLine(decoded) && !isPdfMetadataLine(decoded)) {
                annotLines.add(decoded)
            }
        }

        val combined = buildList {
            for (ann in annotLines) {
                if (!decodedLines.contains(ann)) add(ann)
            }
            addAll(decodedLines)
        }

        return NativePdfExtraction(
            text = combined.joinToString("\n").trim(),
            streamCount = streamCount,
            flateStreamCount = flateCount,
            readableLineCount = combined.size,
            isEncrypted = isEncrypted
        )
    }

    private fun inflateStreamBytes(src: ByteArray, offset: Int, length: Int): String? {
        fun tryInflate(nowrap: Boolean): String? {
            val inflater = Inflater(nowrap)
            return try {
                inflater.setInput(src, offset, length)
                val out = ByteArrayOutputStream(min(length * 3, 16_384))
                val buffer = ByteArray(4096)
                while (!inflater.finished() && out.size() < MAX_STREAM_DECOMPRESSED_BYTES) {
                    val count = inflater.inflate(buffer)
                    if (count == 0) {
                        if (inflater.needsInput() || inflater.needsDictionary()) break
                    } else {
                        out.write(buffer, 0, min(count, MAX_STREAM_DECOMPRESSED_BYTES - out.size()))
                    }
                }
                if (out.size() == 0) null else out.toString(Charsets.ISO_8859_1.name())
            } catch (_: DataFormatException) {
                null
            } catch (_: Exception) {
                null
            } finally {
                runCatching { inflater.end() }
            }
        }
        return tryInflate(false) ?: tryInflate(true)
    }

    private fun extractPdfOperatorsText(
        content: String,
        requireBtOrOperator: Boolean = false
    ): List<String> {
        val out = StringBuilder()
        val btBlocks = Regex("(?s)\\bBT\\b(.*?)\\bET\\b").findAll(content).toList()
        val regions = if (btBlocks.isNotEmpty()) {
            btBlocks.map { it.groupValues[1] }
        } else if (!requireBtOrOperator && (content.contains("Tj") || content.contains("TJ"))) {
            listOf(content)
        } else if (content.contains(") Tj") || content.contains(")Tj") || content.contains("] TJ") || content.contains("]TJ")) {
            listOf(content)
        } else {
            emptyList()
        }

        val nestedLit = "\\((?:[^()\\\\]|\\\\.|\\((?:[^()\\\\]|\\\\.)*\\))*\\)"
        val nestedHex = "<[0-9A-Fa-f\\s]*>"
        val tokenRegex = Regex(
            "(?s)(\\[(?:[^\\[\\]]|$nestedLit|$nestedHex)*\\]\\s*TJ" +
                "|$nestedLit\\s*(?:Tj|'|\"|\\*)" +
                "|<[0-9A-Fa-f\\s]+>\\s*(?:Tj|TJ)" +
                "|[-+]?[0-9]*\\.?[0-9]+\\s+[-+]?[0-9]*\\.?[0-9]+\\s+T[dD]" +
                "|T\\*" +
                "|(?:[-+]?[0-9]*\\.?[0-9]+\\s+){5}[-+]?[0-9]*\\.?[0-9]+\\s+Tm)"
        )

        var lastTmY: Float? = null
        var lastTmX: Float? = null

        for (region in regions) {
            for (tok in tokenRegex.findAll(region)) {
                val raw = tok.value.trim()
                when {
                    raw.endsWith("TJ") && raw.startsWith("[") -> {
                        appendTjArray(raw, out)
                        appendTrailingSeparatorIfNeeded(region, tok.range.last, out)
                    }
                    raw.startsWith("(") -> {
                        val closeIdx = findClosingParenIndex(raw)
                        if (closeIdx > 0) {
                            val literal = unescapePdfLiteral(raw.substring(1, closeIdx))
                            out.append(literal)
                            val op = raw.substring(closeIdx + 1).trim()
                            if (op == "'" || op == "\"") {
                                out.append('\n')
                            } else {
                                appendTrailingSeparatorIfNeeded(region, tok.range.last, out)
                            }
                        }
                    }
                    raw.startsWith("<") -> {
                        val endHex = raw.indexOf('>')
                        if (endHex > 1) {
                            out.append(decodePdfHexString(raw.substring(1, endHex)))
                            appendTrailingSeparatorIfNeeded(region, tok.range.last, out)
                        }
                    }
                    raw.endsWith("Td") || raw.endsWith("TD") -> {
                        val parts = raw.split(Regex("\\s+"))
                        if (parts.size >= 3) {
                            val tx = parts[parts.size - 3].toFloatOrNull() ?: 0f
                            val ty = parts[parts.size - 2].toFloatOrNull() ?: 0f
                            if (abs(ty) > 1.0f) {
                                if (out.isNotEmpty() && out.last() != '\n') out.append('\n')
                            } else if (tx > 2.5f && out.isNotEmpty() && !out.last().isWhitespace()) {
                                out.append(' ')
                            }
                        }
                    }
                    raw.endsWith("Tm") -> {
                        val parts = raw.split(Regex("\\s+"))
                        if (parts.size >= 7) {
                            val e = parts[parts.size - 3].toFloatOrNull()
                            val f = parts[parts.size - 2].toFloatOrNull()
                            if (f != null && lastTmY != null && abs(f - lastTmY) > 1.5f) {
                                if (out.isNotEmpty() && out.last() != '\n') out.append('\n')
                            } else if (e != null && lastTmX != null && abs(e - lastTmX) > 3.0f && out.isNotEmpty() && !out.last().isWhitespace()) {
                                out.append(' ')
                            }
                            if (e != null) lastTmX = e
                            if (f != null) lastTmY = f
                        }
                    }
                    raw == "T*" -> {
                        if (out.isNotEmpty() && out.last() != '\n') out.append('\n')
                    }
                }
            }
            if (out.isNotEmpty() && out.last() != '\n') out.append('\n')
        }

        return out.toString()
            .lines()
            .map { it.replace(Regex("\\s+"), " ").trim() }
            .filter { it.isNotEmpty() }
    }

    private fun appendTrailingSeparatorIfNeeded(region: String, tokenEndIdx: Int, out: StringBuilder) {
        if (out.isEmpty() || out.last() == '\n') return
        var hasNewline = false
        var hasSpace = false
        var idx = tokenEndIdx + 1
        while (idx < region.length && region[idx].isWhitespace()) {
            if (region[idx] == '\n' || region[idx] == '\r') {
                hasNewline = true
                break
            }
            hasSpace = true
            idx++
        }
        when {
            hasNewline -> out.append('\n')
            hasSpace && !out.last().isWhitespace() -> out.append(' ')
        }
    }

    private fun appendTjArray(token: String, out: StringBuilder) {
        val inner = token.substringAfter('[').substringBeforeLast(']')
        val itemRegex = Regex("(?s)\\((?:[^()\\\\]|\\\\.|\\((?:[^()\\\\]|\\\\.)*\\))*\\)|<[0-9A-Fa-f\\s]+>|[-+]?[0-9]+(?:\\.[0-9]+)?")
        for (item in itemRegex.findAll(inner)) {
            val part = item.value.trim()
            when {
                part.startsWith("(") && part.endsWith(")") -> {
                    out.append(unescapePdfLiteral(part.substring(1, part.length - 1)))
                }
                part.startsWith("<") && part.endsWith(">") -> {
                    out.append(decodePdfHexString(part.substring(1, part.length - 1)))
                }
                else -> {
                    val kern = part.toFloatOrNull() ?: 0f
                    if (kern <= -120f && out.isNotEmpty() && !out.last().isWhitespace()) {
                        out.append(' ')
                    }
                }
            }
        }
    }

    private fun findClosingParenIndex(text: String): Int {
        var depth = 0
        var escaped = false
        for (i in text.indices) {
            val c = text[i]
            if (escaped) {
                escaped = false
                continue
            }
            if (c == '\\') {
                escaped = true
            } else if (c == '(') {
                depth++
            } else if (c == ')') {
                depth--
                if (depth == 0) return i
            }
        }
        return -1
    }

    private fun unescapePdfLiteral(raw: String): String {
        val sb = StringBuilder(raw.length)
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            if (c == '\\' && i + 1 < raw.length) {
                val next = raw[i + 1]
                when (next) {
                    'n' -> { sb.append('\n'); i += 2 }
                    'r' -> { sb.append('\r'); i += 2 }
                    't' -> { sb.append('\t'); i += 2 }
                    'b' -> { sb.append(' '); i += 2 }
                    'f' -> { sb.append('\n'); i += 2 }
                    '(', ')', '\\' -> { sb.append(next); i += 2 }
                    '\r', '\n' -> {
                        i += 2
                        if (next == '\r' && i < raw.length && raw[i] == '\n') i++
                    }
                    in '0'..'7' -> {
                        var oct = 0
                        var digits = 0
                        while (digits < 3 && i + 1 + digits < raw.length && raw[i + 1 + digits] in '0'..'7') {
                            oct = oct * 8 + (raw[i + 1 + digits] - '0')
                            digits++
                        }
                        if (oct in 32..126 || oct in 160..255) {
                            sb.append(oct.toChar())
                        }
                        i += 1 + digits
                    }
                    else -> { sb.append(next); i += 2 }
                }
            } else {
                sb.append(c)
                i++
            }
        }
        return sb.toString()
    }

    private fun decodePdfHexString(hexRaw: String): String {
        val clean = hexRaw.replace(Regex("\\s+"), "")
        if (clean.length < 2 || clean.length % 2 != 0) return ""
        val bytes = ByteArray(clean.length / 2)
        for (i in bytes.indices) {
            val b = clean.substring(i * 2, i * 2 + 2).toIntOrNull(16) ?: return ""
            bytes[i] = b.toByte()
        }
        if (bytes.size >= 4 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
            return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
        }
        val ascii = String(bytes, Charsets.ISO_8859_1)
        return if (ascii.all { it.code in 32..126 || it == '\n' || it == '\t' }) ascii else ""
    }

    private fun isReadableTicketLine(line: String): Boolean {
        if (line.length < 2) return false
        if (isPdfMetadataLine(line)) return false
        val nonWs = line.count { !it.isWhitespace() }
        if (nonWs == 0) return false
        val readable = line.count {
            it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' ||
                it in " .,:/-+()&@#'*[]" || it.isWhitespace()
        }
        val ratio = readable.toFloat() / line.length.toFloat()
        return ratio >= 0.78f && line.any { it.isLetterOrDigit() }
    }

    private fun isPdfMetadataLine(line: String): Boolean {
        val lower = line.lowercase(Locale.US)
        return lower.startsWith("skia/pdf") ||
            lower.startsWith("cairo ") ||
            lower.startsWith("reportlab") ||
            lower.startsWith("apache fop") ||
            lower.startsWith("adobe pdf library") ||
            lower.startsWith("d:20")
    }

    internal fun mergeExtractedTexts(nativeText: String, ocrText: String): String {
        if (nativeText.isBlank()) return ocrText.trim()
        if (ocrText.isBlank()) return nativeText.trim()

        val seenNormalized = LinkedHashSet<String>()
        val page2MarkerRegex = Regex("(?im)^\\s*---\\s*PAGE\\s+2\\s*---\\s*$")
        val page2Match = page2MarkerRegex.find(ocrText)

        // When OCR produced explicit multi-page boundaries, keep Page 1 isolated before "--- PAGE 2 ---"
        // and filter native boilerplate (cancellation tables / T&Cs) so secondary pages cannot pollute Page 1.
        val ocrPrefixLines = if (page2Match != null) {
            ocrText.substring(0, page2Match.range.first).lines()
        } else {
            ocrText.lines()
        }
        val ocrSuffixLines = if (page2Match != null) {
            ocrText.substring(page2Match.range.first).lines()
        } else {
            emptyList()
        }

        val nativeBoilerplateStopWords = listOf(
            "cancellation policy",
            "cancellation charges",
            "cancellation time",
            "terms and conditions",
            "terms & conditions",
            "did you know"
        )
        val filteredNativePage1 = mutableListOf<String>()
        for (line in nativeText.lines()) {
            val l = line.trim().lowercase(Locale.US)
            if (l.isEmpty()) continue
            if (nativeBoilerplateStopWords.any { l.startsWith(it) || l == it }) break
            filteredNativePage1.add(line.trim())
        }

        val merged = mutableListOf<String>()
        for (rawLine in ocrPrefixLines + filteredNativePage1 + ocrSuffixLines) {
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty()) continue
            val isPageMarker = trimmed.matches(Regex("(?i)^---\\s*PAGE\\s+\\d+\\s*---$"))
            val normKey = trimmed.lowercase(Locale.US).replace(Regex("\\s+"), " ")
            if (isPageMarker || seenNormalized.add(normKey)) {
                merged.add(trimmed)
            }
        }
        return merged.joinToString("\n")
    }

    suspend fun extractFromPdf(context: Context, pdfUri: Uri): ExtractedTicket {
        return when (val res = extractFromPdfResult(context, pdfUri)) {
            is TicketImportResult.Success -> res.ticket
            is TicketImportResult.Failure -> ExtractedTicket(
                confidenceScore = 0f,
                rawTextSnippet = "",
                ambiguousFields = listOf(res.message)
            )
        }
    }

    /**
     * Validates, downsamples safely, and extracts ticket text from an image URI via on-device OCR.
     */
    suspend fun extractFromImageResult(context: Context, imageUri: Uri): TicketImportResult = withContext(Dispatchers.IO) {
        val stagedResult = prepareStagedTicketFile(
            context = context,
            uri = imageUri,
            expectedType = TicketImportSourceType.IMAGE
        )
        val staged = stagedResult.getOrElse { err ->
            return@withContext TicketImportResult.Failure(
                err.message ?: "Unable to open selected image."
            )
        }
        extractFromStagedFileResult(context, staged)
    }

    private suspend fun extractFromStagedImageInternal(tempFile: File): TicketImportResult {
        var bitmap: Bitmap? = null
        try {
            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            FileInputStream(tempFile).use { BitmapFactory.decodeStream(it, null, boundsOpts) }

            if (boundsOpts.outWidth <= 0 || boundsOpts.outHeight <= 0) {
                return TicketImportResult.Failure(
                    "Unsupported or corrupted image file."
                )
            }

            val sampleSize = calculateInSampleSize(boundsOpts.outWidth, boundsOpts.outHeight, MAX_RENDER_DIMENSION_PX)
            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            bitmap = FileInputStream(tempFile).use { BitmapFactory.decodeStream(it, null, decodeOpts) }
                ?: return TicketImportResult.Failure("Could not decode image pixels.")

            coroutineContext.ensureActive()
            val ocrText = when (val ocrOutcome = runMlKitOcrOutcome(bitmap)) {
                is OcrExecutionResult.Success -> ocrOutcome.text
                is OcrExecutionResult.EngineFailure -> {
                    return TicketImportResult.Failure(
                        "On-device image OCR could not initialize or run (${ocrOutcome.reason}). Try again or paste the booking SMS."
                    )
                }
            }
            if (ocrText.isBlank()) {
                logDiagnosticsSafe(
                    method = TicketExtractionMethod.IMAGE_OCR,
                    pageCount = 1,
                    pagesRendered = 1,
                    nativeChars = 0,
                    ocrChars = 0,
                    ticket = null
                )
                return TicketImportResult.Failure(
                    "No readable ticket text detected in image. Ensure stations or PNR are clearly visible."
                )
            }
            val parsed = TicketParser.parse(ocrText, TicketExtractionMethod.IMAGE_OCR)
            logDiagnosticsSafe(
                method = TicketExtractionMethod.IMAGE_OCR,
                pageCount = 1,
                pagesRendered = 1,
                nativeChars = 0,
                ocrChars = ocrText.length,
                ticket = parsed
            )
            return TicketImportResult.Success(parsed)
        } catch (ce: CancellationException) {
            throw ce
        } catch (oom: OutOfMemoryError) {
            return TicketImportResult.Failure("Image is too large to process safely in memory.")
        } catch (se: SecurityException) {
            return TicketImportResult.Failure("Permission to read the selected image expired or was denied.")
        } catch (e: Exception) {
            return TicketImportResult.Failure(
                "Could not read ticket image (${e.message ?: "invalid image"})."
            )
        } finally {
            bitmap?.recycle()
        }
    }

    suspend fun extractFromImage(context: Context, imageUri: Uri): ExtractedTicket {
        return when (val res = extractFromImageResult(context, imageUri)) {
            is TicketImportResult.Success -> res.ticket
            is TicketImportResult.Failure -> ExtractedTicket(
                confidenceScore = 0f,
                rawTextSnippet = "",
                ambiguousFields = listOf(res.message)
            )
        }
    }

    fun extractFromText(rawText: String): ExtractedTicket {
        return TicketParser.parse(rawText, TicketExtractionMethod.TEXT_INPUT)
    }

    private fun queryContentSizeBytes(context: Context, uri: Uri): Long? {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                val idx = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (idx >= 0 && cursor.moveToFirst() && !cursor.isNull(idx)) {
                    cursor.getLong(idx)
                } else {
                    null
                }
            }
        }.getOrNull()
    }

    internal fun calculateInSampleSize(width: Int, height: Int, maxDim: Int): Int {
        var inSampleSize = 1
        var curW = width
        var curH = height
        while (curW > maxDim || curH > maxDim) {
            inSampleSize *= 2
            curW /= 2
            curH /= 2
        }
        return inSampleSize.coerceAtLeast(1)
    }

    private suspend fun runMlKitOcrOutcome(bitmap: Bitmap): OcrExecutionResult {
        ocrProcessorForTest?.let { return OcrExecutionResult.Success(it(bitmap)) }
        return suspendCancellableCoroutine { cont ->
            try {
                val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
                cont.invokeOnCancellation {
                    runCatching { recognizer.close() }
                }
                val image = InputImage.fromBitmap(bitmap, 0)
                recognizer.process(image)
                    .addOnSuccessListener { visionText ->
                        runCatching { recognizer.close() }
                        if (cont.isActive) {
                            cont.resume(OcrExecutionResult.Success(extractOrderedTextFromVision(visionText)))
                        }
                    }
                    .addOnFailureListener { exc ->
                        runCatching { recognizer.close() }
                        Log.e(TAG, "mlkit_ocr_failure type=${exc::class.java.simpleName}", exc)
                        if (cont.isActive) {
                            cont.resume(
                                OcrExecutionResult.EngineFailure(
                                    exc.message?.takeIf { it.isNotBlank() } ?: exc::class.java.simpleName
                                )
                            )
                        }
                    }
            } catch (e: Exception) {
                Log.e(TAG, "mlkit_init_failure type=${e::class.java.simpleName}", e)
                if (cont.isActive) {
                    cont.resume(
                        OcrExecutionResult.EngineFailure(
                            e.message?.takeIf { it.isNotBlank() } ?: e::class.java.simpleName
                        )
                    )
                }
            }
        }
    }

    private fun extractOrderedTextFromVision(visionText: Text): String {
        val blocks = visionText.textBlocks
        if (blocks.isEmpty()) return visionText.text

        // Preserve logical visual blocks top-to-bottom / left-to-right so two-column cards stay coherent
        val orderedBlocks = blocks.sortedWith(
            compareBy<Text.TextBlock>(
                { (it.boundingBox?.top ?: Int.MAX_VALUE) / 32 },
                { it.boundingBox?.left ?: Int.MAX_VALUE }
            )
        )
        return orderedBlocks.joinToString("\n") { block ->
            val orderedLines = block.lines.sortedWith(
                compareBy<Text.Line>(
                    { it.boundingBox?.top ?: Int.MAX_VALUE },
                    { it.boundingBox?.left ?: Int.MAX_VALUE }
                )
            )
            orderedLines.joinToString("\n") { it.text.trim() }
        }.trim().ifEmpty { visionText.text }
    }

    private fun logDiagnosticsSafe(
        method: TicketExtractionMethod,
        pageCount: Int,
        pagesRendered: Int,
        nativeChars: Int,
        ocrChars: Int,
        ticket: ExtractedTicket?
    ) {
        // Privacy rule: log only structural counts and field status, NEVER PII or raw ticket strings.
        runCatching {
            val extractedFields = ticket?.fieldConfidence
                ?.filterValues { it != com.example.data.model.FieldExtractionConfidence.MISSING }
                ?.keys
                ?.sorted()
                ?: emptyList()
            val missingFields = ticket?.fieldConfidence
                ?.filterValues { it == com.example.data.model.FieldExtractionConfidence.MISSING }
                ?.keys
                ?.sorted()
                ?: emptyList()
            Log.i(
                TAG,
                "method=$method pages=$pageCount rendered=$pagesRendered nativeChars=$nativeChars ocrChars=$ocrChars extracted=$extractedFields missing=$missingFields"
            )
        }
    }
}
