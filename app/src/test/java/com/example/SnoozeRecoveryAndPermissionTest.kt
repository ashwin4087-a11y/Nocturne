package com.example

import android.app.AlarmManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Looper
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.data.db.NocturneDatabase
import com.example.data.model.JourneyEntity
import com.example.data.model.JourneyStatus
import com.example.data.repository.UserSettingsRepository
import com.example.engine.AlarmEvaluator
import com.example.receiver.BootReceiver
import com.example.receiver.BootRecoveryOutcome
import com.example.receiver.NocturneAlarmReceiver
import com.example.service.AlarmScheduleStatus
import com.example.service.NocturneAlarmManager
import com.example.service.NocturneTrackingService
import com.example.service.NotificationHelper
import com.example.ui.AlarmActivity
import com.example.ui.viewmodel.NocturneViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SnoozeRecoveryAndPermissionTest {

    private lateinit var app: NocturneApplication
    private lateinit var db: NocturneDatabase
    private lateinit var alarmManager: AlarmManager

    @Before
    fun setUp(): Unit = runBlocking {
        app = ApplicationProvider.getApplicationContext()
        db = NocturneDatabase.getInstance(app)
        db.journeyDao().clearAllJourneys()
        db.observationDao().clearAllObservations()
        db.persistedRouteDao().clearAllRoutes()
        alarmManager = app.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        NocturneAlarmManager.resetForTest(app)
        NotificationHelper.cancelAllJourneyNotifications(app)
        Shadows.shadowOf(app).denyPermissions(
            android.Manifest.permission.ACCESS_FINE_LOCATION,
            android.Manifest.permission.ACCESS_COARSE_LOCATION,
            android.Manifest.permission.ACCESS_BACKGROUND_LOCATION
        )
    }

    @After
    fun tearDown(): Unit = runBlocking {
        NocturneAlarmManager.resetForTest(app)
        NotificationHelper.cancelAllJourneyNotifications(app)
        db.journeyDao().clearAllJourneys()
        db.observationDao().clearAllObservations()
        db.persistedRouteDao().clearAllRoutes()
    }

    @Test
    fun `exact scheduling when permitted vs setAndAllowWhileIdle inexact fallback when denied`(): Unit = runBlocking {
        val shadowAm = Shadows.shadowOf(alarmManager)
        val now = 1_750_000_000_000L

        // 1. Exact capability granted -> uses setExactAndAllowWhileIdle and reports EXACT
        NocturneAlarmManager.exactAlarmCapabilityForTest = true
        val exactStatus = NocturneAlarmManager.snoozeAlarm(
            context = app,
            destinationName = "Tambaram",
            etaMinutes = 13,
            snoozeMinutes = 5,
            currentTimeMs = now
        )
        assertEquals(AlarmScheduleStatus.EXACT, exactStatus)
        assertEquals(AlarmScheduleStatus.EXACT, NocturneAlarmManager.alarmScheduleStatus.value)
        assertEquals("SET_EXACT_AND_ALLOW_WHILE_IDLE", NocturneAlarmManager.lastScheduledMethodForTest)
        assertEquals(1, shadowAm.scheduledAlarms.size)

        // 2. Exact capability denied -> falls back to setAndAllowWhileIdle and reports INEXACT_FALLBACK
        NocturneAlarmManager.exactAlarmCapabilityForTest = false
        val inexactStatus = NocturneAlarmManager.snoozeAlarm(
            context = app,
            destinationName = "Tambaram",
            etaMinutes = 13,
            snoozeMinutes = 5,
            currentTimeMs = now + 60_000L
        )
        assertEquals(AlarmScheduleStatus.INEXACT_FALLBACK, inexactStatus)
        assertEquals(AlarmScheduleStatus.INEXACT_FALLBACK, NocturneAlarmManager.alarmScheduleStatus.value)
        assertEquals("SET_AND_ALLOW_WHILE_IDLE", NocturneAlarmManager.lastScheduledMethodForTest)
        assertEquals("Repeated snooze must replace previous PendingIntent rather than duplicating", 1, shadowAm.scheduledAlarms.size)
        assertTrue(NocturneAlarmManager.isSnoozePending)
    }

    @Test
    fun `snooze persists in Room across async writes and survives process death and reboot`(): Unit = runBlocking {
        val now = System.currentTimeMillis()
        val jId = db.journeyDao().insertJourney(
            JourneyEntity(
                destinationName = "Vida Theatre, Tambaram",
                destinationLat = 12.9249,
                destinationLon = 80.1000,
                originName = "Chennai",
                wakeUpBufferMinutes = 20,
                status = JourneyStatus.ACTIVE,
                startTimestamp = now - 300_000L,
                alarmTriggered = true,
                alarmTriggeredTimestamp = now - 5_000L
            )
        )

        NocturneAlarmManager.exactAlarmCapabilityForTest = false
        NocturneAlarmManager.triggerAlarmNow(app, "Vida Theatre, Tambaram", 13)
        // Immediately follow with snooze to verify generation guard prevents earlier 0L write from clobbering snoozeTriggerAtMs
        val status = NocturneAlarmManager.snoozeAlarm(
            context = app,
            destinationName = "Vida Theatre, Tambaram",
            etaMinutes = 13,
            snoozeMinutes = 5,
            currentTimeMs = now
        )
        assertEquals(AlarmScheduleStatus.INEXACT_FALLBACK, status)
        val expectedSnoozeAt = now + 5 * 60_000L

        val deadline = System.currentTimeMillis() + 2_000L
        while (System.currentTimeMillis() < deadline &&
            (db.journeyDao().getJourneyById(jId)?.snoozeTriggerAtMs ?: 0L) == 0L
        ) {
            delay(20L)
        }
        val persisted = db.journeyDao().getJourneyById(jId)!!
        assertEquals(expectedSnoozeAt, persisted.snoozeTriggerAtMs)

        // Simulate process death / reboot: cancel AlarmManager in memory and reset in-memory flags
        val shadowAm = Shadows.shadowOf(alarmManager)
        NocturneAlarmManager.cancelAlarm(app) // simulate cleared OS AlarmManager before reboot recovery
        delay(60L)
        // Restore durable Room snooze timestamp as it existed before reboot
        db.journeyDao().updateActiveSnoozeTriggerAtMs(expectedSnoozeAt)
        val recBefore = AlarmEvaluator.reconcileAlarmOrSnoozeOnRestart(
            persistedScheduledTimestamp = 0L,
            persistedSnoozeTriggerMs = expectedSnoozeAt,
            alreadyTriggered = true,
            currentTimeMs = now + 60_000L
        )
        assertTrue(recBefore.shouldReschedule)
        assertTrue(recBefore.isSnooze)
        assertEquals(expectedSnoozeAt, recBefore.targetTriggerTimeMs)

        // BootReceiver restores future snooze alarm cleanly even though FGS cannot auto-start without permissions
        val outcomeFuture = BootReceiver.handleBootRecovery(app)
        assertEquals(BootRecoveryOutcome.ALARM_ONLY_RECONCILED_AND_PROMPTED, outcomeFuture)
        assertTrue(NocturneAlarmManager.isSnoozePending)
        assertEquals(expectedSnoozeAt, NocturneAlarmManager.lastScheduledTriggerAtMs)
        assertEquals(1, shadowAm.scheduledAlarms.size)

        // If reboot happens AFTER snooze elapsed -> BootReceiver triggers immediately and clears snoozeTriggerAtMs
        NocturneAlarmManager.resetForTest(app)
        delay(60L)
        NotificationHelper.cancelAllJourneyNotifications(app)
        db.journeyDao().updateActiveSnoozeTriggerAtMs(System.currentTimeMillis() - 10_000L)
        val outcomeOverdue = BootReceiver.handleBootRecovery(app)
        assertEquals(BootRecoveryOutcome.ALARM_ONLY_RECONCILED_AND_PROMPTED, outcomeOverdue)
        assertTrue(NocturneAlarmManager.isAlarmRinging.value)
        assertEquals(0L, db.journeyDao().getJourneyById(jId)!!.snoozeTriggerAtMs)
    }

    @Test
    fun `receiver triggers snoozed alarm exactly once and preserves DEF-P3-02 vibration cancellation`(): Unit = runBlocking {
        val now = System.currentTimeMillis()
        val jId = db.journeyDao().insertJourney(
            JourneyEntity(
                destinationName = "Tambaram",
                destinationLat = 12.9249,
                destinationLon = 80.1000,
                status = JourneyStatus.ACTIVE,
                startTimestamp = now - 100_000L,
                alarmTriggered = true
            )
        )

        NocturneAlarmManager.exactAlarmCapabilityForTest = true
        NocturneAlarmManager.snoozeAlarm(app, "Tambaram", 13, 5, now)
        val shadowAm = Shadows.shadowOf(alarmManager)
        assertEquals(1, shadowAm.scheduledAlarms.size)

        // Simulate scheduled 4402 broadcast arriving at NocturneAlarmReceiver
        NocturneAlarmReceiver().onReceive(
            app,
            Intent(NocturneAlarmReceiver.ACTION_ALARM_TRIGGER).apply {
                putExtra("EXTRA_DESTINATION", "Tambaram")
                putExtra("EXTRA_ETA", 8)
                putExtra("EXTRA_IS_SNOOZE", true)
                putExtra("EXTRA_TRIGGER_AT_MS", now + 5 * 60_000L)
            }
        )
        delay(80L)

        assertTrue(NocturneAlarmManager.isAlarmRinging.value)
        assertFalse(NocturneAlarmManager.isSnoozePending)
        assertEquals(0, shadowAm.scheduledAlarms.size)
        assertEquals(0L, db.journeyDao().getJourneyById(jId)!!.snoozeTriggerAtMs)

        val originatingVibrator = NocturneAlarmManager.getTrackedOriginatingVibratorForTest()!!
        assertTrue(Shadows.shadowOf(originatingVibrator).isVibrating)

        // Duplicate delivery while ringing remains idempotent and does not leak/restart duplicate vibration
        NocturneAlarmReceiver().onReceive(
            app,
            Intent(NocturneAlarmReceiver.ACTION_ALARM_TRIGGER).apply {
                putExtra("EXTRA_DESTINATION", "Tambaram")
                putExtra("EXTRA_ETA", 8)
                putExtra("EXTRA_IS_SNOOZE", true)
            }
        )
        assertTrue(NocturneAlarmManager.isAlarmRinging.value)

        // Dismiss via Activity context stops originating vibrator and preserves ACTIVE journey
        val activity = Robolectric.buildActivity(AlarmActivity::class.java).create().get()
        NocturneAlarmManager.dismissAlarmKeepTracking(activity)
        assertFalse(NocturneAlarmManager.isAlarmRinging.value)
        assertFalse(Shadows.shadowOf(originatingVibrator).isVibrating)
        assertEquals(JourneyStatus.ACTIVE, db.journeyDao().getJourneyById(jId)!!.status)
    }

    @Test
    fun `exact alarm capability check is distinct from notifications and ViewModel refreshes state`(): Unit = runBlocking {
        Shadows.shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        NocturneAlarmManager.exactAlarmCapabilityForTest = false

        val vm = NocturneViewModel(
            context = app,
            journeyRepo = app.journeyRepository,
            routingRepo = app.routingRepository,
            settingsRepo = UserSettingsRepository(app)
        )
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertFalse("Denied exact-alarm capability must NOT be masked by notification permission", vm.isExactAlarmPermitted.value)
        val exactItemDenied = vm.readinessState.value.first { it.key == "EXACT_ALARM" }
        assertFalse(exactItemDenied.isReady)
        assertTrue(exactItemDenied.explanation.contains("setAndAllowWhileIdle"))

        // Grant exact alarm -> readiness reflects READY cleanly
        NocturneAlarmManager.exactAlarmCapabilityForTest = true
        vm.refreshReadiness()
        assertTrue(vm.isExactAlarmPermitted.value)
        assertTrue(vm.readinessState.value.first { it.key == "EXACT_ALARM" }.isReady)
    }

    @Test
    fun `Room MIGRATION_6_7 preserves existing v6 journeys and initializes snoozeTriggerAtMs to 0`() = runBlocking {
        val dbFile = File(app.cacheDir, "test_v6_to_v7_migration.db")
        if (dbFile.exists()) dbFile.delete()

        val config = SupportSQLiteOpenHelper.Configuration.builder(app)
            .name(dbFile.absolutePath)
            .callback(object : SupportSQLiteOpenHelper.Callback(6) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL(
                        """
                        CREATE TABLE IF NOT EXISTS `journeys` (
                            `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                            `destinationName` TEXT NOT NULL,
                            `destinationLat` REAL NOT NULL,
                            `destinationLon` REAL NOT NULL,
                            `wakeUpBufferMinutes` INTEGER NOT NULL,
                            `status` TEXT NOT NULL,
                            `startTimestamp` INTEGER NOT NULL,
                            `completedTimestamp` INTEGER,
                            `lastKnownLat` REAL,
                            `lastKnownLon` REAL,
                            `lastKnownSpeedKmh` REAL NOT NULL,
                            `lastKnownAccuracyMeters` REAL NOT NULL,
                            `lastFixTimestamp` INTEGER NOT NULL,
                            `remainingDistanceKm` REAL NOT NULL,
                            `straightLineDistanceKm` REAL NOT NULL,
                            `routeCircuityFactor` REAL NOT NULL,
                            `isRouteAware` INTEGER NOT NULL,
                            `etaMinutesPoint` INTEGER NOT NULL,
                            `etaMinutesLower` INTEGER NOT NULL,
                            `etaMinutesUpper` INTEGER NOT NULL,
                            `confidence` TEXT NOT NULL,
                            `anomalyType` TEXT NOT NULL,
                            `anomalyDetail` TEXT,
                            `alarmTriggered` INTEGER NOT NULL,
                            `alarmTriggeredTimestamp` INTEGER,
                            `targetScheduledAlarmMs` INTEGER NOT NULL,
                            `isVehicleStationary` INTEGER NOT NULL,
                            `stationaryDurationMs` INTEGER NOT NULL,
                            `gpsStale` INTEGER NOT NULL,
                            `routeDistanceSource` TEXT NOT NULL,
                            `referenceRouteSummary` TEXT,
                            `deviationState` TEXT NOT NULL,
                            `crossTrackDistanceKm` REAL NOT NULL,
                            `transportMode` TEXT NOT NULL,
                            `ticketPnr` TEXT,
                            `scheduledArrivalTimestamp` INTEGER,
                            `originName` TEXT
                        )
                        """.trimIndent()
                    )
                    db.execSQL(
                        """
                        CREATE TABLE IF NOT EXISTS `observations` (
                            `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                            `journeyId` INTEGER NOT NULL,
                            `timestamp` INTEGER NOT NULL,
                            `lat` REAL NOT NULL,
                            `lon` REAL NOT NULL,
                            `speedKmh` REAL NOT NULL,
                            `accuracyMeters` REAL NOT NULL,
                            `distanceToDestKm` REAL NOT NULL
                        )
                        """.trimIndent()
                    )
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
                    db.execSQL("CREATE INDEX IF NOT EXISTS `index_cached_places_normalizedQuery` ON `cached_places` (`normalizedQuery`)")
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
                    db.execSQL("CREATE INDEX IF NOT EXISTS `index_persisted_routes_routeKey` ON `persisted_routes` (`routeKey`)")
                    db.execSQL("CREATE INDEX IF NOT EXISTS `index_persisted_routes_journeyId` ON `persisted_routes` (`journeyId`)")
                }

                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
            })
            .build()

        val helper = FrameworkSQLiteOpenHelperFactory().create(config)
        val v6Db = helper.writableDatabase
        v6Db.execSQL(
            """
            INSERT INTO journeys (
                id, destinationName, destinationLat, destinationLon, wakeUpBufferMinutes, status, startTimestamp,
                lastKnownSpeedKmh, lastKnownAccuracyMeters, lastFixTimestamp, remainingDistanceKm, straightLineDistanceKm,
                routeCircuityFactor, isRouteAware, etaMinutesPoint, etaMinutesLower, etaMinutesUpper,
                confidence, anomalyType, alarmTriggered, targetScheduledAlarmMs, isVehicleStationary,
                stationaryDurationMs, gpsStale, routeDistanceSource, deviationState, crossTrackDistanceKm, transportMode,
                originName
            ) VALUES (
                9, 'Vida Theatre, Tambaram', 12.9249, 80.1000, 20, 'ACTIVE', 1750000000,
                40.0, 12.0, 1750000100, 10.0, 8.5,
                1.25, 1, 13, 10, 18,
                'HIGH', 'NONE', 1, 1750000200, 0,
                0, 0, 'ESTIMATED_ROUTE', 'NORMAL', 0.0, 'BUS',
                'Chennai'
            )
            """.trimIndent()
        )
        v6Db.close()
        helper.close()

        val migrated = Room.databaseBuilder(app, NocturneDatabase::class.java, dbFile.absolutePath)
            .addMigrations(NocturneDatabase.MIGRATION_6_7)
            .allowMainThreadQueries()
            .build()
        try {
            val loaded = migrated.journeyDao().getJourneyById(9L)
            assertNotNull(loaded)
            assertEquals("Vida Theatre, Tambaram", loaded!!.destinationName)
            assertEquals(0L, loaded.snoozeTriggerAtMs)
            migrated.journeyDao().updateActiveSnoozeTriggerAtMs(1750000999L)
            assertEquals(1750000999L, migrated.journeyDao().getJourneyById(9L)!!.snoozeTriggerAtMs)
        } finally {
            migrated.close()
        }
    }

    @Test
    fun `DEF-P10 readiness surfaces full-screen intent restriction and dangerously low alarm volume independently`(): Unit = runBlocking {
        NocturneAlarmManager.fullScreenIntentCapabilityForTest = false
        NocturneAlarmManager.alarmVolumeStatusForTest = com.example.service.AlarmVolumeStatus(
            currentVolume = 1,
            maxVolume = 15,
            isDangerouslyLow = true
        )

        val vm = NocturneViewModel(
            context = app,
            journeyRepo = app.journeyRepository,
            routingRepo = app.routingRepository,
            settingsRepo = UserSettingsRepository(app)
        )
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        val fsiDenied = vm.readinessState.value.first { it.key == "FULL_SCREEN_INTENT" }
        assertFalse(fsiDenied.isReady)
        val volLow = vm.readinessState.value.first { it.key == "ALARM_VOLUME" }
        assertFalse(volLow.isReady)
        assertTrue(volLow.explanation.contains("1/15"))

        NocturneAlarmManager.fullScreenIntentCapabilityForTest = true
        NocturneAlarmManager.alarmVolumeStatusForTest = com.example.service.AlarmVolumeStatus(
            currentVolume = 10,
            maxVolume = 15,
            isDangerouslyLow = false
        )
        vm.refreshReadiness()
        assertTrue(vm.readinessState.value.first { it.key == "FULL_SCREEN_INTENT" }.isReady)
        assertTrue(vm.readinessState.value.first { it.key == "ALARM_VOLUME" }.isReady)
    }
}
