package com.example.data.ticket

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import com.example.data.model.ExtractedTicket
import com.example.engine.TicketParser
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.File
import java.io.FileOutputStream
import java.io.InputStreamReader
import kotlin.coroutines.resume
import kotlin.math.min

sealed class TicketImportResult {
    data class Success(val ticket: ExtractedTicket) : TicketImportResult()
    data class Failure(val message: String) : TicketImportResult()
}

object TicketImportManager {
    const val MAX_IMPORT_FILE_BYTES: Long = 15L * 1024L * 1024L // 15 MB safety guard
    private const val MAX_RENDER_DIMENSION_PX = 1800

    /**
     * Validates and extracts ticket metadata from a PDF URI.
     * Enforces size limits, %PDF header validation, bounded OOM-safe page rendering,
     * and guaranteed temporary file cleanup.
     */
    suspend fun extractFromPdfResult(context: Context, pdfUri: Uri): TicketImportResult = withContext(Dispatchers.IO) {
        var tempFile: File? = null
        var pfd: ParcelFileDescriptor? = null
        var renderer: PdfRenderer? = null
        val stringBuilder = StringBuilder()

        try {
            val mime = runCatching { context.contentResolver.getType(pdfUri) }.getOrNull()
            if (mime != null && !mime.contains("pdf", ignoreCase = true) && !mime.equals("application/octet-stream", ignoreCase = true)) {
                return@withContext TicketImportResult.Failure(
                    "Unsupported file type ($mime). Please choose a PDF ticket."
                )
            }

            val declaredSize = queryContentSizeBytes(context, pdfUri)
            if (declaredSize != null && declaredSize > MAX_IMPORT_FILE_BYTES) {
                return@withContext TicketImportResult.Failure(
                    "PDF exceeds the 15 MB limit. Try taking a cropped screenshot of the ticket instead."
                )
            }
            if (declaredSize == 0L) {
                return@withContext TicketImportResult.Failure("Selected PDF file is empty.")
            }

            // Copy bounded stream once into private cache so we can verify %PDF header and pass seekable FD to PdfRenderer
            tempFile = File.createTempFile("ticket_pdf_temp", ".pdf", context.cacheDir)
            var totalBytes = 0L
            val header = ByteArray(5)
            var headerLen = 0

            val opened = context.contentResolver.openInputStream(pdfUri)
                ?: return@withContext TicketImportResult.Failure("Unable to open the selected PDF file.")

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
                            return@withContext TicketImportResult.Failure(
                                "PDF exceeds the 15 MB limit. Try a smaller file or screenshot."
                            )
                        }
                        output.write(buf, 0, read)
                    }
                }
            }

            if (totalBytes < 8L || !String(header, 0, headerLen, Charsets.US_ASCII).startsWith("%PDF")) {
                return@withContext TicketImportResult.Failure(
                    "Invalid or corrupted PDF file. Ensure the document starts with a valid PDF header."
                )
            }

            // 1. Direct PDF string literal scan (helpful for digital e-tickets without OCR)
            BufferedReader(InputStreamReader(tempFile.inputStream(), Charsets.ISO_8859_1)).use { reader ->
                val regex = Regex("\\((.*?)\\)")
                val buffer = CharArray(4096)
                var charsRead: Int
                while (reader.read(buffer).also { charsRead = it } != -1 && stringBuilder.length < 8000) {
                    val chunk = String(buffer, 0, charsRead)
                    regex.findAll(chunk).forEach { match ->
                        val text = match.groupValues[1]
                        if (text.length > 2 && text.any { it.isLetter() }) {
                            stringBuilder.append(text).append(" ")
                        }
                    }
                }
            }

            // 2. Render first page bounded to <= 1800px and run offline ML Kit OCR if stream text was sparse
            if (stringBuilder.length < 50) {
                pfd = ParcelFileDescriptor.open(tempFile, ParcelFileDescriptor.MODE_READ_ONLY)
                renderer = PdfRenderer(pfd)
                if (renderer.pageCount <= 0) {
                    return@withContext TicketImportResult.Failure("This PDF contains no readable pages.")
                }
                val page = renderer.openPage(0)
                val maxDim = maxOf(page.width, page.height).coerceAtLeast(1)
                val scale = min(MAX_RENDER_DIMENSION_PX.toFloat() / maxDim.toFloat(), 2.0f).coerceAtLeast(0.5f)
                val renderW = (page.width * scale).toInt().coerceIn(64, MAX_RENDER_DIMENSION_PX)
                val renderH = (page.height * scale).toInt().coerceIn(64, MAX_RENDER_DIMENSION_PX)
                val bitmap = Bitmap.createBitmap(renderW, renderH, Bitmap.Config.ARGB_8888)
                try {
                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    page.close()
                    val ocrText = runMlKitOcr(bitmap)
                    if (ocrText.isNotBlank()) {
                        stringBuilder.append("\n").append(ocrText)
                    }
                } finally {
                    bitmap.recycle()
                }
            }

            val raw = stringBuilder.toString().trim()
            if (raw.isEmpty()) {
                return@withContext TicketImportResult.Failure(
                    "No readable text found in this PDF. Try pasting the booking text or selecting a clearer page."
                )
            }
            TicketImportResult.Success(TicketParser.parse(raw))
        } catch (oom: OutOfMemoryError) {
            TicketImportResult.Failure("PDF page resolution is too large for device memory.")
        } catch (se: SecurityException) {
            TicketImportResult.Failure("Permission to read the selected PDF expired or was denied.")
        } catch (e: Exception) {
            TicketImportResult.Failure(
                "Could not read PDF ticket (${e.message ?: "unrecognized format"})."
            )
        } finally {
            try { renderer?.close() } catch (_: Exception) {}
            try { pfd?.close() } catch (_: Exception) {}
            tempFile?.delete()
        }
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
        var bitmap: Bitmap? = null
        try {
            val mime = runCatching { context.contentResolver.getType(imageUri) }.getOrNull()
            if (mime != null && !mime.startsWith("image/", ignoreCase = true) && !mime.equals("application/octet-stream", ignoreCase = true)) {
                return@withContext TicketImportResult.Failure(
                    "Unsupported file type ($mime). Please choose a PNG, JPG, or screenshot image."
                )
            }

            val declaredSize = queryContentSizeBytes(context, imageUri)
            if (declaredSize != null && declaredSize > MAX_IMPORT_FILE_BYTES) {
                return@withContext TicketImportResult.Failure(
                    "Image exceeds the 15 MB limit. Please crop or compress the screenshot."
                )
            }
            if (declaredSize == 0L) {
                return@withContext TicketImportResult.Failure("Selected image file is empty.")
            }

            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            val boundsStream = context.contentResolver.openInputStream(imageUri)
                ?: return@withContext TicketImportResult.Failure("Unable to open selected image.")
            boundsStream.use { BitmapFactory.decodeStream(it, null, boundsOpts) }

            if (boundsOpts.outWidth <= 0 || boundsOpts.outHeight <= 0) {
                return@withContext TicketImportResult.Failure(
                    "Unsupported or corrupted image file."
                )
            }

            val sampleSize = calculateInSampleSize(boundsOpts.outWidth, boundsOpts.outHeight, MAX_RENDER_DIMENSION_PX)
            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            val decodeStream = context.contentResolver.openInputStream(imageUri)
                ?: return@withContext TicketImportResult.Failure("Unable to decode image.")
            bitmap = decodeStream.use { BitmapFactory.decodeStream(it, null, decodeOpts) }
                ?: return@withContext TicketImportResult.Failure("Could not decode image pixels.")

            val ocrText = runMlKitOcr(bitmap)
            if (ocrText.isBlank()) {
                return@withContext TicketImportResult.Failure(
                    "No readable ticket text detected in image. Ensure stations or PNR are clearly visible."
                )
            }
            TicketImportResult.Success(TicketParser.parse(ocrText))
        } catch (oom: OutOfMemoryError) {
            TicketImportResult.Failure("Image is too large to process safely in memory.")
        } catch (se: SecurityException) {
            TicketImportResult.Failure("Permission to read the selected image expired or was denied.")
        } catch (e: Exception) {
            TicketImportResult.Failure(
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
        return TicketParser.parse(rawText)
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

    private suspend fun runMlKitOcr(bitmap: Bitmap): String = suspendCancellableCoroutine { cont ->
        try {
            val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
            val image = InputImage.fromBitmap(bitmap, 0)
            recognizer.process(image)
                .addOnSuccessListener { visionText ->
                    cont.resume(visionText.text)
                }
                .addOnFailureListener {
                    cont.resume("")
                }
        } catch (e: Exception) {
            cont.resume("")
        }
    }
}
