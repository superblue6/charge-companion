package io.github.superblue6.chargecompanion.core

import kotlin.math.roundToLong

/** Estimates only the nearby target from complete 1% steps in the current continuous run. */
internal class RecentChargeProgress {
    private val boundaries = ArrayDeque<Long>()
    private var latest: BatteryReading? = null

    fun reset() {
        latest = null
        boundaries.clear()
    }

    fun observe(reading: BatteryReading) {
        val previous = latest
        val level = reading.levelPercent
        if (reading.chargeState != ChargeState.CHARGING || level == null || level !in 0..100 ||
            reading.powerSource in setOf(PowerSource.NONE, PowerSource.UNKNOWN) ||
            reading.currentMicroAmps?.let { it <= 0 } == true
        ) {
            reset()
            return
        }
        latest = reading
        val previousLevel = previous?.levelPercent ?: return
        if (level == previousLevel) return
        if (level != previousLevel + 1) {
            boundaries.clear()
            return
        }
        boundaries.addLast(reading.elapsedRealtimeMs)
        while (boundaries.size > 4 || reading.elapsedRealtimeMs - boundaries.first() > 480_000L) {
            boundaries.removeFirst()
        }
    }

    fun remainingTime(reading: BatteryReading, remainingPoints: Int): Long? {
        if (reading != latest || remainingPoints !in 1..5 || boundaries.size < 3) return null
        if (reading.elapsedRealtimeMs - boundaries.first() > 480_000L) return null
        val steps = boundaries.zipWithNext { start, end -> end - start }.sorted()
        if (steps.first() < 5_000L || steps.last() > 2 * steps.first()) return null
        val timePerPoint = if (steps.size == 2) steps.average() else steps[1].toDouble()
        val timeInPoint = reading.elapsedRealtimeMs - boundaries.last()
        if (timeInPoint > 1.5 * timePerPoint) return null
        val partialPoint = (timePerPoint - timeInPoint).coerceAtLeast(timePerPoint * 0.25)
        return ((remainingPoints - 1) * timePerPoint + partialPoint).roundToLong()
    }
}
