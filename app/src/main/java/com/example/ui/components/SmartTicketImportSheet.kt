package com.example.ui.components

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Image
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.model.DestinationSuggestion
import com.example.data.model.ExtractedTicket
import com.example.data.model.JourneyEntity
import com.example.data.repository.RoutingRepository
import com.example.data.ticket.TicketImportManager
import com.example.data.ticket.TicketImportResult
import com.example.engine.GeoMath
import com.example.engine.TicketParser
import com.example.ui.theme.NocturneNumericTypography
import com.example.ui.theme.NocturneTheme
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SmartTicketImportSheet(
    activeJourney: JourneyEntity?,
    onDismiss: () -> Unit,
    onConfirmTicket: (
        destinationName: String,
        destinationLat: Double,
        destinationLon: Double,
        wakeUpBufferMinutes: Int,
        transportMode: String,
        pnr: String?,
        scheduledArrivalMs: Long?,
        originName: String?
    ) -> Unit,
    defaultBufferMinutes: Int = com.example.data.repository.UserSettingsRepository.DEFAULT_WAKE_UP_BUFFER_MINUTES,
    onLookupDestination: (suspend (String) -> Result<DestinationSuggestion?>)? = null,
    initialSharedText: String? = null,
    initialSharedUri: Uri? = null,
    initialSharedMime: String? = null
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = NocturneTheme.colors
    val clipboardManager = LocalClipboardManager.current

    var isProcessing by remember { mutableStateOf(false) }
    var importErrorMessage by remember { mutableStateOf<String?>(null) }
    var extractedTicket by remember { mutableStateOf<ExtractedTicket?>(null) }
    var rawInputText by remember { mutableStateOf(initialSharedText ?: "") }
    var showOverwriteDialog by remember { mutableStateOf(false) }

    // Editable Draft Review Fields — kept distinct from confirmed journey state until explicit confirmation
    var editedDestination by remember { mutableStateOf("") }
    var editedOrigin by remember { mutableStateOf("") }
    var editedMode by remember { mutableStateOf("BUS") }
    var editedPnr by remember { mutableStateOf("") }
    var editedScheduledTime by remember { mutableStateOf("") }
    var editedBufferMinutes by remember(defaultBufferMinutes) { mutableIntStateOf(defaultBufferMinutes) }
    var editedLat by remember { mutableStateOf("") }
    var editedLon by remember { mutableStateOf("") }
    var coordSourceNote by remember { mutableStateOf<String?>(null) }
    var isLookingUpCoords by remember { mutableStateOf(false) }
    var coordLookupMessage by remember { mutableStateOf<String?>(null) }

    fun applyParsedTicket(res: ExtractedTicket) {
        importErrorMessage = null
        extractedTicket = res
        editedDestination = res.destination ?: ""
        editedOrigin = res.origin ?: ""
        editedMode = res.transportMode
        editedPnr = res.pnr ?: ""
        editedScheduledTime = res.scheduledArrivalTimeStr ?: ""
        coordLookupMessage = null

        val matched = resolvePresetDestination(editedDestination)
        if (matched != null) {
            editedLat = matched.lat.toString()
            editedLon = matched.lon.toString()
            coordSourceNote = "Matched offline directory hub (${matched.name}) — please confirm"
        } else {
            editedLat = ""
            editedLon = ""
            coordSourceNote = null
        }
    }

    fun handleImportResult(result: TicketImportResult) {
        when (result) {
            is TicketImportResult.Success -> applyParsedTicket(result.ticket)
            is TicketImportResult.Failure -> {
                importErrorMessage = result.message
                extractedTicket = null
            }
        }
    }

    // Handle shared text or shared PDF/Image URI from Android Share Sheet
    LaunchedEffect(initialSharedText, initialSharedUri, initialSharedMime) {
        if (!initialSharedText.isNullOrBlank()) {
            applyParsedTicket(TicketImportManager.extractFromText(initialSharedText))
        } else if (initialSharedUri != null) {
            isProcessing = true
            importErrorMessage = null
            try {
                val resolvedMime = initialSharedMime ?: context.contentResolver.getType(initialSharedUri) ?: ""
                val result = if (resolvedMime.contains("pdf", ignoreCase = true) ||
                    initialSharedUri.toString().endsWith(".pdf", ignoreCase = true)
                ) {
                    TicketImportManager.extractFromPdfResult(context, initialSharedUri)
                } else {
                    TicketImportManager.extractFromImageResult(context, initialSharedUri)
                }
                handleImportResult(result)
            } finally {
                isProcessing = false
            }
        }
    }

    val pdfPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                isProcessing = true
                importErrorMessage = null
                try {
                    handleImportResult(TicketImportManager.extractFromPdfResult(context, uri))
                } finally {
                    isProcessing = false
                }
            }
        }
    }

    val imagePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                isProcessing = true
                importErrorMessage = null
                try {
                    handleImportResult(TicketImportManager.extractFromImageResult(context, uri))
                } finally {
                    isProcessing = false
                }
            }
        }
    }

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colors.surface,
        dragHandle = null
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = NocturneTheme.spacing.screenMargin, vertical = 14.dp)
                .verticalScroll(rememberScrollState())
                .testTag("smart_ticket_import_sheet")
        ) {
            // Clean Editorial Header (cleared cleanly below system status bar)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (extractedTicket == null) "Import ticket" else "Verify extracted ticket",
                        style = MaterialTheme.typography.headlineMedium,
                        color = colors.ink
                    )
                    Text(
                        text = if (extractedTicket == null) {
                            "Offline OCR & local parsing — nothing uploaded"
                        } else {
                            "Extracted draft — confirm before starting tracking"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.muted
                    )
                }

                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.size(NocturneTheme.sizes.minTouchTarget)
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Close ticket import",
                        tint = colors.ink
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))
            NocturneHairlineDivider()
            Spacer(modifier = Modifier.height(16.dp))

            if (isProcessing) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(190.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(color = colors.accent, modifier = Modifier.size(34.dp))
                        Spacer(modifier = Modifier.height(14.dp))
                        Text(
                            text = "Reading ticket on-device...",
                            style = MaterialTheme.typography.titleMedium,
                            color = colors.ink
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Extracting stations, booking code, and arrival schedule locally",
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.muted
                        )
                    }
                }
            } else if (extractedTicket == null) {
                // Step 1: Source Selector
                SectionHeader(title = "Choose a file (max 15 MB)")
                Spacer(modifier = Modifier.height(10.dp))

                if (!importErrorMessage.isNullOrBlank()) {
                    StatusLine(
                        text = importErrorMessage!!,
                        tone = NocturneTone.ERROR,
                        testTag = "ticket_import_error_status"
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(NocturneTheme.radius.md),
                        color = colors.surfaceSubtle,
                        border = BorderStroke(NocturneTheme.borders.hairline, colors.border),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 84.dp)
                            .clickable(role = Role.Button) {
                                importErrorMessage = null
                                pdfPickerLauncher.launch(arrayOf("application/pdf"))
                            }
                            .testTag("import_pdf_button")
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.Description,
                                contentDescription = null,
                                tint = colors.accent,
                                modifier = Modifier.size(22.dp)
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = "PDF e-ticket",
                                style = MaterialTheme.typography.labelLarge,
                                color = colors.ink
                            )
                            Text(
                                text = "IRCTC, Bus, Rail",
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.muted
                            )
                        }
                    }

                    Surface(
                        shape = RoundedCornerShape(NocturneTheme.radius.md),
                        color = colors.surfaceSubtle,
                        border = BorderStroke(NocturneTheme.borders.hairline, colors.border),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 84.dp)
                            .clickable(role = Role.Button) {
                                importErrorMessage = null
                                imagePickerLauncher.launch("image/*")
                            }
                            .testTag("import_image_button")
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.Image,
                                contentDescription = null,
                                tint = colors.okText,
                                modifier = Modifier.size(22.dp)
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = "Image / OCR",
                                style = MaterialTheme.typography.labelLarge,
                                color = colors.ink
                            )
                            Text(
                                text = "Screenshot, Photo",
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.muted
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(18.dp))
                SectionHeader(title = "Or paste booking SMS / text")
                Spacer(modifier = Modifier.height(8.dp))

                OutlinedTextField(
                    value = rawInputText,
                    onValueChange = {
                        rawInputText = it
                        importErrorMessage = null
                    },
                    placeholder = {
                        Text(
                            "Paste reservation SMS, WhatsApp booking, or PNR text...",
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.muted
                        )
                    },
                    shape = RoundedCornerShape(NocturneTheme.radius.sm),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(104.dp)
                        .testTag("ticket_raw_text_input"),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = colors.accent,
                        unfocusedBorderColor = colors.border,
                        focusedTextColor = colors.ink,
                        unfocusedTextColor = colors.ink
                    )
                )

                Spacer(modifier = Modifier.height(10.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    NocturneButton(
                        text = "Paste",
                        onClick = {
                            val clip = clipboardManager.getText()?.text
                            if (!clip.isNullOrBlank()) {
                                rawInputText = clip
                                importErrorMessage = null
                            } else {
                                Toast.makeText(context, "Clipboard is empty", Toast.LENGTH_SHORT).show()
                            }
                        },
                        icon = Icons.Default.ContentPaste,
                        isSecondary = true,
                        minHeight = 48.dp,
                        modifier = Modifier.weight(0.9f)
                    )
                    NocturneButton(
                        text = "Extract details",
                        onClick = {
                            if (rawInputText.isNotBlank()) {
                                applyParsedTicket(TicketImportManager.extractFromText(rawInputText))
                            } else {
                                importErrorMessage = "Paste booking text or choose a PDF/image file first."
                            }
                        },
                        icon = Icons.Default.Check,
                        minHeight = 48.dp,
                        testTag = "parse_ticket_text_button",
                        modifier = Modifier.weight(1.1f)
                    )
                }

                Spacer(modifier = Modifier.height(16.dp))
                SectionHeader(title = "Sample bookings")
                Spacer(modifier = Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SampleTicketChip(label = "IRCTC Train") {
                        rawInputText = "PNR: 452-9182341 Train: 12631 Nellai Superfast Express\nFrom: Chennai Central (MAS) To: Tirunelveli Junction (TEN)\nDeparture: 20:10 Scheduled Arrival: 06:40 Berth: S3-45"
                    }
                    SampleTicketChip(label = "Intercity Bus") {
                        rawInputText = "KPN Travels Ticket #KP-99214\nOrigin: Bangalore City (SBC) Destination: Madurai Junction\nBoarding: Madiwala 22:15 Scheduled Drop: 05:30 AC Sleeper"
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
            } else {
                // Step 2: Explicit Draft Extraction Verification Screen
                val ticket = extractedTicket!!
                val confPercent = (ticket.confidenceScore * 100).toInt()
                val isHighConfidence = confPercent >= 70 && ticket.ambiguousFields.isEmpty()

                StatusLine(
                    text = buildString {
                        append("Extracted draft ($confPercent% match)")
                        ticket.operator?.takeIf { it.isNotBlank() }?.let { append(" · $it") }
                    },
                    tone = if (isHighConfidence) NocturneTone.INFO else NocturneTone.WARNING,
                    testTag = "ticket_extraction_confidence_status"
                )

                if (ticket.ambiguousFields.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(8.dp))
                    StatusLine(
                        text = "Review needed: ${ticket.ambiguousFields.joinToString(", ")}",
                        tone = NocturneTone.WARNING
                    )
                }

                Spacer(modifier = Modifier.height(14.dp))

                // Editable Destination
                Text(
                    text = "Destination station / drop-off (extracted — confirm)",
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.muted
                )
                Spacer(modifier = Modifier.height(4.dp))
                OutlinedTextField(
                    value = editedDestination,
                    onValueChange = { newVal ->
                        editedDestination = newVal
                        val matched = resolvePresetDestination(newVal)
                        if (matched != null) {
                            editedLat = matched.lat.toString()
                            editedLon = matched.lon.toString()
                            coordSourceNote = "Matched offline directory hub (${matched.name}) — please confirm"
                        } else if (coordSourceNote?.startsWith("Matched offline") == true) {
                            coordSourceNote = null
                        }
                    },
                    placeholder = { Text("e.g. Tirunelveli Junction", color = colors.muted) },
                    singleLine = true,
                    shape = RoundedCornerShape(NocturneTheme.radius.sm),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("ticket_edit_destination"),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = colors.accent,
                        unfocusedBorderColor = colors.border,
                        focusedTextColor = colors.ink,
                        unfocusedTextColor = colors.ink
                    )
                )

                val resolvedLat = editedLat.trim().toDoubleOrNull()
                val resolvedLon = editedLon.trim().toDoubleOrNull()
                val hasValidCoords = resolvedLat != null && resolvedLon != null && GeoMath.isValidCoordinate(resolvedLat, resolvedLon)

                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (hasValidCoords) {
                            coordSourceNote ?: "User-entered coordinates"
                        } else {
                            "Coordinates missing — look up OSM or enter lat/lon"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = if (hasValidCoords) colors.okText else colors.warnText,
                        modifier = Modifier.weight(1f)
                    )
                    if (hasValidCoords) {
                        TextButton(
                            onClick = {
                                editedLat = ""
                                editedLon = ""
                                coordSourceNote = null
                            },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Text("Clear", style = MaterialTheme.typography.labelMedium, color = colors.muted)
                        }
                    }
                }

                Spacer(modifier = Modifier.height(4.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = editedLat,
                        onValueChange = {
                            editedLat = it
                            coordSourceNote = "Confirmed manual coordinate"
                        },
                        placeholder = { Text("Latitude", color = colors.muted) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        shape = RoundedCornerShape(NocturneTheme.radius.sm),
                        modifier = Modifier.weight(1f),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = colors.accent,
                            unfocusedBorderColor = colors.border,
                            focusedTextColor = colors.ink,
                            unfocusedTextColor = colors.ink
                        )
                    )
                    OutlinedTextField(
                        value = editedLon,
                        onValueChange = {
                            editedLon = it
                            coordSourceNote = "Confirmed manual coordinate"
                        },
                        placeholder = { Text("Longitude", color = colors.muted) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        shape = RoundedCornerShape(NocturneTheme.radius.sm),
                        modifier = Modifier.weight(1f),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = colors.accent,
                            unfocusedBorderColor = colors.border,
                            focusedTextColor = colors.ink,
                            unfocusedTextColor = colors.ink
                        )
                    )
                }

                if (onLookupDestination != null && editedDestination.isNotBlank()) {
                    Spacer(modifier = Modifier.height(8.dp))
                    NocturneButton(
                        text = if (isLookingUpCoords) "Looking up via cache / OSM..." else "Look up coordinates (cache / OSM)",
                        onClick = {
                            if (!isLookingUpCoords) {
                                scope.launch {
                                    isLookingUpCoords = true
                                    coordLookupMessage = null
                                    val result = onLookupDestination(editedDestination)
                                    isLookingUpCoords = false
                                    if (result.isSuccess) {
                                        val found = result.getOrNull()
                                        if (found != null) {
                                            editedLat = found.lat.toString()
                                            editedLon = found.lon.toString()
                                            coordSourceNote = "Resolved via ${found.category}: ${found.name}"
                                            coordLookupMessage = "Resolved ${found.name} (${found.locality})"
                                        } else {
                                            coordLookupMessage = "No OSM match for '$editedDestination'. Enter lat/lon manually."
                                        }
                                    } else {
                                        coordLookupMessage = result.exceptionOrNull()?.message
                                            ?: "Lookup failed. Enter coordinates manually."
                                    }
                                }
                            }
                        },
                        isSecondary = true,
                        minHeight = 48.dp,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                if (!coordLookupMessage.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = coordLookupMessage!!,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (hasValidCoords) colors.okText else colors.warnText
                    )
                }

                Spacer(modifier = Modifier.height(12.dp))

                // Editable Origin
                Text(
                    text = "Origin / boarding point (optional)",
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.muted
                )
                Spacer(modifier = Modifier.height(4.dp))
                OutlinedTextField(
                    value = editedOrigin,
                    onValueChange = { editedOrigin = it },
                    placeholder = { Text("e.g. Chennai Central", color = colors.muted) },
                    singleLine = true,
                    shape = RoundedCornerShape(NocturneTheme.radius.sm),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("ticket_edit_origin"),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = colors.accent,
                        unfocusedBorderColor = colors.border,
                        focusedTextColor = colors.ink,
                        unfocusedTextColor = colors.ink
                    )
                )

                Spacer(modifier = Modifier.height(12.dp))

                // Transport Mode
                Text(
                    text = "Confirmed transport mode",
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.muted
                )
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val modes = listOf("BUS" to "Bus", "TRAIN" to "Rail", "CAR" to "Other")
                    modes.forEach { (mKey, mLabel) ->
                        val isSel = editedMode.equals(mKey, ignoreCase = true)
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = NocturneTheme.sizes.minTouchTarget)
                                .clip(RoundedCornerShape(NocturneTheme.radius.sm))
                                .background(if (isSel) colors.primaryActionBg else colors.surfaceSubtle)
                                .semantics { selected = isSel }
                                .clickable(role = Role.RadioButton) { editedMode = mKey },
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = mLabel,
                                style = MaterialTheme.typography.labelLarge,
                                color = if (isSel) colors.primaryActionFg else colors.ink
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                // PNR & Scheduled Arrival
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "PNR / booking #",
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.muted
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        OutlinedTextField(
                            value = editedPnr,
                            onValueChange = { editedPnr = it },
                            placeholder = { Text("Optional", color = colors.muted) },
                            singleLine = true,
                            shape = RoundedCornerShape(NocturneTheme.radius.sm),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("ticket_edit_pnr"),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = colors.accent,
                                unfocusedBorderColor = colors.border,
                                focusedTextColor = colors.ink,
                                unfocusedTextColor = colors.ink
                            )
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Scheduled arrival",
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.muted
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        OutlinedTextField(
                            value = editedScheduledTime,
                            onValueChange = { editedScheduledTime = it },
                            placeholder = { Text("e.g. 06:40", color = colors.muted) },
                            singleLine = true,
                            shape = RoundedCornerShape(NocturneTheme.radius.sm),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("ticket_edit_arrival"),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = colors.accent,
                                unfocusedBorderColor = colors.border,
                                focusedTextColor = colors.ink,
                                unfocusedTextColor = colors.ink
                            )
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                // Wake-up Buffer
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Wake-up buffer",
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.muted
                    )
                    Text(
                        text = "${editedBufferMinutes}m prior",
                        style = NocturneNumericTypography.metricCaption.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.warnText
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    com.example.data.repository.UserSettingsRepository.SUPPORTED_WAKE_UP_BUFFERS.forEach { mins ->
                        val isSel = editedBufferMinutes == mins
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = NocturneTheme.sizes.minTouchTarget)
                                .clip(RoundedCornerShape(NocturneTheme.radius.sm))
                                .background(if (isSel) colors.primaryActionBg else colors.surfaceSubtle)
                                .semantics { selected = isSel }
                                .clickable(role = Role.RadioButton) { editedBufferMinutes = mins },
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "${mins}m",
                                style = NocturneNumericTypography.metricCaption.copy(
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold
                                ),
                                color = if (isSel) colors.primaryActionFg else colors.ink
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(18.dp))

                NocturneButton(
                    text = "Confirm & start journey",
                    onClick = {
                        if (editedDestination.isBlank()) {
                            Toast.makeText(context, "Destination name is required", Toast.LENGTH_SHORT).show()
                            return@NocturneButton
                        }
                        if (!hasValidCoords) {
                            Toast.makeText(context, "Look up or enter valid destination coordinates first", Toast.LENGTH_LONG).show()
                            return@NocturneButton
                        }
                        val resolvedEpochMs = if (editedScheduledTime.isNotBlank()) {
                            TicketParser.parseTimeToTimestamp(editedScheduledTime) ?: ticket.scheduledArrivalEpochMs
                        } else {
                            null
                        }

                        if (activeJourney != null) {
                            showOverwriteDialog = true
                        } else {
                            executeConfirmation(
                                editedDestination = editedDestination,
                                destLat = resolvedLat!!,
                                destLon = resolvedLon!!,
                                editedOrigin = editedOrigin,
                                editedMode = editedMode,
                                editedPnr = editedPnr,
                                editedBufferMinutes = editedBufferMinutes,
                                scheduledEpochMs = resolvedEpochMs,
                                onConfirmTicket = onConfirmTicket
                            )
                        }
                    },
                    icon = Icons.Default.Check,
                    testTag = "confirm_ticket_import_button",
                    modifier = Modifier.fillMaxWidth()
                )

                Spacer(modifier = Modifier.height(8.dp))

                NocturneButton(
                    text = "Back to input",
                    onClick = {
                        extractedTicket = null
                        importErrorMessage = null
                    },
                    isSecondary = true,
                    minHeight = 48.dp,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }

    if (showOverwriteDialog && activeJourney != null) {
        AlertDialog(
            onDismissRequest = { showOverwriteDialog = false },
            containerColor = colors.surface,
            titleContentColor = colors.ink,
            textContentColor = colors.muted,
            title = {
                Text(
                    text = "Replace active journey?",
                    style = MaterialTheme.typography.titleLarge
                )
            },
            text = {
                Text(
                    text = "Tracking to '${activeJourney.destinationName}' is active. Confirming this imported ticket will end that trip and replace its wake-up alarm.",
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showOverwriteDialog = false
                        val lat = editedLat.trim().toDoubleOrNull()
                        val lon = editedLon.trim().toDoubleOrNull()
                        if (lat == null || lon == null || !GeoMath.isValidCoordinate(lat, lon)) {
                            Toast.makeText(context, "Valid destination coordinates required", Toast.LENGTH_LONG).show()
                            return@TextButton
                        }
                        val resolvedEpochMs = if (editedScheduledTime.isNotBlank()) {
                            TicketParser.parseTimeToTimestamp(editedScheduledTime) ?: extractedTicket?.scheduledArrivalEpochMs
                        } else {
                            null
                        }
                        executeConfirmation(
                            editedDestination = editedDestination,
                            destLat = lat,
                            destLon = lon,
                            editedOrigin = editedOrigin,
                            editedMode = editedMode,
                            editedPnr = editedPnr,
                            editedBufferMinutes = editedBufferMinutes,
                            scheduledEpochMs = resolvedEpochMs,
                            onConfirmTicket = onConfirmTicket
                        )
                    },
                    modifier = Modifier.heightIn(min = NocturneTheme.sizes.minTouchTarget)
                ) {
                    Text(
                        text = "Replace journey",
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.dangerText
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showOverwriteDialog = false },
                    modifier = Modifier.heightIn(min = NocturneTheme.sizes.minTouchTarget)
                ) {
                    Text(
                        text = "Keep current",
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.ink
                    )
                }
            }
        )
    }
}

private fun resolvePresetDestination(name: String): DestinationSuggestion? {
    val lower = name.trim().lowercase()
    if (lower.isEmpty()) return null
    return RoutingRepository.PRESET_TRANSIT_STATIONS.firstOrNull {
        it.name.lowercase().contains(lower) || lower.contains(it.name.lowercase())
    }
}

private fun executeConfirmation(
    editedDestination: String,
    destLat: Double,
    destLon: Double,
    editedOrigin: String,
    editedMode: String,
    editedPnr: String,
    editedBufferMinutes: Int,
    scheduledEpochMs: Long?,
    onConfirmTicket: (
        destinationName: String,
        destinationLat: Double,
        destinationLon: Double,
        wakeUpBufferMinutes: Int,
        transportMode: String,
        pnr: String?,
        scheduledArrivalMs: Long?,
        originName: String?
    ) -> Unit
) {
    onConfirmTicket(
        editedDestination.trim(),
        destLat,
        destLon,
        editedBufferMinutes,
        editedMode.uppercase(),
        editedPnr.ifBlank { null },
        scheduledEpochMs,
        editedOrigin.ifBlank { null }
    )
}

@Composable
private fun SampleTicketChip(label: String, onClick: () -> Unit) {
    val colors = NocturneTheme.colors
    Box(
        modifier = Modifier
            .heightIn(min = NocturneTheme.sizes.minTouchTarget)
            .clip(RoundedCornerShape(NocturneTheme.radius.sm))
            .background(colors.surfaceSubtle)
            .border(NocturneTheme.borders.hairline, colors.border, RoundedCornerShape(NocturneTheme.radius.sm))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
            color = colors.accent
        )
    }
}
