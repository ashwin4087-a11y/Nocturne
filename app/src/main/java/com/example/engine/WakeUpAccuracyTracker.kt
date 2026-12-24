package com.example.engine

import android.content.Context
import com.example.data.model.JourneyEntity
import com.example.data.model.JourneyStatus
import com.example.data.model.VehicleMovementState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.roundToInt

enum class WakeUpWindowClassification {
    BEFORE_WINDOW,
    ON_TARGET,
    AFTER_WINDOW,
    NOT_FIRED
}

data class WakeUpAccuracyRecord(
    val journeyId: Long,
    val transportMode: String,
    val targetLeadTimeMinutes: Int,
    val actualArrivalTimestampMs: Long,
    val alarmFiredTimestampMs: Long?,
    val actualLeadTimeMinutes: Double?,
    val signedTimingErrorMinutes: Double?,
    val absoluteTimingErrorMinutes: Double?,
    val classification: WakeUpWindowClassification,
    val isVerifiedArrival: Boolean,
    val routeDistanceKm: Double,
    val travelDurationMinutes: Long
)

data class RuntimeTelemetrySnapshot(
    val journeyId: Long,
    val estimatedArrivalTimeMs: Long,
    val etaEvaluatedAtMs: Long,
    val movementState: VehicleMovementState,
    val effectiveSpeedKmh: Double,
    val targetAlarmTriggerMs: Long
)

/**
 * Evaluates post-trip wake-up timing accuracy strictly on verified completed arrivals.
 */
object WakeUpAccuracyEvaluator {
    const val DEFAULT_TARGET_LEAD_MINUTES = 15
    private const val ON_TARGET_TOLERANCE_MINUTES = 3.0

    fun evaluate(
        journey: JourneyEntity,
        actualArrivalTimestampMs: Long,
        targetLeadTimeMinutes: Int = journey.wakeUpBufferMinutes.takeIf { it > 0 } ?: DEFAULT_TARGET_LEAD_MINUTES
    ): WakeUpAccuracyRecord {
        val isVerifiedArrival = journey.status == JourneyStatus.COMPLETED ||
            (actualArrivalTimestampMs > journey.startTimestamp && journey.remainingDistanceKm <= 2.5)
        val travelDurationMin = ((actualArrivalTimestampMs - journey.startTimestamp) / 60_000L).coerceAtLeast(0L)
        val firedAtMs = journey.alarmTriggeredTimestamp?.takeIf { journey.alarmTriggered && it > 0L }

        if (firedAtMs == null) {
            return WakeUpAccuracyRecord(
                journeyId = journey.id,
                transportMode = journey.transportMode,
                targetLeadTimeMinutes = targetLeadTimeMinutes,
                actualArrivalTimestampMs = actualArrivalTimestampMs,
                alarmFiredTimestampMs = null,
                actualLeadTimeMinutes = null,
                signedTimingErrorMinutes = null,
                absoluteTimingErrorMinutes = null,
                classification = WakeUpWindowClassification.NOT_FIRED,
                isVerifiedArrival = isVerifiedArrival,
                routeDistanceKm = journey.remainingDistanceKm,
                travelDurationMinutes = travelDurationMin
            )
        }

        val actualLeadMin = (actualArrivalTimestampMs - firedAtMs) / 60_000.0
        val signedErrorMin = actualLeadMin - targetLeadTimeMinutes.toDouble()
        val absErrorMin = abs(signedErrorMin)
        val classification = when {
            signedErrorMin > ON_TARGET_TOLERANCE_MINUTES -> WakeUpWindowClassification.BEFORE_WINDOW
            signedErrorMin < -ON_TARGET_TOLERANCE_MINUTES -> WakeUpWindowClassification.AFTER_WINDOW
            else -> WakeUpWindowClassification.ON_TARGET
        }

        return WakeUpAccuracyRecord(
            journeyId = journey.id,
            transportMode = journey.transportMode,
            targetLeadTimeMinutes = targetLeadTimeMinutes,
            actualArrivalTimestampMs = actualArrivalTimestampMs,
            alarmFiredTimestampMs = firedAtMs,
            actualLeadTimeMinutes = actualLeadMin,
            signedTimingErrorMinutes = signedErrorMin,
            absoluteTimingErrorMinutes = absErrorMin,
            classification = classification,
            isVerifiedArrival = isVerifiedArrival,
            routeDistanceKm = journey.remainingDistanceKm,
            travelDurationMinutes = travelDurationMin
        )
    }
}

/**
 * Local privacy-preserving historical pace calibration & completed wake-up accuracy log.
 * Never trains on unverified/cancelled journeys and never overrides live sustained GPS speeds.
 */
class HistoricalCalibrationStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(
        "nocturne_historical_calibration",
        Context.MODE_PRIVATE
    )

    companion object {
        private const val KEY_ACCURACY_RECORDS = "accuracy_records_json"
        private const val KEY_MODE_MULTIPLIER_PREFIX = "mode_speed_multiplier_"
        private const val KEY_LAST_RECORDED_JOURNEY_ID = "last_recorded_journey_id"
        private const val MAX_STORED_RECORDS = 25
    }

    fun recordVerifiedCompletion(
        journey: JourneyEntity,
        actualArrivalTimestampMs: Long,
        observedTripDistanceKm: Double
    ): WakeUpAccuracyRecord {
        val completedView = journey.copy(
            status = JourneyStatus.COMPLETED,
            completedTimestamp = actualArrivalTimestampMs
        )
        val metric = WakeUpAccuracyEvaluator.evaluate(completedView, actualArrivalTimestampMs)
        val lastRecordedId = prefs.getLong(KEY_LAST_RECORDED_JOURNEY_ID, -1L)
        if (lastRecordedId == journey.id && journey.id > 0L) {
            return metric
        }
        saveAccuracyRecord(metric)

        val edit = prefs.edit().putLong(KEY_LAST_RECORDED_JOURNEY_ID, journey.id)
        if (metric.isVerifiedArrival &&
            observedTripDistanceKm >= 15.0 &&
            metric.travelDurationMinutes >= 20L
        ) {
            val nominalSpeed = when (journey.transportMode.uppercase()) {
                "TRAIN" -> 68.0
                "CAR" -> 64.0
                else -> 58.0
            }
            val realizedSpeed = observedTripDistanceKm / (metric.travelDurationMinutes / 60.0)
            if (realizedSpeed in 30.0..110.0) {
                val ratio = (realizedSpeed / nominalSpeed).coerceIn(0.85, 1.15)
                val key = KEY_MODE_MULTIPLIER_PREFIX + journey.transportMode.uppercase()
                val existing = prefs.getFloat(key, 1.0f).toDouble()
                val updated = ((existing * 0.80) + (ratio * 0.20)).coerceIn(0.85, 1.15)
                edit.putFloat(key, updated.toFloat())
            }
        }
        edit.apply()
        return metric
    }

    fun getSpeedMultiplierForMode(transportMode: String): Double {
        val key = KEY_MODE_MULTIPLIER_PREFIX + transportMode.trim().uppercase()
        return prefs.getFloat(key, 1.0f).toDouble().coerceIn(0.85, 1.15)
    }

    fun getAccuracyRecords(): List<WakeUpAccuracyRecord> {
        val raw = prefs.getString(KEY_ACCURACY_RECORDS, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    val fired = if (obj.has("alarmFiredMs") && !obj.isNull("alarmFiredMs")) obj.getLong("alarmFiredMs") else null
                    val actualLead = if (obj.has("actualLeadMin") && !obj.isNull("actualLeadMin")) obj.getDouble("actualLeadMin") else null
                    val signedErr = if (obj.has("signedErrMin") && !obj.isNull("signedErrMin")) obj.getDouble("signedErrMin") else null
                    val absErr = if (obj.has("absErrMin") && !obj.isNull("absErrMin")) obj.getDouble("absErrMin") else null
                    add(
                        WakeUpAccuracyRecord(
                            journeyId = obj.getLong("journeyId"),
                            transportMode = obj.optString("mode", "BUS"),
                            targetLeadTimeMinutes = obj.optInt("targetLeadMin", 15),
                            actualArrivalTimestampMs = obj.getLong("actualArrivalMs"),
                            alarmFiredTimestampMs = fired,
                            actualLeadTimeMinutes = actualLead,
                            signedTimingErrorMinutes = signedErr,
                            absoluteTimingErrorMinutes = absErr,
                            classification = runCatching {
                                WakeUpWindowClassification.valueOf(obj.optString("classification", "NOT_FIRED"))
                            }.getOrDefault(WakeUpWindowClassification.NOT_FIRED),
                            isVerifiedArrival = obj.optBoolean("verified", false),
                            routeDistanceKm = obj.optDouble("distKm", 0.0),
                            travelDurationMinutes = obj.optLong("durationMin", 0L)
                        )
                    )
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun saveAccuracyRecord(record: WakeUpAccuracyRecord) {
        val updated = (listOf(record) + getAccuracyRecords().filterNot { it.journeyId == record.journeyId })
            .take(MAX_STORED_RECORDS)
        val arr = JSONArray()
        for (r in updated) {
            arr.put(
                JSONObject().apply {
                    put("journeyId", r.journeyId)
                    put("mode", r.transportMode)
                    put("targetLeadMin", r.targetLeadTimeMinutes)
                    put("actualArrivalMs", r.actualArrivalTimestampMs)
                    if (r.alarmFiredTimestampMs != null) put("alarmFiredMs", r.alarmFiredTimestampMs)
                    if (r.actualLeadTimeMinutes != null) put("actualLeadMin", (r.actualLeadTimeMinutes * 10.0).roundToInt() / 10.0)
                    if (r.signedTimingErrorMinutes != null) put("signedErrMin", (r.signedTimingErrorMinutes * 10.0).roundToInt() / 10.0)
                    if (r.absoluteTimingErrorMinutes != null) put("absErrMin", (r.absoluteTimingErrorMinutes * 10.0).roundToInt() / 10.0)
                    put("classification", r.classification.name)
                    put("verified", r.isVerifiedArrival)
                    put("distKm", r.routeDistanceKm)
                    put("durationMin", r.travelDurationMinutes)
                }
            )
        }
        prefs.edit().putString(KEY_ACCURACY_RECORDS, arr.toString()).apply()
    }
}

/**
 * Process-wide coherent runtime telemetry holder (arrival epoch, movement state, and alarm deadline)
 * synchronized across foreground tracking service, ViewModel, and UI without altering Room v7 schema.
 */
object JourneyRuntimeTelemetryHolder {
    private val _snapshotFlow = MutableStateFlow<RuntimeTelemetrySnapshot?>(null)
    val snapshotFlow = _snapshotFlow.asStateFlow()

    fun publish(snapshot: RuntimeTelemetrySnapshot) {
        _snapshotFlow.value = snapshot
    }

    fun clearForJourney(journeyId: Long? = null) {
        val cur = _snapshotFlow.value
        if (journeyId == null || cur?.journeyId == journeyId) {
            _snapshotFlow.value = null
        }
    }
}
