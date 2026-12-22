package com.example

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import com.example.data.db.NocturneDatabase
import com.example.data.model.FieldExtractionConfidence
import com.example.data.model.TicketExtractionMethod
import com.example.data.repository.JourneyRepository
import com.example.data.repository.UserSettingsRepository
import com.example.data.ticket.PdfRenderSession
import com.example.data.ticket.TicketImportManager
import com.example.data.ticket.TicketImportResult
import com.example.data.ticket.TicketImportSourceType
import com.example.engine.TicketParser
import com.example.ui.components.SmartTicketImportSheet
import com.example.ui.theme.MyApplicationTheme
import com.example.ui.viewmodel.NocturneViewModel
import com.example.ui.viewmodel.TicketImportStage
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.Deflater

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TicketPdfImportTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var app: Application

    @Before
    fun setup() {
        app = ApplicationProvider.getApplicationContext()
        TicketImportManager.parsingTimeoutMsForTest = TicketImportManager.PARSING_TIMEOUT_MS
        TicketImportManager.ocrProcessorForTest = null
        TicketImportManager.pdfSessionFactoryForTest = null
        Robolectric.buildContentProvider(TestTicketContentProvider::class.java)
            .create("com.example.tickettest.provider")
        TestTicketContentProvider.reset()
    }

    @After
    fun tearDown() {
        TicketImportManager.parsingTimeoutMsForTest = TicketImportManager.PARSING_TIMEOUT_MS
        TicketImportManager.ocrProcessorForTest = null
        TicketImportManager.pdfSessionFactoryForTest = null
        TestTicketContentProvider.reset()
    }

    @Test
    fun `valid IRCTC PDF extracts boarding, destination, journey date, departure, train name, number, operator, and PNR`() = runBlocking {
        val pdfBytes = (
            "%PDF-1.4\n" +
                "1 0 obj << /Type /Catalog >> endobj\n" +
                "(IRCTC Electronic Reservation Slip) Tj\n" +
                "(PNR No: 452-9182341) Tj\n" +
                "(Train No./Name: 12631 / NELLAI EXPRESS) Tj\n" +
                "(Date of Journey: 20-Dec-2026) Tj\n" +
                "(Boarding Station: Chennai Egmore) Tj\n" +
                "(Resv Upto: Tirunelveli Junction) Tj\n" +
                "(Scheduled Departure: 20:10) Tj\n" +
                "(Scheduled Arrival: 06:40) Tj\n" +
                "%%EOF"
            ).toByteArray(Charsets.ISO_8859_1)

        val uri = Uri.parse("content://com.example.tickettest.provider/valid_irctc.pdf")
        TestTicketContentProvider.register(uri, "application/pdf", pdfBytes)

        val result = TicketImportManager.extractFromPdfResult(app, uri)
        assertTrue(result is TicketImportResult.Success)
        val ticket = (result as TicketImportResult.Success).ticket

        assertEquals("TRAIN", ticket.transportMode)
        assertEquals("Indian Railways / IRCTC", ticket.operator)
        assertEquals("452-9182341", ticket.pnr)
        assertEquals("12631", ticket.serviceNumber)
        assertEquals("NELLAI EXPRESS", ticket.trainName)
        assertEquals("20-Dec-2026", ticket.journeyDateStr)
        assertEquals("Chennai Egmore", ticket.origin)
        assertEquals("Tirunelveli Junction", ticket.destination)
        assertEquals("20:10", ticket.departureTimeStr)
        assertEquals("06:40", ticket.scheduledArrivalTimeStr)
        assertTrue(ticket.ambiguousFields.isEmpty())
    }

    @Test
    fun `missing destination flags ambiguity cleanly without inventing a place`() {
        val ticket = TicketParser.parse(
            "IRCTC e-Ticket PNR: 452-9182341\nTrain No./Name: 12631 / NELLAI EXPRESS\nFrom: Chennai Central\nDate of Journey: 20-Dec-2026\nDeparture: 20:10"
        )
        assertNull(ticket.destination)
        assertEquals("Chennai Central", ticket.origin)
        assertTrue(ticket.ambiguousFields.any { it.contains("Destination", ignoreCase = true) })
    }

    @Test
    fun `missing departure time flags missing field rather than copying scheduled arrival`() {
        val ticket = TicketParser.parse(
            "IRCTC PNR: 819-4401922\nTrain: 12635 Vaigai Express\nFrom: Chennai Egmore\nTo: Madurai Junction\nScheduled Arrival: 21:15"
        )
        assertEquals("Madurai Junction", ticket.destination)
        assertEquals("21:15", ticket.scheduledArrivalTimeStr)
        assertNull(ticket.departureTimeStr)
        assertTrue(ticket.ambiguousFields.any { it.contains("Departure", ignoreCase = true) })
    }

    @Test
    fun `invalid calendar date is rejected and flagged without normalizing into fake date`() {
        val ticket = TicketParser.parse(
            "IRCTC PNR: 452-9182341\nTrain: 12631 Nellai Express\nDate of Journey: 31/02/2026\nFrom: Chennai Egmore\nTo: Tirunelveli Junction\nDeparture: 20:10 Scheduled Arrival: 06:40"
        )
        assertNull(ticket.journeyDateStr)
        assertTrue(ticket.ambiguousFields.any { it.contains("Invalid journey date", ignoreCase = true) })
        assertNull(TicketParser.normalizeAndValidateDate("2026-13-45"))
    }

    @Test
    fun `malformed PDF header fails safely without crashing`() = runBlocking {
        val uri = Uri.parse("content://com.example.tickettest.provider/corrupt.pdf")
        TestTicketContentProvider.register(
            uri,
            "application/pdf",
            "CORRUPT_HEADER_DATA_NOT_A_PDF".toByteArray()
        )
        val result = TicketImportManager.extractFromPdfResult(app, uri)
        assertTrue(result is TicketImportResult.Failure)
        assertTrue((result as TicketImportResult.Failure).message.contains("Invalid or corrupted", ignoreCase = true))
    }

    @Test
    fun `empty PDF fails safely with clear message`() = runBlocking {
        val uri = Uri.parse("content://com.example.tickettest.provider/empty.pdf")
        TestTicketContentProvider.register(uri, "application/pdf", ByteArray(0), declaredSize = 0L)
        val result = TicketImportManager.extractFromPdfResult(app, uri)
        assertTrue(result is TicketImportResult.Failure)
        assertTrue((result as TicketImportResult.Failure).message.contains("empty", ignoreCase = true))
    }

    @Test
    fun `oversized PDF input is rejected before decoding`() = runBlocking {
        val uri = Uri.parse("content://com.example.tickettest.provider/huge.pdf")
        TestTicketContentProvider.register(
            uri,
            "application/pdf",
            "%PDF-1.4\n".toByteArray(),
            declaredSize = TicketImportManager.MAX_IMPORT_FILE_BYTES + 1024L
        )
        val result = TicketImportManager.extractFromPdfResult(app, uri)
        assertTrue(result is TicketImportResult.Failure)
        assertTrue((result as TicketImportResult.Failure).message.contains("15 MB limit", ignoreCase = true))
    }

    @Test
    fun `unsupported MIME file type is rejected safely`() = runBlocking {
        val uri = Uri.parse("content://com.example.tickettest.provider/archive.zip")
        TestTicketContentProvider.register(uri, "application/zip", "PK\u0003\u0004dummy".toByteArray())
        val result = TicketImportManager.extractFromPdfResult(app, uri)
        assertTrue(result is TicketImportResult.Failure)
        assertTrue((result as TicketImportResult.Failure).message.contains("Unsupported file type", ignoreCase = true))
    }

    @Test
    fun `parsing timeout guard cancels slow extraction gracefully`() = runBlocking {
        val fakeBitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        TicketImportManager.parsingTimeoutMsForTest = 60L
        TicketImportManager.ocrProcessorForTest = {
            delay(500L)
            "To: Tirunelveli Junction"
        }
        val imageFile = File(app.cacheDir, "timeout_test.png").apply {
            outputStream().use { fakeBitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        val uri = Uri.parse("content://com.example.tickettest.provider/slow.png")
        TestTicketContentProvider.register(uri, "image/png", imageFile.readBytes())
        fakeBitmap.recycle()

        val result = TicketImportManager.extractFromImageResult(app, uri)
        assertTrue(result is TicketImportResult.Failure)
        assertTrue((result as TicketImportResult.Failure).message.contains("timed out", ignoreCase = true))
    }

    @Test
    fun `editable draft fields save to Room only after explicit confirmation`() = runBlocking {
        val db = NocturneDatabase.getInstance(app)
        db.journeyDao().clearAllJourneys()
        val repo = JourneyRepository(db.journeyDao(), db.observationDao())
        var savedId = -1L

        composeRule.setContent {
            MyApplicationTheme(darkTheme = false) {
                SmartTicketImportSheet(
                    activeJourney = null,
                    defaultBufferMinutes = 20,
                    onDismiss = {},
                    onConfirmTicket = { dest, lat, lon, buf, mode, pnr, arrivalMs, origin ->
                        runBlocking {
                            savedId = repo.startNewJourney(
                                destinationName = dest,
                                destinationLat = lat,
                                destinationLon = lon,
                                wakeUpBufferMinutes = buf,
                                transportMode = mode,
                                ticketPnr = pnr,
                                scheduledArrivalTimestamp = arrivalMs,
                                originName = origin
                            )
                        }
                    },
                    initialSharedText = "IRCTC PNR: 452-9182341 Train: 12631 Nellai Express\nDate of Journey: 20-Dec-2026\nFrom: Chennai Central\nTo: Tirunelveli Junction\nDeparture: 20:10 Scheduled Arrival: 06:40"
                )
            }
        }

        composeRule.waitForIdle()
        // Nothing persisted before user clicks confirm
        assertNull(db.journeyDao().getActiveJourneyDirect())

        composeRule.onNodeWithTag("ticket_edit_destination").performScrollTo().performTextReplacement("Tirunelveli Junction")
        composeRule.onNodeWithTag("ticket_edit_journey_date").performScrollTo().performTextReplacement("21-Dec-2026")
        composeRule.onNodeWithTag("ticket_edit_departure_time").performScrollTo().performTextReplacement("20:15")
        composeRule.onNodeWithTag("ticket_edit_train_name").performScrollTo().performTextReplacement("Nellai SF Express")
        composeRule.onNodeWithTag("ticket_edit_pnr").performScrollTo().performTextReplacement("452-9999999")
        composeRule.onNodeWithTag("confirm_ticket_import_button").performScrollTo().performClick()
        composeRule.waitForIdle()

        assertTrue(savedId > 0L)
        val stored = db.journeyDao().getActiveJourneyDirect()
        assertNotNull(stored)
        assertEquals("Tirunelveli Junction", stored!!.destinationName)
        assertEquals("452-9999999", stored.ticketPnr)
        assertEquals(20, stored.wakeUpBufferMinutes)
        assertFalse(stored.alarmTriggered)
        db.journeyDao().clearAllJourneys()
    }

    @Test
    fun `compressed FlateDecode PDF extracts native ticket text cleanly without metadata noise`() = runBlocking {
        val contentOps = """
            BT
            /F1 12 Tf
            (Chennai-Tirunelveli on Thursday, 17 December 2026) Tj
            T*
            (PNR) Tj
            T*
            (9900112233) Tj
            T*
            (Travels) Tj
            T*
            (FlixBus) Tj
            T*
            (A/C Sleeper (2+1)) Tj
            T*
            (Journey Date and Time) Tj
            T*
            (17/12/2026, 07:55 PM) Tj
            T*
            (Boarding Point) Tj
            T*
            (Chennai) Tj
            T*
            (Chennai - East Tambaram) Tj
            T*
            (Dropping Point) Tj
            T*
            (Tirunelveli) Tj
            T*
            (DROPPING DATE & TIME:) Tj
            T*
            (18/12/2026, 08:00 AM) Tj
            T*
            (Seat no) Tj
            T*
            (4A) Tj
            ET
        """.trimIndent().toByteArray(Charsets.ISO_8859_1)

        val compressed = deflateBytes(contentOps)
        val out = ByteArrayOutputStream()
        out.write("%PDF-1.4\n1 0 obj << /Producer (Skia/PDF m120) /CreationDate (D:20261216000000) >> endobj\n".toByteArray(Charsets.ISO_8859_1))
        out.write("2 0 obj << /Length ${compressed.size} /Filter /FlateDecode >>\nstream\n".toByteArray(Charsets.ISO_8859_1))
        out.write(compressed)
        out.write("\nendstream\nendobj\n%%EOF".toByteArray(Charsets.ISO_8859_1))

        val uri = Uri.parse("content://com.example.tickettest.provider/compressed_flate.pdf")
        TestTicketContentProvider.register(uri, "application/pdf", out.toByteArray())

        val result = TicketImportManager.extractFromPdfResult(app, uri)
        assertTrue(result is TicketImportResult.Success)
        val ticket = (result as TicketImportResult.Success).ticket

        assertEquals(TicketExtractionMethod.PDF_NATIVE_TEXT, ticket.extractionMethod)
        assertEquals("BUS", ticket.transportMode)
        assertEquals("FlixBus", ticket.operator)
        assertEquals("A/C Sleeper (2+1)", ticket.busType)
        assertEquals("9900112233", ticket.pnr)
        assertEquals("17-Dec-2026", ticket.journeyDateStr)
        assertEquals("07:55 PM", ticket.departureTimeStr)
        assertEquals("08:00 AM", ticket.scheduledArrivalTimeStr)
        assertEquals("Chennai", ticket.origin)
        assertEquals("Chennai - East Tambaram", ticket.boardingPoint)
        assertEquals("Tirunelveli", ticket.destination)
        assertEquals("4A", ticket.seatNumber)
        assertTrue(ticket.confidenceScore >= 0.90f)
    }

    @Test
    fun `scanned image-only PDF renders white-backed bitmap and falls back to multi-page OCR`() = runBlocking {
        val observedPixelIsOpaqueWhite = mutableListOf<Boolean>()
        val renderedPages = mutableListOf<Int>()
        TicketImportManager.pdfSessionFactoryForTest = {
            object : PdfRenderSession {
                override val pageCount: Int = 2
                override fun renderPage(pageIndex: Int, maxDimensionPx: Int): Bitmap {
                    renderedPages.add(pageIndex)
                    return TicketImportManager.createWhiteBackedPageBitmap(120, 160)
                }
                override fun close() {}
            }
        }
        var pageCounter = 0
        TicketImportManager.ocrProcessorForTest = { bmp ->
            val centerPixel = bmp.getPixel(bmp.width / 2, bmp.height / 2)
            observedPixelIsOpaqueWhite.add(centerPixel == Color.WHITE)
            when (pageCounter++) {
                0 -> """
                    Chennai-Tirunelveli on Thursday, 17 December 2026
                    Travels
                    FlixBus
                    A/C Sleeper (2+1)
                    Journey Date and Time
                    17/12/2026, 07:55 PM
                    Boarding Point
                    Chennai
                    Chennai - East Tambaram (W)
                    Dropping Point
                    Tirunelveli
                    DROPPING DATE & TIME:
                    18/12/2026, 08:00 AM
                    PNR
                    9900112233
                    Seat no
                    4A
                """.trimIndent()
                else -> "Cancellation policy\nFrom 22nd Oct until 1st Nov"
            }
        }

        val dummyPdf = "%PDF-1.4\n1 0 obj << /Subtype /Image /DCTDecode /Length 4 >>\nstream\nJFIF\nendstream\n%%EOF"
            .toByteArray(Charsets.ISO_8859_1)
        val uri = Uri.parse("content://com.example.tickettest.provider/scanned_ticket.pdf")
        TestTicketContentProvider.register(uri, "application/pdf", dummyPdf)

        val result = TicketImportManager.extractFromPdfResult(app, uri)
        assertTrue(result is TicketImportResult.Success)
        val ticket = (result as TicketImportResult.Success).ticket

        assertEquals(listOf(0, 1), renderedPages)
        assertTrue(observedPixelIsOpaqueWhite.all { it })
        assertEquals(TicketExtractionMethod.PDF_OCR, ticket.extractionMethod)
        assertEquals("Tirunelveli", ticket.destination)
        assertEquals("Chennai - East Tambaram (W)", ticket.boardingPoint)
        assertEquals("17-Dec-2026", ticket.journeyDateStr)
        assertEquals("07:55 PM", ticket.departureTimeStr)
    }

    @Test
    fun `hybrid PDF combines OCR edited header banner with native body without duplicating noise`() = runBlocking {
        // Native stream omits header banner & destination; OCR recovers the rasterized header banner
        val nativeOps = """
            BT
            (Travels) Tj T*
            (FlixBus) Tj T*
            (Journey Date and Time) Tj T*
            (05/11/2026, 07:55 PM) Tj T*
            (PNR) Tj T*
            (9900112233) Tj
            ET
        """.trimIndent().toByteArray(Charsets.ISO_8859_1)
        val compressed = deflateBytes(nativeOps)
        val out = ByteArrayOutputStream()
        out.write("%PDF-1.4\n1 0 obj << /Length ${compressed.size} /Filter /FlateDecode >>\nstream\n".toByteArray(Charsets.ISO_8859_1))
        out.write(compressed)
        out.write("\nendstream\nendobj\n%%EOF".toByteArray(Charsets.ISO_8859_1))

        TicketImportManager.pdfSessionFactoryForTest = {
            object : PdfRenderSession {
                override val pageCount: Int = 1
                override fun renderPage(pageIndex: Int, maxDimensionPx: Int): Bitmap =
                    TicketImportManager.createWhiteBackedPageBitmap(100, 100)
                override fun close() {}
            }
        }
        TicketImportManager.ocrProcessorForTest = {
            """
                Chennai-Tirunelveli on Thursday, 17
                December 2026
                Boarding Point
                Chennai
                Chennai - East Tambaram (W)
                Dropping Point
                Tirunelveli
                DROPPING DATE & TIME:
                06/11/2026, 08:00 AM
            """.trimIndent()
        }

        val uri = Uri.parse("content://com.example.tickettest.provider/hybrid_bus.pdf")
        TestTicketContentProvider.register(uri, "application/pdf", out.toByteArray())

        val result = TicketImportManager.extractFromPdfResult(app, uri)
        assertTrue(result is TicketImportResult.Success)
        val ticket = (result as TicketImportResult.Success).ticket

        assertEquals(TicketExtractionMethod.PDF_HYBRID, ticket.extractionMethod)
        assertEquals("Chennai", ticket.origin)
        assertEquals("Tirunelveli", ticket.destination)
        assertEquals("Chennai - East Tambaram (W)", ticket.boardingPoint)
        assertEquals("17-Dec-2026", ticket.journeyDateStr)
        assertEquals(FieldExtractionConfidence.AMBIGUOUS, ticket.fieldConfidence["journeyDate"])
        assertTrue(ticket.ambiguousFields.any { it.contains("Multiple journey dates", ignoreCase = true) })
        assertEquals("07:55 PM", ticket.departureTimeStr)
        assertEquals("08:00 AM", ticket.scheduledArrivalTimeStr)
    }

    @Test
    fun `multi-page bus ticket ignores page 2 cancellation dates and page 3 nearby destinations`() {
        val multiPage = """
            --- PAGE 1 ---
            Chennai-Tirunelveli on Thursday, 17
            December 2026
            Ticket no
            RB00001234
            PNR
            9900112233
            Journey Date and Time
            05/11/2026, 07:55 PM
            Travels
            FlixBus
            A/C Sleeper (2+1)
            Boarding Point
            Chennai
            Chennai - East Tambaram (W)
            Dropping Point
            Tirunelveli
            Bypass Junction Opposite Stop
            DROPPING DATE & TIME:
            06/11/2026, 08:00 AM
            Passenger Name Gender Age Seat no
            Sample Passenger Female 25 4A
            --- PAGE 2 ---
            Cancellation policy
            From 22nd Oct 2026 07:55 PM Until 01 Nov 2026 07:55 PM 10% Deduction
            --- PAGE 3 ---
            Nearby destinations from Chennai
            Chennai to Kanchipuram
            Chennai to Pondicherry
        """.trimIndent()

        val ticket = TicketParser.parse(multiPage, TicketExtractionMethod.PDF_OCR)
        assertEquals("Chennai", ticket.origin)
        assertEquals("Tirunelveli", ticket.destination)
        assertEquals("Chennai - East Tambaram (W)", ticket.boardingPoint)
        assertEquals("17-Dec-2026", ticket.journeyDateStr)
        assertEquals("FlixBus", ticket.operator)
        assertEquals("A/C Sleeper (2+1)", ticket.busType)
        assertEquals("4A", ticket.seatNumber)
        assertEquals("9900112233", ticket.pnr)
        assertEquals("07:55 PM", ticket.departureTimeStr)
        assertEquals("08:00 AM", ticket.scheduledArrivalTimeStr)
    }

    @Test
    fun `supported ticket date formats and OCR date-time typos parse without substituting system date`() {
        assertEquals("17-Dec-2026", TicketParser.normalizeAndValidateDate("17 Dec 2026"))
        assertEquals("17-Dec-2026", TicketParser.normalizeAndValidateDate("17 December 2026"))
        assertEquals("17-Dec-2026", TicketParser.normalizeAndValidateDate("17-12-2026"))
        assertEquals("17-Dec-2026", TicketParser.normalizeAndValidateDate("17/12/2026"))
        assertEquals("17-Dec-2026", TicketParser.normalizeAndValidateDate("2026-12-17"))
        assertEquals("17-Dec-2026", TicketParser.normalizeAndValidateDate("17/I2/2O26"))

        val missingDateTicket = TicketParser.parse("From: Chennai\nTo: Madurai\nDeparture: 21:00")
        assertNull(missingDateTicket.journeyDateStr)
        assertEquals(FieldExtractionConfidence.MISSING, missingDateTicket.fieldConfidence["journeyDate"])

        val ocrTypoTicket = TicketParser.parse(
            "Operator: KPN Travels\nFrom: Chennai\nTo: Madurai\nJourney Date: 17/I2/2O26\nDeparture: O7:5S PM\nScheduled Arrival: O6:IO AM"
        )
        assertEquals("17-Dec-2026", ocrTypoTicket.journeyDateStr)
        assertEquals("07:55 PM", ocrTypoTicket.departureTimeStr)
        assertEquals("06:10 AM", ocrTypoTicket.scheduledArrivalTimeStr)
    }

    @Test
    fun `missing boarding point flags missing honestly without copying destination`() {
        val ticket = TicketParser.parse(
            "Travels: SETC\nTo: Madurai Junction\nJourney Date: 17-12-2026\nDeparture: 22:30"
        )
        assertEquals("Madurai Junction", ticket.destination)
        assertNull(ticket.origin)
        assertNull(ticket.boardingPoint)
        assertEquals(FieldExtractionConfidence.MISSING, ticket.fieldConfidence["boardingPoint"])
        assertEquals("22:30", ticket.departureTimeStr)
    }

    @Test
    fun `no readable info returns zero confidence and redacts contact tokens in snippet`() {
        val gibberish = TicketParser.parse("Welcome passenger sample@example.com +91 9876543210 thank you")
        assertEquals(0f, gibberish.confidenceScore)
        assertTrue(gibberish.ambiguousFields.isNotEmpty())

        val contactTicket = TicketParser.parse(
            "From: Chennai\nTo: Tirunelveli\nDeparture: 20:00\nContact: sample@example.com 9876543210"
        )
        assertFalse(contactTicket.rawTextSnippet.contains("sample@example.com"))
        assertFalse(contactTicket.rawTextSnippet.contains("9876543210"))
    }

    @Test
    fun `URI permission revocation SecurityException returns clear failure`() = runBlocking {
        val uri = Uri.parse("content://com.example.tickettest.provider/denied.pdf")
        TestTicketContentProvider.register(uri, "application/pdf", "%PDF-1.4\n%%EOF".toByteArray(), throwSecurityException = true)
        val result = TicketImportManager.extractFromPdfResult(app, uri)
        assertTrue(result is TicketImportResult.Failure)
        assertTrue((result as TicketImportResult.Failure).message.contains("Permission", ignoreCase = true))
    }

    @Test
    fun `coroutine cancellation during OCR propagates CancellationException and closes session`() = runBlocking {
        var sessionClosed = false
        TicketImportManager.pdfSessionFactoryForTest = {
            object : PdfRenderSession {
                override val pageCount: Int = 1
                override fun renderPage(pageIndex: Int, maxDimensionPx: Int): Bitmap =
                    TicketImportManager.createWhiteBackedPageBitmap(80, 80)
                override fun close() { sessionClosed = true }
            }
        }
        TicketImportManager.ocrProcessorForTest = {
            delay(1_000L)
            "From: Chennai To: Madurai"
        }
        val uri = Uri.parse("content://com.example.tickettest.provider/cancellable.pdf")
        TestTicketContentProvider.register(uri, "application/pdf", "%PDF-1.4\n1 0 obj << >> endobj\n%%EOF".toByteArray())

        val job = async {
            TicketImportManager.extractFromPdfResult(app, uri)
        }
        delay(80L)
        job.cancel()
        var caughtCancel = false
        try {
            job.await()
        } catch (_: CancellationException) {
            caughtCancel = true
        }
        assertTrue(caughtCancel)
        assertTrue(sessionClosed)
    }

    @Test
    fun `sanitised bus ticket populates editable UI draft fields cleanly`() {
        val busTicketText = """
            Chennai-Tirunelveli on Thursday, 17
            December 2026
            Journey Date and Time
            17/12/2026, 07:55 PM
            Travels
            FlixBus
            A/C Sleeper (2+1)
            Boarding Point
            Chennai
            Chennai - East Tambaram (W)
            Dropping Point
            Tirunelveli
            DROPPING DATE & TIME:
            18/12/2026, 08:00 AM
            PNR
            9900112233
            Seat no
            4A
        """.trimIndent()

        composeRule.setContent {
            MyApplicationTheme(darkTheme = false) {
                SmartTicketImportSheet(
                    activeJourney = null,
                    defaultBufferMinutes = 20,
                    onDismiss = {},
                    onConfirmTicket = { _, _, _, _, _, _, _, _ -> },
                    initialSharedText = busTicketText
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("ticket_edit_destination").performScrollTo().assertTextContains("Tirunelveli")
        composeRule.onNodeWithTag("ticket_edit_origin").performScrollTo().assertTextContains("Chennai")
        composeRule.onNodeWithTag("ticket_edit_boarding_point").performScrollTo().assertTextContains("Chennai - East Tambaram (W)")
        composeRule.onNodeWithTag("ticket_edit_journey_date").performScrollTo().assertTextContains("17-Dec-2026")
        composeRule.onNodeWithTag("ticket_edit_departure_time").performScrollTo().assertTextContains("07:55 PM")
        composeRule.onNodeWithTag("ticket_edit_bus_type").performScrollTo().assertTextContains("A/C Sleeper (2+1)")
        composeRule.onNodeWithTag("ticket_edit_seat").performScrollTo().assertTextContains("4A")
        composeRule.onNodeWithTag("ticket_edit_operator").performScrollTo().assertTextContains("FlixBus")
        composeRule.onNodeWithTag("ticket_edit_pnr").performScrollTo().assertTextContains("9900112233")
        composeRule.onNodeWithTag("ticket_edit_arrival").performScrollTo().assertTextContains("08:00 AM")
    }

    @Test
    fun `generic headings GST clauses passenger counts and JOURNEY keyword are rejected semantically`() {
        val noisyBusText = """
            Payment Summary
            From: (inclusive of GST)
            To: Ticket Information
            Boarding Point
            9, Chennai
            Dropping Point
            Booking Details
            Service No: JOURNEY
            Bus No: BUS
            Train Name: TRAVEL
            Booked on: 15/12/2026, 04:15 PM
            07:25 PM
            Booking Date: 15-Dec-2026
            Total Fare Rs. 1250 (inclusive of GST)
            Terms and Conditions
        """.trimIndent()

        val ticket = TicketParser.parse(noisyBusText, TicketExtractionMethod.PDF_OCR)

        assertNull(ticket.origin)
        assertNull(ticket.destination)
        assertNull(ticket.boardingPoint)
        assertNull(ticket.serviceNumber)
        assertNull(ticket.trainName)
        assertNull(ticket.journeyDateStr) // Booking Date is NOT Journey Date
        assertEquals("07:25 PM", ticket.departureTimeStr)
        assertEquals(FieldExtractionConfidence.PARTIAL, ticket.fieldConfidence["departureTime"])
        assertEquals(FieldExtractionConfidence.MISSING, ticket.fieldConfidence["destination"])
        assertEquals(FieldExtractionConfidence.MISSING, ticket.fieldConfidence["origin"])
        assertTrue("Confidence must reflect low reliability (< 0.40), was ${ticket.confidenceScore}", ticket.confidenceScore < 0.40f)
        assertTrue(ticket.ambiguousFields.isNotEmpty())
    }

    @Test
    fun `booking payment and issue dates do not override journey date and conflicting journey dates stay ambiguous`() {
        val bookingVsJourney = """
            Booking Date: 10-Dec-2026
            Payment Date: 10/12/2026
            Issue Date: 11-12-2026
            From: Chennai Central
            To: Madurai Mattuthavani
            Journey Date: 23-Dec-2026
            Departure Time: 21:15
            Arrival Time: 05:30
        """.trimIndent()

        val parsed = TicketParser.parse(bookingVsJourney, TicketExtractionMethod.PDF_NATIVE_TEXT)
        assertEquals("23-Dec-2026", parsed.journeyDateStr)
        assertEquals(FieldExtractionConfidence.HIGH, parsed.fieldConfidence["journeyDate"])
        assertEquals("21:15", parsed.departureTimeStr)
        assertEquals(FieldExtractionConfidence.HIGH, parsed.fieldConfidence["departureTime"])

        val conflictingDates = """
            Chennai-Madurai on Wednesday, 23 December 2026
            From: Chennai
            To: Madurai
            Journey Date: 25-Dec-2026
            Departure Time: 07:25 PM
        """.trimIndent()

        val conflicted = TicketParser.parse(conflictingDates, TicketExtractionMethod.PDF_OCR)
        assertEquals(FieldExtractionConfidence.AMBIGUOUS, conflicted.fieldConfidence["journeyDate"])
        assertTrue(conflicted.ambiguousFields.any { it.contains("Multiple journey dates", ignoreCase = true) })
        assertTrue("Conflicted ticket cannot be 100% confident", conflicted.confidenceScore <= 0.84f)
    }

    @Test
    fun `multi-line split OCR preserves legitimate multi-word Indian stations and calibrates OCR ceiling`() {
        val multiLineIndianStations = """
            Service Number
            TN01N9921
            Operator
            SETC Express
            From
            Kilambakkam Bus Terminus
            To
            Vannarpettai Tirunelveli
            Boarding Point
            Chennai - East Tambaram (W)
            100 Feet Road, Indiranagar
            Journey Date
            23 December 2026
            Departure Time
            07:25 PM
            Scheduled Arrival
            06:30 AM
            PNR No
            RB88224411
        """.trimIndent()

        val ocrTicket = TicketParser.parse(multiLineIndianStations, TicketExtractionMethod.PDF_OCR)
        assertEquals("TN01N9921", ocrTicket.serviceNumber)
        assertEquals("SETC Express", ocrTicket.operator)
        assertEquals("Kilambakkam Bus Terminus", ocrTicket.origin)
        assertEquals("Vannarpettai Tirunelveli", ocrTicket.destination)
        assertEquals("100 Feet Road, Indiranagar", ocrTicket.boardingPoint)
        assertEquals("23-Dec-2026", ocrTicket.journeyDateStr)
        assertEquals("07:25 PM", ocrTicket.departureTimeStr)
        assertEquals("06:30 AM", ocrTicket.scheduledArrivalTimeStr)
        assertEquals(FieldExtractionConfidence.HIGH, ocrTicket.fieldConfidence["destination"])
        assertEquals(FieldExtractionConfidence.HIGH, ocrTicket.fieldConfidence["departureTime"])
        assertTrue("OCR extraction should be >= 0.85 and <= 0.94", ocrTicket.confidenceScore in 0.85f..0.94f)
    }

    @Test
    fun `verification UI surfaces unreliable warning and estimated time confirmation for noisy ticket`() {
        val unreliableText = """
            Ticket Information
            From: (inclusive of GST)
            To: Booking Details
            Boarding Point
            9, Chennai
            Service No: JOURNEY
            07:25 PM
        """.trimIndent()

        composeRule.setContent {
            MyApplicationTheme(darkTheme = false) {
                SmartTicketImportSheet(
                    activeJourney = null,
                    defaultBufferMinutes = 20,
                    onDismiss = {},
                    onConfirmTicket = { _, _, _, _, _, _, _, _ -> },
                    initialSharedText = unreliableText
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("ticket_extraction_confidence_status").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Low confidence", substring = true).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("ticket_unreliable_extraction_status").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Departure time (estimated — confirm required)").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("ticket_edit_destination").performScrollTo().assertTextContains("e.g. Tirunelveli Junction")
        composeRule.onNodeWithTag("ticket_edit_departure_time").performScrollTo().assertTextContains("07:25 PM")
    }

    @Test
    fun `DEF-P10 multi-page bus OCR ticket A strips pin prefix ignores redRail promo isolates page 1 and extracts 8UB berth`() = runBlocking {
        val dummyPdf = ("%PDF-1.4\n1 0 obj << /Type /Catalog >> endobj\n" + " ".repeat(200) + "\n%%EOF")
            .toByteArray(Charsets.ISO_8859_1)

        var callIdx = 0
        val pages = listOf(
            """
                Hey Passenger One,
                Thank you for booking your bus ticket with redBus. Here are the ticket details for your upcoming trip from Chennai to Tirunelveli on Wednesday, 23 December 2026
                Ticket Details
                Journey Date and Time
                23/12/2026, 07:25 PM
                Travels
                PLR TRAVELS
                A/C Sleeper (2+1)
                Ticket Price
                Rs. 5877.9
                (inclusive of GST)
                Boarding Point
                Chennai
                Tambaram Hindu Mission Hospital Opp
                Dropping Point
                9 Tirunelveli
                North Bypass Road Next To Hotel Apple Tree
                DROPPING DATE & TIME:
                24/12/2026, 04:50 AM
                Passenger Details
                Seat no
                Passenger One
                20Yrs, MALE
                8UB
                Passenger Two
                19Yrs, FEMALE
                9UB
                Ticket Information
                Chennai-Tirunelveli on Wednesday, 23 December 2026
                Ticket Number: TKT000123 | PNR No: TESTPNR001
                redRail USE CODE: RAIL100 and save on train tickets!
            """.trimIndent(),
            """
                Cancellation policy
                From 23rd Dec 02:45 PM Until 23rd Dec 06:45 PM
                Rs. 5038(90%)
            """.trimIndent(),
            """
                Terms and conditions
                1. redBus is an online ticketing platform.
            """.trimIndent()
        )
        TicketImportManager.pdfSessionFactoryForTest = {
            object : PdfRenderSession {
                override val pageCount: Int = pages.size
                override fun renderPage(pageIndex: Int, maxDimensionPx: Int): Bitmap =
                    TicketImportManager.createWhiteBackedPageBitmap(80, 80)
                override fun close() {}
            }
        }
        TicketImportManager.ocrProcessorForTest = {
            pages.getOrElse(callIdx++) { "" }
        }

        val uri = Uri.parse("content://com.example.tickettest.provider/bus_ticket_a_multipage.pdf")
        TestTicketContentProvider.register(uri, "application/pdf", dummyPdf)

        val result = TicketImportManager.extractFromPdfResult(app, uri)
        assertTrue(result is TicketImportResult.Success)
        val ticket = (result as TicketImportResult.Success).ticket

        assertEquals(TicketExtractionMethod.PDF_OCR, ticket.extractionMethod)
        assertEquals("BUS", ticket.transportMode)
        assertEquals("Chennai", ticket.origin)
        assertEquals("Tirunelveli", ticket.destination)
        assertEquals("Tambaram Hindu Mission Hospital Opp", ticket.boardingPoint)
        assertEquals("23-Dec-2026", ticket.journeyDateStr)
        assertEquals("07:25 PM", ticket.departureTimeStr)
        assertEquals("04:50 AM", ticket.scheduledArrivalTimeStr)
        assertEquals("8UB", ticket.seatNumber)
        assertEquals("PLR TRAVELS", ticket.operator)
        assertEquals("TESTPNR001", ticket.pnr)
    }

    @Test
    fun `DEF-P10 incomplete native text with Railway landmark and Until cancellation noise triggers OCR and stays BUS`() = runBlocking {
        // Simulates native PDF stream where Page 1 labels are partial/corrupted while Page 2 has cancellation text
        val nativeOps = """
            BT
            (Travels) Tj T*
            (FlixBus) Tj T*
            (A/C) Tj T*
            (Opposite to Tambaram Railway Station) Tj T*
            (05/11/2026, 07:55 PM) Tj T*
            (Cancellation policy) Tj T*
            (From 22nd Oct 05:50 PM Until 1st Nov 05:50 PM) Tj
            ET
        """.trimIndent().toByteArray(Charsets.ISO_8859_1)
        val compressed = deflateBytes(nativeOps)
        val out = ByteArrayOutputStream()
        out.write("%PDF-1.4\n1 0 obj << /Length ${compressed.size} /Filter /FlateDecode >>\nstream\n".toByteArray(Charsets.ISO_8859_1))
        out.write(compressed)
        out.write("\nendstream\nendobj\n%%EOF".toByteArray(Charsets.ISO_8859_1))

        var ocrCalled = false
        TicketImportManager.pdfSessionFactoryForTest = {
            object : PdfRenderSession {
                override val pageCount: Int = 2
                override fun renderPage(pageIndex: Int, maxDimensionPx: Int): Bitmap =
                    TicketImportManager.createWhiteBackedPageBitmap(80, 80)
                override fun close() {}
            }
        }
        TicketImportManager.ocrProcessorForTest = {
            ocrCalled = true
            """
                Chennai-Tirunelveli on Thursday, 17 December 2026
                Journey Date and Time
                05/11/2026, 07:55 PM
                Travels
                FlixBus
                A/C
                Sleeper (2+1)
                Boarding Point
                Chennai
                Chennai - East Tambaram (W)
                Infront of MCC College, Opposite to Tambaram Railway Station
                Dropping Point
                Tirunelveli
                Opposite to Vannarapattai Hotel
                DROPPING DATE & TIME:
                06/11/2026, 08:00 AM
                PNR No: TESTPNR002
                redRail USE CODE: RAIL100
            """.trimIndent()
        }

        val uri = Uri.parse("content://com.example.tickettest.provider/bus_ticket_b_hybrid.pdf")
        TestTicketContentProvider.register(uri, "application/pdf", out.toByteArray())

        val result = TicketImportManager.extractFromPdfResult(app, uri)
        assertTrue(result is TicketImportResult.Success)
        val ticket = (result as TicketImportResult.Success).ticket

        assertTrue("OCR fallback must trigger when native stream lacks valid origin/destination/PNR", ocrCalled)
        assertEquals("BUS", ticket.transportMode)
        assertEquals("Chennai", ticket.origin)
        assertEquals("Tirunelveli", ticket.destination)
        assertEquals("Chennai - East Tambaram (W)", ticket.boardingPoint)
        assertEquals("08:00 AM", ticket.scheduledArrivalTimeStr)
        assertEquals("A/C Sleeper (2+1)", ticket.busType)
        assertEquals("TESTPNR002", ticket.pnr)
    }

    @Test
    fun `DEF-P10 generic Railway or Until words never pass semantic place validation or preset lookup`() {
        assertNull(TicketParser.validatePlaceCandidate("Until"))
        assertNull(TicketParser.validatePlaceCandidate("Railway"))
        assertNull(TicketParser.validatePlaceCandidate("Railway Station"))
        assertNull(TicketParser.validatePlaceCandidate("9 Tirunelveli"))
        assertNotNull(TicketParser.validatePlaceCandidate("Tambaram Railway Station"))
        assertNotNull(TicketParser.validatePlaceCandidate("New Delhi Railway Station"))

        // Verify SmartTicketImportSheet does NOT auto-assign "New Delhi Railway Station" for generic "Railway"
        composeRule.setContent {
            MyApplicationTheme(darkTheme = false) {
                SmartTicketImportSheet(
                    activeJourney = null,
                    defaultBufferMinutes = 15,
                    onDismiss = {},
                    onConfirmTicket = { _, _, _, _, _, _, _, _ -> },
                    initialSharedText = "To: Railway\nFrom: Until"
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("New Delhi Railway Station", substring = true).assertDoesNotExist()
    }

    @Test
    fun `image picker URI stages once via ContentResolver before bitmap decoding and OCR`() = runBlocking {
        val pngBytes = ByteArrayOutputStream().apply {
            val bmp = Bitmap.createBitmap(120, 120, Bitmap.Config.ARGB_8888).apply {
                eraseColor(Color.WHITE)
            }
            bmp.compress(Bitmap.CompressFormat.PNG, 100, this)
            bmp.recycle()
        }.toByteArray()

        val uri = Uri.parse("content://com.example.tickettest.provider/single_use_img.png")
        TestTicketContentProvider.register(
            uri = uri,
            mime = "image/png",
            bytes = pngBytes,
            singleUseOnly = true
        )
        TicketImportManager.ocrProcessorForTest = {
            "KPN Travels\nFrom: Chennai To: Tirunelveli\nDeparture: 09:30 PM Scheduled Arrival: 06:00 AM\nPNR: KP998811"
        }

        val result = TicketImportManager.extractFromImageResult(app, uri)
        assertTrue("Expected Success even on single-open ContentProvider URI, got $result", result is TicketImportResult.Success)
        val ticket = (result as TicketImportResult.Success).ticket
        assertEquals(TicketExtractionMethod.IMAGE_OCR, ticket.extractionMethod)
        assertEquals("Tirunelveli", ticket.destination)
        assertEquals(1, TestTicketContentProvider.openCountFor(uri))
        assertTrue(
            "Staged temp files must be cleaned up after extraction",
            app.cacheDir.listFiles()?.none { it.name.startsWith("ticket_staged_") } ?: true
        )
    }

    @Test
    fun `ViewModel preserves picked URI and completed draft across recompositions and picker cancel`() {
        val pngBytes = ByteArrayOutputStream().apply {
            val bmp = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888).apply {
                eraseColor(Color.WHITE)
            }
            bmp.compress(Bitmap.CompressFormat.PNG, 100, this)
            bmp.recycle()
        }.toByteArray()

        val imageUri = Uri.parse("content://com.example.tickettest.provider/vm_img.png")
        TestTicketContentProvider.register(
            uri = imageUri,
            mime = "image/png",
            bytes = pngBytes,
            singleUseOnly = true
        )
        TicketImportManager.ocrProcessorForTest = {
            "From: Bengaluru To: Madurai\nDeparture: 10:15 PM Arrival: 06:30 AM\nPNR: BUS774411"
        }

        val db = NocturneDatabase.getInstance(app)
        val vm = NocturneViewModel(
            context = app,
            journeyRepo = JourneyRepository(db.journeyDao(), db.observationDao(), db.persistedRouteDao()),
            settingsRepo = UserSettingsRepository(app)
        )

        var recompositionTrigger by mutableIntStateOf(0)
        composeRule.setContent {
            val importState by vm.ticketImportState.collectAsState()
            @Suppress("UNUSED_VARIABLE")
            val tick = recompositionTrigger
            MyApplicationTheme(darkTheme = false) {
                if (importState.isSheetOpen) {
                    SmartTicketImportSheet(
                        activeJourney = null,
                        importState = importState,
                        onRawTextChange = vm::onTicketRawTextChanged,
                        onExtractText = vm::extractTicketFromRawText,
                        onBackToInput = vm::backToTicketInput,
                        onDismiss = { vm.closeTicketImportSheet() },
                        onConfirmTicket = { _, _, _, _, _, _, _, _ -> }
                    )
                }
            }
        }

        vm.openTicketImportSheet()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("smart_ticket_import_sheet").assertIsDisplayed()

        // Null URI cancellation must keep the sheet open without wiping state
        vm.handlePickedTicketUri(null, TicketImportSourceType.IMAGE)
        assertTrue(vm.ticketImportState.value.isSheetOpen)

        // Pick image URI -> must complete staging then extraction -> survive recomposition
        vm.handlePickedTicketUri(imageUri, TicketImportSourceType.IMAGE)
        val deadline = System.currentTimeMillis() + 10_000L
        while (vm.ticketImportState.value.stage != TicketImportStage.REVIEW &&
            vm.ticketImportState.value.stage != TicketImportStage.ERROR &&
            System.currentTimeMillis() < deadline
        ) {
            ShadowLooper.idleMainLooper()
            Thread.sleep(20)
        }
        ShadowLooper.idleMainLooper()
        composeRule.waitForIdle()

        val stateAfterPick = vm.ticketImportState.value
        assertEquals(TicketImportStage.REVIEW, stateAfterPick.stage)
        assertEquals(imageUri, stateAfterPick.selectedUri)
        assertEquals("Madurai", stateAfterPick.extractedTicket?.destination)

        // Force parent recomposition — selectedUri and draft destination must not clear
        recompositionTrigger++
        composeRule.waitForIdle()
        assertEquals(imageUri, vm.ticketImportState.value.selectedUri)
        composeRule.onNodeWithTag("ticket_edit_destination").performScrollTo().assertTextContains("Madurai")
    }

    @Test
    fun `ViewModel handlePickedTicketUri processes PDF URI end-to-end before extraction`() {
        val pdfBytes = (
            "%PDF-1.4\n" +
                "1 0 obj << /Type /Catalog >> endobj\n" +
                "(IRCTC Electronic Reservation Slip) Tj\n" +
                "(PNR No: 412-9018231) Tj\n" +
                "(Train No./Name: 12631 / NELLAI EXPRESS) Tj\n" +
                "(Date of Journey: 23-Dec-2026) Tj\n" +
                "(Boarding Station: Chennai Central) Tj\n" +
                "(Resv Upto: Tirunelveli Junction) Tj\n" +
                "(Scheduled Departure: 20:10) Tj\n" +
                "(Scheduled Arrival: 06:40) Tj\n" +
                "%%EOF"
            ).toByteArray(Charsets.ISO_8859_1)
        val pdfUri = Uri.parse("content://com.example.tickettest.provider/vm_ticket.pdf")
        TestTicketContentProvider.register(
            uri = pdfUri,
            mime = "application/pdf",
            bytes = pdfBytes,
            singleUseOnly = true
        )

        val db = NocturneDatabase.getInstance(app)
        val vm = NocturneViewModel(
            context = app,
            journeyRepo = JourneyRepository(db.journeyDao(), db.observationDao(), db.persistedRouteDao()),
            settingsRepo = UserSettingsRepository(app)
        )

        vm.handlePickedTicketUri(pdfUri, TicketImportSourceType.PDF)
        val deadline = System.currentTimeMillis() + 10_000L
        while (vm.ticketImportState.value.stage != TicketImportStage.REVIEW &&
            vm.ticketImportState.value.stage != TicketImportStage.ERROR &&
            System.currentTimeMillis() < deadline
        ) {
            ShadowLooper.idleMainLooper()
            Thread.sleep(20)
        }
        ShadowLooper.idleMainLooper()

        val state = vm.ticketImportState.value
        assertEquals("Unexpected state=${state.stage} error=${state.errorMessage}", TicketImportStage.REVIEW, state.stage)
        assertEquals(pdfUri, state.selectedUri)
        assertEquals("Tirunelveli Junction", state.extractedTicket?.destination)
        assertEquals(1, TestTicketContentProvider.openCountFor(pdfUri))
    }

    @Test
    fun `shared ticket URI propagates via ViewModel without losing sheet state`() {
        val pdfBytes = (
            "%PDF-1.4\n" +
                "1 0 obj << /Type /Catalog >> endobj\n" +
                "(IRCTC Electronic Reservation Slip) Tj\n" +
                "(PNR No: 881-2201928) Tj\n" +
                "(Train No./Name: 12633 / KANYAKUMARI EXPRESS) Tj\n" +
                "(Date of Journey: 23-Dec-2026) Tj\n" +
                "(Boarding Station: Chennai Egmore) Tj\n" +
                "(Resv Upto: Madurai Junction) Tj\n" +
                "(Scheduled Departure: 17:20) Tj\n" +
                "(Scheduled Arrival: 01:10) Tj\n" +
                "%%EOF"
            ).toByteArray(Charsets.ISO_8859_1)
        val sharedUri = Uri.parse("content://com.example.tickettest.provider/shared_ticket.pdf")
        TestTicketContentProvider.register(sharedUri, "application/pdf", pdfBytes, singleUseOnly = true)

        val db = NocturneDatabase.getInstance(app)
        val vm = NocturneViewModel(
            context = app,
            journeyRepo = JourneyRepository(db.journeyDao(), db.observationDao(), db.persistedRouteDao()),
            settingsRepo = UserSettingsRepository(app)
        )

        vm.handleIncomingShareTicket(sharedText = null, sharedUri = sharedUri, sharedMime = "application/pdf")
        val deadline = System.currentTimeMillis() + 10_000L
        while (vm.ticketImportState.value.stage != TicketImportStage.REVIEW &&
            vm.ticketImportState.value.stage != TicketImportStage.ERROR &&
            System.currentTimeMillis() < deadline
        ) {
            ShadowLooper.idleMainLooper()
            Thread.sleep(20)
        }
        ShadowLooper.idleMainLooper()

        val state = vm.ticketImportState.value
        assertTrue(state.isSheetOpen)
        assertEquals("Unexpected state=${state.stage} error=${state.errorMessage}", TicketImportStage.REVIEW, state.stage)
        assertEquals(sharedUri, state.selectedUri)
        assertEquals("Madurai Junction", state.extractedTicket?.destination)
    }

    private fun deflateBytes(input: ByteArray): ByteArray {
        val deflater = Deflater()
        deflater.setInput(input)
        deflater.finish()
        val out = ByteArrayOutputStream(input.size)
        val buf = ByteArray(1024)
        while (!deflater.finished()) {
            val count = deflater.deflate(buf)
            out.write(buf, 0, count)
        }
        deflater.end()
        return out.toByteArray()
    }

    class TestTicketContentProvider : ContentProvider() {
        companion object {
            private val store = mutableMapOf<String, Entry>()
            private val openCounts = mutableMapOf<String, Int>()

            data class Entry(
                val mime: String,
                val bytes: ByteArray,
                val declaredSize: Long?,
                val throwSecurityException: Boolean = false,
                val singleUseOnly: Boolean = false
            )

            fun register(
                uri: Uri,
                mime: String,
                bytes: ByteArray,
                declaredSize: Long? = bytes.size.toLong(),
                throwSecurityException: Boolean = false,
                singleUseOnly: Boolean = false
            ) {
                store[uri.toString()] = Entry(mime, bytes, declaredSize, throwSecurityException, singleUseOnly)
                openCounts[uri.toString()] = 0
            }

            fun openCountFor(uri: Uri): Int = openCounts[uri.toString()] ?: 0

            fun reset() {
                store.clear()
                openCounts.clear()
            }
        }

        override fun onCreate(): Boolean = true

        override fun getType(uri: Uri): String? = store[uri.toString()]?.mime

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?
        ): Cursor {
            val entry = store[uri.toString()]
            val cursor = MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE))
            if (entry != null) {
                cursor.addRow(arrayOf<Any?>(uri.lastPathSegment ?: "ticket.pdf", entry.declaredSize))
            }
            return cursor
        }

        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
            val key = uri.toString()
            val entry = store[key] ?: return null
            if (entry.throwSecurityException) {
                throw SecurityException("Permission revoked for $uri")
            }
            val nextCount = (openCounts[key] ?: 0) + 1
            openCounts[key] = nextCount
            if (entry.singleUseOnly && nextCount > 1) {
                throw SecurityException("Transient single-use URI permission already consumed for $uri")
            }
            val ctx = context ?: return null
            val out = File.createTempFile("provider_test_", ".bin", ctx.cacheDir)
            out.writeBytes(entry.bytes)
            return ParcelFileDescriptor.open(out, ParcelFileDescriptor.MODE_READ_ONLY)
        }

        override fun openAssetFile(uri: Uri, mode: String) =
            openFile(uri, mode)?.let { android.content.res.AssetFileDescriptor(it, 0, android.content.res.AssetFileDescriptor.UNKNOWN_LENGTH) }

        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
    }
}
