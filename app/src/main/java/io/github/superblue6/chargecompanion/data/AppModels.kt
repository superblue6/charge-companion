package io.github.superblue6.chargecompanion.data

import io.github.superblue6.chargecompanion.core.BatteryReading
import io.github.superblue6.chargecompanion.core.EtaPrediction

data class RawBatteryReading(val reading: BatteryReading, val rawCurrentMicroAmps: Long?)

data class LiveSnapshot(
    val reading: BatteryReading,
    val rawCurrentMicroAmps: Long?,
    val prediction: EtaPrediction? = null,
    val sessionId: Long? = null,
    val statusText: String,
    val notificationMode: String = "普通通知",
    val samplingGapMs: Long? = null,
    val errorMessage: String? = null
)

object AppRuntime {
    @Volatile var latest: LiveSnapshot? = null
}

data class SessionSummary(
    val id: Long,
    val startedAtMs: Long,
    val endedAtMs: Long?,
    val startPercent: Int?,
    val endPercent: Int?,
    val source: String,
    val profileId: String,
    val sampleCount: Int,
    val completed: Boolean,
    val endReason: String?
)

data class HistorySummary(val sessionCount: Int, val sampleCount: Int, val segmentCount: Int)

data class StoredSample(
    val id: Long,
    val sessionId: Long,
    val reading: BatteryReading,
    val rawCurrentMicroAmps: Long?,
    val etaMs: Long?,
    val etaLowMs: Long?,
    val etaHighMs: Long?,
    val estimateSource: String,
    val gapMs: Long?
)
