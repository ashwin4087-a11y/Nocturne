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
                NocturneAlarmManager.triggerAlarmNow(appCtx, destination, eta)
                // Persist alarmTriggered = true asynchronously so ETA updates do not re-fire after "I'm awake"
                val pendingResult = try {
                    goAsync()
                } catch (_: Exception) {
                    null
                }
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        val db = NocturneDatabase.getInstance(appCtx)
                val active = db.journeyDao().getActiveJourneyDirect()
                if (active != null && active.status == JourneyStatus.ACTIVE) {
                    db.journeyDao().markActiveAlarmTriggeredAndClearSnooze(
                        journeyId = active.id,
                        alarmTriggered = true,
                        triggeredAtMs = System.currentTimeMillis()
                    )
                }
                    } catch (_: Exception) {
                    } finally {
                        pendingResult?.finish()
                    }
                }
            }
            ACTION_DISMISS_ALARM -> {
                NocturneAlarmManager.dismissAlarmKeepTracking(appCtx)
            }
            ACTION_SNOOZE_ALARM -> {
                val destination = intent.getStringExtra("EXTRA_DESTINATION") ?: "Your Destination"
                val eta = intent.getIntExtra("EXTRA_ETA", 30)
                val snoozeMin = intent.getIntExtra("EXTRA_SNOOZE_MINUTES", NocturneAlarmManager.DEFAULT_SNOOZE_MINUTES)
                NocturneAlarmManager.snoozeAlarm(appCtx, destination, eta, snoozeMin)
            }
        }
    }
}
