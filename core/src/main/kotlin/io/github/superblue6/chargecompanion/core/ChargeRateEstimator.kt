package io.github.superblue6.chargecompanion.core

import kotlin.math.abs

enum class ChargeRateSource { CHARGE_COUNTER, CURRENT }

/** Signed battery-side net charge rate. Divide by 1,000 for mAh per minute. */
data class ChargeRate(val microAhPerMinute: Double, val source: ChargeRateSource)

/**
 * Prefer observed charge-counter progress over at least 15 seconds, using only the last minute.
 * Until that is available, calibrated current provides an instantaneous unit conversion.
 * Neither source measures charger-input power or predicts future charging speed.
 */
class ChargeRateEstimator {
    private data class CounterPoint(val elapsedMs: Long, val microAh: Long)

    private val counters = ArrayDeque<CounterPoint>()
    private var lastReading: BatteryReading? = null
    private var lastRate: ChargeRate? = null

    /** Returns null outside active charging or when both rate measurements are unavailable. */
    fun observe(reading: BatteryReading): ChargeRate? {
        if (reading == lastReading) return lastRate
        val previous = lastReading
        lastReading = reading
        lastRate = null
        if (reading.chargeState != ChargeState.CHARGING ||
            reading.powerSource in setOf(PowerSource.NONE, PowerSource.UNKNOWN) ||
            reading.elapsedRealtimeMs < 0
        ) {
            counters.clear()
            return null
        }

        if (previous != null) {
            val elapsedDelta = reading.elapsedRealtimeMs - previous.elapsedRealtimeMs
            if (elapsedDelta <= 0 || elapsedDelta > MAX_SAMPLE_GAP_MS ||
                previous.powerSource != reading.powerSource || previous.profileId != reading.profileId
            ) counters.clear()
        }

        val counter = reading.chargeCounterMicroAh?.takeIf { it in 1L..100_000_000L }
        if (counter == null) {
            counters.clear()
        } else {
            val now = reading.elapsedRealtimeMs
            while (counters.isNotEmpty() && counters.first().elapsedMs < now - WINDOW_MS) counters.removeFirst()
            val before = counters.lastOrNull()
            if (before != null) {
                val deltaMs = now - before.elapsedMs
                // A gauge reset or implausible jump must not become an enormous measured rate.
                // Use the same broad +/-100 A validity limit as battery-current telemetry.
                val impliedMicroAmps = (counter - before.microAh).toDouble() * 3_600_000.0 / deltaMs
                if (deltaMs <= 0 || abs(impliedMicroAmps) > MAX_CURRENT_UA) counters.clear()
            }
            counters.addLast(CounterPoint(now, counter))
            while (counters.size > 256) counters.removeFirst()
            val start = counters.first()
            val durationMs = now - start.elapsedMs
            if (durationMs >= MIN_COUNTER_INTERVAL_MS) {
                lastRate = ChargeRate((counter - start.microAh).toDouble() * 60_000.0 / durationMs, ChargeRateSource.CHARGE_COUNTER)
            }
        }

        if (lastRate == null) {
            lastRate = reading.currentMicroAmps?.takeIf { it in -MAX_CURRENT_UA..MAX_CURRENT_UA }
                ?.let { ChargeRate(it / 60.0, ChargeRateSource.CURRENT) }
        }
        return lastRate
    }

    fun reset() {
        counters.clear()
        lastReading = null
        lastRate = null
    }

    private companion object {
        const val WINDOW_MS = 60_000L
        const val MIN_COUNTER_INTERVAL_MS = 15_000L
        const val MAX_SAMPLE_GAP_MS = 120_000L
        const val MAX_CURRENT_UA = 100_000_000L
    }
}
