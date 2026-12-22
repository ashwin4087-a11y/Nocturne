package com.example

import android.app.Application
import com.example.data.db.NocturneDatabase
import com.example.data.repository.JourneyRepository
import com.example.data.repository.ReverseLocationRepository
import com.example.data.repository.RoutingRepository
import com.example.data.repository.SharedPrefsReverseAddressCache
import com.example.data.repository.UserSettingsRepository
import com.example.data.ticket.SharedPrefsSavedTicketStore
import com.example.map.MapOfflineCacheManager
import com.example.routing.NominatimGeocodingProvider
import com.example.routing.OsmRailProvider
import com.example.routing.OsrmRoadRoutingProvider
import com.example.service.NotificationHelper

class NocturneApplication : Application() {

    val database: NocturneDatabase by lazy {
        NocturneDatabase.getInstance(this)
    }

    val nominatimProvider: NominatimGeocodingProvider by lazy {
        NominatimGeocodingProvider()
    }

    val journeyRepository: JourneyRepository by lazy {
        JourneyRepository(
            journeyDao = database.journeyDao(),
            observationDao = database.observationDao(),
            persistedRouteDao = database.persistedRouteDao()
        )
    }

    val routingRepository: RoutingRepository by lazy {
        RoutingRepository(
            geocodingProvider = nominatimProvider,
            roadRoutingProvider = OsrmRoadRoutingProvider(),
            railDataProvider = OsmRailProvider(),
            cachedPlaceDao = database.cachedPlaceDao(),
            persistedRouteDao = database.persistedRouteDao()
        )
    }

    val reverseLocationRepository: ReverseLocationRepository by lazy {
        ReverseLocationRepository(
            reverseGeocodingProvider = nominatimProvider,
            cacheStore = SharedPrefsReverseAddressCache(this)
        )
    }

    val savedTicketStore: SharedPrefsSavedTicketStore by lazy {
        SharedPrefsSavedTicketStore(this)
    }

    val mapOfflineCacheManager: MapOfflineCacheManager by lazy {
        MapOfflineCacheManager(this)
    }

    val userSettingsRepository: UserSettingsRepository by lazy {
        UserSettingsRepository(this)
    }

    override fun onCreate() {
        super.onCreate()
        try {
            NotificationHelper.createChannels(this)
        } catch (e: Exception) {
            android.util.Log.w("NocturneApp", "Notification channel setup failed: ${e.message}")
        }
    }
}
