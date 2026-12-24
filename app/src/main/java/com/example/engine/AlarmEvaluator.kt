package com.example.engine

import com.example.data.model.ConfidenceLevel
import com.example.data.model.EtaResult
import kotlin.math.abs

object AlarmEvaluator {
    private const val RESCHEDULE_HYSTERESIS_MS = 3 * 60 * 1000L

    data class AlarmDecision(
        val shouldTriggerNow: Boolean,
        val shouldReschedule: Boolean,
        val targetTriggerTimeMs: Long,
        val reasoning: String
    )

    /**
     * Evaluates whether the arrival threshold has been reached or if an alarm should be scheduled/updated.
     *
     * @param etaResult Current ETA calculation with uncertainty interval
     * @param wakeUpBufferMinutes Configured wake-up buffer (e.g. 15 or 30 minutes)
     * @param alreadyTriggered Whether the alarm has already fired for this journey
     * @param persistedTargetTriggerMs Previously persisted alarm trigger timestamp from database
     * @param currentTimeMs Current evaluation epoch millis
     * @param consecutiveThresholdHits Consecutive GPS cycles at/below wake-up threshold (prevents single-fix premature alarms)
     * @param requiredThresholdConfirmations Number of cycles required before triggering non-imminent alarms
     */
    fun evaluate(
        etaResult: EtaResult,
        wakeUpBufferMinutes: Int,
        alreadyTriggered: Boolean,
        persistedTargetTriggerMs: Long = 0L,
        currentTimeMs: Long = System.currentTimeMillis(),
        consecutiveThresholdHits: Int = 1,
        requiredThresholdConfirmations: Int = 1
    ): AlarmDecision {
        if (alreadyTriggered) {
            return AlarmDecision(
                shouldTriggerNow = false,
                shouldReschedule = false,
                targetTriggerTimeMs = 0L,
                reasoning = "Alarm has already been triggered for this journey."
            )
        }

        // Defensive threshold check:
        // Do NOT expand with ConfidenceLevel.LOW (which caused +6m premature highway alarms).
        // Keep UNRELIABLE +4m defensive margin for severely stale GPS when already within lower bound.
        val meetsPointThreshold = etaResult.pointMinutes <= wakeUpBufferMinutes
        val meetsUnreliableLowerBound = etaResult.confidence == ConfidenceLevel.UNRELIABLE &&
            etaResult.lowerMinutes <= wakeUpBufferMinutes &&
            (etaResult.pointMinutes - wakeUpBufferMinutes) <= 4
        val isAtOrBelowThreshold = meetsPointThreshold || meetsUnreliableLowerBound

        val estimatedArrivalMs = if (etaResult.estimatedArrivalTimeMs > 0L) {
            etaResult.estimatedArrivalTimeMs
        } else {
            currentTimeMs + (etaResult.pointMinutes * 60 * 1000L)
        }

        if (isAtOrBelowThreshold) {
            val isImminentArrival = etaResult.pointMinutes <= 2 || etaResult.distanceRemainingKm <= 1.2
            if (isImminentArrival || consecutiveThresholdHits >= requiredThresholdConfirmations) {
                return AlarmDecision(
                    shouldTriggerNow = true,
                    shouldReschedule = false,
                    targetTriggerTimeMs = currentTimeMs,
                    reasoning = "Estimated arrival has entered the ${wakeUpBufferMinutes}-minute wake-up perimeter (${etaResult.pointMinutes}m point ETA, ${etaResult.lowerMinutes}m lower bound)."
                )
            }
            // Single fix dipped to threshold: arm a tight 45-second confirmation schedule instead of firing on one outlier.
            val confirmTargetMs = currentTimeMs + 45_000L
            val diffMs = if (persistedTargetTriggerMs > 0L) abs(confirmTargetMs - persistedTargetTriggerMs) else Long.MAX_VALUE
            return AlarmDecision(
                shouldTriggerNow = false,
                shouldReschedule = persistedTargetTriggerMs <= 0L || diffMs >= 60_000L,
                targetTriggerTimeMs = confirmTargetMs,
                reasoning = "Awaiting second confirming GPS fix before firing ${wakeUpBufferMinutes}-minute wake-up alarm."
            )
        }

        // Derive alarm target coherently from the single ETA snapshot arrival timestamp minus buffer
        val minutesUntilTrigger = (etaResult.pointMinutes - wakeUpBufferMinutes).coerceAtLeast(1)
        val targetTriggerTimeMs = maxOf(
            currentTimeMs + 30_000L,
            estimatedArrivalMs - (wakeUpBufferMinutes * 60 * 1000L)
        )

        val timeDiffMs = if (persistedTargetTriggerMs > 0L) {
            abs(targetTriggerTimeMs - persistedTargetTriggerMs)
        } else {
            Long.MAX_VALUE
        }

        val shouldReschedule = persistedTargetTriggerMs <= 0L || timeDiffMs >= RESCHEDULE_HYSTERESIS_MS

        return AlarmDecision(
            shouldTriggerNow = false,
            shouldReschedule = shouldReschedule,
            targetTriggerTimeMs = targetTriggerTimeMs,
            reasoning = if (shouldReschedule) {
                "Alarm scheduled for ${minutesUntilTrigger} min ahead (arrival minus ${wakeUpBufferMinutes}m buffer)."
            } else {
                "Target trigger within 3m hysteresis window; keeping durable schedule stable."
            }
        )
    }

    data class RestartReconciliation(
        val shouldTriggerNow: Boolean,
        val shouldReschedule: Boolean,
        val targetTriggerTimeMs: Long,
        val isSnooze: Boolean,
        val reasoning: String
    )

    /**
     * Reconciles persisted alarm state on application restart or device boot.
     */
    fun reconcileOnRestart(
        persistedScheduledTimestamp: Long,
        alreadyTriggered: Boolean,
        currentTimeMs: Long = System.currentTimeMillis()
    ): AlarmDecision {
        if (alreadyTriggered) {
            return AlarmDecision(false, false, 0L, "Already triggered prior to restart.")
        }
        if (persistedScheduledTimestamp <= 0L) {
            return AlarmDecision(false, false, 0L, "No prior scheduled alarm timestamp.")
        }

        return if (currentTimeMs >= persistedScheduledTimestamp) {
            // Elapsed while app was killed! Trigger immediately
            AlarmDecision(
                shouldTriggerNow = true,
                shouldReschedule = false,
                targetTriggerTimeMs = currentTimeMs,
                reasoning = "Scheduled wake-up time elapsed while application was backgrounded/stopped."
            )
        } else {
            // Re-arm AlarmManager with remaining time
            AlarmDecision(
                shouldTriggerNow = false,
                shouldReschedule = true,
                targetTriggerTimeMs = persistedScheduledTimestamp,
                reasoning = "Re-arming pending exact alarm on application resumption."
            )
        }
    }

    /**
     * Reconciles both pending snooze schedules and primary wake-up alarms after process death or reboot.
     * Pending snoozes take priority even when the primary threshold alarm already triggered.
     */
    fun reconcileAlarmOrSnoozeOnRestart(
        persistedScheduledTimestamp: Long,
        persistedSnoozeTriggerMs: Long,
        alreadyTriggered: Boolean,
        currentTimeMs: Long = System.currentTimeMillis()
    ): RestartReconciliation {
        if (persistedSnoozeTriggerMs > 0L) {
            return if (currentTimeMs >= persistedSnoozeTriggerMs) {
                RestartReconciliation(
                    shouldTriggerNow = true,
                    shouldReschedule = false,
                    targetTriggerTimeMs = currentTimeMs,
                    isSnooze = true,
                    reasoning = "Pending snooze trigger elapsed during restart or reboot."
                )
            } else {
                RestartReconciliation(
                    shouldTriggerNow = false,
                    shouldReschedule = true,
                    targetTriggerTimeMs = persistedSnoozeTriggerMs,
                    isSnooze = true,
                    reasoning = "Restoring persisted snooze alarm schedule on resumption."
                )
            }
        }
        val base = reconcileOnRestart(
            persistedScheduledTimestamp = persistedScheduledTimestamp,
            alreadyTriggered = alreadyTriggered,
            currentTimeMs = currentTimeMs
        )
        return RestartReconciliation(
            shouldTriggerNow = base.shouldTriggerNow,
            shouldReschedule = base.shouldReschedule,
            targetTriggerTimeMs = base.targetTriggerTimeMs,
            isSnooze = false,
            reasoning = base.reasoning
        )
    }
}
