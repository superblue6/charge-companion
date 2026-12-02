package io.github.superblue6.chargecompanion.core

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

/**
 * Local, inspectable five-point learning model. Calls are intended to be serialized by the app.
 * There is no current/capacity shortcut and no extrapolation into unobserved future SOC bins.
 */
class EtaEngine(
    initialSegments: List<ChargeSegment> = emptyList(),
    private val recorderConfig: RecorderConfig = RecorderConfig(),
) {
    private val recorder = SegmentRecorder(recorderConfig)
    private val netDischargeGuard = NetDischargeGuard(recorderConfig)
    private val history = linkedMapOf<String, ChargeSegment>()
    private val liveSegments = mutableListOf<ChargeSegment>()

    init {
        initialSegments.filter(::isValid).sortedBy { it.endTimestampEpochMs }.forEach {
            history.putIfAbsent(it.id, it)
        }
    }

    fun record(reading: BatteryReading, targetPercent: Int = 100): ObservationResult {
        require(targetPercent in 1..100) { "targetPercent must be in 1..100" }
        if (netDischargeGuard.observe(reading)) {
            recorder.discardIncompleteRun()
            liveSegments.clear()
            return ObservationResult(emptyList(), predict(reading, targetPercent))
        }
        val runBefore = recorder.runGeneration
        val added = recorder.onReading(reading).filter(::isValid).filter { it.id !in history }
        if (recorder.runGeneration != runBefore) liveSegments.clear()
        added.forEach {
            history[it.id] = it
            liveSegments += it
        }
        return ObservationResult(added, predict(reading, targetPercent))
    }

    fun snapshotSegments(): List<ChargeSegment> = history.values.toList()

    fun clearHistory() {
        history.clear()
        liveSegments.clear()
        recorder.reset()
        netDischargeGuard.reset()
    }

    fun predict(reading: BatteryReading, targetPercent: Int = 100): EtaPrediction {
        require(targetPercent in 1..100) { "targetPercent must be in 1..100" }
        if (reading.powerSource == PowerSource.NONE) {
            return EtaPrediction(EtaStatus.NOT_PLUGGED, targetPercent = targetPercent)
        }
        if (reading.powerSource == PowerSource.UNKNOWN) {
            return EtaPrediction(EtaStatus.DATA_UNAVAILABLE, targetPercent = targetPercent)
        }
        if (reading.chargeState == ChargeState.FULL) {
            return EtaPrediction(
                EtaStatus.SYSTEM_FULL, target = PredictionTarget.SYSTEM_FULL,
                targetPercent = targetPercent, remainingTimeMs = 0,
            )
        }
        val level = reading.levelPercent
        if (level == null || level !in 0..100) {
            return EtaPrediction(EtaStatus.DATA_UNAVAILABLE, targetPercent = targetPercent)
        }
        if (level >= targetPercent) {
            return EtaPrediction(
                EtaStatus.TARGET_REACHED, targetPercent = targetPercent, remainingTimeMs = 0,
                coveredRemainingPercent = 100.0,
            )
        }
        if (reading.chargeState == ChargeState.UNKNOWN) {
            return EtaPrediction(EtaStatus.DATA_UNAVAILABLE, targetPercent = targetPercent)
        }
        if (reading.chargeState != ChargeState.CHARGING) {
            return EtaPrediction(EtaStatus.PAUSED, targetPercent = targetPercent)
        }
        if (netDischargeGuard.isPausedFor(reading)) {
            return EtaPrediction(EtaStatus.PAUSED, targetPercent = targetPercent)
        }

        val past = history.values.filter { it.endTimestampEpochMs <= reading.timestampEpochMs }
        val bins = mutableListOf<Bin>()
        var binStart = level / 5 * 5
        while (binStart < targetPercent) {
            val points = min(targetPercent, binStart + 5) - max(level, binStart)
            if (points > 0) {
                val candidates = past.filter { it.startLevelPercent == binStart }
                    .mapNotNull { segment ->
                        val weight = contextWeight(segment, reading)
                        if (weight > 1e-8) WeightedSegment(segment, weight) else null
                    }
                bins += Bin(binStart, points, candidates)
            }
            binStart += 5
        }
        val used = bins.flatMap { it.candidates }.distinctBy { it.segment.id }
        val coveredPoints = bins.filter { it.candidates.isNotEmpty() }.sumOf { it.points }
        val coverage = 100.0 * coveredPoints / (targetPercent - level)
        val segmentCount = used.size
        val sessionCount = used.map { it.segment.sessionId }.distinct().size
        if (bins.any { it.candidates.isEmpty() }) {
            return fallback(reading, targetPercent, segmentCount, sessionCount, coverage)
        }

        val liveRatio = liveCorrection(reading, past)
        var baselineTotal = 0.0
        var correctedTotal = 0.0
        for (bin in bins) {
            val baseline = weightedQuantile(
                bin.candidates.map { WeightedValue(it.segment.durationMs / 5.0, it.weight) }, 0.5,
            ) * bin.points
            val distance = max(0, bin.start - level)
            val influence = exp(-distance / 15.0)
            baselineTotal += baseline
            correctedTotal += baseline * (1.0 + influence * (liveRatio - 1.0))
        }
        val remaining = correctedTotal.roundToLong().coerceAtLeast(1_000L)
        val minSessionsPerBin = bins.minOf { bin ->
            val significantWeight = bin.candidates.maxOf { it.weight } * 0.15
            bin.candidates.filter {
                it.weight >= significantWeight && isCloseContext(it.segment, reading)
            }
                .map { it.segment.sessionId }.distinct().size
        }
        val confidence = when {
            minSessionsPerBin >= 8 -> Confidence.HIGH
            minSessionsPerBin >= 3 -> Confidence.MEDIUM
            else -> Confidence.LOW
        }
        val range = empiricalRange(bins, correctedTotal / baselineTotal, remaining)
        return EtaPrediction(
            status = EtaStatus.ESTIMATING,
            source = EtaSource.LEARNED,
            target = PredictionTarget.TARGET_LEVEL,
            targetPercent = targetPercent,
            remainingTimeMs = remaining,
            lowerBoundMs = range?.first,
            upperBoundMs = range?.second,
            confidence = confidence,
            observedSegmentCount = segmentCount,
            observedSessionCount = sessionCount,
            coveredRemainingPercent = coverage,
        )
    }

    private data class WeightedSegment(val segment: ChargeSegment, val weight: Double)
    private data class WeightedValue(val value: Double, val weight: Double)
    private data class Bin(val start: Int, val points: Int, val candidates: List<WeightedSegment>)

    private fun fallback(
        reading: BatteryReading,
        targetPercent: Int,
        segmentCount: Int,
        sessionCount: Int,
        coverage: Double,
    ): EtaPrediction {
        val system = reading.systemRemainingTimeMs
            ?.takeIf { targetPercent == 100 && it in 1L..604_800_000L }
        return EtaPrediction(
            status = if (system == null) EtaStatus.LEARNING else EtaStatus.ESTIMATING,
            source = if (system == null) EtaSource.NONE else EtaSource.SYSTEM,
            target = if (system == null) PredictionTarget.TARGET_LEVEL else PredictionTarget.SYSTEM_FULL,
            targetPercent = targetPercent,
            remainingTimeMs = system,
            confidence = if (system == null) Confidence.NONE else Confidence.LOW,
            observedSegmentCount = segmentCount,
            observedSessionCount = sessionCount,
            coveredRemainingPercent = coverage,
        )
    }

    private fun contextWeight(segment: ChargeSegment, reading: BatteryReading): Double {
        val sourceWeight = when {
            segment.powerSource == reading.powerSource -> 1.0
            segment.powerSource.isWired() && reading.powerSource.isWired() -> 0.35
            else -> return 0.0 // Wireless and wired curves must not be silently interchanged.
        }
        val profileWeight = when {
            segment.profileId == reading.profileId -> 1.0
            segment.profileId == null || reading.profileId == null -> 0.5
            else -> 0.2
        }
        val ageDays = max(0.0, (reading.timestampEpochMs - segment.endTimestampEpochMs) / 86_400_000.0)
        val ageWeight = exp(-ageDays / 90.0)
        val temperatureWeight = if (segment.meanTemperatureDeciCelsius != null &&
            reading.temperatureDeciCelsius != null
        ) exp(-abs(segment.meanTemperatureDeciCelsius - reading.temperatureDeciCelsius) / 100.0)
        else 0.7
        val screenWeight = exp(-abs(segment.screenOnFraction - if (reading.isScreenOn) 1.0 else 0.0) * 1.5)
        val interpolationWeight = if (segment.interpolatedBoundaryCount == 0) 1.0 else 0.8
        return sourceWeight * profileWeight * ageWeight * temperatureWeight * screenWeight * interpolationWeight
    }

    /** Many old or mismatched sessions must not imply high confidence in a new condition. */
    private fun isCloseContext(segment: ChargeSegment, reading: BatteryReading): Boolean =
        segment.powerSource == reading.powerSource &&
            (reading.profileId == null || segment.profileId == reading.profileId) &&
            segment.meanTemperatureDeciCelsius != null && reading.temperatureDeciCelsius != null &&
            abs(segment.meanTemperatureDeciCelsius - reading.temperatureDeciCelsius) <= 50.0 &&
            abs(segment.screenOnFraction - if (reading.isScreenOn) 1.0 else 0.0) <= 0.5 &&
            reading.timestampEpochMs - segment.endTimestampEpochMs <= 15_552_000_000L

    private fun liveCorrection(reading: BatteryReading, past: List<ChargeSegment>): Double {
        val recent = liveSegments.filter {
            it.sessionId == recorder.currentSessionId &&
                it.endTimestampEpochMs <= reading.timestampEpochMs &&
                reading.timestampEpochMs - it.endTimestampEpochMs <= 900_000L
        }.takeLast(3)
        var observed = 0.0
        var expected = 0.0
        for (live in recent) {
            val prior = past.filter {
                it.sessionId != live.sessionId && it.startLevelPercent == live.startLevelPercent
            }.mapNotNull {
                val weight = contextWeight(it, reading)
                if (weight > 1e-8) WeightedValue(it.durationMs.toDouble(), weight) else null
            }
            if (prior.isNotEmpty()) {
                observed += live.durationMs
                expected += weightedQuantile(prior, 0.5)
            }
        }
        return if (expected <= 0.0) 1.0 else (observed / expected).coerceIn(0.4, 2.5)
    }

    /**
     * Compare complete historical remaining paths, preserving within-session correlation.
     * These 15th/85th percentiles describe observed spread, NOT future coverage probability.
     */
    private fun empiricalRange(bins: List<Bin>, correction: Double, point: Long): Pair<Long, Long>? {
        val sessionIds = bins.flatMap { it.candidates }.map { it.segment.sessionId }.distinct()
        val totals = sessionIds.mapNotNull { sessionId ->
            val candidatesByBin = bins.map { bin ->
                bin.candidates.filter { it.segment.sessionId == sessionId }
            }
            if (candidatesByBin.any { it.isEmpty() }) return@mapNotNull null
            var total = 0.0
            var weight = 0.0
            for (index in bins.indices) {
                val candidates = candidatesByBin[index]
                total += weightedQuantile(
                    candidates.map { WeightedValue(it.segment.durationMs / 5.0, it.weight) }, 0.5,
                ) * bins[index].points
                weight += candidates.maxOf { it.weight }
            }
            WeightedValue(total * correction, weight / bins.size)
        }
        if (totals.size < 3) return null
        val lower = min(weightedQuantile(totals, 0.15), point * 0.9).roundToLong().coerceAtLeast(1_000L)
        val upper = max(weightedQuantile(totals, 0.85), point * 1.1).roundToLong().coerceAtLeast(point)
        return lower.coerceAtMost(point) to upper
    }

    private fun weightedQuantile(values: List<WeightedValue>, quantile: Double): Double {
        require(values.isNotEmpty())
        val sorted = values.sortedBy { it.value }
        val threshold = sorted.sumOf { it.weight } * quantile
        var accumulated = 0.0
        for (item in sorted) {
            accumulated += item.weight
            if (accumulated >= threshold) return item.value
        }
        return sorted.last().value
    }

    private fun isValid(segment: ChargeSegment): Boolean =
        segment.id.isNotBlank() && segment.sessionId.isNotBlank() &&
            segment.startLevelPercent in 0..95 && segment.startLevelPercent % 5 == 0 &&
            segment.endLevelPercent == segment.startLevelPercent + 5 &&
            segment.durationMs in recorderConfig.minSegmentDurationMs..recorderConfig.maxSegmentDurationMs &&
            segment.endTimestampEpochMs >= segment.startTimestampEpochMs &&
            segment.powerSource != PowerSource.NONE && segment.powerSource != PowerSource.UNKNOWN &&
            segment.sampleCount >= 2 &&
            segment.screenOnFraction.isFinite() && segment.screenOnFraction in 0.0..1.0 &&
            (segment.meanTemperatureDeciCelsius == null ||
                (segment.meanTemperatureDeciCelsius.isFinite() && segment.meanTemperatureDeciCelsius in -400.0..1_000.0)) &&
            segment.interpolatedBoundaryCount in 0..2

    private fun PowerSource.isWired(): Boolean = this == PowerSource.AC || this == PowerSource.USB
}
