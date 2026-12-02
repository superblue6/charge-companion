package io.github.superblue6.chargecompanion.data

import io.github.superblue6.chargecompanion.core.BatteryReading
import io.github.superblue6.chargecompanion.core.EtaPrediction
import io.github.superblue6.chargecompanion.core.ChargeRate

data class RawBatteryReading(val reading: BatteryReading, val rawCurrentMicroAmps: Long?)

data class LiveSnapshot(
    val reading: BatteryReading,
    val rawCurrentMicroAmps: Long?,
    val prediction: EtaPrediction? = null,
    val sessionId: Long? = null,
    val statusText: String,
    val notificationMode: String = "普通通知",
    val samplingGapMs: Long? = null,
    val errorMessage: String? = null,
    val chargeRate: ChargeRate? = null
)

object AppRuntime {
    @Volatile var latest: LiveSnapshot? = null
        set(value) { field = value; islandPresentationChanged?.invoke() }
    // UI-only debug fixtures never enter latest, the estimator, or the history database.
    @Volatile var islandPreviewSnapshot: LiveSnapshot? = null
        set(value) { field = value; islandPresentationChanged?.invoke() }
    @Volatile var islandPreviewActive: Boolean = false
        set(value) { field = value; islandPresentationChanged?.invoke() }
    @Volatile var islandPresentationChanged: (() -> Unit)? = null
    @Volatile var customIslandVisible: Boolean = false
    @Volatile var xiaomiFocusPermission: Boolean? = null
    @Volatile var xiaomiFocusProtocol: Int = 0
    @Volatile var preferNativeIslandPreview: Boolean = false
    @Volatile var animateIslandPreview: Boolean = false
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
