package io.github.superblue6.chargecompanion.core

import kotlin.math.abs

/**
 * Some devices keep reporting CHARGING while a heavy workload drains the battery on external
 * power. Only a sustained sequence of observed negative current with no SOC/counter progress
 * can suppress ETA. Unknown or zero current is not evidence of discharge.
 */
internal class NetDischargeGuard(private val config: RecorderConfig) {
    private var lastReading: BatteryReading? = null
    private var negativeSinceElapsedMs: Long? = null
    private var negativeSampleCount = 0
    private var paused = false

    fun reset() {
        lastReading = null
        clearEvidence()
    }

    fun observe(reading: BatteryReading): Boolean {
        val previous = lastReading
        if (reading == previous) return paused
        lastReading = reading

        val current = reading.currentMicroAmps
        val level = reading.levelPercent
        val eligible = reading.powerSource !in setOf(PowerSource.NONE, PowerSource.UNKNOWN) &&
            reading.chargeState == ChargeState.CHARGING &&
            level != null && level in 0..100 && reading.elapsedRealtimeMs >= 0 &&
            current != null && current in -100_000_000L..-1L
        if (!eligible) {
            // Positive current permits recovery. Null/zero/invalid current withdraws this
            // inference rather than inventing continued discharge or claiming a recovery.
            clearEvidence()
            return false
        }

        val elapsedDelta = previous?.let { reading.elapsedRealtimeMs - it.elapsedRealtimeMs }
        val wallDelta = previous?.let { reading.timestampEpochMs - it.timestampEpochMs }
        val discontinuity = previous == null || elapsedDelta == null || wallDelta == null ||
            elapsedDelta <= 0 || elapsedDelta > config.maxSampleGapMs ||
            abs(wallDelta.toDouble() - elapsedDelta) > config.maxWallClockDriftMs ||
            previous.powerSource != reading.powerSource || previous.profileId != reading.profileId ||
            previous.chargeState != ChargeState.CHARGING
        val beforeCounter = previous?.usableChargeCounter()
        val nowCounter = reading.usableChargeCounter()
        val counterAvailabilityChanged = (beforeCounter == null) != (nowCounter == null)
        val observedProgress = (previous?.levelPercent != null && level!! > previous.levelPercent) ||
            (beforeCounter != null && nowCounter != null && nowCounter > beforeCounter)

        if (discontinuity || counterAvailabilityChanged || observedProgress || negativeSinceElapsedMs == null) {
            negativeSinceElapsedMs = reading.elapsedRealtimeMs
            negativeSampleCount = 1
            paused = false
            return false
        }

        negativeSampleCount++
        paused = negativeSampleCount >= MIN_NEGATIVE_SAMPLES &&
            reading.elapsedRealtimeMs - checkNotNull(negativeSinceElapsedMs) >= WINDOW_MS
        return paused
    }

    /**
     * A later observation must not leak its state into a historical predict() call. Detection
     * is replayed through record(); predict() only applies evidence to its observed snapshot.
     */
    fun isPausedFor(reading: BatteryReading): Boolean = paused && reading == lastReading

    private fun clearEvidence() {
        negativeSinceElapsedMs = null
        negativeSampleCount = 0
        paused = false
    }

    private fun BatteryReading.usableChargeCounter(): Long? =
        chargeCounterMicroAh?.takeIf { it in 1L..100_000_000L }

    private companion object {
        const val WINDOW_MS = 90_000L
        const val MIN_NEGATIVE_SAMPLES = 3
    }
}
