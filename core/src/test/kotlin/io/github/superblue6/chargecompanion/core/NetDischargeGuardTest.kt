package io.github.superblue6.chargecompanion.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NetDischargeGuardTest {
    private fun engine() = EtaEngine(listOf(segment(90), segment(95)))

    private fun negative(
        seconds: Long,
        level: Int = 95,
        counter: Long? = null,
    ) = reading(level, seconds).copy(
        currentMicroAmps = -350_000,
        chargeCounterMicroAh = counter,
    )

    @Test fun oneNegativeReadingDoesNotSuppressAnEstimate() {
        val engine = engine()
        engine.record(reading(95, 0))
        assertEquals(EtaStatus.ESTIMATING, engine.record(negative(30)).prediction.status)
        assertEquals(EtaStatus.ESTIMATING, engine.record(reading(95, 60)).prediction.status)
    }

    @Test fun sustainedNegativeCurrentWithNoProgressSuppressesEtaAfterNinetySeconds() {
        val engine = engine()
        listOf(0L, 30L, 60L).forEach {
            assertEquals(EtaStatus.ESTIMATING, engine.record(negative(it)).prediction.status)
        }
        val result = engine.record(negative(90))
        assertEquals(EtaStatus.PAUSED, result.prediction.status)
        assertNull(result.prediction.remainingTimeMs)
        assertTrue(result.segmentsAdded.isEmpty())
        assertEquals(-350_000L, negative(90).currentMicroAmps)
        assertEquals(ChargeState.CHARGING, negative(90).chargeState)
    }

    @Test fun twoDistantNegativeSnapshotsAreNotEnoughEvidence() {
        val engine = engine()
        engine.record(negative(0))
        assertEquals(EtaStatus.ESTIMATING, engine.record(negative(90)).prediction.status)
    }

    @Test fun chargeCounterGrowthPreventsInferenceDespiteNegativeCurrentSign() {
        val engine = engine()
        listOf(0L, 30L, 60L, 90L, 120L).forEachIndexed { index, seconds ->
            val result = engine.record(negative(seconds, counter = 4_000_000L + index * 100))
            assertEquals(EtaStatus.ESTIMATING, result.prediction.status)
        }
    }

    @Test fun socGrowthPreventsInferenceDespiteNegativeInstantaneousCurrent() {
        val engine = engine()
        val stream = listOf(
            negative(0, 94), negative(30, 95), negative(60, 95),
            negative(90, 96), negative(120, 96),
        )
        stream.forEach { assertEquals(EtaStatus.ESTIMATING, engine.record(it).prediction.status) }
    }

    @Test fun positiveCurrentImmediatelyPermitsNormalPredictionAgain() {
        val engine = engine()
        listOf(0L, 30L, 60L, 90L).forEach { engine.record(negative(it)) }
        assertEquals(EtaStatus.ESTIMATING, engine.record(reading(95, 120)).prediction.status)
        assertEquals(EtaStatus.ESTIMATING, engine.record(negative(150)).prediction.status)
    }

    @Test fun observedCounterProgressClearsAnExistingInference() {
        val engine = engine()
        listOf(0L, 30L, 60L, 90L).forEach { engine.record(negative(it, counter = 4_000_000)) }
        assertEquals(EtaStatus.ESTIMATING, engine.record(negative(120, counter = 4_000_100)).prediction.status)
    }

    @Test fun longSamplingGapResetsTheEvidenceWindow() {
        val engine = engine()
        listOf(0L, 30L, 60L).forEach { engine.record(negative(it)) }
        listOf(300L, 330L, 360L).forEach {
            assertEquals(EtaStatus.ESTIMATING, engine.record(negative(it)).prediction.status)
        }
        assertEquals(EtaStatus.PAUSED, engine.record(negative(390)).prediction.status)
    }

    @Test fun zeroAndMissingCurrentAreNotEvidenceAndDoNotBlockNormalPrediction() {
        listOf<Long?>(0L, null).forEach { unavailable ->
            val engine = engine()
            listOf(0L, 30L, 60L, 90L, 120L).forEach { seconds ->
                assertEquals(
                    EtaStatus.ESTIMATING,
                    engine.record(reading(95, seconds).copy(currentMicroAmps = unavailable)).prediction.status,
                )
            }
            engine.record(negative(150))
            engine.record(negative(180))
            engine.record(reading(95, 210).copy(currentMicroAmps = unavailable))
            assertEquals(EtaStatus.ESTIMATING, engine.record(negative(240)).prediction.status)
        }
    }

    @Test fun losingCurrentEvidenceWithdrawsTheInferenceWithoutClaimingRecovery() {
        val engine = engine()
        listOf(0L, 30L, 60L, 90L).forEach { engine.record(negative(it)) }
        assertEquals(
            EtaStatus.ESTIMATING,
            engine.record(reading(95, 120).copy(currentMicroAmps = null)).prediction.status,
        )
    }

    @Test fun laterPauseEvidenceCannotLeakIntoAnEarlierPredictCall() {
        val engine = engine()
        val old = negative(30)
        listOf(negative(0), old, negative(60), negative(90)).forEach { engine.record(it) }
        assertEquals(EtaStatus.PAUSED, engine.predict(negative(90)).status)
        assertEquals(EtaStatus.ESTIMATING, engine.predict(old).status)
        assertEquals(EtaStatus.ESTIMATING, engine.predict(negative(90).copy(currentMicroAmps = 1_000_000)).status)
    }

    @Test fun inferredPauseDiscardsTheUnfinishedTrainingIntervalWithoutChangingReadings() {
        val engine = engine()
        val stream = listOf(reading(89, 0), reading(90, 10)) +
            listOf(30L, 60L, 90L, 120L).map { negative(it, level = 90) } +
            (91..100).map { reading(it, 150L + (it - 91) * 10) }
        val completed = stream.flatMap { engine.record(it).segmentsAdded }
        assertEquals(listOf(95), completed.map { it.startLevelPercent })
        assertEquals(50_000L, completed.single().durationMs)
    }

    @Test fun powerSourceAndProfileChangesResetTheInferenceWindow() {
        val engine = engine()
        engine.record(negative(0))
        engine.record(negative(30))
        engine.record(negative(60))
        val changed = negative(90).copy(profileId = "another-charger")
        assertEquals(EtaStatus.ESTIMATING, engine.record(changed).prediction.status)
        assertEquals(EtaStatus.ESTIMATING, engine.record(negative(120).copy(powerSource = PowerSource.USB)).prediction.status)
    }
}
