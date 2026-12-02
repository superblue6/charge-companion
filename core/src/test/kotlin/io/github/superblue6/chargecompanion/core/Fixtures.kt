package io.github.superblue6.chargecompanion.core

internal const val TEST_EPOCH_MS = 1_700_000_000_000L

internal fun reading(
    level: Int?,
    seconds: Long = 0,
    source: PowerSource = PowerSource.AC,
    state: ChargeState = ChargeState.CHARGING,
    profile: String? = null,
    systemEta: Long? = null,
) = BatteryReading(
    elapsedRealtimeMs = seconds * 1_000,
    timestampEpochMs = TEST_EPOCH_MS + seconds * 1_000,
    levelPercent = level,
    currentMicroAmps = 1_500_000,
    voltageMilliVolts = 4_000,
    temperatureDeciCelsius = 300,
    powerSource = source,
    chargeState = state,
    profileId = profile,
    systemRemainingTimeMs = systemEta,
)

internal fun segment(
    start: Int,
    duration: Long = 300_000,
    session: String = "history-a",
    source: PowerSource = PowerSource.AC,
    profile: String? = null,
    endEpochMs: Long = TEST_EPOCH_MS - 60_000,
) = ChargeSegment(
    id = "$session-$start-$endEpochMs",
    sessionId = session,
    startLevelPercent = start,
    endLevelPercent = start + 5,
    durationMs = duration,
    startTimestampEpochMs = endEpochMs - duration,
    endTimestampEpochMs = endEpochMs,
    powerSource = source,
    profileId = profile,
    meanTemperatureDeciCelsius = 300.0,
    screenOnFraction = 0.0,
    sampleCount = 12,
)
