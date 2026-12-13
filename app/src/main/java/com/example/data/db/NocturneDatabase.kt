package com.example.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.data.model.CachedPlaceEntity
import com.example.data.model.JourneyEntity
import com.example.data.model.ObservationEntity
import com.example.data.model.PersistedRouteEntity

@Database(
    entities = [
        JourneyEntity::class,
        ObservationEntity::class,
        CachedPlaceEntity::class,
        PersistedRouteEntity::class
    ],
    version = 7,
    exportSchema = false
)
abstract class NocturneDatabase : RoomDatabase() {
    abstract fun journeyDao(): JourneyDao
    abstract fun observationDao(): ObservationDao
    abstract fun cachedPlaceDao(): CachedPlaceDao
    abstract fun persistedRouteDao(): PersistedRouteDao

    companion object {
        @Volatile
        private var INSTANCE: NocturneDatabase? = null

        /**
         * Migration from Schema Version 1 to Version 2:
         * Preserves existing active journeys and journey history during upgrades
         * by adding newly supported telemetry and state columns with safe default values.
         */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE journeys ADD COLUMN remainingDistanceKm REAL NOT NULL DEFAULT 0.0")
                db.execSQL("ALTER TABLE journeys ADD COLUMN straightLineDistanceKm REAL NOT NULL DEFAULT 0.0")
                db.execSQL("ALTER TABLE journeys ADD COLUMN routeCircuityFactor REAL NOT NULL DEFAULT 1.25")
                db.execSQL("ALTER TABLE journeys ADD COLUMN isRouteAware INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE journeys ADD COLUMN targetScheduledAlarmMs INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE journeys ADD COLUMN isVehicleStationary INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE journeys ADD COLUMN stationaryDurationMs INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE journeys ADD COLUMN gpsStale INTEGER NOT NULL DEFAULT 0")
            }
        }

        /**
         * Migration from Schema Version 2 to Version 3:
         * Adds Google Maps routing reference metadata and distance source classification.
         */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE journeys ADD COLUMN routeDistanceSource TEXT NOT NULL DEFAULT 'ESTIMATED_ROUTE'")
                db.execSQL("ALTER TABLE journeys ADD COLUMN referenceRouteSummary TEXT DEFAULT NULL")
            }
        }

        /**
         * Migration from Schema Version 3 to Version 4:
         * Adds route deviation tracking, transport mode, and smart ticket import metadata.
         */
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE journeys ADD COLUMN deviationState TEXT NOT NULL DEFAULT 'NORMAL'")
                db.execSQL("ALTER TABLE journeys ADD COLUMN crossTrackDistanceKm REAL NOT NULL DEFAULT 0.0")
                db.execSQL("ALTER TABLE journeys ADD COLUMN transportMode TEXT NOT NULL DEFAULT 'BUS'")
                db.execSQL("ALTER TABLE journeys ADD COLUMN ticketPnr TEXT DEFAULT NULL")
                db.execSQL("ALTER TABLE journeys ADD COLUMN scheduledArrivalTimestamp INTEGER DEFAULT NULL")
                db.execSQL("ALTER TABLE journeys ADD COLUMN originName TEXT DEFAULT NULL")
            }
        }

        /**
         * Migration from Schema Version 4 to Version 5:
         * Adds persistent Room cache table for Nominatim geocoding search results.
         */
        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `cached_places` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `normalizedQuery` TEXT NOT NULL,
                        `placeId` TEXT NOT NULL,
                        `name` TEXT NOT NULL,
                        `locality` TEXT NOT NULL,
                        `lat` REAL NOT NULL,
                        `lon` REAL NOT NULL,
                        `category` TEXT NOT NULL,
                        `provider` TEXT NOT NULL,
                        `cachedAtMs` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_cached_places_normalizedQuery` ON `cached_places` (`normalizedQuery`)"
                )
            }
        }

        /**
         * Migration from Schema Version 5 to Version 6:
         * Adds persistent storage for verified road and railway route geometry, provenance,
         * route type, retrieval timestamp, and verification status without modifying existing tables.
         */
        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `persisted_routes` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `journeyId` INTEGER,
                        `routeKey` TEXT NOT NULL,
                        `routeType` TEXT NOT NULL,
                        `providerName` TEXT NOT NULL,
                        `providerProvenance` TEXT NOT NULL,
                        `verificationStatus` TEXT NOT NULL,
                        `summary` TEXT NOT NULL,
                        `distanceKm` REAL NOT NULL,
                        `durationMinutes` INTEGER NOT NULL,
                        `geometryJson` TEXT NOT NULL,
                        `retrievedAtMs` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_persisted_routes_routeKey` ON `persisted_routes` (`routeKey`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_persisted_routes_journeyId` ON `persisted_routes` (`journeyId`)"
                )
            }
        }

        /**
         * Migration from Schema Version 6 to Version 7:
         * Adds persistent snooze trigger timestamp to active journeys for reboot and process-death recovery.
         */
        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE journeys ADD COLUMN snoozeTriggerAtMs INTEGER NOT NULL DEFAULT 0")
            }
        }

        fun getInstance(context: Context): NocturneDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    NocturneDatabase::class.java,
                    "nocturne_local.db"
                )
                    .addMigrations(
                        MIGRATION_1_2,
                        MIGRATION_2_3,
                        MIGRATION_3_4,
                        MIGRATION_4_5,
                        MIGRATION_5_6,
                        MIGRATION_6_7
                    )
                    .build()
                INSTANCE = instance
                instance
            }
        }
    }
}
