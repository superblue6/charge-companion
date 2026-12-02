package io.github.superblue6.chargecompanion.core

/** Public values have explicit units. Missing/unsupported readings are null, never zero. */
enum class PowerSource { NONE, AC, USB, WIRELESS, DOCK, UNKNOWN }
enum class ChargeState { CHARGING, FULL, NOT_CHARGING, DISCHARGING, UNKNOWN }

data class BatteryReading(
    val elapsedRealtimeMs: Long,
    val timestampEpochMs: Long,
    val levelPercent: Int?,
    /** Android convention: positive = net current entering the battery. Never take abs(). */
    val currentMicroAmps: Long? = null,
    val voltageMilliVolts: Int? = null,
    val temperatureDeciCelsius: Int? = null,
    val chargeCounterMicroAh: Long? = null,
    val powerSource: PowerSource = PowerSource.UNKNOWN,
    val chargeState: ChargeState = ChargeState.UNKNOWN,
    val isScreenOn: Boolean = false,
    val systemRemainingTimeMs: Long? = null,
    val profileId: String? = null,
    /** Full battery capacity estimate, not the remaining charge counter; null if unavailable. */
    val batteryCapacityMicroAh: Long? = null,
)

/** Only complete, observed five-percentage-point intervals are training samples. */
data class ChargeSegment(
    val id: String,
    val sessionId: String,
    val startLevelPercent: Int,
    val endLevelPercent: Int,
    val durationMs: Long,
    val startTimestampEpochMs: Long,
    val endTimestampEpochMs: Long,
    val powerSource: PowerSource,
    val profileId: String?,
    val meanTemperatureDeciCelsius: Double?,
    val screenOnFraction: Double,
    val sampleCount: Int,
    val interpolatedBoundaryCount: Int = 0,
)

enum class EtaStatus {
    ESTIMATING, TARGET_REACHED, SYSTEM_FULL, NOT_PLUGGED,
    PAUSED, LEARNING, DATA_UNAVAILABLE,
}
enum class EtaSource { NONE, LEARNED, SYSTEM, CAPACITY, OBSERVED, MIXED }
enum class PredictionTarget { TARGET_LEVEL, SYSTEM_FULL }
enum class Confidence { NONE, LOW, MEDIUM, HIGH }

data class EtaPrediction(
    val status: EtaStatus,
    val source: EtaSource = EtaSource.NONE,
    val target: PredictionTarget = PredictionTarget.TARGET_LEVEL,
    val targetPercent: Int = 100,
    val remainingTimeMs: Long? = null,
    /** Empirical spread, not a calibrated statistical confidence interval. */
    val lowerBoundMs: Long? = null,
    val upperBoundMs: Long? = null,
    val confidence: Confidence = Confidence.NONE,
    val observedSegmentCount: Int = 0,
    val observedSessionCount: Int = 0,
    /** Coverage of the remaining percentage-point range, from 0.0 to 100.0. */
    val coveredRemainingPercent: Double = 0.0,
)

data class ObservationResult(
    val segmentsAdded: List<ChargeSegment>,
    val prediction: EtaPrediction,
)

data class RecorderConfig(
    val maxSampleGapMs: Long = 120_000L,
    val maxLevelJumpPercent: Int = 3,
    val minSegmentDurationMs: Long = 1_000L,
    val maxSegmentDurationMs: Long = 7_200_000L,
    val maxWallClockDriftMs: Long = 120_000L,
) {
    init {
        require(maxSampleGapMs > 0)
        require(maxLevelJumpPercent in 1..4)
        require(minSegmentDurationMs > 0)
        require(maxSegmentDurationMs >= minSegmentDurationMs)
        require(maxWallClockDriftMs >= 0)
    }
}
