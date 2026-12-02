package io.github.superblue6.chargecompanion.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SegmentRecorderTest {
    @Test fun partialChargeContributesOnlyObservedCompleteIntervals() {
        val recorder = SegmentRecorder()
        val completed = (37..47).flatMap {
            recorder.onReading(reading(it, (it - 37) * 10L))
        }
        assertEquals(listOf(40), completed.map { it.startLevelPercent })
        assertEquals(45, completed.single().endLevelPercent)
        assertEquals(50_000L, completed.single().durationMs)
        assertTrue(recorder.onReading(reading(47, 110, PowerSource.NONE)).isEmpty())
    }

    @Test fun firstReadingOnBoundaryStillDiscardsUnobservedStart() {
        val recorder = SegmentRecorder()
        val completed = (40..50).flatMap {
            recorder.onReading(reading(it, (it - 40) * 10L))
        }
        assertEquals(listOf(45), completed.map { it.startLevelPercent })
    }

    @Test fun smallSkippedBoundaryIsInterpolatedAndMarked() {
        val recorder = SegmentRecorder()
        val levels = listOf(37, 39, 41, 43, 45)
        val completed = levels.flatMapIndexed { index, level ->
            recorder.onReading(reading(level, index * 10L))
        }
        val result = completed.single()
        assertEquals(40, result.startLevelPercent)
        assertEquals(25_000L, result.durationMs)
        assertEquals(1, result.interpolatedBoundaryCount)
    }

    @Test fun pauseDoesNotContaminateNextInterval() {
        val recorder = SegmentRecorder()
        val readings = listOf(
            reading(39, 0), reading(40, 10), reading(42, 20),
            reading(42, 30, state = ChargeState.NOT_CHARGING),
            reading(43, 40), reading(45, 50), reading(47, 60), reading(50, 70),
        )
        val result = readings.flatMap(recorder::onReading)
        assertEquals(listOf(45), result.map { it.startLevelPercent })
        assertEquals(20_000L, result.single().durationMs)
    }

    @Test fun longMissingDataDoesNotCountAsObservedCharging() {
        val recorder = SegmentRecorder()
        val result = listOf(
            reading(39, 0), reading(40, 10), reading(42, 20),
            reading(44, 300), reading(45, 310), reading(47, 320), reading(50, 330),
        ).flatMap(recorder::onReading)
        assertEquals(listOf(45), result.map { it.startLevelPercent })
        assertEquals(20_000L, result.single().durationMs)
    }

    @Test fun fallingSocDiscardsIncompleteInterval() {
        val recorder = SegmentRecorder()
        val result = listOf(39, 40, 43, 42, 45, 47, 50).flatMapIndexed { index, level ->
            recorder.onReading(reading(level, index * 10L))
        }
        assertEquals(listOf(45), result.map { it.startLevelPercent })
    }

    @Test fun sourceChangeStartsANewLearningRun() {
        val recorder = SegmentRecorder()
        val result = listOf(
            reading(39, 0), reading(40, 10), reading(42, 20),
            reading(43, 30, PowerSource.USB), reading(45, 40, PowerSource.USB),
            reading(47, 50, PowerSource.USB), reading(50, 60, PowerSource.USB),
        ).flatMap(recorder::onReading)
        assertEquals(listOf(45), result.map { it.startLevelPercent })
        assertEquals(PowerSource.USB, result.single().powerSource)
    }

    @Test fun profileChangeDoesNotMixTwoChargersInOneSample() {
        val recorder = SegmentRecorder()
        val result = listOf(
            reading(39, 0, profile = "desk"), reading(40, 10, profile = "desk"),
            reading(42, 20, profile = "bed"), reading(45, 30, profile = "bed"),
            reading(47, 40, profile = "bed"), reading(50, 50, profile = "bed"),
        ).flatMap(recorder::onReading)
        assertEquals(listOf(45), result.map { it.startLevelPercent })
        assertEquals("bed", result.single().profileId)
    }

    @Test fun fullStatusCanCloseTheLastObservedInterval() {
        val recorder = SegmentRecorder()
        val result = listOf(
            reading(94, 0), reading(95, 10), reading(97, 20), reading(99, 30),
            reading(100, 40, state = ChargeState.FULL),
            reading(100, 50, state = ChargeState.FULL),
        ).flatMap(recorder::onReading)
        assertEquals(listOf(95), result.map { it.startLevelPercent })
        assertEquals(30_000L, result.single().durationMs)
    }

    @Test fun repeatedSnapshotIsIdempotent() {
        val recorder = SegmentRecorder()
        val boundary = reading(40, 10)
        val result = listOf(reading(39, 0), boundary, boundary, reading(42, 20), reading(45, 30))
            .flatMap(recorder::onReading)
        assertEquals(1, result.size)
        assertEquals(20_000L, result.single().durationMs)
    }

    @Test fun invalidLevelAndLargeSocJumpCannotGenerateACompleteSample() {
        val recorder = SegmentRecorder()
        val result = listOf(
            reading(39, 0), reading(40, 10), reading(null, 20), reading(45, 30),
            reading(50, 40), reading(55, 50),
        ).flatMap(recorder::onReading)
        assertTrue(result.isEmpty())
    }

    @Test fun wallClockAdjustmentCannotCreateAnInvalidTrainingLabel() {
        val recorder = SegmentRecorder()
        val result = listOf(
            reading(39, 0), reading(40, 10),
            reading(42, 20).copy(timestampEpochMs = TEST_EPOCH_MS - 600_000),
            reading(45, 30),
        ).flatMap(recorder::onReading)
        assertTrue(result.isEmpty())
    }
}
