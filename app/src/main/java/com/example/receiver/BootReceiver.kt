package com.example.receiver

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.annotation.VisibleForTesting
import androidx.core.content.ContextCompat
import com.example.data.db.NocturneDatabase
import com.example.data.model.JourneyStatus
import com.example.engine.AlarmEvaluator
import com.example.service.NocturneAlarmManager
import com.example.service.NocturneTrackingService
import com.example.service.NotificationHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

enum class BootRecoveryOutcome {
    NO_ACTIVE_JOURNEY,
    FGS_RESTARTED,
    ALARM_ONLY_RECONCILED_AND_PROMPTED,
    FAILED
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            val pendingResult = goAsync()
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    handleBootRecovery(context)
                } finally {
                    pendingResult.finish()
                }
            }
        }
    }

    companion object {
        @VisibleForTesting
        suspend fun handleBootRecovery(context: Context): BootRecoveryOutcome {
            return try {
                NotificationHelper.createChannels(context)
                val db = NocturneDatabase.getInstance(context)
                val activeJourney = db.journeyDao().getActiveJourneyDirect()
                if (activeJourney == null || activeJourney.status != JourneyStatus.ACTIVE) {
                    return BootRecoveryOutcome.NO_ACTIVE_JOURNEY
                }

                val hasFgLocation = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.ACCESS_FINE_LOCATION
                ) == PackageManager.PERMISSION_GRANTED ||
                    ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.ACCESS_COARSE_LOCATION
                    ) == PackageManager.PERMISSION_GRANTED

                val hasBgLocation = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.ACCESS_BACKGROUND_LOCATION
                    ) == PackageManager.PERMISSION_GRANTED
                } else {
                    true
                }

                var fgsStarted = false
                if (hasFgLocation && (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE || hasBgLocation)) {
                    try {
                        val serviceIntent = Intent(context, NocturneTrackingService::class.java).apply {
                            action = NocturneTrackingService.ACTION_START_TRACKING
                            putExtra(NocturneTrackingService.EXTRA_JOURNEY_ID, activeJourney.id)
                        }
                        ContextCompat.startForegroundService(context, serviceIntent)
                        fgsStarted = true
                    } catch (e: Exception) {
                        Log.w("NocturneBoot", "Unable to start location foreground service on boot: ${e.message}")
                    }
                }

                if (fgsStarted) {
                    return BootRecoveryOutcome.FGS_RESTARTED
                }

                // If OS or permission state prevents starting FGS on boot, reconcile persisted alarm/snooze
                // and post an honest recovery prompt so the passenger is notified without false tracking claims.
                val decision = AlarmEvaluator.reconcileAlarmOrSnoozeOnRestart(
                    persistedScheduledTimestamp = activeJourney.targetScheduledAlarmMs,
                    persistedSnoozeTriggerMs = activeJourney.snoozeTriggerAtMs,
                    alreadyTriggered = activeJourney.alarmTriggered,
                    currentTimeMs = System.currentTimeMillis()
                )
                if (decision.shouldTriggerNow) {
                    db.journeyDao().updateJourney(
                        activeJourney.copy(
                            alarmTriggered = true,
                            alarmTriggeredTimestamp = System.currentTimeMillis(),
                            snoozeTriggerAtMs = 0L
                        )
                    )
                    NocturneAlarmManager.triggerAlarmNow(
                        context,
                        activeJourney.destinationName,
                        activeJourney.etaMinutesPoint
                    )
                } else if (decision.shouldReschedule) {
                    if (decision.isSnooze) {
                        NocturneAlarmManager.restoreScheduledSnooze(
                            context = context,
                            triggerAtMillis = decision.targetTriggerTimeMs,
                            destinationName = activeJourney.destinationName,
                            etaMinutes = activeJourney.etaMinutesPoint
                        )
                    } else {
                        NocturneAlarmManager.scheduleExactAlarm(
                            context,
                            decision.targetTriggerTimeMs,
                            activeJourney.destinationName,
                            activeJourney.etaMinutesPoint
                        )
                    }
                }

                val notifManager =
                    context.getSystemService(Context.NOTIFICATION_SERVICE) as? android.app.NotificationManager
                notifManager?.notify(
                    NotificationHelper.RECOVERY_NOTIFICATION_ID,
                    NotificationHelper.buildRecoveryPromptNotification(
                        context = context,
                        destinationName = activeJourney.destinationName,
                        permissionMissing = !hasFgLocation
                    )
                )
                BootRecoveryOutcome.ALARM_ONLY_RECONCILED_AND_PROMPTED
            } catch (e: Exception) {
                Log.e("NocturneBoot", "Error restoring active journey on boot")
                BootRecoveryOutcome.FAILED
            }
        }
    }
}
