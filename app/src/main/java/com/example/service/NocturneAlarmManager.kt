package com.example.service

import android.app.AlarmManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.annotation.VisibleForTesting
import com.example.data.db.NocturneDatabase
import com.example.receiver.NocturneAlarmReceiver
import com.example.ui.AlarmActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicLong

enum class AlarmScheduleStatus {
    EXACT,
    INEXACT_FALLBACK,
    FAILED
}

data class AlarmVolumeStatus(
    val currentVolume: Int,
    val maxVolume: Int,
    val isDangerouslyLow: Boolean
)

object NocturneAlarmManager {
    private const val TAG = "NocturneAlarm"
    private const val ALARM_REQUEST_CODE = 4401
    private const val SNOOZE_REQUEST_CODE = 4402
    const val DEFAULT_SNOOZE_MINUTES = 5

    private var activeRingtone: Ringtone? = null
    private var activeVibrator: Vibrator? = null
    private var activeVibratorManagerHandle: Any? = null
    private var activeAudioManager: AudioManager? = null
    private var activeAudioFocusRequest: Any? = null

    @VisibleForTesting
    internal var hasActiveAudioFocusForTest: Boolean = false
        private set

    @VisibleForTesting
    internal var vibratorProviderForTest: ((Context) -> Vibrator?)? = null

    @VisibleForTesting
    internal var onVibratorCancelForTest: ((Vibrator?) -> Unit)? = null

    @VisibleForTesting
    internal var exactAlarmCapabilityForTest: Boolean? = null

    @VisibleForTesting
    internal var fullScreenIntentCapabilityForTest: Boolean? = null

    @VisibleForTesting
    internal var alarmVolumeStatusForTest: AlarmVolumeStatus? = null

    @VisibleForTesting
    internal var lastScheduledMethodForTest: String? = null

    @Volatile
    var lastScheduleStatus: AlarmScheduleStatus = AlarmScheduleStatus.EXACT
        private set

    private val _alarmScheduleStatus = MutableStateFlow(AlarmScheduleStatus.EXACT)
    val alarmScheduleStatus = _alarmScheduleStatus.asStateFlow()

    private val snoozePersistGeneration = AtomicLong(0L)
    private val snoozePersistMutex = Mutex()

    @Volatile
    var lastScheduledTriggerAtMs: Long = 0L
        private set

    @Volatile
    var lastSnoozeTriggerAtMs: Long = 0L
        private set

    @Volatile
    var isSnoozePending: Boolean = false
        private set

    private val _isAlarmRinging = MutableStateFlow(false)
    val isAlarmRinging = _isAlarmRinging.asStateFlow()

    /**
     * Authoritative runtime capability check for exact alarm scheduling.
     * Separate from USE_FULL_SCREEN_INTENT and POST_NOTIFICATIONS.
     */
    fun canScheduleExactAlarms(context: Context): Boolean {
        exactAlarmCapabilityForTest?.let { return it }
        val appCtx = normalizeContext(context)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                val alarmManager = appCtx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
                alarmManager?.canScheduleExactAlarms() == true
            } catch (_: Exception) {
                false
            }
        } else {
            true
        }
    }

    /**
     * Authoritative runtime check for Android 14+ USE_FULL_SCREEN_INTENT AppOp access.
     */
    fun canUseFullScreenIntent(context: Context): Boolean {
        fullScreenIntentCapabilityForTest?.let { return it }
        val appCtx = normalizeContext(context)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            try {
                val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                nm?.canUseFullScreenIntent() == true
            } catch (_: Exception) {
                false
            }
        } else {
            true
        }
    }

    /**
     * Read-only inspection of device STREAM_ALARM volume vs hardware max; never alters user volume.
     */
    fun getAlarmVolumeStatus(context: Context): AlarmVolumeStatus {
        alarmVolumeStatusForTest?.let { return it }
        val appCtx = normalizeContext(context)
        return try {
            val audioManager = appCtx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            if (audioManager != null) {
                val cur = audioManager.getStreamVolume(AudioManager.STREAM_ALARM)
                val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_ALARM).coerceAtLeast(1)
                val lowThreshold = maxOf(2, (max * 0.20f).toInt())
                AlarmVolumeStatus(
                    currentVolume = cur,
                    maxVolume = max,
                    isDangerouslyLow = cur <= lowThreshold
                )
            } else {
                AlarmVolumeStatus(currentVolume = 7, maxVolume = 15, isDangerouslyLow = false)
            }
        } catch (_: Exception) {
            AlarmVolumeStatus(currentVolume = 7, maxVolume = 15, isDangerouslyLow = false)
        }
    }

    /**
     * Schedules destination arrival alarm with defensive capability checking.
     * If exact alarm permission (SCHEDULE_EXACT_ALARM / USE_EXACT_ALARM) is restricted or denied,
     * gracefully falls back to setAndAllowWhileIdle() (API 23+) and records INEXACT_FALLBACK status
     * so UI and passengers are informed of potential OS batching delays.
     */
    @Synchronized
    fun scheduleExactAlarm(
        context: Context,
        triggerAtMillis: Long,
        destinationName: String,
        etaMinutes: Int
    ): AlarmScheduleStatus {
        val appCtx = normalizeContext(context)
        return scheduleInternal(
            context = appCtx,
            requestCode = ALARM_REQUEST_CODE,
            triggerAtMillis = triggerAtMillis,
            destinationName = destinationName,
            etaMinutes = etaMinutes,
            isSnooze = false
        )
    }

    @Synchronized
    fun snoozeAlarm(
        context: Context,
        destinationName: String,
        etaMinutes: Int,
        snoozeMinutes: Int = DEFAULT_SNOOZE_MINUTES,
        currentTimeMs: Long = System.currentTimeMillis()
    ): AlarmScheduleStatus {
        val appCtx = normalizeContext(context)
        // Stop current presentation and cancel any obsolete triggers BEFORE scheduling the new snooze
        cancelPendingAlarmIntentsLocked(appCtx)
        stopSoundAndVibrationLocked(appCtx)
        val safeMinutes = snoozeMinutes.coerceIn(1, 30)
        val snoozeTriggerMs = currentTimeMs + (safeMinutes * 60_000L)
        val remainingEta = (etaMinutes - safeMinutes).coerceAtLeast(1)
        val status = scheduleInternal(
            context = appCtx,
            requestCode = SNOOZE_REQUEST_CODE,
            triggerAtMillis = snoozeTriggerMs,
            destinationName = destinationName,
            etaMinutes = remainingEta,
            isSnooze = true
        )
        if (status != AlarmScheduleStatus.FAILED) {
            persistSnoozeTriggerAsync(appCtx, snoozeTriggerMs)
        } else {
            persistSnoozeTriggerAsync(appCtx, 0L)
        }
        return status
    }

    /**
     * Extends an active or pending snooze deadline by [extraMinutes] without resetting prior wait time.
     */
    @Synchronized
    fun extendSnoozeByMinutes(
        context: Context,
        destinationName: String,
        etaMinutes: Int,
        extraMinutes: Int = 2,
        currentTimeMs: Long = System.currentTimeMillis()
    ): AlarmScheduleStatus {
        val appCtx = normalizeContext(context)
        cancelPendingAlarmIntentsLocked(appCtx)
        stopSoundAndVibrationLocked(appCtx)
        val safeExtra = extraMinutes.coerceIn(1, 30)
        val baseTimeMs = maxOf(currentTimeMs, lastSnoozeTriggerAtMs)
        val extendedTriggerMs = baseTimeMs + (safeExtra * 60_000L)
        val remainingEta = (etaMinutes - safeExtra).coerceAtLeast(1)
        val status = scheduleInternal(
            context = appCtx,
            requestCode = SNOOZE_REQUEST_CODE,
            triggerAtMillis = extendedTriggerMs,
            destinationName = destinationName,
            etaMinutes = remainingEta,
            isSnooze = true
        )
        if (status != AlarmScheduleStatus.FAILED) {
            persistSnoozeTriggerAsync(appCtx, extendedTriggerMs)
        } else {
            persistSnoozeTriggerAsync(appCtx, 0L)
        }
        return status
    }

    /**
     * Restores a previously persisted snooze trigger timestamp after process death or reboot
     * without resetting the original trigger time.
     */
    @Synchronized
    fun restoreScheduledSnooze(
        context: Context,
        triggerAtMillis: Long,
        destinationName: String,
        etaMinutes: Int
    ): AlarmScheduleStatus {
        val appCtx = normalizeContext(context)
        return scheduleInternal(
            context = appCtx,
            requestCode = SNOOZE_REQUEST_CODE,
            triggerAtMillis = triggerAtMillis,
            destinationName = destinationName,
            etaMinutes = etaMinutes.coerceAtLeast(1),
            isSnooze = true
        )
    }

    private fun updateScheduleStatusLocked(status: AlarmScheduleStatus) {
        lastScheduleStatus = status
        _alarmScheduleStatus.value = status
    }

    private fun scheduleInternal(
        context: Context,
        requestCode: Int,
        triggerAtMillis: Long,
        destinationName: String,
        etaMinutes: Int,
        isSnooze: Boolean
    ): AlarmScheduleStatus {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
            ?: return AlarmScheduleStatus.FAILED.also { updateScheduleStatusLocked(it) }

        val intent = Intent(context, NocturneAlarmReceiver::class.java).apply {
            action = NocturneAlarmReceiver.ACTION_ALARM_TRIGGER
            putExtra("EXTRA_DESTINATION", destinationName)
            putExtra("EXTRA_ETA", etaMinutes)
            putExtra("EXTRA_IS_SNOOZE", isSnooze)
            putExtra("EXTRA_TRIGGER_AT_MS", triggerAtMillis)
        }
        // Cancel any prior PendingIntent for this requestCode so duplicates cannot linger
        val existingPending = PendingIntent.getBroadcast(
            context,
            requestCode,
            Intent(context, NocturneAlarmReceiver::class.java).apply {
                action = NocturneAlarmReceiver.ACTION_ALARM_TRIGGER
            },
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        )
        if (existingPending != null) {
            alarmManager.cancel(existingPending)
            existingPending.cancel()
        }

        val pendingIntent = PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val canExact = canScheduleExactAlarms(context)

        if (canExact) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    alarmManager.setExactAndAllowWhileIdle(
                        AlarmManager.RTC_WAKEUP,
                        triggerAtMillis,
                        pendingIntent
                    )
                    lastScheduledMethodForTest = "SET_EXACT_AND_ALLOW_WHILE_IDLE"
                } else {
                    alarmManager.setExact(
                        AlarmManager.RTC_WAKEUP,
                        triggerAtMillis,
                        pendingIntent
                    )
                    lastScheduledMethodForTest = "SET_EXACT"
                }
                updateScheduleStatusLocked(AlarmScheduleStatus.EXACT)
                lastScheduledTriggerAtMs = triggerAtMillis
                if (isSnooze) {
                    isSnoozePending = true
                    lastSnoozeTriggerAtMs = triggerAtMillis
                } else if (!isSnoozePending) {
                    isSnoozePending = false
                    lastSnoozeTriggerAtMs = 0L
                }
                return AlarmScheduleStatus.EXACT
            } catch (e: SecurityException) {
                Log.w(TAG, "Exact alarm permission restricted; falling back to allow-while-idle wake-up")
            }
        }

        // Inexact fallback: use setAndAllowWhileIdle (API 23+) instead of set() so Doze does not defer indefinitely
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                alarmManager.setAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    triggerAtMillis,
                    pendingIntent
                )
                lastScheduledMethodForTest = "SET_AND_ALLOW_WHILE_IDLE"
            } else {
                alarmManager.set(
                    AlarmManager.RTC_WAKEUP,
                    triggerAtMillis,
                    pendingIntent
                )
                lastScheduledMethodForTest = "SET"
            }
            updateScheduleStatusLocked(AlarmScheduleStatus.INEXACT_FALLBACK)
            lastScheduledTriggerAtMs = triggerAtMillis
            if (isSnooze) {
                isSnoozePending = true
                lastSnoozeTriggerAtMs = triggerAtMillis
            } else if (!isSnoozePending) {
                isSnoozePending = false
                lastSnoozeTriggerAtMs = 0L
            }
            AlarmScheduleStatus.INEXACT_FALLBACK
        } catch (e: Exception) {
            Log.e(TAG, "Failed to schedule alarm fallback")
            updateScheduleStatusLocked(AlarmScheduleStatus.FAILED)
            AlarmScheduleStatus.FAILED
        }
    }

    @Synchronized
    fun cancelAlarm(context: Context) {
        val appCtx = normalizeContext(context)
        cancelPendingAlarmIntentsLocked(appCtx)
        lastScheduledTriggerAtMs = 0L
        lastSnoozeTriggerAtMs = 0L
        isSnoozePending = false
        persistSnoozeTriggerAsync(appCtx, 0L)
        stopSoundAndVibrationLocked(appCtx)
    }

    /**
     * Stops sound, vibration, and notifications for an active alarm and clears obsolete scheduled triggers,
     * while preserving the active Room journey and foreground GPS tracking.
     */
    @Synchronized
    fun dismissAlarmKeepTracking(context: Context) {
        val appCtx = normalizeContext(context)
        cancelPendingAlarmIntentsLocked(appCtx)
        lastScheduledTriggerAtMs = 0L
        lastSnoozeTriggerAtMs = 0L
        isSnoozePending = false
        persistSnoozeTriggerAsync(appCtx, 0L)
        stopSoundAndVibrationLocked(appCtx)
    }

    private fun cancelPendingAlarmIntentsLocked(appCtx: Context) {
        val alarmManager = appCtx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
        val intent = Intent(appCtx, NocturneAlarmReceiver::class.java).apply {
            action = NocturneAlarmReceiver.ACTION_ALARM_TRIGGER
        }
        for (reqCode in listOf(ALARM_REQUEST_CODE, SNOOZE_REQUEST_CODE)) {
            val pendingIntent = PendingIntent.getBroadcast(
                appCtx,
                reqCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            alarmManager?.cancel(pendingIntent)
            pendingIntent.cancel()
        }
    }

    @Synchronized
    fun triggerAlarmNow(context: Context, destinationName: String, etaMinutes: Int) {
        val appCtx = normalizeContext(context)
        val alreadyRinging = _isAlarmRinging.value
        // Clear any pending main or snooze broadcasts and Room snooze timestamp so they cannot fire redundantly
        cancelPendingAlarmIntentsLocked(appCtx)
        lastScheduledTriggerAtMs = 0L
        lastSnoozeTriggerAtMs = 0L
        isSnoozePending = false
        persistSnoozeTriggerAsync(appCtx, 0L)
        _isAlarmRinging.value = true

        // 1. Play audio alarm ringtone and start multi-cadence vibration (idempotent if already ringing)
        if (!alreadyRinging) {
            startSoundAndVibration(appCtx)
        }

        // 2. Post high-priority Heads-Up Notification with Full-Screen Intent
        val notificationManager =
            appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        val alarmNotif = NotificationHelper.buildAlarmNotification(appCtx, destinationName, etaMinutes)
        notificationManager?.notify(NotificationHelper.ALARM_NOTIFICATION_ID, alarmNotif)

        // 3. Attempt direct activity launch if permissible
        try {
            val activityIntent = Intent(appCtx, AlarmActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_NO_USER_ACTION
                putExtra("EXTRA_DESTINATION", destinationName)
                putExtra("EXTRA_ETA", etaMinutes)
            }
            appCtx.startActivity(activityIntent)
        } catch (e: Exception) {
            // Handled gracefully: heads-up full-screen notification guarantees delivery
            Log.d(TAG, "Direct launch suppressed by OS background activity restrictions")
        }
    }

    @Synchronized
    fun startSoundAndVibration(context: Context) {
        val appCtx = normalizeContext(context)
        try {
            stopActiveRingtoneOnly()
            cancelTrackedVibrationLocked(appCtx)

            val alarmAudioAttributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()

            requestAlarmAudioFocusLocked(appCtx, alarmAudioAttributes)

            // Play Alarm ringtone
            val alarmUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            val ringtone = RingtoneManager.getRingtone(appCtx, alarmUri)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                ringtone?.audioAttributes = alarmAudioAttributes
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                ringtone?.isLooping = true
            }
            ringtone?.play()
            activeRingtone = ringtone

            // Acquire and retain the exact originating Vibrator/VibratorManager from applicationContext
            val vibrator = acquireAndTrackOriginatingVibratorLocked(appCtx)
            val pattern = longArrayOf(0, 800, 400, 800, 400, 1200)
            if (vibrator != null) {
                when {
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> {
                        val vibAttrs = VibrationAttributes.Builder()
                            .setUsage(VibrationAttributes.USAGE_ALARM)
                            .build()
                        vibrator.vibrate(VibrationEffect.createWaveform(pattern, 0), vibAttrs)
                    }
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.O -> {
                        @Suppress("DEPRECATION")
                        vibrator.vibrate(VibrationEffect.createWaveform(pattern, 0), alarmAudioAttributes)
                    }
                    else -> {
                        @Suppress("DEPRECATION")
                        vibrator.vibrate(pattern, 0, alarmAudioAttributes)
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error initializing ringtone or vibration: ${e.message}")
        }
    }

    @Synchronized
    fun stopSoundAndVibration(context: Context) {
        val appCtx = normalizeContext(context)
        stopSoundAndVibrationLocked(appCtx)
    }

    private fun stopSoundAndVibrationLocked(appCtx: Context) {
        _isAlarmRinging.value = false
        try {
            stopActiveRingtoneOnly()
            abandonAlarmAudioFocusLocked()
            cancelTrackedVibrationLocked(appCtx)

            val notificationManager =
                appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            notificationManager?.cancel(NotificationHelper.ALARM_NOTIFICATION_ID)
        } catch (e: Exception) {
            Log.e(TAG, "Error stopping ringtone or vibration: ${e.message}")
        }
    }

    private val alarmAudioFocusListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        when (focusChange) {
            AudioManager.AUDIOFOCUS_LOSS,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                // Keep critical wake-up alarm reliable; log transient focus interruption only
                Log.d(TAG, "Audio focus interrupted ($focusChange) while wake-up alarm active")
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                hasActiveAudioFocusForTest = true
            }
        }
    }

    private fun requestAlarmAudioFocusLocked(appCtx: Context, attrs: AudioAttributes) {
        try {
            val audioManager = appCtx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            abandonAlarmAudioFocusLocked()
            activeAudioManager = audioManager
            val result = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val req = Api26AudioFocusHelper.buildRequest(attrs, alarmAudioFocusListener)
                activeAudioFocusRequest = req
                Api26AudioFocusHelper.request(audioManager, req)
            } else {
                @Suppress("DEPRECATION")
                audioManager.requestAudioFocus(
                    alarmAudioFocusListener,
                    AudioManager.STREAM_ALARM,
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT
                )
            }
            hasActiveAudioFocusForTest = (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
            if (result != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                Log.w(TAG, "Audio focus not granted for USAGE_ALARM (result=$result); continuing alarm playback")
            }
        } catch (e: Exception) {
            hasActiveAudioFocusForTest = false
            Log.w(TAG, "Audio focus acquisition failed: ${e.message}")
        }
    }

    private fun abandonAlarmAudioFocusLocked() {
        try {
            val am = activeAudioManager
            if (am != null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    (activeAudioFocusRequest as? AudioFocusRequest)?.let { req ->
                        Api26AudioFocusHelper.abandon(am, req)
                    }
                } else {
                    @Suppress("DEPRECATION")
                    am.abandonAudioFocus(alarmAudioFocusListener)
                }
            }
        } catch (_: Exception) {
        } finally {
            activeAudioFocusRequest = null
            activeAudioManager = null
            hasActiveAudioFocusForTest = false
        }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private object Api26AudioFocusHelper {
        fun buildRequest(
            attrs: AudioAttributes,
            listener: AudioManager.OnAudioFocusChangeListener
        ): AudioFocusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(attrs)
            .setAcceptsDelayedFocusGain(false)
            .setWillPauseWhenDucked(false)
            .setOnAudioFocusChangeListener(listener)
            .build()

        fun request(am: AudioManager, req: AudioFocusRequest): Int = am.requestAudioFocus(req)

        fun abandon(am: AudioManager, req: AudioFocusRequest): Int = am.abandonAudioFocusRequest(req)
    }

    /**
     * Serializes durable snoozeTriggerAtMs writes to Room using monotonic generation checks
     * so earlier zero-writes can never overwrite a newly scheduled snooze.
     */
    private fun persistSnoozeTriggerAsync(appCtx: Context, snoozeTriggerAtMs: Long) {
        val gen = snoozePersistGeneration.incrementAndGet()
        CoroutineScope(Dispatchers.IO).launch {
            snoozePersistMutex.withLock {
                if (gen != snoozePersistGeneration.get()) return@withLock
                try {
                    NocturneDatabase.getInstance(appCtx)
                        .journeyDao()
                        .updateActiveSnoozeTriggerAtMs(snoozeTriggerAtMs)
                } catch (_: Exception) {}
            }
        }
    }

    private fun stopActiveRingtoneOnly() {
        try {
            activeRingtone?.stop()
        } catch (_: Exception) {}
        activeRingtone = null
    }

    private fun normalizeContext(context: Context): Context = context.applicationContext ?: context

    private fun acquireAndTrackOriginatingVibratorLocked(appCtx: Context): Vibrator? {
        vibratorProviderForTest?.let { testProvider ->
            val v = testProvider(appCtx)
            activeVibrator = v
            activeVibratorManagerHandle = null
            return v
        }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val vm = Api31VibratorHelper.getVibratorManager(appCtx)
            activeVibratorManagerHandle = vm
            val v = vm?.let { Api31VibratorHelper.getDefaultVibrator(it) }
            activeVibrator = v
            v
        } else {
            @Suppress("DEPRECATION")
            val v = appCtx.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            activeVibrator = v
            activeVibratorManagerHandle = null
            v
        }
    }

    private fun cancelTrackedVibrationLocked(appCtx: Context) {
        // 1. Always cancel through the exact originating VibratorManager and Vibrator instances
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (activeVibratorManagerHandle as? VibratorManager)?.let { vm ->
                runCatching { Api31VibratorHelper.cancel(vm) }
            }
        }
        activeVibrator?.let { v ->
            onVibratorCancelForTest?.invoke(v)
            runCatching { v.cancel() }
        }

        // 2. Defense-in-depth cancellation on applicationContext service instances if distinct
        if (vibratorProviderForTest == null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = Api31VibratorHelper.getVibratorManager(appCtx)
                if (vm != null && vm !== activeVibratorManagerHandle) {
                    runCatching { Api31VibratorHelper.cancel(vm) }
                }
                val dv = vm?.let { Api31VibratorHelper.getDefaultVibrator(it) }
                if (dv != null && dv !== activeVibrator) {
                    runCatching { dv.cancel() }
                }
            } else {
                @Suppress("DEPRECATION")
                val v = appCtx.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
                if (v != null && v !== activeVibrator) {
                    runCatching { v.cancel() }
                }
            }
        }

        activeVibrator = null
        activeVibratorManagerHandle = null
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private object Api31VibratorHelper {
        fun getVibratorManager(context: Context): VibratorManager? =
            context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager

        fun getDefaultVibrator(manager: VibratorManager): Vibrator =
            manager.defaultVibrator

        fun cancel(manager: VibratorManager) {
            manager.cancel()
        }
    }

    @VisibleForTesting
    internal fun getTrackedOriginatingVibratorForTest(): Vibrator? = activeVibrator

    @VisibleForTesting
    internal fun getTrackedVibratorManagerForTest(): Any? = activeVibratorManagerHandle

    @VisibleForTesting
    internal fun resetForTest(context: Context) {
        vibratorProviderForTest = null
        onVibratorCancelForTest = null
        exactAlarmCapabilityForTest = null
        fullScreenIntentCapabilityForTest = null
        alarmVolumeStatusForTest = null
        lastScheduledMethodForTest = null
        hasActiveAudioFocusForTest = false
        cancelAlarm(context)
    }
}
