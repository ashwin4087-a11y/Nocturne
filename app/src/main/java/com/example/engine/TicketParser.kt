package com.example.engine

import com.example.data.model.ExtractedTicket
import com.example.data.model.FieldExtractionConfidence
import com.example.data.model.TicketExtractionMethod
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.regex.Pattern
import kotlin.math.min

object TicketParser {

    private data class IsolatedSections(
        val primaryText: String,
        val ticketBodyText: String
    )

    private val BUS_TYPE_KEYWORDS = listOf(
        "sleeper", "seater", "semi-sleeper", "a/c", "ac ", "non-ac", "non ac",
        "volvo", "scania", "mercedes", "bharatbenz", "multi-axle", "2+1", "2+2", "leyland"
    )

    private val BOILERPLATE_HEADINGS = listOf(
        "cancellation policy",
        "cancellation charges",
        "cancellation time",
        "charges are computed",
        "terms and conditions",
        "terms & conditions",
        "did you know",
        "nearby destinations",
        "popular bus routes",
        "important information",
        "helpful links",
        "need help",
        "chat with redbuddy",
        "customer support",
        "fare breakup",
        "fare details",
        "payment details",
        "payment summary",
        "gst details",
        "tax invoice",
        "tax details"
    )

    private val NON_PLACE_SINGLE_WORDS = setOf(
        "until", "before", "after", "opposite", "infront", "near", "landmark",
        "railway", "station", "railway station", "bus stand", "bus stop",
        "terminus", "junction", "airport", "stop", "city", "state", "india",
        "policy", "charges", "charge", "excluding", "including", "according",
        "valid", "applicable", "redbuddy", "support", "upcoming", "trip"
    )

    private val GENERIC_DOCUMENT_HEADINGS = setOf(
        "ticket information", "ticket details", "booking information", "booking details",
        "journey information", "journey details", "trip details", "travel details",
        "passenger details", "passenger information", "fare details", "fare breakup",
        "payment details", "payment summary", "payment information", "gst details",
        "tax invoice", "invoice details", "terms", "terms and conditions",
        "terms & conditions", "cancellation policy", "cancellation details",
        "important information", "important notes", "general instructions",
        "contact details", "helpdesk", "customer support", "customer care",
        "summary", "overview", "confirmation", "itinerary", "e-ticket",
        "electronic reservation slip", "boarding details", "dropping details",
        "bus details", "train details", "operator details", "route details",
        "seat details", "coach details", "pnr details", "travel insurance",
        "gst", "journey", "travel", "travels", "bus", "train", "ticket", "booking",
        "seat", "berth", "coach", "passenger", "passengers", "price", "fare", "total",
        "amount", "paid", "na", "n/a", "none", "null"
    )

    private val TAX_OR_BILLING_PHRASES = listOf(
        "inclusive of gst", "exclusive of gst", "inclusive of all taxes", "gst",
        "cgst", "sgst", "igst", "tax invoice", "total fare", "base fare",
        "convenience fee", "service charge", "discount", "amount paid",
        "total amount", "net payable", "rupees", "inr", "rs.", "payment method",
        "transaction id", "upi", "credit card", "debit card", "netbanking",
        "refund", "non-refundable", "cancellation charges", "price breakup"
    )

    private val INSTRUCTION_OR_BOILERPLATE_PHRASES = listOf(
        "please arrive", "click here", "download", "print this", "carry valid",
        "carry id", "mandatory", "helpline", "customer care", "subject to",
        "thank you", "onward journey", "return journey", "for more details",
        "visit our", "terms apply", "reporting time", "contact number",
        "toll free", "email id"
    )

    private val GENERIC_SERVICE_WORDS = setOf(
        "JOURNEY", "TRAVEL", "TRAVELS", "BUS", "TRAIN", "TICKET", "BOOKING",
        "SERVICE", "NUMBER", "TRIP", "ROUTE", "ONWARD", "RETURN", "PNR",
        "GST", "FARE", "PAID", "CONFIRMED", "INFORMATION", "DETAILS", "SUMMARY",
        "BOARDING", "DROPPING", "EXPRESS", "PASSENGER", "SLEEPER", "SEATER"
    )

    private val NON_JOURNEY_DATE_LINE_KEYWORDS = listOf(
        "booking date", "booked on", "booked at", "date of booking",
        "issue date", "issued on", "payment date", "paid on",
        "invoice date", "transaction date", "printed on", "generated on",
        "cancellation", "refund", "valid till", "valid upto", "expiry",
        "until ", "before ", "excluding gst", "per seat basis"
    )

    private val NON_JOURNEY_TIME_LINE_KEYWORDS = listOf(
        "booking date", "booked on", "booked at", "issue date", "issued on",
        "payment date", "paid on", "payment time", "invoice", "transaction",
        "printed", "generated", "cancellation", "refund", "customer support",
        "customer care", "helpline", "until ", "before ", "excluding gst",
        "per seat basis", "cancellation charges", "cancellation time"
    )

    /**
     * Parses raw ticket text (from PDF native text, OCR, clipboard, or share intent) into a structured ExtractedTicket.
     * Enforces semantic field validation, contextual label association, boilerplate isolation, and calibrated confidence
     * so unrelated headings, GST clauses, or passenger counts never report misleading high confidence.
     */
    fun parse(rawText: String): ExtractedTicket = parse(rawText, TicketExtractionMethod.TEXT_INPUT)

    fun parse(
        rawText: String,
        extractionMethod: TicketExtractionMethod = TicketExtractionMethod.TEXT_INPUT
    ): ExtractedTicket {
        val sanitized = normalizeRawText(rawText)
        if (sanitized.isEmpty()) {
            return ExtractedTicket(
                confidenceScore = 0f,
                rawTextSnippet = "",
                ambiguousFields = listOf("Empty ticket input"),
                extractionMethod = extractionMethod,
                fieldConfidence = buildMissingConfidenceMap(),
                diagnosticSummary = "No ticket text provided"
            )
        }

        val sections = isolatePrimaryAndSecondarySections(sanitized)
        val primary = sections.primaryText
        val body = sections.ticketBodyText

        val ambiguous = mutableListOf<String>()
        val rejectedIssues = mutableListOf<String>()

        // 1. Context-aware multi-line stacked section parsing (label-to-value blocks)
        val stacked = extractStackedSections(primary, rejectedIssues)

        // 2. Detect Transport Mode, Operator & Bus Type
        val lowerBody = body.lowercase(Locale.US)
        val modeDetectionBody = filterModeDetectionLines(body).lowercase(Locale.US)
        val hasStrongTrainSignal = modeDetectionBody.contains("irctc") ||
            modeDetectionBody.contains("indian railway") ||
            modeDetectionBody.contains("train no") ||
            modeDetectionBody.contains("train name") ||
            modeDetectionBody.contains("amtrak") ||
            modeDetectionBody.contains("sncf") ||
            modeDetectionBody.contains("resv upto") ||
            modeDetectionBody.contains("electronic reservation slip") ||
            Regex("\\btrain\\s*(?:ticket|express|mail|superfast|sf)\\b").containsMatchIn(modeDetectionBody)
        val hasGenericTrainSignal = Regex("\\b(?:train|rail|railway|berth|coach)\\b").containsMatchIn(modeDetectionBody) ||
            modeDetectionBody.contains("pnr no")
        val hasStrongBusSignal = modeDetectionBody.contains("redbus") ||
            modeDetectionBody.contains("flixbus") ||
            modeDetectionBody.contains("greyhound") ||
            modeDetectionBody.contains("bus ticket") ||
            modeDetectionBody.contains("bus operator") ||
            modeDetectionBody.contains("travels") ||
            modeDetectionBody.contains("a/c sleeper") ||
            modeDetectionBody.contains("semi-sleeper") ||
            modeDetectionBody.contains("boarding point") ||
            modeDetectionBody.contains("dropping point")
        val hasGenericBusSignal = hasStrongBusSignal ||
            modeDetectionBody.contains("bus") ||
            modeDetectionBody.contains("volvo") ||
            modeDetectionBody.contains("sleeper") ||
            modeDetectionBody.contains("seater")
        val hasExplicitBusOnlySignal = modeDetectionBody.contains("redbus") ||
            modeDetectionBody.contains("flixbus") ||
            modeDetectionBody.contains("bus ticket") ||
            modeDetectionBody.contains("dropping point")

        val explicitOpMatcher = Pattern.compile(
            "(?im)^(?:operator|carrier|agency|travels)[ \\t]*[:\\-][ \\t]*([A-Za-z0-9\\s&/().,-]{2,42})$"
        ).matcher(primary)
        val explicitInlineOp = if (explicitOpMatcher.find()) validateOperatorCandidate(explicitOpMatcher.group(1)) else null
        val resolvedOperatorRaw = explicitInlineOp ?: stacked.operator

        var busType: String? = stacked.busType
        if (busType == null) {
            val inlineBusType = body.lines()
                .map { it.trim() }
                .firstOrNull { line ->
                    line.length in 5..52 &&
                        !line.contains(":") &&
                        !containsTaxOrInstructionNoise(line) &&
                        BUS_TYPE_KEYWORDS.any { kw -> line.lowercase(Locale.US).contains(kw) }
                }
            busType = inlineBusType?.let { cleanStationName(it) }
        }

        val mode: String
        val operator: String?
        when {
            hasStrongTrainSignal && !hasExplicitBusOnlySignal -> {
                mode = "TRAIN"
                operator = resolvedOperatorRaw ?: when {
                    lowerBody.contains("irctc") || lowerBody.contains("indian railway") -> "Indian Railways / IRCTC"
                    lowerBody.contains("amtrak") -> "Amtrak"
                    lowerBody.contains("sncf") -> "SNCF"
                    else -> "Rail Transit Operator"
                }
            }
            hasStrongBusSignal -> {
                mode = "BUS"
                operator = resolvedOperatorRaw ?: when {
                    lowerBody.contains("flixbus") -> "FlixBus"
                    lowerBody.contains("greyhound") -> "Greyhound"
                    lowerBody.contains("kpn") -> "KPN Travels"
                    lowerBody.contains("ksrtc") -> "KSRTC"
                    lowerBody.contains("setc") -> "SETC"
                    lowerBody.contains("redbus") -> "Intercity Bus (redBus)"
                    else -> null
                }
            }
            hasGenericBusSignal && !hasGenericTrainSignal -> {
                mode = "BUS"
                operator = resolvedOperatorRaw ?: when {
                    lowerBody.contains("flixbus") -> "FlixBus"
                    lowerBody.contains("greyhound") -> "Greyhound"
                    lowerBody.contains("kpn") -> "KPN Travels"
                    lowerBody.contains("ksrtc") -> "KSRTC"
                    lowerBody.contains("setc") -> "SETC"
                    lowerBody.contains("redbus") -> "Intercity Bus (redBus)"
                    else -> null
                }
            }
            hasGenericTrainSignal -> {
                mode = "TRAIN"
                operator = resolvedOperatorRaw ?: when {
                    lowerBody.contains("irctc") || lowerBody.contains("indian railway") -> "Indian Railways / IRCTC"
                    lowerBody.contains("amtrak") -> "Amtrak"
                    lowerBody.contains("sncf") -> "SNCF"
                    else -> "Rail Transit Operator"
                }
            }
            lowerBody.contains("junction") || lowerBody.contains("coach") -> {
                mode = "TRAIN"
                operator = resolvedOperatorRaw ?: "Rail Transit Operator"
            }
            else -> {
                mode = "BUS"
                operator = resolvedOperatorRaw
            }
        }

        // 3. Extract PNR / Booking Reference (prefer explicit PNR over Ticket no)
        var pnr: String? = stacked.pnr
        if (pnr == null) {
            val pnrMatcher = Pattern.compile(
                "(?im)\\bpnr(?:[ \\t]*(?:no\\.?|number))?[ \\t]*[:#-]*[ \\t]*((?=.*\\d)[A-Z0-9-]{5,18})\\b"
            ).matcher(primary)
            if (pnrMatcher.find()) {
                pnr = pnrMatcher.group(1)?.uppercase(Locale.US)
            }
        }
        if (pnr == null) {
            val ticketRefMatcher = Pattern.compile(
                "(?im)\\b(?:booking[ \\t]*(?:ref|reference|id|no\\.?|#)|ticket[ \\t]*(?:no\\.?|number|id|#)|reservation[ \\t]*(?:no\\.?|id|ref))[ \\t]*[:#-]*[ \\t]*((?=.*\\d)[A-Z0-9-]{5,18})\\b"
            ).matcher(primary)
            if (ticketRefMatcher.find()) {
                pnr = ticketRefMatcher.group(1)?.uppercase(Locale.US)
            } else {
                pnr = stacked.ticketNo
            }
        }

        // 4. Extract Service Number & Train Name with strict semantic rejection of generic words
        var serviceNumber: String? = stacked.serviceNumber
        var trainName: String? = null

        val combinedTrainMatcher = Pattern.compile(
            "(?im)(?:train\\s*no\\.?\\s*/\\s*name|train\\s*no\\.?|train)[ \\t]*[:\\-#]*[ \\t]*([0-9]{4,6})\\s*(?:/|-|\\s+)\\s*([A-Za-z][A-Za-z0-9\\s.&'-]{2,42}?)(?=\\s+(?:from|to|origin|date|doj|dep|departure|scheduled|berth|coach|pnr)\\b|\\r|\\n|$)"
        ).matcher(primary)
        if (combinedTrainMatcher.find()) {
            val candNo = combinedTrainMatcher.group(1)?.trim()?.uppercase(Locale.US)
            val candName = validateTrainOrServiceName(combinedTrainMatcher.group(2))
            if (isValidServiceNumberCandidate(candNo)) serviceNumber = candNo
            if (candName != null) trainName = candName
        }

        if (serviceNumber == null) {
            val serviceMatcher = Pattern.compile(
                "(?im)(?:train\\s*(?:no\\.?|#)|service\\s*(?:no\\.?|number|#)|bus\\s*(?:no\\.?|number|#)|trip\\s*(?:no\\.?|#))[ \\t]*[:\\-#]*[ \\t]*([A-Za-z0-9-]{2,15})\\b"
            ).matcher(primary)
            while (serviceMatcher.find()) {
                val rawSvc = serviceMatcher.group(1)?.trim()?.uppercase(Locale.US)
                if (isValidServiceNumberCandidate(rawSvc)) {
                    serviceNumber = rawSvc
                    break
                } else if (!rawSvc.isNullOrBlank()) {
                    rejectedIssues.add("Service number candidate rejected ($rawSvc)")
                }
            }
        }
        if (trainName == null) {
            val trainNameMatcher = Pattern.compile(
                "(?im)(?:train\\s*name|service\\s*name)[ \\t]*[:\\-][ \\t]*([A-Za-z][A-Za-z0-9\\s.&'-]{2,42})(?=\\s+(?:from|to|date|dep|scheduled|berth|coach)\\b|\\r|\\n|$)"
            ).matcher(primary)
            if (trainNameMatcher.find()) {
                val rawName = trainNameMatcher.group(1)
                val validName = validateTrainOrServiceName(rawName)
                if (validName != null) {
                    trainName = validName
                } else if (!rawName.isNullOrBlank()) {
                    rejectedIssues.add("Service name candidate rejected")
                }
            }
        }

        // 5. Extract Seat / Berth Number
        var seatNumber: String? = stacked.seatNumber
        if (seatNumber == null) {
            val seatMatcher = Pattern.compile(
                "(?im)\\b(?:seat(?:\\s*(?:no\\.?|number))?|berth)[ \\t]*[:\\-#]*[ \\t]*([^\\r\\n]{1,18})"
            ).matcher(primary)
            while (seatMatcher.find()) {
                val extracted = extractSeatToken(seatMatcher.group(1) ?: "", allowPureNumeric = true)
                if (extracted != null) {
                    seatNumber = extracted
                    break
                }
            }
        }

        // 6. Extract Header Banner Route & Explicit Labeled Origin / Boarding / Destination / Drop-Off
        val headerRoute = extractHeaderRouteAndDate(primary, rejectedIssues)

        var origin: String? = null
        var boardingPoint: String? = stacked.boardingPoint
        var destination: String? = null
        var dropOffPoint: String? = stacked.dropOffPoint

        var explicitOriginLabel = stacked.originCity != null
        var explicitDestLabel = stacked.destinationCity != null
        var hasConflictingOrigins = false
        var hasConflictingDestinations = false

        val fromMatcher = Pattern.compile(
            "(?im)(?:^|(?<=\\s))(?:from|origin|source|departing\\s*from)[ \\t]*[:\\-][ \\t]*([^\\r\\n]{2,56}?)(?=(?:\\s+to\\b|\\s+dest|\\s+resv|\\s+arrival|\\s+dep|\\s+date|\\r|\\n|$))"
        ).matcher(primary)
        while (fromMatcher.find()) {
            val rawOrig = fromMatcher.group(1)
            val validOrig = validatePlaceCandidate(rawOrig)
            if (validOrig != null) {
                if (origin == null) {
                    origin = validOrig
                    explicitOriginLabel = true
                } else if (!origin.equals(validOrig, ignoreCase = true) && !placesLookSameHub(origin, validOrig)) {
                    hasConflictingOrigins = true
                }
            } else if (!rawOrig.isNullOrBlank()) {
                rejectedIssues.add("Origin candidate rejected as non-place text")
            }
        }

        val toMatcher = Pattern.compile(
            "(?im)(?:^|(?<=\\s)|(?<=from\\b[^\\r\\n]{2,40}\\s))(?:resv\\s*upto|\\bto|destination|dest|arriving\\s*at)[ \\t]*[:\\-][ \\t]*([^\\r\\n]{2,56}?)(?=(?:\\s+on\\b|\\s+date|\\s+doj|\\s+boarding|\\s+drop|\\s+dep|\\s+scheduled|\\s+arrival|\\r|\\n|$))"
        ).matcher(primary)
        while (toMatcher.find()) {
            val rawDest = toMatcher.group(1)
            val validDest = validatePlaceCandidate(rawDest)
            if (validDest != null) {
                if (destination == null) {
                    destination = validDest
                    explicitDestLabel = true
                } else if (!destination.equals(validDest, ignoreCase = true) && !placesLookSameHub(destination, validDest)) {
                    hasConflictingDestinations = true
                }
            } else if (!rawDest.isNullOrBlank()) {
                rejectedIssues.add("Destination candidate rejected as non-place text")
            }
        }

        val boardingMatcher = Pattern.compile(
            "(?im)(?:^|(?<=\\s))(?:boarding\\s*(?:station|point|at)?)[ \\t]*[:\\-][ \\t]*([^\\r\\n]{2,64}?)(?=(?:\\s+to\\b|\\s+resv|\\s+drop|\\s+dep|\\s+date|\\s+scheduled|\\r|\\n|$))"
        ).matcher(primary)
        while (boardingMatcher.find()) {
            val rawBp = boardingMatcher.group(1)
            val validBp = validateBoardingPointCandidate(rawBp)
            if (validBp != null && !validBp.matches(Regex("\\d{1,2}:\\d{2}.*"))) {
                boardingPoint = validBp
                break
            } else if (!rawBp.isNullOrBlank() && !rawBp.trim().matches(Regex("\\d{1,2}:\\d{2}.*"))) {
                rejectedIssues.add("Boarding point candidate rejected")
            }
        }

        val dropOffMatcher = Pattern.compile(
            "(?im)(?:^|(?<=\\s))(?:dropping\\s*point|drop\\s*(?:off|point)|alighting\\s*(?:point|station|stop|at))[ \\t]*[:\\-][ \\t]*([^\\r\\n]{2,64}?)(?=(?:\\s+dep|\\s+scheduled|\\s+arrival|\\r|\\n|$))"
        ).matcher(primary)
        while (dropOffMatcher.find()) {
            val rawDrop = dropOffMatcher.group(1)
            val validDrop = validatePlaceCandidate(rawDrop, allowAddressDetail = true)
            if (validDrop != null) {
                dropOffPoint = validDrop
                break
            } else if (!rawDrop.isNullOrBlank()) {
                rejectedIssues.add("Drop-off candidate rejected as non-place text")
            }
        }

        if (origin == null) origin = stacked.originCity
        if (origin == null) origin = headerRoute.origin
        val originDerivedFromBoarding = origin == null && boardingPoint != null
        if (origin == null) origin = boardingPoint

        if (destination == null) destination = stacked.destinationCity
        if (destination == null) destination = headerRoute.destination
        val destDerivedFromDropOff = destination == null && dropOffPoint != null
        if (destination == null) destination = dropOffPoint

        // Check if stacked/header destination conflict with inline origin/destination
        if (origin != null && stacked.originCity != null && !placesLookSameHub(origin, stacked.originCity)) {
            hasConflictingOrigins = true
        }
        if (destination != null && stacked.destinationCity != null && !placesLookSameHub(destination, stacked.destinationCity)) {
            hasConflictingDestinations = true
        }

        // Strict arrow / "A to B" route fallback ONLY when explicit labels did not match
        var usedFallbackRoute = false
        if (origin == null || destination == null) {
            val arrowMatcher = Pattern.compile(
                "(?m)^\\s*([A-Za-z][A-Za-z\\s().]{2,28}?)\\s*(?:->|—|–|\\bto\\b)\\s*([A-Za-z][A-Za-z\\s().]{2,28}?)\\s*$"
            ).matcher(primary)
            while (arrowMatcher.find()) {
                val leftRaw = arrowMatcher.group(1)
                val rightRaw = arrowMatcher.group(2)
                val left = validatePlaceCandidate(leftRaw)
                val right = validatePlaceCandidate(rightRaw)
                if (left != null && right != null && !isLikelyNonRoutePhrase(left, right)) {
                    if (origin == null) origin = left
                    if (destination == null) destination = right
                    usedFallbackRoute = true
                    break
                }
            }
        }

        // Prevent identical generic text from accidentally filling both endpoints via weak matches
        if (origin != null && destination != null && origin.equals(destination, ignoreCase = true)) {
            if (!explicitDestLabel && stacked.destinationCity == null) {
                destination = null
                ambiguous.add("Duplicate origin/destination text rejected")
            }
        }

        // 7. Context-Aware Journey Date Extraction (distinguish Booking/Payment/Issue dates from Journey dates)
        val filteredJourneyLines = primary.lines()
            .filter { line ->
                val l = line.lowercase(Locale.US)
                !NON_JOURNEY_DATE_LINE_KEYWORDS.any { kw -> l.contains(kw) }
            }
            .joinToString("\n")

        val headerDate = headerRoute.dateStr
        var bodyDate = stacked.journeyDateStr
        var invalidDateFound: String? = null

        if (bodyDate == null) {
            val labeledDateMatcher = Pattern.compile(
                "(?im)(?:date\\s*of\\s*journey|journey\\s*date(?:\\s*(?:&|and)\\s*time)?|doj|dep(?:arture)?\\s*date|travel\\s*date|traveling\\s*on|boarding\\s*date)[ \\t]*[:\\-]?[ \\t]*([0-9OIlS]{4}[-/][0-9OIlS]{1,2}[-/][0-9OIlS]{1,2}|[0-9OIlS]{1,2}[-/][0-9OIlS]{1,2}[-/][0-9OIlS]{2,4}|[0-9OIlS]{1,2}(?:st|nd|rd|th)?[-\\s]+[A-Za-z]{3,9}[-\\s]+[0-9OIlS]{2,4})"
            ).matcher(filteredJourneyLines)
            if (labeledDateMatcher.find()) {
                val rawDate = labeledDateMatcher.group(1)?.trim()
                val validated = normalizeAndValidateDate(rawDate)
                if (validated != null) {
                    bodyDate = validated
                } else if (!rawDate.isNullOrBlank()) {
                    invalidDateFound = rawDate
                }
            }
        }

        if (bodyDate == null && invalidDateFound == null && headerDate == null) {
            val genericDateMatcher = Pattern.compile(
                "(?im)^(?:date)[ \\t]*[:\\-][ \\t]*([0-9OIlS]{4}[-/][0-9OIlS]{1,2}[-/][0-9OIlS]{1,2}|[0-9OIlS]{1,2}[-/][0-9OIlS]{1,2}[-/][0-9OIlS]{2,4}|[0-9OIlS]{1,2}(?:st|nd|rd|th)?[-\\s]+[A-Za-z]{3,9}[-\\s]+[0-9OIlS]{2,4})"
            ).matcher(filteredJourneyLines)
            if (genericDateMatcher.find()) {
                val rawDate = genericDateMatcher.group(1)?.trim()
                val validated = normalizeAndValidateDate(rawDate)
                if (validated != null) {
                    bodyDate = validated
                } else if (!rawDate.isNullOrBlank()) {
                    invalidDateFound = rawDate
                }
            }
        }

        // Scan any extra conflicting journey dates inside filteredJourneyLines (excluding arrival date lines)
        val distinctJourneyDates = LinkedHashSet<String>()
        if (headerDate != null) distinctJourneyDates.add(headerDate)
        if (bodyDate != null) distinctJourneyDates.add(bodyDate)
        for (line in filteredJourneyLines.lines()) {
            val l = line.lowercase(Locale.US)
            if (l.contains("journey") || l.contains("doj") || l.contains("departure date") || l.contains("travel date") || l.contains("boarding date")) {
                extractDateFromLine(line)?.let { distinctJourneyDates.add(it) }
            }
        }

        val hasConflictingDates = distinctJourneyDates.size > 1
        val journeyDateStr: String? = when {
            headerDate != null -> headerDate
            bodyDate != null -> bodyDate
            else -> null
        }

        if (invalidDateFound != null && journeyDateStr == null) {
            ambiguous.add("Invalid journey date ($invalidDateFound)")
        } else if (hasConflictingDates) {
            ambiguous.add("Multiple journey dates detected (${distinctJourneyDates.joinToString(" vs ")}) — verify date")
        }

        // 8. Context-Aware Departure & Scheduled Arrival Times
        val filteredTimeText = primary.lines()
            .filter { line ->
                val l = line.lowercase(Locale.US)
                !NON_JOURNEY_TIME_LINE_KEYWORDS.any { kw -> l.contains(kw) }
            }
            .joinToString("\n")

        var departureTimeStr: String? = stacked.departureTimeStr
        var scheduledArrivalTimeStr: String? = stacked.scheduledArrivalTimeStr
        var explicitDepLabel = departureTimeStr != null
        var explicitArrLabel = scheduledArrivalTimeStr != null

        val timeTokenPattern = "((?:[01OIl]?[0-9OIlS]|2[0-3]):[0-5OIlS][0-9OIlS]\\s*(?:am|pm)|(?:[01OIl]?[0-9OIlS]|2[0-3]):[0-5OIlS][0-9OIlS])"

        if (departureTimeStr == null) {
            val depMatcher = Pattern.compile(
                "(?im)(?:scheduled\\s*departure|departure(?:\\s*time)?|departs(?:\\s*at)?|dep(?:\\s*time)?|start\\s*time|boarding(?:\\s*time)?|journey\\s*date\\s*(?:&|and)\\s*time)[ \\t]*[:\\-*]*[ \\t]*(?:[0-9]{1,4}[-/][0-9]{1,2}[-/][0-9]{2,4}[,\\s]*)?$timeTokenPattern\\b"
            ).matcher(filteredTimeText)
            if (depMatcher.find()) {
                departureTimeStr = normalizeExtractedTime(depMatcher.group(1))
                if (departureTimeStr != null) explicitDepLabel = true
            }
        }

        if (scheduledArrivalTimeStr == null) {
            val arrMatcher = Pattern.compile(
                "(?im)(?:scheduled\\s*(?:arrival|drop)|dropping\\s*date\\s*(?:&|and)\\s*time|dropping\\s*time|drop\\s*time|arrival(?:\\s*time)?|arriving(?:\\s*at)?|arr)[ \\t]*[:\\-*]*[ \\t]*(?:[0-9]{1,4}[-/][0-9]{1,2}[-/][0-9]{2,4}[,\\s]*)?$timeTokenPattern\\b"
            ).matcher(filteredTimeText)
            if (arrMatcher.find()) {
                scheduledArrivalTimeStr = normalizeExtractedTime(arrMatcher.group(1))
                if (scheduledArrivalTimeStr != null) explicitArrLabel = true
            }
        }

        if (departureTimeStr == null) {
            val boardingInlineTime = Pattern.compile(
                "(?im)boarding[ \\t]*[:\\-][^\\r\\n]*?$timeTokenPattern\\b"
            ).matcher(filteredTimeText)
            if (boardingInlineTime.find()) {
                departureTimeStr = normalizeExtractedTime(boardingInlineTime.group(1))
                if (departureTimeStr != null) explicitDepLabel = true
            }
        }

        // Unlabeled time fallback — ALWAYS marked as estimated (PARTIAL) and flagged for confirmation
        if (departureTimeStr == null || scheduledArrivalTimeStr == null) {
            val bareTimeMatcher = Pattern.compile(
                "(?i)(?:^|\\s|,)$timeTokenPattern\\b"
            ).matcher(filteredTimeText)
            val extractedTimes = mutableListOf<String>()
            while (bareTimeMatcher.find()) {
                normalizeExtractedTime(bareTimeMatcher.group(1))?.let { candidate ->
                    if (!extractedTimes.contains(candidate)) extractedTimes.add(candidate)
                }
            }
            if (departureTimeStr == null && extractedTimes.isNotEmpty()) {
                val candidate = extractedTimes.firstOrNull { it != scheduledArrivalTimeStr }
                if (candidate != null) {
                    departureTimeStr = candidate
                    explicitDepLabel = false
                }
            }
            if (scheduledArrivalTimeStr == null && extractedTimes.size >= 2) {
                scheduledArrivalTimeStr = extractedTimes.lastOrNull { it != departureTimeStr }
                if (scheduledArrivalTimeStr != null) explicitArrLabel = false
            }
        }

        // Check whether ANY reliable journey-specific information survived semantic validation
        val hasAnyCoreField = destination != null || origin != null || boardingPoint != null ||
            journeyDateStr != null || departureTimeStr != null || scheduledArrivalTimeStr != null ||
            pnr != null || serviceNumber != null || trainName != null

        if (!hasAnyCoreField) {
            return ExtractedTicket(
                confidenceScore = 0f,
                rawTextSnippet = redactContacts(sanitized),
                ambiguousFields = listOf("Document contains text, but no reliable journey details could be identified"),
                extractionMethod = extractionMethod,
                fieldConfidence = buildMissingConfidenceMap(),
                diagnosticSummary = "No reliable destination, boarding point, date, or time identified"
            )
        }

        val scheduledEpochMs = parseTimeToTimestamp(scheduledArrivalTimeStr, journeyDateStr)

        // 9. Honest Field-Level Confidence
        val fieldConfidence = LinkedHashMap<String, FieldExtractionConfidence>()
        fieldConfidence["destination"] = when {
            destination == null -> FieldExtractionConfidence.MISSING
            hasConflictingDestinations -> FieldExtractionConfidence.AMBIGUOUS
            explicitDestLabel || stacked.destinationCity != null || headerRoute.destination != null -> FieldExtractionConfidence.HIGH
            usedFallbackRoute || destDerivedFromDropOff -> FieldExtractionConfidence.PARTIAL
            else -> FieldExtractionConfidence.PARTIAL
        }
        fieldConfidence["origin"] = when {
            origin == null -> FieldExtractionConfidence.MISSING
            hasConflictingOrigins -> FieldExtractionConfidence.AMBIGUOUS
            explicitOriginLabel || stacked.originCity != null || headerRoute.origin != null -> FieldExtractionConfidence.HIGH
            usedFallbackRoute || originDerivedFromBoarding -> FieldExtractionConfidence.PARTIAL
            else -> FieldExtractionConfidence.PARTIAL
        }
        fieldConfidence["boardingPoint"] = when {
            boardingPoint != null -> FieldExtractionConfidence.HIGH
            origin != null -> FieldExtractionConfidence.PARTIAL
            else -> FieldExtractionConfidence.MISSING
        }
        fieldConfidence["journeyDate"] = when {
            hasConflictingDates -> FieldExtractionConfidence.AMBIGUOUS
            journeyDateStr != null -> FieldExtractionConfidence.HIGH
            invalidDateFound != null -> FieldExtractionConfidence.AMBIGUOUS
            else -> FieldExtractionConfidence.MISSING
        }
        fieldConfidence["departureTime"] = when {
            departureTimeStr == null -> FieldExtractionConfidence.MISSING
            explicitDepLabel -> FieldExtractionConfidence.HIGH
            else -> FieldExtractionConfidence.PARTIAL
        }
        fieldConfidence["scheduledArrival"] = when {
            scheduledArrivalTimeStr == null -> FieldExtractionConfidence.MISSING
            explicitArrLabel -> FieldExtractionConfidence.HIGH
            else -> FieldExtractionConfidence.PARTIAL
        }
        fieldConfidence["operator"] = if (!operator.isNullOrBlank()) FieldExtractionConfidence.HIGH else FieldExtractionConfidence.MISSING
        fieldConfidence["pnr"] = if (!pnr.isNullOrBlank()) FieldExtractionConfidence.HIGH else FieldExtractionConfidence.MISSING
        fieldConfidence["serviceNumber"] = if (!serviceNumber.isNullOrBlank()) FieldExtractionConfidence.HIGH else FieldExtractionConfidence.MISSING
        fieldConfidence["busType"] = if (!busType.isNullOrBlank()) FieldExtractionConfidence.HIGH else FieldExtractionConfidence.MISSING
        fieldConfidence["seatNumber"] = if (!seatNumber.isNullOrBlank()) FieldExtractionConfidence.HIGH else FieldExtractionConfidence.MISSING

        if (destination == null) ambiguous.add("Destination station/point not detected")
        if (hasConflictingDestinations) ambiguous.add("Multiple destination candidates — verify destination")
        if (origin == null && boardingPoint == null) ambiguous.add("Origin/boarding station not detected")
        if (hasConflictingOrigins) ambiguous.add("Multiple origin candidates — verify origin")
        if (departureTimeStr == null) ambiguous.add("Departure time missing")
        if (departureTimeStr != null && !explicitDepLabel) {
            ambiguous.add("Departure time estimated from unlabeled timestamp — confirm")
        }
        if (scheduledArrivalTimeStr == null) ambiguous.add("Scheduled arrival time missing")
        if (scheduledArrivalTimeStr != null && !explicitArrLabel) {
            ambiguous.add("Arrival time estimated from unlabeled timestamp — confirm")
        }
        ambiguous.addAll(rejectedIssues.distinct().take(4))

        // 10. Recalibrated Semantic & Contextual Confidence Calculation
        val confidence = computeCalibratedConfidence(
            fieldConfidence = fieldConfidence,
            hasOperatorOrService = !serviceNumber.isNullOrBlank() || !trainName.isNullOrBlank() || !operator.isNullOrBlank(),
            hasPnr = !pnr.isNullOrBlank(),
            extractionMethod = extractionMethod,
            rejectedCount = rejectedIssues.size,
            destination = destination,
            origin = origin,
            boardingPoint = boardingPoint,
            departureTimeStr = departureTimeStr
        )

        val missingCoreNames = listOfNotNull(
            if (destination == null) "destination" else null,
            if (origin == null && boardingPoint == null) "boarding point" else null,
            if (journeyDateStr == null) "journey date" else null,
            if (departureTimeStr == null) "departure time" else null
        )
        val verifiedCount = fieldConfidence.values.count { it == FieldExtractionConfidence.HIGH }
        val uncertainCount = fieldConfidence.values.count {
            it == FieldExtractionConfidence.PARTIAL || it == FieldExtractionConfidence.AMBIGUOUS
        }
        val diagSummary = buildString {
            append("$verifiedCount verified")
            if (uncertainCount > 0) append(" · $uncertainCount need review")
            append(" via ${formatMethodLabel(extractionMethod)}")
            if (missingCoreNames.isNotEmpty()) {
                append(" · Missing: ${missingCoreNames.joinToString(", ")}")
            }
            if (rejectedIssues.isNotEmpty()) {
                append(" · Filtered ${rejectedIssues.size} unrelated label(s)")
            }
        }

        return ExtractedTicket(
            origin = origin,
            destination = destination,
            boardingPoint = boardingPoint,
            dropOffPoint = dropOffPoint,
            journeyDateStr = journeyDateStr,
            trainName = trainName,
            busType = busType,
            seatNumber = seatNumber,
            transportMode = mode,
            operator = operator,
            serviceNumber = serviceNumber,
            pnr = pnr,
            departureTimeStr = departureTimeStr,
            scheduledArrivalTimeStr = scheduledArrivalTimeStr,
            scheduledArrivalEpochMs = scheduledEpochMs,
            intermediateStops = emptyList(),
            confidenceScore = confidence,
            rawTextSnippet = redactContacts(sanitized),
            ambiguousFields = ambiguous.distinct(),
            extractionMethod = extractionMethod,
            fieldConfidence = fieldConfidence,
            diagnosticSummary = diagSummary
        )
    }

    private fun computeCalibratedConfidence(
        fieldConfidence: Map<String, FieldExtractionConfidence>,
        hasOperatorOrService: Boolean,
        hasPnr: Boolean,
        extractionMethod: TicketExtractionMethod,
        rejectedCount: Int,
        destination: String?,
        origin: String?,
        boardingPoint: String?,
        departureTimeStr: String?
    ): Float {
        fun qualityFactor(conf: FieldExtractionConfidence?): Float = when (conf) {
            FieldExtractionConfidence.HIGH -> 1.0f
            FieldExtractionConfidence.PARTIAL -> 0.45f
            FieldExtractionConfidence.AMBIGUOUS -> 0.30f
            else -> 0.0f
        }

        val destConf = fieldConfidence["destination"]
        val origConf = fieldConfidence["origin"]
        val bpConf = fieldConfidence["boardingPoint"]
        val depConf = fieldConfidence["departureTime"]
        val arrConf = fieldConfidence["scheduledArrival"]
        val dateConf = fieldConfidence["journeyDate"]

        var score = 0.0f
        score += 0.28f * qualityFactor(destConf)
        score += 0.12f * qualityFactor(origConf)
        score += 0.06f * qualityFactor(bpConf)
        score += 0.16f * qualityFactor(depConf)
        score += 0.14f * qualityFactor(arrConf)
        score += 0.12f * qualityFactor(dateConf)
        if (hasPnr) score += 0.06f
        if (hasOperatorOrService) score += 0.06f

        // Penalize documents where unrelated headings/GST/counts triggered extraction collisions
        val rejectionPenalty = min(0.36f, rejectedCount * 0.12f)
        score -= rejectionPenalty

        val hasUncertainEssential =
            (destConf != null && destConf != FieldExtractionConfidence.HIGH && destConf != FieldExtractionConfidence.MISSING) ||
                origConf == FieldExtractionConfidence.AMBIGUOUS ||
                depConf == FieldExtractionConfidence.PARTIAL ||
                depConf == FieldExtractionConfidence.AMBIGUOUS ||
                dateConf == FieldExtractionConfidence.AMBIGUOUS

        if (hasUncertainEssential) {
            score = min(score, 0.84f)
        }
        if (extractionMethod == TicketExtractionMethod.PDF_OCR ||
            extractionMethod == TicketExtractionMethod.IMAGE_OCR ||
            extractionMethod == TicketExtractionMethod.PDF_HYBRID
        ) {
            // OCR output should invite confirmation rather than falsely claiming 100% certainty
            score = min(score, 0.94f)
        }
        if (destination == null) {
            score = min(score, 0.42f)
        }
        if (origin == null && boardingPoint == null) {
            score = min(score, 0.62f)
        }
        if (departureTimeStr == null) {
            score = min(score, 0.70f)
        }
        if (destination == null && origin == null && boardingPoint == null) {
            score = min(score, 0.20f)
        }

        return score.coerceIn(0f, 1f)
    }

    private fun redactContacts(text: String): String {
        return text
            .replace(Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}"), "[redacted-email]")
            .replace(Regex("\\b(?:\\+?91[-\\s]?)?[6-9]\\d{9}\\b"), "[redacted-phone]")
            .take(160)
            .replace("\n", " ")
    }

    private fun formatMethodLabel(method: TicketExtractionMethod): String = when (method) {
        TicketExtractionMethod.PDF_NATIVE_TEXT -> "PDF text"
        TicketExtractionMethod.PDF_OCR -> "PDF OCR"
        TicketExtractionMethod.PDF_HYBRID -> "Hybrid PDF + OCR"
        TicketExtractionMethod.IMAGE_OCR -> "Image OCR"
        TicketExtractionMethod.TEXT_INPUT -> "Text parse"
    }

    private fun buildMissingConfidenceMap(): Map<String, FieldExtractionConfidence> = mapOf(
        "destination" to FieldExtractionConfidence.MISSING,
        "origin" to FieldExtractionConfidence.MISSING,
        "boardingPoint" to FieldExtractionConfidence.MISSING,
        "journeyDate" to FieldExtractionConfidence.MISSING,
        "departureTime" to FieldExtractionConfidence.MISSING,
        "scheduledArrival" to FieldExtractionConfidence.MISSING,
        "operator" to FieldExtractionConfidence.MISSING,
        "pnr" to FieldExtractionConfidence.MISSING,
        "serviceNumber" to FieldExtractionConfidence.MISSING,
        "busType" to FieldExtractionConfidence.MISSING,
        "seatNumber" to FieldExtractionConfidence.MISSING
    )

    private fun normalizeRawText(rawText: String): String {
        val unified = rawText
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .replace('\u00A0', ' ')
            .replace("\u200B", "")
            .replace("\uFEFF", "")
            .trim()
        if (unified.isEmpty()) return ""
        return unified.replace(
            Regex("(?i)(\\b[0-9OIlS]{1,2}(?:st|nd|rd|th)?)\\s*\\n\\s*(Jan(?:uary)?|Feb(?:ruary)?|Mar(?:ch)?|Apr(?:il)?|May|Jun(?:e)?|Jul(?:y)?|Aug(?:ust)?|Sep(?:tember)?|Oct(?:ober)?|Nov(?:ember)?|Dec(?:ember)?\\b)")
        ) { match ->
            "${match.groupValues[1]} ${match.groupValues[2]}"
        }
    }

    private fun isolatePrimaryAndSecondarySections(text: String): IsolatedSections {
        val pages = text.split(Regex("(?im)^\\s*---\\s*PAGE\\s+\\d+\\s*---\\s*$"))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        val keptLines = mutableListOf<String>()
        val page1Lines = mutableListOf<String>()

        pages.forEachIndexed { pageIdx, pageContent ->
            var hitBoilerplate = false
            for (line in pageContent.lines()) {
                val lower = line.trim().lowercase(Locale.US)
                if (BOILERPLATE_HEADINGS.any { heading -> lower.startsWith(heading) || lower == heading }) {
                    hitBoilerplate = true
                }
                if (!hitBoilerplate) {
                    keptLines.add(line)
                    if (pageIdx == 0) page1Lines.add(line)
                }
            }
        }

        val primary = page1Lines.joinToString("\n").trim().ifEmpty { text }
        val body = keptLines.joinToString("\n").trim().ifEmpty { text }
        return IsolatedSections(primaryText = primary, ticketBodyText = body)
    }

    private data class HeaderRouteInfo(
        val origin: String? = null,
        val destination: String? = null,
        val dateStr: String? = null
    )

    private fun extractHeaderRouteAndDate(
        primaryText: String,
        rejectedIssues: MutableList<String>
    ): HeaderRouteInfo {
        val topLinesList = primaryText.lines().take(12)
        val filteredTop = topLinesList
            .filter { line ->
                val l = line.lowercase(Locale.US)
                !NON_JOURNEY_DATE_LINE_KEYWORDS.any { l.contains(it) }
            }
            .joinToString("\n")

        val routeWithDateRegex = Pattern.compile(
            "(?im)^\\s*([A-Za-z][A-Za-z\\s.]{2,26}?)\\s*(?:-|–|—|->|\\bto\\b)\\s*([A-Za-z][A-Za-z\\s.]{2,26}?)\\s+on\\s+(?:(?:Mon|Tue|Wed|Thu|Fri|Sat|Sun)[a-z]*,?\\s+)?([0-9OIlS]{1,2}(?:st|nd|rd|th)?[-\\s]+(?:Jan(?:uary)?|Feb(?:ruary)?|Mar(?:ch)?|Apr(?:il)?|May|Jun(?:e)?|Jul(?:y)?|Aug(?:ust)?|Sep(?:tember)?|Oct(?:ober)?|Nov(?:ember)?|Dec(?:ember)?)[-\\s]+[0-9OIlS]{2,4}|[0-9OIlS]{1,4}[-/][0-9OIlS]{1,2}[-/][0-9OIlS]{2,4})\\b"
        )
        val m = routeWithDateRegex.matcher(filteredTop)
        if (m.find()) {
            val orig = validatePlaceCandidate(m.group(1))
            val dest = validatePlaceCandidate(m.group(2))
            val dt = normalizeAndValidateDate(m.group(3))
            if (orig == null && !m.group(1).isNullOrBlank()) rejectedIssues.add("Header origin rejected")
            if (dest == null && !m.group(2).isNullOrBlank()) rejectedIssues.add("Header destination rejected")
            return HeaderRouteInfo(origin = orig, destination = dest, dateStr = dt)
        }

        val standaloneHeaderDate = Pattern.compile(
            "(?im)(?:\\bon\\s+)?(?:Mon|Tue|Wed|Thu|Fri|Sat|Sun)[a-z]*,?\\s+([0-9OIlS]{1,2}(?:st|nd|rd|th)?[-\\s]+(?:Jan(?:uary)?|Feb(?:ruary)?|Mar(?:ch)?|Apr(?:il)?|May|Jun(?:e)?|Jul(?:y)?|Aug(?:ust)?|Sep(?:tember)?|Oct(?:ober)?|Nov(?:ember)?|Dec(?:ember)?)[-\\s]+[0-9OIlS]{2,4})\\b"
        ).matcher(filteredTop)
        if (standaloneHeaderDate.find()) {
            val dt = normalizeAndValidateDate(standaloneHeaderDate.group(1))
            if (dt != null) {
                return HeaderRouteInfo(dateStr = dt)
            }
        }
        return HeaderRouteInfo()
    }

    private data class StackedTicketFields(
        val originCity: String? = null,
        val boardingPoint: String? = null,
        val destinationCity: String? = null,
        val dropOffPoint: String? = null,
        val journeyDateStr: String? = null,
        val departureTimeStr: String? = null,
        val scheduledArrivalTimeStr: String? = null,
        val operator: String? = null,
        val busType: String? = null,
        val pnr: String? = null,
        val ticketNo: String? = null,
        val seatNumber: String? = null,
        val serviceNumber: String? = null
    )

    private fun extractStackedSections(
        primaryText: String,
        rejectedIssues: MutableList<String>
    ): StackedTicketFields {
        val lines = primaryText.lines().map { it.trim() }.filter { it.isNotEmpty() }
        var originCity: String? = null
        var boardingPoint: String? = null
        var destinationCity: String? = null
        var dropOffPoint: String? = null
        var journeyDateStr: String? = null
        var departureTimeStr: String? = null
        var scheduledArrivalTimeStr: String? = null
        var operator: String? = null
        var busType: String? = null
        var pnr: String? = null
        var ticketNo: String? = null
        var seatNumber: String? = null
        var serviceNumber: String? = null

        fun isSectionHeader(line: String): Boolean {
            val l = line.lowercase(Locale.US).trimEnd(':', '-', '.').trim()
            if (l in GENERIC_DOCUMENT_HEADINGS) return true
            return l == "journey date and time" || l == "journey date & time" ||
                l == "journey date" || l == "date of journey" ||
                l == "departure time" || l == "departure" ||
                l == "arrival time" || l == "scheduled arrival" ||
                l == "dropping date & time" || l == "dropping date and time" ||
                l == "travels" || l == "bus operator" || l == "operator" ||
                l == "from" || l == "origin" || l == "to" || l == "destination" ||
                l == "boarding point" || l == "dropping point" ||
                l == "ticket no" || l == "ticket number" ||
                l == "pnr" || l == "pnr no" ||
                l == "service no" || l == "service number" || l == "bus no" ||
                l == "seat no" || l == "seat number" ||
                l.startsWith("landmark:") || l.startsWith("boarding point contact") ||
                l.startsWith("reporting time") || l.startsWith("total fare") ||
                l.startsWith("passenger details") || l.startsWith("booking date") ||
                l.startsWith("payment") || l.startsWith("gst")
        }

        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            val lower = line.lowercase(Locale.US).trimEnd(':').trim()

            when {
                lower == "journey date and time" || lower == "journey date & time" ||
                    lower == "boarding date & time" || lower == "journey date" || lower == "date of journey" -> {
                    val valueLine = lines.getOrNull(i + 1)
                    if (valueLine != null && !isSectionHeader(valueLine) && !isNonJourneyDateLine(valueLine)) {
                        journeyDateStr = extractDateFromLine(valueLine) ?: journeyDateStr
                        departureTimeStr = extractTimeFromLine(valueLine) ?: departureTimeStr
                    }
                }
                lower == "departure time" || lower == "scheduled departure" || lower == "departure" -> {
                    val valueLine = lines.getOrNull(i + 1)
                    if (valueLine != null && !isSectionHeader(valueLine) && !isNonJourneyTimeLine(valueLine)) {
                        departureTimeStr = extractTimeFromLine(valueLine) ?: departureTimeStr
                    }
                }
                lower == "dropping date & time" || lower == "dropping date and time" ||
                    lower == "arrival date & time" || lower == "arrival time" || lower == "scheduled arrival" -> {
                    val valueLine = lines.getOrNull(i + 1)
                    if (valueLine != null && !isSectionHeader(valueLine) && !isNonJourneyTimeLine(valueLine)) {
                        scheduledArrivalTimeStr = extractTimeFromLine(valueLine) ?: scheduledArrivalTimeStr
                    }
                }
                lower == "travels" || lower == "bus operator" || lower == "operator" -> {
                    val opLine = lines.getOrNull(i + 1)
                    if (opLine != null && !isSectionHeader(opLine)) {
                        if (BUS_TYPE_KEYWORDS.any { opLine.lowercase(Locale.US).contains(it) }) {
                            if (!containsTaxOrInstructionNoise(opLine)) {
                                val nextType = lines.getOrNull(i + 2)?.takeIf { next ->
                                    !isSectionHeader(next) &&
                                        !containsTaxOrInstructionNoise(next) &&
                                        BUS_TYPE_KEYWORDS.any { next.lowercase(Locale.US).contains(it) }
                                }
                                val combinedType = if (nextType != null && opLine.length <= 10) "$opLine $nextType" else opLine
                                busType = cleanStationName(combinedType)
                            }
                        } else {
                            val validOp = validateOperatorCandidate(opLine)
                            if (validOp != null) {
                                operator = validOp
                                val typeLine = lines.getOrNull(i + 2)
                                if (typeLine != null && !isSectionHeader(typeLine) &&
                                    !containsTaxOrInstructionNoise(typeLine) &&
                                    BUS_TYPE_KEYWORDS.any { typeLine.lowercase(Locale.US).contains(it) }
                                ) {
                                    val nextType = lines.getOrNull(i + 3)?.takeIf { next ->
                                        !isSectionHeader(next) &&
                                            !containsTaxOrInstructionNoise(next) &&
                                            BUS_TYPE_KEYWORDS.any { next.lowercase(Locale.US).contains(it) }
                                    }
                                    val combinedType = if (nextType != null && typeLine.length <= 10) "$typeLine $nextType" else typeLine
                                    busType = cleanStationName(combinedType)
                                }
                            } else {
                                rejectedIssues.add("Operator candidate rejected")
                            }
                        }
                    }
                }
                lower == "from" || lower == "origin" -> {
                    val origLine = lines.getOrNull(i + 1)?.takeIf { !isSectionHeader(it) }
                    if (origLine != null) {
                        val validOrig = validatePlaceCandidate(origLine)
                        if (validOrig != null) {
                            originCity = validOrig
                        } else {
                            rejectedIssues.add("Stacked origin candidate rejected")
                        }
                    }
                }
                lower == "to" || lower == "destination" -> {
                    val destLine = lines.getOrNull(i + 1)?.takeIf { !isSectionHeader(it) }
                    if (destLine != null) {
                        val validDest = validatePlaceCandidate(destLine)
                        if (validDest != null) {
                            destinationCity = validDest
                        } else {
                            rejectedIssues.add("Stacked destination candidate rejected")
                        }
                    }
                }
                lower == "boarding point" -> {
                    val rawLine1 = lines.getOrNull(i + 1)?.takeIf { !isSectionHeader(it) }
                    val line1 = rawLine1?.let { stripStackedOcrPinGlyph(it) }
                    val line2 = lines.getOrNull(i + 2)?.takeIf { !isSectionHeader(it) && it.length <= 72 }
                    val validCity = validateBoardingPointCandidate(line1)
                    val validStop = validateBoardingPointCandidate(line2)
                    if (validCity != null) {
                        originCity = originCity ?: validCity
                        boardingPoint = validStop ?: validCity
                    } else {
                        if (rawLine1 != null) rejectedIssues.add("Boarding point candidate rejected")
                        if (validStop != null) boardingPoint = validStop
                    }
                }
                lower == "dropping point" || lower == "drop off point" || lower == "drop-off point" -> {
                    val rawLine1 = lines.getOrNull(i + 1)?.takeIf { !isSectionHeader(it) }
                    val line1 = rawLine1?.let { stripStackedOcrPinGlyph(it) }
                    val line2 = lines.getOrNull(i + 2)?.takeIf { !isSectionHeader(it) && it.length <= 120 }
                    val validCity = validatePlaceCandidate(line1)
                    val validStop = validatePlaceCandidate(line2, allowAddressDetail = true)
                    if (validCity != null) {
                        destinationCity = validCity
                        dropOffPoint = validStop ?: validCity
                    } else if (rawLine1 != null) {
                        rejectedIssues.add("Dropping point candidate rejected as non-place text")
                    }
                }
                lower == "service no" || lower == "service number" || lower == "bus no" -> {
                    val valLine = lines.getOrNull(i + 1)?.takeIf { !isSectionHeader(it) }
                    val tok = valLine?.split(Regex("\\s+"))?.firstOrNull()?.uppercase(Locale.US)
                    if (isValidServiceNumberCandidate(tok)) {
                        serviceNumber = tok
                    } else if (!tok.isNullOrBlank()) {
                        rejectedIssues.add("Stacked service number rejected ($tok)")
                    }
                }
                lower == "pnr" || lower == "pnr no" -> {
                    val valLine = lines.getOrNull(i + 1)?.takeIf { !isSectionHeader(it) }
                    val tok = valLine?.split(Regex("\\s+"))?.firstOrNull { it.any(Char::isDigit) && it.length in 5..18 }
                    if (tok != null) pnr = tok.uppercase(Locale.US)
                }
                lower == "ticket no" || lower == "ticket number" -> {
                    val valLine = lines.getOrNull(i + 1)?.takeIf { !isSectionHeader(it) }
                    val tok = valLine?.split(Regex("\\s+"))?.firstOrNull { it.any(Char::isDigit) && it.length in 5..18 }
                    if (tok != null) ticketNo = tok.uppercase(Locale.US)
                }
                lower == "seat no" || lower == "seat number" || lower.contains("seat no") -> {
                    val searchChunk = listOfNotNull(lines.getOrNull(i), lines.getOrNull(i + 1), lines.getOrNull(i + 2)).joinToString(" ")
                    val seatTok = extractSeatToken(searchChunk, allowPureNumeric = false)
                    if (seatTok != null) {
                        seatNumber = seatTok
                    }
                }
            }
            i++
        }

        if (seatNumber == null) {
            for (idx in lines.indices) {
                if (lines[idx].lowercase(Locale.US).contains("seat")) {
                    for (offset in 1..4) {
                        val row = lines.getOrNull(idx + offset) ?: break
                        val tok = extractSeatToken(row, allowPureNumeric = false)
                        if (tok != null) {
                            seatNumber = tok
                            break
                        }
                    }
                    if (seatNumber != null) break
                }
            }
        }

        return StackedTicketFields(
            originCity = originCity,
            boardingPoint = boardingPoint,
            destinationCity = destinationCity,
            dropOffPoint = dropOffPoint,
            journeyDateStr = journeyDateStr,
            departureTimeStr = departureTimeStr,
            scheduledArrivalTimeStr = scheduledArrivalTimeStr,
            operator = operator,
            busType = busType,
            pnr = pnr,
            ticketNo = ticketNo,
            seatNumber = seatNumber,
            serviceNumber = serviceNumber
        )
    }

    // --- SEMANTIC VALIDATION HELPERS ---

    internal fun validatePlaceCandidate(raw: String?, allowAddressDetail: Boolean = false): String? {
        val cleaned = cleanStationName(raw) ?: return null
        val maxLen = if (allowAddressDetail) 110 else 64
        if (cleaned.length < 2 || cleaned.length > maxLen) return null

        val lower = cleaned.lowercase(Locale.US)
        val stripped = lower.trim('(', ')', '[', ']', ',', '.', '-', ':', ' ')

        // Reject wrapped tax/parenthetical phrases like "(inclusive of GST)"
        if (cleaned.startsWith("(") && cleaned.endsWith(")")) return null
        if (cleaned.startsWith("(")) return null

        // Reject generic section headings, non-place stopwords, or boilerplate labels
        if (stripped in GENERIC_DOCUMENT_HEADINGS || stripped in NON_PLACE_SINGLE_WORDS) return null
        if (GENERIC_DOCUMENT_HEADINGS.any { heading ->
                heading.length >= 6 && (stripped == heading || stripped.startsWith("$heading:"))
            }
        ) {
            return null
        }

        // Reject GST, currency, fare, payment, or instruction noise
        if (containsTaxOrInstructionNoise(cleaned)) return null

        // Reject pure numbers, currencies, times, or dates
        if (cleaned.matches(Regex("^\\d+$"))) return null
        if (isValidTimeString(cleaned) || normalizeAndValidateDate(cleaned) != null) return null

        // Reject leading bare numeric list items or passenger counts such as "9, Chennai", "2. Madurai", "1) Tambaram"
        if (isLeadingNumberedOrCountItem(cleaned, allowAddressDetail = allowAddressDetail)) return null

        // Must contain at least one alphabetic word >= 2 letters
        val words = cleaned.split(Regex("\\s+"))
        if (!words.any { w -> w.count(Char::isLetter) >= 2 }) return null

        return cleaned
    }

    internal fun validateBoardingPointCandidate(raw: String?): String? {
        val place = validatePlaceCandidate(raw, allowAddressDetail = true) ?: return null
        val lower = place.lowercase(Locale.US)
        if (Regex("\\b\\d+\\s*(?:passengers?|adults?|children|kids?|seats?|pax)\\b", RegexOption.IGNORE_CASE).containsMatchIn(lower)) {
            return null
        }
        return place
    }

    internal fun isValidServiceNumberCandidate(raw: String?): Boolean {
        val token = raw?.trim()?.uppercase(Locale.US) ?: return false
        if (token.length !in 2..15) return false
        if (!token.matches(Regex("[A-Z0-9-]+"))) return false
        if (token in GENERIC_SERVICE_WORDS) return false
        // Genuine rail/bus service numbers contain digits (e.g. 12631, KA-01-F-4412, TN01N9921)
        return token.any(Char::isDigit)
    }

    internal fun validateTrainOrServiceName(raw: String?): String? {
        val cleaned = cleanStationName(raw) ?: return null
        val stripped = cleaned.lowercase(Locale.US).trim()
        if (stripped in GENERIC_DOCUMENT_HEADINGS) return null
        if (cleaned.uppercase(Locale.US) in GENERIC_SERVICE_WORDS) return null
        if (containsTaxOrInstructionNoise(cleaned)) return null
        return cleaned
    }

    private fun validateOperatorCandidate(raw: String?): String? {
        val cleaned = cleanStationName(raw) ?: return null
        val lower = cleaned.lowercase(Locale.US)
        if (lower in GENERIC_DOCUMENT_HEADINGS) return null
        if (containsTaxOrInstructionNoise(cleaned)) return null
        if (isLeadingNumberedOrCountItem(cleaned)) return null
        return cleaned
    }

    private fun filterModeDetectionLines(body: String): String {
        return body.lines().filter { raw ->
            val l = raw.trim().lowercase(Locale.US)
            if (l.isEmpty()) return@filter false
            val isPromoLine = l.contains("redrail") ||
                l.contains("use code") ||
                l.contains("coupon") ||
                l.contains("cashback") ||
                l.contains("promo") ||
                l.contains("did you know") ||
                l.contains("chat with") ||
                l.contains("routepass") ||
                (l.contains("get 1 ticket") && l.contains("free")) ||
                (l.contains("on train tickets") && (l.contains("off") || l.contains("save") || l.contains("code")))
            val isLandmarkLine = l.startsWith("landmark:") ||
                l.contains("opposite to") ||
                l.contains("infront of") ||
                l.contains("in front of") ||
                l.contains("next to")
            !isPromoLine && !(isLandmarkLine && l.contains("railway station"))
        }.joinToString("\n")
    }

    private fun extractSeatToken(text: String, allowPureNumeric: Boolean): String? {
        val pattern = if (allowPureNumeric) {
            "\\b([A-Z0-9]{1,3}-[0-9]{1,3}[A-Z]?|[0-9]{1,2}[A-Z]{1,3}|[A-Z]{1,2}[0-9]{1,2}|[0-9]{1,3})\\b"
        } else {
            "\\b(S[0-9]{1,2}-[0-9]{1,2}[A-Z]?|[A-Z]{1,2}-[0-9]{1,3}|[0-9]{1,2}[A-Z]{1,3}|[A-Z]{1,2}[0-9]{1,2})\\b"
        }
        val excludedSuffixes = setOf(
            "AM", "PM", "YR", "YRS", "KM", "HR", "HRS", "MIN", "SEC", "RS", "INR",
            "GST", "ST", "ND", "RD", "TH", "DEC", "NOV", "JAN", "FEB", "MAR", "APR",
            "MAY", "JUN", "JUL", "AUG", "SEP", "OCT", "MB", "GB"
        )
        for (m in Regex(pattern, RegexOption.IGNORE_CASE).findAll(text)) {
            val tok = m.groupValues[1].uppercase(Locale.US)
            if (!tok.any(Char::isDigit)) continue
            val lettersOnly = tok.replace(Regex("[^A-Z]"), "")
            if (lettersOnly in excludedSuffixes) continue
            // Reject common phone/date prefixes or year tokens like 2026
            if (tok.length == 4 && tok.all(Char::isDigit) && (tok.startsWith("19") || tok.startsWith("20"))) continue
            return tok
        }
        return null
    }

    private fun stripStackedOcrPinGlyph(line: String): String {
        val trimmed = line.trim()
        val match = Regex("^([0-9•*@#])[ \\t]+([A-Z][A-Za-z.\\s-]{2,})$").matchEntire(trimmed) ?: return trimmed
        val rest = match.groupValues[2].trim()
        val lowerRest = rest.lowercase(Locale.US)
        if (Regex("^(?:passengers?|adults?|children|kids?|seats?|persons?|pax|yrs?|years?)\\b").containsMatchIn(lowerRest)) {
            return trimmed
        }
        return rest
    }

    private fun isLeadingNumberedOrCountItem(text: String, allowAddressDetail: Boolean = false): Boolean {
        if (Regex("^\\s*\\d{1,3}\\s*[,.)\\-/]+\\s*.*").matches(text)) return true
        if (Regex("^\\s*\\d{1,3}\\s+(?:passengers?|adults?|children|kids?|seats?|persons?|pax)\\b.*", RegexOption.IGNORE_CASE).matches(text)) {
            return true
        }
        if (!allowAddressDetail && Regex("^\\s*\\d{1,3}\\s+[A-Za-z].*").matches(text)) {
            return true
        }
        return false
    }

    private fun containsTaxOrInstructionNoise(text: String): Boolean {
        val lower = text.lowercase(Locale.US)
        if (text.contains("₹") || text.contains("$")) return true
        if (TAX_OR_BILLING_PHRASES.any { lower.contains(it) }) return true
        if (INSTRUCTION_OR_BOILERPLATE_PHRASES.any { lower.contains(it) }) return true
        if (Regex("\\b(?:rs\\.?|inr)\\s*\\d+", RegexOption.IGNORE_CASE).containsMatchIn(lower)) return true
        return false
    }

    private fun isNonJourneyDateLine(line: String): Boolean {
        val l = line.lowercase(Locale.US)
        return NON_JOURNEY_DATE_LINE_KEYWORDS.any { l.contains(it) }
    }

    private fun isNonJourneyTimeLine(line: String): Boolean {
        val l = line.lowercase(Locale.US)
        return NON_JOURNEY_TIME_LINE_KEYWORDS.any { l.contains(it) }
    }

    private fun placesLookSameHub(a: String, b: String): Boolean {
        val la = a.lowercase(Locale.US).trim()
        val lb = b.lowercase(Locale.US).trim()
        return la == lb || la.contains(lb) || lb.contains(la)
    }

    private fun extractDateFromLine(line: String): String? {
        val m = Pattern.compile(
            "(?i)([0-9OIlS]{4}[-/][0-9OIlS]{1,2}[-/][0-9OIlS]{1,2}|[0-9OIlS]{1,2}[-/][0-9OIlS]{1,2}[-/][0-9OIlS]{2,4}|[0-9OIlS]{1,2}(?:st|nd|rd|th)?[-\\s]+(?:Jan(?:uary)?|Feb(?:ruary)?|Mar(?:ch)?|Apr(?:il)?|May|Jun(?:e)?|Jul(?:y)?|Aug(?:ust)?|Sep(?:tember)?|Oct(?:ober)?|Nov(?:ember)?|Dec(?:ember)?)[-\\s]+[0-9OIlS]{2,4})"
        ).matcher(line)
        return if (m.find()) normalizeAndValidateDate(m.group(1)) else null
    }

    private fun extractTimeFromLine(line: String): String? {
        val m = Pattern.compile(
            "(?i)((?:[01OIl]?[0-9OIlS]|2[0-3]):[0-5OIlS][0-9OIlS]\\s*(?:am|pm)|(?:[01OIl]?[0-9OIlS]|2[0-3]):[0-5OIlS][0-9OIlS])\\b"
        ).matcher(line)
        return if (m.find()) normalizeExtractedTime(m.group(1)) else null
    }

    private fun isLikelyNonRoutePhrase(left: String, right: String): Boolean {
        val l = left.lowercase(Locale.US)
        val r = right.lowercase(Locale.US)
        val noise = listOf(
            "cancellation", "terms", "refund", "hours", "click", "visit", "did you",
            "before", "until", "opposite", "infront", "in front", "according",
            "highlighted", "computed", "per seat", "gst", "information", "details"
        )
        return noise.any { l.contains(it) || r.contains(it) }
    }

    internal fun cleanStationName(raw: String?): String? {
        if (raw == null) return null
        val cleaned = raw.replace(Regex("[^a-zA-Z0-9\\s().,&'/+-]"), " ")
            .trim()
            .trim('-', ',', '.', ':')
            .replace(Regex("\\s+"), " ")
        return if (cleaned.length >= 2 && cleaned.any(Char::isLetter)) cleaned else null
    }

    private fun normalizeOcrNumericPart(token: String): String {
        val sb = StringBuilder(token.length)
        for (c in token) {
            sb.append(
                when (c) {
                    'O', 'o' -> '0'
                    'I', 'l', '|' -> '1'
                    'S', 's' -> '5'
                    'B' -> '8'
                    else -> c
                }
            )
        }
        return sb.toString()
    }

    private fun normalizeOcrDateCandidate(raw: String): String {
        val collapsed = raw.trim()
            .replace(Regex("\\s+"), " ")
            .replace(Regex("(?i)\\b(\\d{1,2})(?:st|nd|rd|th)\\b"), "$1")
        if (collapsed.matches(Regex("[0-9OIlSB]{1,4}[-/][0-9OIlSB]{1,2}[-/][0-9OIlSB]{2,4}"))) {
            return normalizeOcrNumericPart(collapsed)
        }
        val parts = collapsed.split(Regex("[-\\s]+"))
        if (parts.size == 3) {
            val day = normalizeOcrNumericPart(parts[0])
            val month = parts[1].replace(Regex("^(st|nd|rd|th)$", RegexOption.IGNORE_CASE), "")
            val year = normalizeOcrNumericPart(parts[2])
            val sep = if (collapsed.contains("-")) "-" else " "
            return "$day$sep$month$sep$year"
        }
        return collapsed
    }

    internal fun normalizeExtractedTime(rawTime: String?): String? {
        val raw = rawTime?.trim()?.replace(Regex("\\s+"), " ") ?: return null
        val m = Pattern.compile("(?i)^([0-9OIlSB]{1,2}):([0-9OIlSB]{2})(?:\\s*(am|pm))?$").matcher(raw)
        if (!m.matches()) return null
        val hh = normalizeOcrNumericPart(m.group(1) ?: return null)
        val mm = normalizeOcrNumericPart(m.group(2) ?: return null)
        val amPm = m.group(3)?.uppercase(Locale.US)
        val candidate = if (amPm != null) "$hh:$mm $amPm" else "$hh:$mm"
        return if (parseStrictTime(candidate) != null) candidate else null
    }

    /**
     * Strictly validates common ticket date formats without inventing invalid calendar dates
     * (e.g., rejects 31/02/2026 or 2026-13-45).
     */
    fun normalizeAndValidateDate(dateStr: String?): String? {
        val raw = dateStr?.trim() ?: return null
        if (raw.isEmpty()) return null
        val trimmed = normalizeOcrDateCandidate(raw)

        val formats = listOf(
            "dd-MMM-yyyy",
            "dd MMM yyyy",
            "dd-MMMM-yyyy",
            "dd MMMM yyyy",
            "dd/MM/yyyy",
            "dd-MM-yyyy",
            "yyyy-MM-dd",
            "yyyy/MM/dd",
            "dd/MM/yy",
            "dd-MM-yy"
        )
        for (pattern in formats) {
            try {
                val sdf = SimpleDateFormat(pattern, Locale.US).apply { isLenient = false }
                val parsed = sdf.parse(trimmed) ?: continue
                val cal = Calendar.getInstance().apply { time = parsed }
                val year = cal.get(Calendar.YEAR)
                if (year !in 2020..2100) continue
                return SimpleDateFormat("dd-MMM-yyyy", Locale.US).format(parsed)
            } catch (_: Exception) {
                // Try next strict pattern
            }
        }
        return null
    }

    fun isValidTimeString(timeStr: String?): Boolean {
        val trimmed = timeStr?.trim() ?: return false
        if (trimmed.isEmpty()) return false
        return parseStrictTime(trimmed) != null
    }

    private fun parseStrictTime(timeStr: String): Calendar? {
        val lower = timeStr.trim().lowercase(Locale.US)
        val pattern = if (lower.contains("am") || lower.contains("pm")) "hh:mm a" else "HH:mm"
        return try {
            val sdf = SimpleDateFormat(pattern, Locale.US).apply { isLenient = false }
            val date = sdf.parse(timeStr.trim()) ?: return null
            Calendar.getInstance().apply { time = date }
        } catch (_: Exception) {
            null
        }
    }

    fun parseTimeToTimestamp(timeStr: String?): Long? = parseTimeToTimestamp(timeStr, null)

    fun parseTimeToTimestamp(timeStr: String?, journeyDateStr: String?): Long? {
        if (timeStr.isNullOrBlank()) return null
        val normalizedTime = normalizeExtractedTime(timeStr) ?: timeStr.trim()
        val parsedTime = parseStrictTime(normalizedTime) ?: return null
        val baseCal = Calendar.getInstance()

        val validDate = normalizeAndValidateDate(journeyDateStr)
        if (validDate != null) {
            val dateParsed = SimpleDateFormat("dd-MMM-yyyy", Locale.US).apply { isLenient = false }.parse(validDate)
            if (dateParsed != null) {
                baseCal.time = dateParsed
                baseCal.set(Calendar.HOUR_OF_DAY, parsedTime.get(Calendar.HOUR_OF_DAY))
                baseCal.set(Calendar.MINUTE, parsedTime.get(Calendar.MINUTE))
                baseCal.set(Calendar.SECOND, 0)
                baseCal.set(Calendar.MILLISECOND, 0)
                return baseCal.timeInMillis
            }
        }

        baseCal.set(Calendar.HOUR_OF_DAY, parsedTime.get(Calendar.HOUR_OF_DAY))
        baseCal.set(Calendar.MINUTE, parsedTime.get(Calendar.MINUTE))
        baseCal.set(Calendar.SECOND, 0)
        baseCal.set(Calendar.MILLISECOND, 0)

        if (baseCal.timeInMillis < System.currentTimeMillis()) {
            baseCal.add(Calendar.DAY_OF_YEAR, 1)
        }
        return baseCal.timeInMillis
    }
}
