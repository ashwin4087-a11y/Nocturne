package com.example

import android.app.Application
import com.example.data.db.NocturneDatabase
import com.example.data.repository.JourneyRepository
import com.example.data.repository.RoutingRepository
import com.example.data.repository.UserSettingsRepository
import com.example.routing.NominatimGeocodingProvider
import com.example.routing.OsmRailProvider
import com.example.routing.OsrmRoadRoutingProvider
import com.example.service.NotificationHelper

class NocturneApplication : Application() {

    val database: NocturneDatabase by lazy {
        NocturneDatabase.getInstance(this)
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
            geocodingProvider = NominatimGeocodingProvider(),
            roadRoutingProvider = OsrmRoadRoutingProvider(),
            railDataProvider = OsmRailProvider(),
            cachedPlaceDao = database.cachedPlaceDao(),
            persistedRouteDao = database.persistedRouteDao()
        )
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
