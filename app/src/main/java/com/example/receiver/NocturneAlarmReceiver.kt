package com.example.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.example.data.db.NocturneDatabase
import com.example.data.model.JourneyStatus
import com.example.service.NocturneAlarmManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class NocturneAlarmReceiver : BroadcastReceiver() {
    companion object {
        const val ACTION_ALARM_TRIGGER = "com.example.nocturne.ACTION_ALARM_TRIGGER"
        const val ACTION_DISMISS_ALARM = "com.example.nocturne.ACTION_DISMISS_ALARM"
        const val ACTION_SNOOZE_ALARM = "com.example.nocturne.ACTION_SNOOZE_ALARM"
    }

    override fun onReceive(context: Context, intent: Intent) {
        val appCtx = context.applicationContext ?: context
        when (intent.action) {
            ACTION_ALARM_TRIGGER -> {
                val destination = intent.getStringExtra("EXTRA_DESTINATION") ?: "Your Destination"
                val eta = intent.getIntExtra("EXTRA_ETA", 30)
                val isSnooze = intent.getBooleanExtra("EXTRA_IS_SNOOZE", false)

                // Always fire user-requested snooze alarms and keep duplicate in-flight alarms idempotent
                if (isSnooze || NocturneAlarmManager.isAlarmRinging.value) {
                    NocturneAlarmManager.triggerAlarmNow(appCtx, destination, eta)
                }

                // Reconcile against live Room journey state so stale non-snooze alarms do not wake hours early
                val pendingResult = try {
                    goAsync()
                } catch (_: Exception) {
                    null
                }
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        val db = NocturneDatabase.getInstance(appCtx)
                        val active = db.journeyDao().getActiveJourneyDirect()
                        val nowMs = System.currentTimeMillis()
                        if (active != null && active.status == JourneyStatus.ACTIVE) {
                            val fixAgeMs = if (active.lastFixTimestamp > 0L) {
                                (nowMs - active.lastFixTimestamp).coerceAtLeast(0L)
                            } else {
                                Long.MAX_VALUE
                            }
                            val hasFreshMismatch = !isSnooze &&
                                !NocturneAlarmManager.isAlarmRinging.value &&
                                !active.alarmTriggered &&
                                !active.gpsStale &&
                                fixAgeMs in 0L..240_000L &&
                                active.etaMinutesPoint > active.wakeUpBufferMinutes + 5

                            if (hasFreshMismatch) {
                                val correctedMinutesUntilTrigger = (active.etaMinutesPoint - active.wakeUpBufferMinutes).coerceAtLeast(2)
                                val correctedTriggerMs = nowMs + correctedMinutesUntilTrigger * 60_000L
                                NocturneAlarmManager.scheduleExactAlarm(
                                    context = appCtx,
                                    triggerAtMillis = correctedTriggerMs,
                                    destinationName = active.destinationName,
                                    etaMinutes = active.etaMinutesPoint
                                )
                                db.journeyDao().updateJourney(
                                    active.copy(targetScheduledAlarmMs = correctedTriggerMs)
                                )
                            } else if (!active.alarmTriggered || isSnooze) {
                                if (!isSnooze && !NocturneAlarmManager.isAlarmRinging.value) {
                                    NocturneAlarmManager.triggerAlarmNow(appCtx, active.destinationName, active.etaMinutesPoint.coerceAtLeast(1))
                                }
                                db.journeyDao().markActiveAlarmTriggeredAndClearSnooze(
                                    journeyId = active.id,
                                    alarmTriggered = true,
                                    triggeredAtMs = nowMs
                                )
                            }
                        } else if (!isSnooze && !NocturneAlarmManager.isAlarmRinging.value) {
                            NocturneAlarmManager.triggerAlarmNow(appCtx, destination, eta)
                        }
                    } catch (_: Exception) {
                        if (!isSnooze && !NocturneAlarmManager.isAlarmRinging.value) {
                            NocturneAlarmManager.triggerAlarmNow(appCtx, destination, eta)
                        }
                    } finally {
                        pendingResult?.finish()
                    }
                }
            }
            ACTION_DISMISS_ALARM -> {
                NocturneAlarmManager.dismissAlarmKeepTracking(appCtx)
                val pendingResult = try { goAsync() } catch (_: Exception) { null }
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        NocturneDatabase.getInstance(appCtx)
                            .journeyDao()
                            .updateActiveSnoozeTriggerAtMs(0L)
                    } catch (_: Exception) {
                    } finally {
                        pendingResult?.finish()
                    }
                }
            }
            ACTION_SNOOZE_ALARM -> {
                val destination = intent.getStringExtra("EXTRA_DESTINATION") ?: "Your Destination"
                val eta = intent.getIntExtra("EXTRA_ETA", 30)
                val snoozeMin = intent.getIntExtra("EXTRA_SNOOZE_MINUTES", NocturneAlarmManager.DEFAULT_SNOOZE_MINUTES)
                val status = NocturneAlarmManager.snoozeAlarm(appCtx, destination, eta, snoozeMin)
                val scheduledMs = if (status != com.example.service.AlarmScheduleStatus.FAILED) {
                    NocturneAlarmManager.lastSnoozeTriggerAtMs
                } else {
                    0L
                }
                val pendingResult = try { goAsync() } catch (_: Exception) { null }
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        NocturneDatabase.getInstance(appCtx)
                            .journeyDao()
                            .updateActiveSnoozeTriggerAtMs(scheduledMs)
                    } catch (_: Exception) {
                    } finally {
                        pendingResult?.finish()
                    }
                }
            }
        }
    }
}
