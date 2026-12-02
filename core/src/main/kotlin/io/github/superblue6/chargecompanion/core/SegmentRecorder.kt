package io.github.superblue6.chargecompanion.core

import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * A conservative streaming recorder. The initial partial interval is deliberately discarded,
 * including when the first reading happens to be a multiple of five: its start was not observed.
 * A small skipped boundary is interpolated between two observations and explicitly marked.
 */
class SegmentRecorder(private val config: RecorderConfig = RecorderConfig()) {
    private data class Boundary(
        val level: Int,
        val elapsedMs: Long,
        val wallMs: Long,
        val interpolated: Boolean,
    )

    private class Accumulator {
        var durationMs = 0L
        var temperatureDurationMs = 0L
        var temperatureSum = 0.0
        var screenOnMs = 0L
        var sampleCount = 1

        fun add(previous: BatteryReading, duration: Long) {
            if (duration <= 0) return
            durationMs += duration
            previous.temperatureDeciCelsius?.takeIf { it in -400..1_000 }?.let {
                temperatureDurationMs += duration
                temperatureSum += it * duration.toDouble()
            }
            if (previous.isScreenOn) screenOnMs += duration
            sampleCount++
        }

        val temperature: Double?
            get() = if (temperatureDurationMs == 0L) null
            else temperatureSum / temperatureDurationMs
        val screenOnFraction: Double
            get() = if (durationMs == 0L) 0.0 else screenOnMs.toDouble() / durationMs
    }

    private var last: BatteryReading? = null
    private var anchor: Boundary? = null
    private var nextBoundary = 105
    private var accumulator = Accumulator()
    internal var currentSessionId: String? = null
        private set
    /** Changes whenever an incomplete run is invalidated, including pauses and missing data. */
    internal var runGeneration: Long = 0
        private set

    fun reset() {
        last = null
        currentSessionId = null
        resetRun(null)
    }

    /** Keep learned/physical-session identity while rejecting a run whose continuity is lost. */
    internal fun discardIncompleteRun() {
        last = null
        resetRun(null)
    }

    fun onReading(reading: BatteryReading): List<ChargeSegment> {
        val level = reading.levelPercent
        if (reading.powerSource == PowerSource.NONE) {
            reset()
            return emptyList()
        }
        if (reading.powerSource == PowerSource.UNKNOWN ||
            level == null || level !in 0..100 || reading.elapsedRealtimeMs < 0
        ) {
            last = null
            resetRun(null)
            return emptyList()
        }

        val previous = last
        // Repeated delivery of the same snapshot must not erase an in-progress interval.
        if (reading == previous) return emptyList()

        val sourceChanged = previous != null &&
            (previous.powerSource != reading.powerSource || previous.profileId != reading.profileId)
        val rebooted = previous != null && reading.elapsedRealtimeMs < previous.elapsedRealtimeMs
        if (currentSessionId == null || sourceChanged || rebooted) {
            currentSessionId = "${reading.timestampEpochMs}:${reading.elapsedRealtimeMs}:${reading.powerSource}"
        }

        if (!reading.canObserveProgress()) {
            resetRun(level)
            last = reading
            return emptyList()
        }

        val previousLevel = previous?.levelPercent
        val elapsedDelta = if (previous == null) 0L
        else reading.elapsedRealtimeMs - previous.elapsedRealtimeMs
        val wallDelta = if (previous == null) 0L
        else reading.timestampEpochMs - previous.timestampEpochMs
        val discontinuity = previous == null || previousLevel == null ||
            !previous.canObserveProgress() || sourceChanged ||
            elapsedDelta <= 0 || elapsedDelta > config.maxSampleGapMs ||
            abs(wallDelta.toDouble() - elapsedDelta) > config.maxWallClockDriftMs ||
            level < previousLevel || level - previousLevel > config.maxLevelJumpPercent

        if (discontinuity) {
            resetRun(level)
            last = reading
            return emptyList()
        }

        // All preceding guards ensure these are non-null and monotonic.
        val before = previous!!
        val beforeLevel = previousLevel!!
        val completed = mutableListOf<ChargeSegment>()
        if (level >= nextBoundary && nextBoundary <= 100) {
            val fraction = (nextBoundary - beforeLevel).toDouble() / (level - beforeLevel)
            val boundary = Boundary(
                level = nextBoundary,
                elapsedMs = before.elapsedRealtimeMs + (elapsedDelta * fraction).roundToLong(),
                wallMs = before.timestampEpochMs + (wallDelta * fraction).roundToLong(),
                interpolated = level != nextBoundary,
            )
            val start = anchor
            if (start != null) {
                accumulator.add(before, boundary.elapsedMs - before.elapsedRealtimeMs)
                val duration = boundary.elapsedMs - start.elapsedMs
                if (duration in config.minSegmentDurationMs..config.maxSegmentDurationMs) {
                    val session = checkNotNull(currentSessionId)
                    completed += ChargeSegment(
                        id = "$session:${start.level}:${start.elapsedMs}:${boundary.elapsedMs}",
                        sessionId = session,
                        startLevelPercent = start.level,
                        endLevelPercent = boundary.level,
                        durationMs = duration,
                        startTimestampEpochMs = start.wallMs,
                        endTimestampEpochMs = boundary.wallMs,
                        powerSource = reading.powerSource,
                        profileId = reading.profileId,
                        meanTemperatureDeciCelsius = accumulator.temperature,
                        screenOnFraction = accumulator.screenOnFraction,
                        sampleCount = accumulator.sampleCount,
                        interpolatedBoundaryCount =
                            (if (start.interpolated) 1 else 0) +
                                (if (boundary.interpolated) 1 else 0),
                    )
                }
            }
            anchor = boundary
            nextBoundary += 5
            accumulator = Accumulator()
            accumulator.add(before, reading.elapsedRealtimeMs - boundary.elapsedMs)
        } else if (anchor != null) {
            accumulator.add(before, elapsedDelta)
        }

        last = reading
        if (reading.chargeState == ChargeState.FULL || level == 100) resetRun(level)
        return completed
    }

    private fun resetRun(level: Int?) {
        anchor = null
        nextBoundary = level?.let { (it / 5 + 1) * 5 } ?: 105
        accumulator = Accumulator()
        runGeneration++
    }

    private fun BatteryReading.canObserveProgress(): Boolean =
        powerSource != PowerSource.NONE && powerSource != PowerSource.UNKNOWN &&
            (chargeState == ChargeState.CHARGING || chargeState == ChargeState.FULL)
}
