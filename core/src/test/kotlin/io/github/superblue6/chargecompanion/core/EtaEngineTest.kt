package io.github.superblue6.chargecompanion.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EtaEngineTest {
    @Test fun learnedCurveKeepsSlowTailInsteadOfLinearCurrentExtrapolation() {
        val engine = EtaEngine(listOf(segment(85), segment(90), segment(95, 900_000)))
        val result = engine.predict(reading(85))
        assertEquals(EtaSource.LEARNED, result.source)
        assertEquals(PredictionTarget.TARGET_LEVEL, result.target)
        assertEquals(1_500_000L, result.remainingTimeMs)
        assertEquals(Confidence.LOW, result.confidence)
        assertNull(result.lowerBoundMs)
    }

    @Test fun arbitraryTargetUsesOnlyRemainingPartsOfCoveredBins() {
        val engine = EtaEngine(listOf(segment(85, 300_000), segment(90, 600_000)))
        val result = engine.predict(reading(88), targetPercent = 93)
        assertEquals(480_000L, result.remainingTimeMs)
        assertEquals(100.0, result.coveredRemainingPercent, 0.001)
    }

    @Test fun missingTailCannotBeInventedFromEarlyChargingData() {
        val engine = EtaEngine(listOf(segment(85), segment(90)))
        val result = engine.predict(reading(85))
        assertEquals(EtaStatus.LEARNING, result.status)
        assertNull(result.remainingTimeMs)
        assertEquals(66.6667, result.coveredRemainingPercent, 0.001)
    }

    @Test fun systemFallbackIsExplicitlyAFullStatusEstimate() {
        val result = EtaEngine().predict(reading(80, systemEta = 1_200_000))
        assertEquals(EtaStatus.ESTIMATING, result.status)
        assertEquals(EtaSource.SYSTEM, result.source)
        assertEquals(PredictionTarget.SYSTEM_FULL, result.target)
        assertEquals(1_200_000L, result.remainingTimeMs)
    }

    @Test fun systemFullEstimateIsNotScaledForAnEightyOrNinetyPercentTarget() {
        val engine = EtaEngine()
        listOf(80, 90).forEach { target ->
            val result = engine.predict(reading(70, systemEta = 1_200_000), target)
            assertEquals(EtaStatus.LEARNING, result.status)
            assertNull(result.remainingTimeMs)
        }
    }

    @Test fun pausedChargingNeverKeepsCountingDown() {
        val engine = EtaEngine(listOf(segment(95)))
        val result = engine.predict(reading(95, state = ChargeState.NOT_CHARGING, systemEta = 120_000))
        assertEquals(EtaStatus.PAUSED, result.status)
        assertNull(result.remainingTimeMs)
    }

    @Test fun displayHundredAndSystemFullAreDifferentStates() {
        val engine = EtaEngine()
        val displayed = engine.predict(reading(100))
        val full = engine.predict(reading(100, state = ChargeState.FULL))
        assertEquals(EtaStatus.TARGET_REACHED, displayed.status)
        assertEquals(PredictionTarget.TARGET_LEVEL, displayed.target)
        assertEquals(EtaStatus.SYSTEM_FULL, full.status)
        assertEquals(PredictionTarget.SYSTEM_FULL, full.target)
    }

    @Test fun reachedCustomTargetWinsOverAChargingPause() {
        val result = EtaEngine().predict(reading(80, state = ChargeState.NOT_CHARGING), 80)
        assertEquals(EtaStatus.TARGET_REACHED, result.status)
        assertEquals(0L, result.remainingTimeMs)
    }

    @Test fun unpluggedAndMissingSocDoNotFabricateAnEstimate() {
        val engine = EtaEngine()
        assertEquals(EtaStatus.NOT_PLUGGED, engine.predict(reading(70, source = PowerSource.NONE)).status)
        assertEquals(EtaStatus.DATA_UNAVAILABLE, engine.predict(reading(null, systemEta = 120_000)).status)
        assertEquals(EtaStatus.DATA_UNAVAILABLE, engine.predict(reading(70, source = PowerSource.UNKNOWN)).status)
    }

    @Test fun invalidSystemEstimatesAreRejected() {
        val engine = EtaEngine()
        listOf(-1L, 0L, Long.MAX_VALUE).forEach { eta ->
            assertEquals(EtaStatus.LEARNING, engine.predict(reading(70, systemEta = eta)).status)
        }
    }

    @Test fun replayCannotSeeSegmentsThatEndInTheFuture() {
        val engine = EtaEngine(listOf(segment(95, endEpochMs = TEST_EPOCH_MS + 1)))
        assertEquals(EtaStatus.LEARNING, engine.predict(reading(95)).status)
        assertEquals(EtaSource.LEARNED, engine.predict(reading(95, seconds = 1)).source)
    }

    @Test fun persistedDuplicatesAndMalformedRowsDoNotIncreaseEvidence() {
        val valid = segment(95)
        val engine = EtaEngine(listOf(
            valid, valid,
            valid.copy(id = "negative-duration", durationMs = -1),
            valid.copy(id = "bad-screen", screenOnFraction = Double.NaN),
            valid.copy(id = "bad-range", endLevelPercent = 99),
        ))
        assertEquals(1, engine.snapshotSegments().size)
        assertEquals(1, engine.predict(reading(95)).observedSegmentCount)
    }

    @Test fun wiredHistoryIsNotSubstitutedForWirelessCharging() {
        val result = EtaEngine(listOf(segment(95))).predict(reading(95, source = PowerSource.WIRELESS))
        assertEquals(EtaStatus.LEARNING, result.status)
    }

    @Test fun currentSignAndMissingCurrentAreNotInventedOrUsedForLinearEta() {
        val engine = EtaEngine(listOf(segment(95)))
        val negative = reading(95).copy(currentMicroAmps = -2_000_000)
        val missing = reading(95).copy(currentMicroAmps = null)
        assertEquals(-2_000_000L, negative.currentMicroAmps)
        assertEquals(300_000L, engine.predict(negative).remainingTimeMs)
        assertEquals(300_000L, engine.predict(missing).remainingTimeMs)
    }

    @Test fun empiricalSpreadUsesWholeSessionPathsInsteadOfAddingBinQuantiles() {
        val history = listOf(
            segment(90, 200_000, "a"), segment(95, 800_000, "a"),
            segment(90, 800_000, "b"), segment(95, 200_000, "b"),
            segment(90, 500_000, "c"), segment(95, 500_000, "c"),
        )
        val result = EtaEngine(history).predict(reading(90))
        assertEquals(1_000_000L, result.remainingTimeMs)
        assertEquals(900_000L, result.lowerBoundMs)
        assertEquals(1_100_000L, result.upperBoundMs)
        assertEquals(Confidence.MEDIUM, result.confidence)
    }

    @Test fun manyHistoricalSessionsDoNotGiveHighConfidenceForUnseenHeatOrProfile() {
        val history = (1..8).map { segment(95, session = "session-$it", profile = "desk") }
        val engine = EtaEngine(history)
        assertEquals(Confidence.HIGH, engine.predict(reading(95, profile = "desk")).confidence)
        assertEquals(Confidence.LOW, engine.predict(reading(95, profile = "desk").copy(temperatureDeciCelsius = 420)).confidence)
        assertEquals(Confidence.LOW, engine.predict(reading(95, profile = "travel")).confidence)
    }

    @Test fun currentSessionSlowdownCorrectsNearFutureAndPauseResetsIt() {
        val engine = EtaEngine(listOf(
            segment(80, 50_000), segment(85, 50_000),
            segment(90, 50_000), segment(95, 100_000),
        ))
        val readings = listOf(
            reading(79, 0), reading(80, 10), reading(81, 30), reading(82, 50),
            reading(83, 70), reading(84, 90), reading(85, 110),
        )
        val observations = readings.map { engine.record(it) }
        val slowed = observations.last().prediction.remainingTimeMs!!
        assertEquals(1, observations.sumOf { it.segmentsAdded.size })
        assertTrue(slowed > 200_000L)
        assertTrue(slowed < 400_000L)
        engine.record(reading(85, 120, state = ChargeState.NOT_CHARGING))
        assertEquals(200_000L, engine.record(reading(85, 130)).prediction.remainingTimeMs)
    }

    @Test fun chronologicalReplayIsDeterministicAndHistoryCanBeRestored() {
        val initial = listOf(segment(95))
        val stream = (89..100).map { reading(it, (it - 89) * 10L) }
        val first = EtaEngine(initial)
        val second = EtaEngine(initial)
        assertEquals(stream.map { first.record(it) }, stream.map { second.record(it) })
        first.record(reading(100, 190, source = PowerSource.NONE))
        val restored = EtaEngine(first.snapshotSegments())
        assertEquals(first.predict(reading(95, 200)), restored.predict(reading(95, 200)))
        assertFalse(restored.snapshotSegments().isEmpty())
        restored.clearHistory()
        assertTrue(restored.snapshotSegments().isEmpty())
    }
}
