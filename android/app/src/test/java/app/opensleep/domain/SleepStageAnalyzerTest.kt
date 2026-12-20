package app.opensleep.domain

import app.opensleep.data.local.SleepStage
import app.opensleep.data.local.SleepStageType
import app.opensleep.domain.sleep.HypnogramEngine
import app.opensleep.domain.sonar.LowLevelActivityAggregator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

class SleepStageAnalyzerTest {

    private class Movement(val fromMin: Double, val toMin: Double, val everySec: Double, val burstSec: Double, val strength: Double)

    private fun isMoving(movements: List<Movement>, tSec: Double): Double {
        val tMin = tSec / 60.0
        var strength = 0.0
        for (m in movements) {
            if (tMin >= m.fromMin && tMin < m.toMin && (tSec - m.fromMin * 60.0) % m.everySec < m.burstSec) {
                strength = maxOf(strength, m.strength)
            }
        }
        return strength
    }

    private fun feedAccelerometer(
        analyzer: SleepStageAnalyzer,
        fromMin: Int,
        toMin: Int,
        movements: List<Movement>,
        rnd: Random,
        noise: Double = 0.004
    ) {
        val stepMs = 200L
        var t = START + fromMin * 60_000L
        val end = START + toMin * 60_000L
        while (t < end) {
            val strength = isMoving(movements, (t - START) / 1000.0)
            val z = 9.81 + noise * rnd.nextGaussian() + strength * rnd.nextGaussian()
            analyzer.addSample(t, 0f, 0f, z.toFloat())
            t += stepMs
        }
    }

    private fun accelerometerNight(minutes: Int, movements: List<Movement>, seed: Long = 7L): List<SleepStage> {
        val analyzer = SleepStageAnalyzer()
        analyzer.sensorMode = TrackingSensorMode.ACCELEROMETER
        analyzer.start(START)
        feedAccelerometer(analyzer, 0, minutes, movements, Random(seed))
        return analyzer.computeStages(START, START + minutes * 60_000L)
    }

    private fun sonarNight(
        minutes: Int,
        movements: List<Movement>,
        seed: Long = 7L,
        analyzer: SleepStageAnalyzer = SleepStageAnalyzer(),
        onEpoch: (Int) -> Unit = {}
    ): List<SleepStage> {
        val rnd = Random(seed)
        val aggregator = LowLevelActivityAggregator(SAMPLE_RATE)
        analyzer.sensorMode = TrackingSensorMode.SONAR
        analyzer.start(START)
        val framesPerSec = SAMPLE_RATE / 8192.0
        val totalFrames = (minutes * 60 * framesPerSec).toInt()
        var nextEpochSec = 10.0
        var epochs = 0
        for (frame in 0 until totalFrames) {
            val tSec = frame / framesPerSec
            var level = 100.0 * (1.0 + 0.04 * rnd.nextGaussian())
            val strength = isMoving(movements, tSec)
            if (strength > 0.0) {
                level += 100.0 * strength * (0.5 + rnd.nextDouble())
            }
            aggregator.update(level.toFloat())
            if (tSec >= nextEpochSec) {
                nextEpochSec += 10.0
                epochs++
                onEpoch(epochs)
                analyzer.addSonarSample(START + epochs * EPOCH_MS, aggregator.getAggregatedActivity())
            }
        }
        return analyzer.computeStages(START, START + minutes * 60_000L)
    }

    private fun minutesOf(stages: List<SleepStage>, type: SleepStageType, fromMin: Int = 0, toMin: Int = Int.MAX_VALUE): Double {
        val from = START + fromMin * 60_000L
        val to = if (toMin == Int.MAX_VALUE) Long.MAX_VALUE else START + toMin * 60_000L
        return stages.filter { it.type == type }.sumOf {
            (minOf(it.endMs, to) - maxOf(it.startMs, from)).coerceAtLeast(0L)
        } / 60_000.0
    }

    private fun describe(stages: List<SleepStage>): String =
        SleepStageType.entries.joinToString { "$it=${minutesOf(stages, it).toInt()}m" } + " segments=${stages.size} " +
            stages.joinToString(" ") { "${it.type.name.first()}${(it.startMs - START) / 60_000}-${(it.endMs - START) / 60_000}" }

    private fun typicalNight(): List<Movement> {
        val movements = ArrayList<Movement>()
        movements.add(Movement(0.0, 12.0, 20.0, 6.0, 1.0))
        var cycle = 12.0
        while (cycle < 440.0) {
            movements.add(Movement(cycle, cycle + 15.0, 150.0, 5.0, 0.8))
            movements.add(Movement(cycle + 50.0, cycle + 90.0, 170.0, 5.0, 0.8))
            cycle += 90.0
        }
        movements.add(Movement(200.0, 208.0, 15.0, 8.0, 1.2))
        movements.add(Movement(450.0, 460.0, 15.0, 8.0, 1.2))
        return movements
    }

    @Test
    fun accelerometerNightHasAllSleepStagesAndIsMostlyAsleep() {
        val stages = accelerometerNight(460, typicalNight())
        println("accelerometer typical: " + describe(stages))
        assertTrue(describe(stages), minutesOf(stages, SleepStageType.DEEP) >= 60.0)
        assertTrue(describe(stages), minutesOf(stages, SleepStageType.LIGHT) >= 30.0)
        assertTrue(describe(stages), minutesOf(stages, SleepStageType.REM) >= 5.0)
        assertTrue(describe(stages), minutesOf(stages, SleepStageType.AWAKE) <= 460 * 0.25)
    }

    @Test
    fun sonarNightHasAllSleepStagesAndIsMostlyAsleep() {
        val stages = sonarNight(460, typicalNight())
        println("sonar typical: " + describe(stages))
        assertTrue(describe(stages), minutesOf(stages, SleepStageType.DEEP) >= 60.0)
        assertTrue(describe(stages), minutesOf(stages, SleepStageType.LIGHT) >= 30.0)
        assertTrue(describe(stages), minutesOf(stages, SleepStageType.REM) >= 5.0)
        assertTrue(describe(stages), minutesOf(stages, SleepStageType.AWAKE) <= 460 * 0.25)
    }

    @Test
    fun sustainedMovementIsAwakeInBothModes() {
        val movements = listOf(
            Movement(0.0, 180.0, 900.0, 4.0, 0.6),
            Movement(180.0, 200.0, 12.0, 8.0, 1.2),
            Movement(200.0, 360.0, 900.0, 4.0, 0.6)
        )
        val accelerometer = accelerometerNight(360, movements)
        val sonar = sonarNight(360, movements)
        println("accelerometer restless: " + describe(accelerometer))
        println("sonar restless: " + describe(sonar))
        assertTrue(describe(accelerometer), minutesOf(accelerometer, SleepStageType.AWAKE, 180, 205) >= 10.0)
        assertTrue(describe(accelerometer), minutesOf(accelerometer, SleepStageType.AWAKE, 30, 170) <= 10.0)
        assertTrue(describe(sonar), minutesOf(sonar, SleepStageType.AWAKE, 30, 170) <= 10.0)
    }

    @Test
    fun stillRecordingIsNotAwake() {
        val accelerometer = accelerometerNight(360, emptyList())
        val sonar = sonarNight(360, emptyList())
        println("accelerometer still: " + describe(accelerometer))
        println("sonar still: " + describe(sonar))
        assertTrue(describe(accelerometer), minutesOf(accelerometer, SleepStageType.AWAKE) <= 360 * 0.1)
        assertTrue(describe(sonar), minutesOf(sonar, SleepStageType.AWAKE) <= 360 * 0.1)
    }

    @Test
    fun recordingOfTwentyMinutesOrLessHasNoHypnogram() {
        val stages = accelerometerNight(20, listOf(Movement(0.0, 20.0, 300.0, 4.0, 0.6)))
        assertTrue(describe(stages), stages.none { it.type != SleepStageType.AWAKE })
    }

    @Test
    fun remNeverStartsInTheFirstFiftyMinutes() {
        for (seed in 1L..5L) {
            val stages = accelerometerNight(460, typicalNight(), seed)
            val firstRem = stages.firstOrNull { it.type == SleepStageType.REM } ?: continue
            assertTrue(describe(stages), firstRem.startMs >= START + 50 * 60_000L)
        }
    }

    @Test
    fun accelerometerDoesNotAddEpochsInSonarMode() {
        val analyzer = SleepStageAnalyzer()
        val rnd = Random(3L)
        val stages = sonarNight(120, listOf(Movement(0.0, 120.0, 600.0, 4.0, 0.6)), analyzer = analyzer) { epoch ->
            var t = START + (epoch - 1) * EPOCH_MS
            while (t < START + epoch * EPOCH_MS) {
                analyzer.addSample(t, 0f, 0f, (9.81 + 0.004 * rnd.nextGaussian()).toFloat())
                t += 200L
            }
        }
        assertEquals(describe(stages), START + 120 * 60_000L, stages.last().endMs)
        assertTrue(describe(stages), minutesOf(stages, SleepStageType.AWAKE) <= 10.0)
    }

    @Test
    fun handlingThePhoneInSonarModeIsAwake() {
        val analyzer = SleepStageAnalyzer()
        val rnd = Random(3L)
        val stages = sonarNight(180, listOf(Movement(0.0, 180.0, 900.0, 4.0, 0.6)), analyzer = analyzer) { epoch ->
            val minute = epoch / 6.0
            val shake = if (minute >= 90.0 && minute < 100.0) 6.0 * rnd.nextDouble() else 0.0
            var t = START + (epoch - 1) * EPOCH_MS
            while (t < START + epoch * EPOCH_MS) {
                analyzer.addSample(t, 0f, 0f, (9.81 + 0.004 * rnd.nextGaussian() + shake * rnd.nextGaussian()).toFloat())
                t += 200L
            }
        }
        println("sonar phone handled: " + describe(stages))
        assertTrue(describe(stages), minutesOf(stages, SleepStageType.AWAKE, 90, 105) >= 5.0)
        assertTrue(describe(stages), minutesOf(stages, SleepStageType.AWAKE, 10, 85) <= 5.0)
    }

    @Test
    fun restartKeepsTheNightAndLeavesTheOutageEmpty() {
        val rnd = Random(11L)
        val first = SleepStageAnalyzer()
        first.sensorMode = TrackingSensorMode.ACCELEROMETER
        first.start(START)
        feedAccelerometer(first, 0, 240, typicalNight(), rnd)
        val before = first.computeStages(START)
        val saved = first.saveState()

        val second = SleepStageAnalyzer()
        second.sensorMode = TrackingSensorMode.ACCELEROMETER
        second.start(START)
        assertTrue(second.restoreState(saved))
        feedAccelerometer(second, 270, 460, typicalNight(), rnd)
        val after = second.computeStages(START, START + 460 * 60_000L)
        println("restart before: " + describe(before))
        println("restart after: " + describe(after))

        assertTrue(describe(after), after.size > 3)
        assertTrue(describe(after), after.first().startMs <= START + 5 * 60_000L)
        assertTrue(describe(after), minutesOf(after, SleepStageType.DEEP, 0, 240) >= 30.0)
        val covered = SleepStageType.entries.sumOf { minutesOf(after, it, 245, 265) }
        assertEquals(describe(after), 0.0, covered, 0.01)
        assertTrue(describe(after), SleepStageType.entries.sumOf { minutesOf(after, it, 300, 460) } >= 150.0)
    }

    @Test
    fun restoreRejectsStateFromAnotherSessionOrMode() {
        val first = SleepStageAnalyzer()
        first.start(START)
        feedAccelerometer(first, 0, 10, emptyList(), Random(1L))
        val saved = first.saveState()

        val otherSession = SleepStageAnalyzer()
        otherSession.start(START + 1)
        assertFalse(otherSession.restoreState(saved))

        val otherMode = SleepStageAnalyzer()
        otherMode.sensorMode = TrackingSensorMode.SONAR
        otherMode.start(START)
        assertFalse(otherMode.restoreState(saved))
    }

    @Test
    fun awakeEventsKeepTheReferenceOrderAndPairing() {
        val events = HypnogramEngine.AwakeEvents()
        events.add(1000L, true)
        events.add(2000L, false)
        events.add(2000L, true)
        events.add(3000L, false)
        assertEquals(
            listOf(HypnogramEngine.Interval(1000L, 2000L), HypnogramEngine.Interval(2000L, 3000L)),
            events.intervals()
        )

        val nested = HypnogramEngine.AwakeEvents()
        nested.add(1000L, true)
        nested.add(4000L, false)
        nested.add(2000L, true)
        nested.add(3000L, false)
        assertEquals(
            listOf(HypnogramEngine.Interval(2000L, 3000L), HypnogramEngine.Interval(1000L, 4000L)),
            nested.intervals()
        )

        val duplicate = HypnogramEngine.AwakeEvents()
        duplicate.add(1000L, true)
        duplicate.add(1000L, true)
        assertEquals(listOf(1000L, 1001L), duplicate.toList().map { it.timestamp })
    }

    private companion object {
        private const val START = 1_700_000_000_000L
        private const val EPOCH_MS = 10_000L
        private const val SAMPLE_RATE = 44100
    }
}
