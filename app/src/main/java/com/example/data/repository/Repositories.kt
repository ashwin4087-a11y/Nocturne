package com.example.data.repository

import android.content.Context
import android.content.SharedPreferences
import com.example.data.db.JourneyDao
import com.example.data.db.ObservationDao
import com.example.data.db.PersistedRouteDao
import com.example.data.db.RouteGeometryCodec
import com.example.data.model.ConfidenceLevel
import com.example.data.model.DistanceSource
import com.example.data.model.JourneyEntity
import com.example.data.model.JourneyStatus
import com.example.data.model.ObservationEntity
import com.example.data.model.PersistedRouteEntity
import com.example.data.model.RouteOption
import com.example.data.model.ThemePreference
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOf
import java.util.Locale

class JourneyRepository(
    private val journeyDao: JourneyDao,
    private val observationDao: ObservationDao,
    private val persistedRouteDao: PersistedRouteDao? = null
) {
    val activeJourneyFlow: Flow<JourneyEntity?> = journeyDao.getActiveJourneyFlow()
    val allJourneysFlow: Flow<List<JourneyEntity>> = journeyDao.getAllJourneysFlow()

    fun observeRecentObservations(journeyId: Long): Flow<List<ObservationEntity>> {
        return observationDao.observeRecentObservations(journeyId)
    }

    suspend fun getActiveJourneyDirect(): JourneyEntity? {
        return journeyDao.getActiveJourneyDirect()
    }

    suspend fun tryStartNewJourney(
        destinationName: String,
        destinationLat: Double,
        destinationLon: Double,
        wakeUpBufferMinutes: Int,
        circuityFactor: Double = 1.25,
        routeDistanceSource: String = "ESTIMATED_ROUTE",
        referenceRouteSummary: String? = null,
        transportMode: String = "BUS",
        ticketPnr: String? = null,
        scheduledArrivalTimestamp: Long? = null,
        originName: String? = null,
        replaceExisting: Boolean = false
    ): Result<Long> {
        val newJourney = JourneyEntity(
            destinationName = destinationName,
            destinationLat = destinationLat,
            destinationLon = destinationLon,
            wakeUpBufferMinutes = wakeUpBufferMinutes,
            routeCircuityFactor = circuityFactor,
            isRouteAware = routeDistanceSource == "MAPPED_ROUTE",
            status = JourneyStatus.ACTIVE,
            startTimestamp = System.currentTimeMillis(),
            routeDistanceSource = routeDistanceSource,
            referenceRouteSummary = referenceRouteSummary,
            transportMode = transportMode,
            ticketPnr = ticketPnr,
            scheduledArrivalTimestamp = scheduledArrivalTimestamp,
            originName = originName
        )
        val id = journeyDao.startSingleActiveJourney(newJourney, replaceExisting)
            ?: return Result.failure(
                IllegalStateException("An active journey is already in progress. End or complete it before starting another.")
            )
        return Result.success(id)
    }

    suspend fun startNewJourney(
        destinationName: String,
        destinationLat: Double,
        destinationLon: Double,
        wakeUpBufferMinutes: Int,
        circuityFactor: Double = 1.25,
        routeDistanceSource: String = "ESTIMATED_ROUTE",
        referenceRouteSummary: String? = null,
        transportMode: String = "BUS",
        ticketPnr: String? = null,
        scheduledArrivalTimestamp: Long? = null,
        originName: String? = null,
        replaceExisting: Boolean = false
    ): Long {
        return tryStartNewJourney(
            destinationName = destinationName,
            destinationLat = destinationLat,
            destinationLon = destinationLon,
            wakeUpBufferMinutes = wakeUpBufferMinutes,
            circuityFactor = circuityFactor,
            routeDistanceSource = routeDistanceSource,
            referenceRouteSummary = referenceRouteSummary,
            transportMode = transportMode,
            ticketPnr = ticketPnr,
            scheduledArrivalTimestamp = scheduledArrivalTimestamp,
            originName = originName,
            replaceExisting = replaceExisting
        ).getOrThrow()
    }

    suspend fun prepareDraftJourney(
        destinationName: String,
        destinationLat: Double,
        destinationLon: Double,
        wakeUpBufferMinutes: Int,
        circuityFactor: Double = 1.25,
        routeDistanceSource: String = "ESTIMATED_ROUTE",
        referenceRouteSummary: String? = null,
        transportMode: String = "BUS",
        ticketPnr: String? = null,
        scheduledArrivalTimestamp: Long? = null,
        originName: String? = null
    ): Long {
        val draft = JourneyEntity(
            destinationName = destinationName,
            destinationLat = destinationLat,
            destinationLon = destinationLon,
            wakeUpBufferMinutes = wakeUpBufferMinutes,
            routeCircuityFactor = circuityFactor,
            isRouteAware = routeDistanceSource == "MAPPED_ROUTE",
            status = JourneyStatus.IDLE,
            startTimestamp = System.currentTimeMillis(),
            routeDistanceSource = routeDistanceSource,
            referenceRouteSummary = referenceRouteSummary,
            transportMode = transportMode,
            ticketPnr = ticketPnr,
            scheduledArrivalTimestamp = scheduledArrivalTimestamp,
            originName = originName
        )
        return journeyDao.insertJourney(draft)
    }

    suspend fun activateDraftJourney(journeyId: Long, replaceExisting: Boolean = false): Boolean {
        val target = journeyDao.getJourneyById(journeyId) ?: return false
        if (!target.status.canTransitionTo(JourneyStatus.ACTIVE)) return false
        val existingActive = journeyDao.getActiveJourneyDirect()
        if (existingActive != null && existingActive.id != journeyId) {
            if (!replaceExisting) return false
            journeyDao.cancelAllActiveJourneys()
        }
        journeyDao.updateJourney(
            target.copy(
                status = JourneyStatus.ACTIVE,
                startTimestamp = System.currentTimeMillis()
            )
        )
        return true
    }

    suspend fun updateJourney(journey: JourneyEntity) {
        journeyDao.updateJourney(journey)
    }

    suspend fun endJourney(journeyId: Long, completed: Boolean): Boolean {
        val current = journeyDao.getJourneyById(journeyId) ?: return false
        val targetStatus = if (completed) JourneyStatus.COMPLETED else JourneyStatus.CANCELLED
        if (!current.status.canTransitionTo(targetStatus)) {
            return false
        }
        val rowsUpdated = journeyDao.transitionActiveJourneyStatus(
            journeyId = journeyId,
            newStatus = targetStatus,
            completedAt = System.currentTimeMillis()
        )
        if (rowsUpdated == 0 && current.status == JourneyStatus.IDLE) {
            journeyDao.updateJourney(
                current.copy(
                    status = targetStatus,
                    completedTimestamp = System.currentTimeMillis()
                )
            )
            return true
        }
        return rowsUpdated > 0
    }

    suspend fun endAllActiveJourneys(completed: Boolean = false): Int {
        val actives = journeyDao.getAllActiveJourneysDirect()
        var ended = 0
        for (journey in actives) {
            if (endJourney(journey.id, completed)) {
                ended++
            }
        }
        return ended
    }

    suspend fun recordObservation(observation: ObservationEntity) {
        observationDao.insertObservation(observation)
    }

    suspend fun getRecentObservations(journeyId: Long): List<ObservationEntity> {
        return observationDao.getRecentObservations(journeyId)
    }

    suspend fun clearHistory() {
        journeyDao.clearAllJourneys()
        observationDao.clearAllObservations()
        persistedRouteDao?.clearJourneyBoundRoutes()
    }

    suspend fun saveVerifiedJourneyRoute(
        journeyId: Long,
        route: RouteOption,
        originLat: Double?,
        originLon: Double?,
        destLat: Double,
        destLon: Double
    ): Boolean {
        val dao = persistedRouteDao ?: return false
        if (route.distanceSource != DistanceSource.MAPPED_ROUTE) return false
        val routeKey = if (originLat != null && originLon != null) {
            String.format(Locale.US, "%s:%.4f,%.4f->%.4f,%.4f", route.mode.name, originLat, originLon, destLat, destLon)
        } else {
            String.format(Locale.US, "%s:journey_%d->%.4f,%.4f", route.mode.name, journeyId, destLat, destLon)
        }

        val entity = RouteGeometryCodec.buildVerifiedEntityOrNull(
            journeyId = journeyId,
            routeKey = routeKey,
            routeType = route.mode.name,
            providerName = route.providerName ?: "",
            providerProvenance = route.providerProvenance ?: "",
            verificationStatus = route.verificationStatus,
            summary = route.summary,
            distanceKm = route.distanceKm,
            durationMinutes = route.durationMinutes,
            points = route.polylinePoints,
            retrievedAtMs = route.retrievedAtMs ?: System.currentTimeMillis()
        ) ?: return false

        dao.replaceJourneyRoute(journeyId, entity)
        return true
    }

    suspend fun getVerifiedRouteForJourney(journeyId: Long): PersistedRouteEntity? {
        return persistedRouteDao?.getRouteForJourney(journeyId)
    }

    fun observeVerifiedRouteForJourney(journeyId: Long): Flow<PersistedRouteEntity?> {
        return persistedRouteDao?.observeRouteForJourney(journeyId) ?: flowOf(null)
    }
}

class UserSettingsRepository(context: Context) {
    companion object {
        const val DEFAULT_WAKE_UP_BUFFER_MINUTES = 15
        val SUPPORTED_WAKE_UP_BUFFERS = listOf(15, 20, 30, 45, 60)
    }

    private val prefs: SharedPreferences =
        context.getSharedPreferences("nocturne_settings", Context.MODE_PRIVATE)

    private val _themeFlow = MutableStateFlow(getThemePreference())
    val themeFlow = _themeFlow.asStateFlow()

    private val _defaultBufferFlow = MutableStateFlow(getDefaultBufferMinutes())
    val defaultBufferFlow = _defaultBufferFlow.asStateFlow()

    fun getThemePreference(): ThemePreference {
        val name = prefs.getString("theme_mode", ThemePreference.SYSTEM.name)
        return try {
            ThemePreference.valueOf(name ?: ThemePreference.SYSTEM.name)
        } catch (e: Exception) {
            ThemePreference.SYSTEM
        }
    }

    fun setThemePreference(pref: ThemePreference) {
        prefs.edit().putString("theme_mode", pref.name).apply()
        _themeFlow.value = pref
    }

    fun getDefaultBufferMinutes(): Int {
        val stored = prefs.getInt("default_buffer_minutes", DEFAULT_WAKE_UP_BUFFER_MINUTES)
        return if (stored in SUPPORTED_WAKE_UP_BUFFERS) stored else DEFAULT_WAKE_UP_BUFFER_MINUTES
    }

    fun setDefaultBufferMinutes(minutes: Int) {
        val normalized = if (minutes in SUPPORTED_WAKE_UP_BUFFERS) minutes else DEFAULT_WAKE_UP_BUFFER_MINUTES
        prefs.edit().putInt("default_buffer_minutes", normalized).apply()
        _defaultBufferFlow.value = normalized
    }

    fun isReduceMotionEnabled(): Boolean {
        return prefs.getBoolean("reduce_motion", false)
    }

    fun setReduceMotionEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("reduce_motion", enabled).apply()
    }

    fun isOnboardingCompleted(): Boolean {
        return prefs.getBoolean("onboarding_done", false)
    }

    fun setOnboardingCompleted(completed: Boolean) {
        prefs.edit().putBoolean("onboarding_done", completed).apply()
    }
}
