package com.example.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import com.example.data.model.CachedPlaceEntity
import com.example.data.model.JourneyEntity
import com.example.data.model.JourneyStatus
import com.example.data.model.ObservationEntity
import com.example.data.model.PersistedRouteEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface JourneyDao {
    @Query("SELECT * FROM journeys WHERE status = 'ACTIVE' ORDER BY id DESC LIMIT 1")
    fun getActiveJourneyFlow(): Flow<JourneyEntity?>

    @Query("SELECT * FROM journeys WHERE status = 'ACTIVE' ORDER BY id DESC LIMIT 1")
    suspend fun getActiveJourneyDirect(): JourneyEntity?

    @Query("SELECT * FROM journeys ORDER BY id DESC")
    fun getAllJourneysFlow(): Flow<List<JourneyEntity>>

    @Query("SELECT * FROM journeys WHERE id = :id")
    suspend fun getJourneyById(id: Long): JourneyEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertJourney(journey: JourneyEntity): Long

    @Update
    suspend fun updateJourney(journey: JourneyEntity)

    @Query("SELECT COUNT(*) FROM journeys WHERE status = 'ACTIVE'")
    suspend fun countActiveJourneys(): Int

    @Query("SELECT * FROM journeys WHERE status = 'ACTIVE' ORDER BY id DESC")
    suspend fun getAllActiveJourneysDirect(): List<JourneyEntity>

    @Query("UPDATE journeys SET status = 'CANCELLED', completedTimestamp = :cancelledAt, snoozeTriggerAtMs = 0 WHERE status = 'ACTIVE'")
    suspend fun cancelAllActiveJourneys(cancelledAt: Long = System.currentTimeMillis())

    @Query("UPDATE journeys SET status = :newStatus, completedTimestamp = :completedAt, snoozeTriggerAtMs = 0 WHERE id = :journeyId AND status = 'ACTIVE'")
    suspend fun transitionActiveJourneyStatus(journeyId: Long, newStatus: JourneyStatus, completedAt: Long): Int

    @Query("UPDATE journeys SET snoozeTriggerAtMs = :snoozeTriggerAtMs WHERE status = 'ACTIVE'")
    suspend fun updateActiveSnoozeTriggerAtMs(snoozeTriggerAtMs: Long)

    @Query("UPDATE journeys SET alarmTriggered = :alarmTriggered, alarmTriggeredTimestamp = :triggeredAtMs, snoozeTriggerAtMs = 0 WHERE id = :journeyId AND status = 'ACTIVE'")
    suspend fun markActiveAlarmTriggeredAndClearSnooze(journeyId: Long, alarmTriggered: Boolean, triggeredAtMs: Long)

    @Transaction
    suspend fun startSingleActiveJourney(newJourney: JourneyEntity, replaceExisting: Boolean): Long? {
        val existingActive = getActiveJourneyDirect()
        if (existingActive != null) {
            if (!replaceExisting) {
                return null
            }
            cancelAllActiveJourneys()
        }
        return insertJourney(newJourney)
    }

    @Query("DELETE FROM journeys")
    suspend fun clearAllJourneys()
}

@Dao
interface ObservationDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertObservation(observation: ObservationEntity)

    @Query("SELECT * FROM observations WHERE journeyId = :journeyId ORDER BY timestamp DESC LIMIT 30")
    suspend fun getRecentObservations(journeyId: Long): List<ObservationEntity>

    @Query("SELECT * FROM observations WHERE journeyId = :journeyId ORDER BY timestamp DESC LIMIT 10")
    fun observeRecentObservations(journeyId: Long): Flow<List<ObservationEntity>>

    @Query("DELETE FROM observations WHERE journeyId = :journeyId")
    suspend fun deleteObservationsForJourney(journeyId: Long)

    @Query("DELETE FROM observations")
    suspend fun clearAllObservations()
}

@Dao
interface CachedPlaceDao {
    @Query("SELECT * FROM cached_places WHERE normalizedQuery = :normalizedQuery ORDER BY id ASC")
    suspend fun getExactQueryMatches(normalizedQuery: String): List<CachedPlaceEntity>

    @Query(
        "SELECT * FROM cached_places WHERE LOWER(name) LIKE '%' || :lowerTerm || '%' " +
            "OR LOWER(locality) LIKE '%' || :lowerTerm || '%' ORDER BY cachedAtMs DESC LIMIT 20"
    )
    suspend fun searchCachedPlaces(lowerTerm: String): List<CachedPlaceEntity>

    @Query("SELECT * FROM cached_places ORDER BY cachedAtMs DESC LIMIT :limit")
    suspend fun getRecentCachedPlaces(limit: Int = 10): List<CachedPlaceEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPlaces(places: List<CachedPlaceEntity>)

    @Query("DELETE FROM cached_places WHERE normalizedQuery = :normalizedQuery")
    suspend fun deletePlacesForQuery(normalizedQuery: String)

    @Transaction
    suspend fun replaceQueryCache(normalizedQuery: String, places: List<CachedPlaceEntity>) {
        deletePlacesForQuery(normalizedQuery)
        if (places.isNotEmpty()) {
            insertPlaces(places)
        }
    }

    @Query("DELETE FROM cached_places")
    suspend fun clearAllCachedPlaces()
}

@Dao
interface PersistedRouteDao {
    @Query("SELECT * FROM persisted_routes WHERE routeKey = :routeKey AND journeyId IS NULL ORDER BY retrievedAtMs DESC LIMIT 1")
    suspend fun getCachedRouteByKey(routeKey: String): PersistedRouteEntity?

    @Query("SELECT * FROM persisted_routes WHERE journeyId = :journeyId ORDER BY id DESC LIMIT 1")
    suspend fun getRouteForJourney(journeyId: Long): PersistedRouteEntity?

    @Query("SELECT * FROM persisted_routes WHERE journeyId = :journeyId ORDER BY id DESC LIMIT 1")
    fun observeRouteForJourney(journeyId: Long): Flow<PersistedRouteEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertRoute(route: PersistedRouteEntity): Long

    @Query("DELETE FROM persisted_routes WHERE routeKey = :routeKey AND journeyId IS NULL")
    suspend fun deleteCachedRoutesForKey(routeKey: String)

    @Query("DELETE FROM persisted_routes WHERE journeyId = :journeyId")
    suspend fun deleteRoutesForJourney(journeyId: Long)

    @Transaction
    suspend fun replaceCachedRoute(route: PersistedRouteEntity) {
        deleteCachedRoutesForKey(route.routeKey)
        insertRoute(route)
    }

    @Transaction
    suspend fun replaceJourneyRoute(journeyId: Long, route: PersistedRouteEntity) {
        deleteRoutesForJourney(journeyId)
        insertRoute(route.copy(journeyId = journeyId))
    }

    @Query("DELETE FROM persisted_routes WHERE journeyId IS NOT NULL")
    suspend fun clearJourneyBoundRoutes()

    @Query("DELETE FROM persisted_routes")
    suspend fun clearAllRoutes()
}
