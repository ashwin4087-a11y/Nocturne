package com.example.data.ticket

import android.content.Context
import android.content.SharedPreferences
import com.example.data.model.ExtractedTicket
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi

@JsonClass(generateAdapter = true)
data class SavedTicketRecord(
    val journeyId: Long,
    val destinationName: String,
    val originName: String? = null,
    val boardingPoint: String? = null,
    val dropOffPoint: String? = null,
    val journeyDateStr: String? = null,
    val departureTimeStr: String? = null,
    val trainName: String? = null,
    val busType: String? = null,
    val seatNumber: String? = null,
    val serviceNumber: String? = null,
    val operator: String? = null,
    val transportMode: String = "BUS",
    val pnr: String? = null,
    val scheduledArrivalTimeStr: String? = null,
    val scheduledArrivalEpochMs: Long? = null,
    val wakeUpBufferMinutes: Int = 15,
    val extractionMethod: String = "TEXT_INPUT",
    val confirmedAtMs: Long = 0L
)

interface SavedTicketRepository {
    fun saveTicketForJourney(record: SavedTicketRecord)
    fun getTicketForJourney(journeyId: Long): SavedTicketRecord?
    fun getLatestTicket(): SavedTicketRecord?
    fun clearAll()
}

/**
 * Local offline store for confirmed ticket details (PNR, boarding/drop-off points,
 * date/departure time, coach, seat/berth, operator) keyed by journeyId.
 * Kept in SharedPreferences so Room schema v7 and migrations 1->7 remain untouched.
 */
class SharedPrefsSavedTicketStore(context: Context) : SavedTicketRepository {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val adapter = Moshi.Builder().build().adapter(SavedTicketRecord::class.java)

    override fun saveTicketForJourney(record: SavedTicketRecord) {
        try {
            val json = adapter.toJson(record)
            prefs.edit()
                .putString("$KEY_PREFIX${record.journeyId}", json)
                .putString(KEY_LATEST, json)
                .apply()
        } catch (_: Exception) {}
    }

    override fun getTicketForJourney(journeyId: Long): SavedTicketRecord? {
        val raw = prefs.getString("$KEY_PREFIX$journeyId", null) ?: return null
        return runCatching { adapter.fromJson(raw) }.getOrNull()
    }

    override fun getLatestTicket(): SavedTicketRecord? {
        val raw = prefs.getString(KEY_LATEST, null) ?: return null
        return runCatching { adapter.fromJson(raw) }.getOrNull()
    }

    override fun clearAll() {
        prefs.edit().clear().apply()
    }

    companion object {
        private const val PREFS_NAME = "nocturne_saved_ticket_prefs"
        private const val KEY_PREFIX = "ticket_journey_"
        private const val KEY_LATEST = "ticket_latest"

        fun fromConfirmedFields(
            journeyId: Long,
            destinationName: String,
            originName: String?,
            transportMode: String,
            pnr: String?,
            scheduledArrivalEpochMs: Long?,
            wakeUpBufferMinutes: Int,
            draft: ExtractedTicket?,
            confirmedAtMs: Long
        ): SavedTicketRecord {
            return SavedTicketRecord(
                journeyId = journeyId,
                destinationName = destinationName,
                originName = originName ?: draft?.origin,
                boardingPoint = draft?.boardingPoint,
                dropOffPoint = draft?.dropOffPoint ?: destinationName,
                journeyDateStr = draft?.journeyDateStr,
                departureTimeStr = draft?.departureTimeStr,
                trainName = draft?.trainName,
                busType = draft?.busType,
                seatNumber = draft?.seatNumber,
                serviceNumber = draft?.serviceNumber,
                operator = draft?.operator,
                transportMode = transportMode,
                pnr = pnr ?: draft?.pnr,
                scheduledArrivalTimeStr = draft?.scheduledArrivalTimeStr,
                scheduledArrivalEpochMs = scheduledArrivalEpochMs ?: draft?.scheduledArrivalEpochMs,
                wakeUpBufferMinutes = wakeUpBufferMinutes,
                extractionMethod = draft?.extractionMethod?.name ?: "TEXT_INPUT",
                confirmedAtMs = confirmedAtMs
            )
        }
    }
}
