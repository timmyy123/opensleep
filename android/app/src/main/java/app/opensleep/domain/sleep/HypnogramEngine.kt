package app.opensleep.domain.sleep

import app.opensleep.data.local.SleepStage
import app.opensleep.data.local.SleepStageType
import java.util.BitSet
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

object HypnogramEngine {

    const val FRAMERATE_MS = 10_000L
    const val WATCHER_RATE_MS = 30_000L
    const val MISSING_VALUE = -0.001f

    private const val DEEP_SLEEP_THRESHOLD = 3.1f
    private const val MIN_DEEP_SLEEP_MS = 900_000L
    private const val MIN_HYPNOGRAM_MS = 1_200_000L
    private const val AWAKE_MERGE_GAP_MS = 300_000L
    private const val AWAKE_EXCLUSION_MARGIN_MS = 60_000L
    private const val LONG_AWAKE_MS = 360_000L
    private const val MINUTE_MS = 60_000L

    enum class RawPhase { DEEP, LIGHT, BROKEN }

    data class Interval(val from: Long, val to: Long) {
        val length: Long get() = to - from

        fun intersection(other: Interval): Interval? {
            if (from >= other.from && to <= other.to) return this
            if (other.from >= from && other.to <= to) return other
            if (from >= other.from && from <= other.to) return Interval(from, other.to)
            if (other.from < from) return null
            if (other.from <= to) return Interval(other.from, to)
            return null
        }
    }

    data class PhaseInterval(val from: Long, val to: Long, val phase: RawPhase) {
        val length: Long get() = to - from
    }

    class AwakeEvents {
        data class Event(val timestamp: Long, val isStart: Boolean)

        private val events = ArrayList<Event>()

        fun copy(): AwakeEvents {
            val other = AwakeEvents()
            other.events.addAll(events)
            return other
        }

        fun clear() = events.clear()

        fun toList(): List<Event> = ArrayList(events)

        fun restore(list: List<Event>) {
            events.clear()
            events.addAll(list)
        }

        fun add(timestamp: Long, isStart: Boolean) = add(timestamp, isStart, 0)

        private fun add(timestamp: Long, isStart: Boolean, retry: Int) {
            val ordinal = if (isStart) 0 else 1
            var i = events.size
            while (i > 0) {
                val previous = events[i - 1]
                if (previous.isStart == isStart && previous.timestamp == timestamp) {
                    if (retry < 30) {
                        add(timestamp + 1, isStart, retry + 1)
                    } else {
                        events.add(i, Event(timestamp, isStart))
                    }
                    return
                }
                val previousOrdinal = if (previous.isStart) 0 else 1
                if (previous.timestamp >= timestamp && (previous.timestamp != timestamp || previousOrdinal <= ordinal)) {
                    i--
                    continue
                }
                events.add(i, Event(timestamp, isStart))
                return
            }
            events.add(0, Event(timestamp, isStart))
        }

        fun intervals(): List<Interval> {
            val result = ArrayList<Interval>()
            val starts = ArrayList<Long>()
            for (event in events) {
                if (event.isStart) {
                    starts.add(event.timestamp)
                } else if (starts.isNotEmpty()) {
                    result.add(Interval(starts.removeAt(starts.size - 1), event.timestamp))
                }
            }
            return result
        }
    }

    class ActivityResult(
        val rawActivity: Float,
        val actigraph: Float,
        val isSomeActivity: Boolean,
        val isHighActivity: Boolean
    )

    class HighActivityDetector {
        class Result(val isSomeActivity: Boolean, val isHighActivity: Boolean)

        private var callCount = 0
        private val median = Moving.quantileScalable(720, 0.5f)
        private val maximum = Moving.quantileScalable(720, 0.995f)

        fun update(value: Float): Result {
            callCount++
            val result = evaluate(value)
            return if (callCount >= 30) result else Result(false, false)
        }

        private fun evaluate(value: Float): Result {
            var amplitude = abs(value)
            val medianValue = median.apply(amplitude)
            if (medianValue != 0.0f) {
                amplitude /= medianValue
            }
            var maxValue = maximum.apply(amplitude)
            if (maxValue <= 1.0f) return Result(false, false)
            if (callCount < 360) {
                maxValue = max(100.0f, maxValue)
            }
            val score = min(maxValue, amplitude).toDouble().pow(1.0 / log10(maxValue.toDouble())).toFloat()
            return Result(score > 2.5f, score > 3.3f)
        }
    }

    class AccelActivityAggregator {
        private val baseline = Moving.quantilePrecise(6, 0.5f)
        private val highActivityDetector = HighActivityDetector()

        fun update(value: Float): ActivityResult {
            val actigraph = abs(value - baseline.apply(value))
            val result = highActivityDetector.update(actigraph)
            return ActivityResult(value, actigraph, result.isSomeActivity, result.isHighActivity)
        }
    }

    class SonarActivityAggregator {
        private val highActivityDetector = HighActivityDetector()

        fun update(value: Float): ActivityResult {
            val result = highActivityDetector.update(value)
            return ActivityResult(value, value, result.isSomeActivity, result.isHighActivity)
        }
    }

    class LivePhaseDetector(private val sensitivityChecks: Int = 3) {
        private val highActivityCount = Moving.sum(6)
        private val someActivityCount = Moving.sum(30)
        private var pointsCount = 0

        fun update(isHighActivity: Boolean, isSomeActivity: Boolean): SleepStageType {
            val highCount = highActivityCount.apply(if (isHighActivity) 1.0f else 0.0f)
            val someCount = someActivityCount.apply(if (isSomeActivity) 1.0f else 0.0f)
            pointsCount++
            if (pointsCount < 12) return SleepStageType.LIGHT
            val isDeep = highCount.roundToInt() < 1 || someCount.roundToInt() < sensitivityChecks
            return if (isDeep) SleepStageType.DEEP else SleepStageType.LIGHT
        }
    }

    class AverageActivityOverThreshold(private val threshold: Float) {
        private var callCount = 0
        private var looksLikeMilliG = false
        private val averageActivity = Moving.avg(30)

        fun update(activity: Float): Boolean {
            callCount++
            if (activity > 150.0f && !looksLikeMilliG) {
                looksLikeMilliG = true
            }
            val limit = (if (looksLikeMilliG) 100.0f else 1.0f) * threshold
            val average = averageActivity.apply(activity)
            return callCount >= 30 && average > limit
        }
    }

    class AwakeWhenHighActivity(threshold: Float = 1.5f) {
        private val classifier = AverageActivityOverThreshold(threshold)
        private var lastAwakeDetected = 0L

        fun update(activity: Float, nowMs: Long) {
            if (classifier.update(activity)) {
                lastAwakeDetected = nowMs
            }
        }

        fun isAwake(nowMs: Long): Boolean = nowMs - lastAwakeDetected < 60_000L
    }

    class AwakeWhenHighActivityFrequency(
        private val threshold: Float = 0.35f,
        private val windowSize: Int = 30
    ) {
        var beginningRecomputed = false

        fun isAwake(history: FloatArray, sessionStartMs: Long, nowMs: Long, events: AwakeEvents): Boolean {
            if (history.size < windowSize) return false
            val flags = AdaptiveNormalizationFilter.normalizeAmplitudes(history).getHighActivityFlagsFloat(3.0f)
            val result = average(flags, flags.size - windowSize, flags.size) >= threshold
            recomputeBeginning(flags, sessionStartMs, nowMs, events)
            return result
        }

        private fun recomputeBeginning(flags: FloatArray, sessionStartMs: Long, nowMs: Long, events: AwakeEvents) {
            if (beginningRecomputed || flags.size < 720) return
            val millisPerPoint = (nowMs - sessionStartMs) / flags.size
            if (millisPerPoint < 9000 || millisPerPoint > 11000) {
                beginningRecomputed = true
                return
            }
            val sum = Moving.sum(windowSize)
            var awake = false
            for (i in flags.indices) {
                val over = sum.apply(flags[i]) >= threshold * windowSize.toFloat()
                if (awake && !over) {
                    events.add(i * millisPerPoint + sessionStartMs, false)
                    awake = false
                }
                if (!awake && over) {
                    events.add(i * millisPerPoint + sessionStartMs, true)
                    awake = true
                }
            }
            if (awake) {
                events.add(flags.size * millisPerPoint + sessionStartMs, false)
            }
            beginningRecomputed = true
        }
    }

    private fun average(values: FloatArray, from: Int, to: Int): Float {
        if (to - from == 0) return 0.0f
        var sum = 0.0f
        var count = 0
        for (i in from until to) {
            sum += values[i]
            count++
        }
        if (count == 0) return 0.0f
        return sum / count
    }

    fun buildHypnogram(
        rawHistory: List<Float>,
        sessionStartMs: Long,
        sessionEndMs: Long,
        awakeEvents: AwakeEvents,
        lastActivityUpdateMs: Long
    ): List<SleepStage> {
        if (sessionEndMs <= sessionStartMs) return emptyList()
        val events = awakeEvents.copy()
        val size = rawHistory.size
        var filtered = FloatArray(size) { rawHistory[it] }
        var highActivityFlags: BitSet? = null

        if (size != 0 && (sessionEndMs - sessionStartMs) / size <= 15_000L && size >= 12) {
            val aggregation = if (size < 90) 3 else if (size < 360) 6 else 30
            val excluded = computeExcludedIndices(events.intervals(), size, lastActivityUpdateMs)
            val normalized = AdaptiveNormalizationFilter.normalizeAmplitudes(filtered, excluded)
            highActivityFlags = normalized.getHighActivityFlags(2.5f)
            filtered = normalized.aggregateOutput(aggregation)
        }

        var base: List<PhaseInterval> = emptyList()
        var rem: List<Interval> = emptyList()
        if (highActivityFlags != null && filtered.isNotEmpty()) {
            val millisPerPoint = millisPerPoint(sessionStartMs, sessionEndMs, filtered.size)
            val aggregation = (millisPerPoint / FRAMERATE_MS).toInt()
            if (filtered.size * millisPerPoint > MIN_HYPNOGRAM_MS) {
                val frequency = highActivityFrequency(highActivityFlags, filtered.size, aggregation)
                base = postProcessDeepIntervals(
                    classifyActivitySegments(filtered, frequency, sessionStartMs, sessionEndMs, millisPerPoint)
                )
                rem = detectRem(base)
            }
        }

        clearRecordOverlaps(events, sessionStartMs, sessionEndMs)
        mergeOverlaps(events, AWAKE_MERGE_GAP_MS)
        val awake = events.intervals()
        val clearedRem = rem.flatMap { clearRemAtAwake(it, awake) }.filter { it.length >= 5 * MINUTE_MS }
        return toStages(sessionStartMs, sessionEndMs, base, clearedRem, awake)
    }

    private fun timestampToHistoryIndex(timestamp: Long, size: Int, lastActivityUpdateMs: Long): Int {
        return (size - 1) - ((lastActivityUpdateMs - timestamp) / FRAMERATE_MS).toInt()
    }

    private fun computeExcludedIndices(awake: List<Interval>, size: Int, lastActivityUpdateMs: Long): BitSet {
        val bitSet = BitSet()
        for (interval in awake) {
            val last = min(
                timestampToHistoryIndex(interval.to + AWAKE_EXCLUSION_MARGIN_MS, size, lastActivityUpdateMs),
                size - 1
            )
            if (last < 0) continue
            var i = max(timestampToHistoryIndex(interval.from - AWAKE_EXCLUSION_MARGIN_MS, size, lastActivityUpdateMs), 0)
            while (i <= last) {
                bitSet.set(i)
                i++
            }
        }
        bitSet.set(0, min(size / 5, 60))
        if (bitSet.cardinality() > size * 0.66) {
            bitSet.clear()
        }
        return bitSet
    }

    private fun millisPerPoint(fromMs: Long, toMs: Long, points: Int): Long {
        val perPoint = (toMs - fromMs) / points
        if (perPoint <= 25_000L) return 10_000L
        if (perPoint <= 50_000L) return 30_000L
        return if (perPoint <= 100_000L) 60_000L else 300_000L
    }

    private fun highActivityFrequency(bitSet: BitSet, targetSize: Int, aggregation: Int): FloatArray {
        val total = targetSize * aggregation
        val flags = FloatArray(total)
        val limit = min(bitSet.length(), total)
        for (i in 0 until limit) {
            if (bitSet.get(i)) {
                flags[i] = 1.0f
            }
        }
        for (i in 0 until total) {
            flags[i] = average(flags, i, min(i + aggregation, total))
        }
        if (aggregation == 1) return flags
        val length = total / aggregation
        return FloatArray(length) { flags[it * aggregation] }
    }

    private fun classifyActivitySegments(
        history: FloatArray,
        highActivityFrequency: FloatArray,
        fromMs: Long,
        toMs: Long,
        millisPerPoint: Long
    ): List<PhaseInterval> {
        val minFrequency = min((3 / (millisPerPoint / FRAMERATE_MS).toInt()).toFloat(), 0.1f)
        val phases = Array(history.size) { i ->
            val value = history[i]
            if (value < 0.0f) {
                RawPhase.BROKEN
            } else if (value >= DEEP_SLEEP_THRESHOLD) {
                val frequency = highActivityFrequency[i]
                if (frequency <= 0.0f || frequency >= minFrequency) RawPhase.LIGHT else RawPhase.DEEP
            } else {
                RawPhase.DEEP
            }
        }
        val intervals = ArrayList<PhaseInterval>()
        var runStart = 0
        for (i in phases.indices) {
            if (i == phases.size - 1 || phases[i + 1] != phases[i]) {
                intervals.add(
                    PhaseInterval(runStart * millisPerPoint + fromMs, (i + 1) * millisPerPoint + fromMs, phases[i])
                )
                runStart = i + 1
            }
        }
        if (intervals.isNotEmpty() && intervals.last().to < toMs) {
            val last = intervals.last()
            intervals[intervals.size - 1] = PhaseInterval(last.from, toMs, last.phase)
        }
        return intervals
    }

    private fun postProcessDeepIntervals(intervals: List<PhaseInterval>): List<PhaseInterval> {
        val converted = intervals.map {
            if (it.phase == RawPhase.DEEP && it.length < MIN_DEEP_SLEEP_MS) {
                PhaseInterval(it.from, it.to, RawPhase.LIGHT)
            } else {
                it
            }
        }
        val result = ArrayList<PhaseInterval>()
        var lightStart = 0L
        for (i in converted.indices) {
            val current = converted[i]
            if (current.phase == RawPhase.LIGHT) {
                val previous = if (i == 0) null else converted[i - 1]
                val next = if (i == converted.size - 1) null else converted[i + 1]
                if (previous == null || previous.phase != RawPhase.LIGHT) {
                    lightStart = current.from
                }
                if (next == null || next.phase != RawPhase.LIGHT) {
                    result.add(PhaseInterval(lightStart, current.to, RawPhase.LIGHT))
                }
            } else {
                result.add(current)
            }
        }
        return result
    }

    private fun detectRem(intervals: List<PhaseInterval>): List<Interval> {
        val minDeep = 10 * MINUTE_MS
        val minLight = 15 * MINUTE_MS
        val delay = 10 * MINUTE_MS
        val step = 5 * MINUTE_MS
        val maxLength = 50 * MINUTE_MS
        val result = ArrayList<Interval>()
        for (i in 1 until intervals.size) {
            val previous = intervals[i - 1]
            if (previous.phase != RawPhase.DEEP || previous.length < minDeep) continue
            val current = intervals[i]
            if (current.phase != RawPhase.LIGHT || current.length < minLight) continue
            val start = current.from + delay
            val available = current.length - delay
            val end = start + min(available, min(maxLength, max(step, (((available / step) + 1) / 2) * step)))
            val earliest = intervals[0].from + 50 * MINUTE_MS
            if (earliest <= start) {
                result.add(Interval(start, end))
            } else if (end - earliest >= step) {
                result.add(Interval(earliest, end))
            }
        }
        return result
    }

    private fun clearRecordOverlaps(events: AwakeEvents, fromMs: Long, toMs: Long) {
        val intervals = events.intervals()
        events.clear()
        val record = Interval(fromMs, toMs)
        for (interval in intervals) {
            val intersection = record.intersection(interval) ?: continue
            events.add(intersection.from, true)
            events.add(intersection.to, false)
        }
    }

    private fun mergeOverlaps(events: AwakeEvents, maxGapMs: Long) {
        val intervals = events.intervals()
        if (intervals.size <= 1) return
        events.clear()
        val merged = ArrayList<Interval>()
        var current = intervals[0]
        for (i in 1 until intervals.size) {
            val next = intervals[i]
            if (next.from - current.to <= maxGapMs) {
                current = Interval(current.from, next.to)
            } else {
                merged.add(current)
                current = next
            }
        }
        merged.add(current)
        for (interval in merged) {
            events.add(interval.from, true)
            events.add(interval.to, false)
        }
    }

    private fun clearRemAtAwake(rem: Interval, awake: List<Interval>): List<Interval> {
        var current = rem
        var last: Interval? = null
        val result = ArrayList<Interval>()
        for (interval in awake) {
            if (current.to <= interval.from) break
            if (interval.intersection(current) == null) continue
            if (interval.from <= current.from && interval.to >= current.to) {
                last = Interval(0L, 0L)
                break
            }
            if (interval.from > current.from) {
                if (interval.to >= current.to) {
                    last = Interval(current.from, interval.from)
                    break
                }
                result.add(Interval(current.from, interval.from))
            }
            if (interval.length >= LONG_AWAKE_MS) {
                last = Interval(0L, 0L)
                break
            }
            current = Interval(interval.to, current.to)
        }
        val remainder = last ?: current
        if (remainder.length > 0) {
            result.add(remainder)
        }
        return result
    }

    private fun toStages(
        fromMs: Long,
        toMs: Long,
        base: List<PhaseInterval>,
        rem: List<Interval>,
        awake: List<Interval>
    ): List<SleepStage> {
        val boundaries = sortedSetOf(fromMs, toMs)
        for (interval in base) {
            boundaries.add(interval.from.coerceIn(fromMs, toMs))
            boundaries.add(interval.to.coerceIn(fromMs, toMs))
        }
        for (interval in rem) {
            boundaries.add(interval.from.coerceIn(fromMs, toMs))
            boundaries.add(interval.to.coerceIn(fromMs, toMs))
        }
        for (interval in awake) {
            boundaries.add(interval.from.coerceIn(fromMs, toMs))
            boundaries.add(interval.to.coerceIn(fromMs, toMs))
        }
        val points = boundaries.toList()
        val stages = ArrayList<SleepStage>()
        for (i in 0 until points.size - 1) {
            val start = points[i]
            val end = points[i + 1]
            val middle = (start + end) / 2
            val type = when {
                awake.any { it.from <= middle && middle < it.to } -> SleepStageType.AWAKE
                rem.any { it.from <= middle && middle < it.to } -> SleepStageType.REM
                else -> when (base.firstOrNull { it.from <= middle && middle < it.to }?.phase) {
                    RawPhase.DEEP -> SleepStageType.DEEP
                    RawPhase.LIGHT -> SleepStageType.LIGHT
                    else -> null
                }
            } ?: continue
            val previous = stages.lastOrNull()
            if (previous != null && previous.type == type && previous.endMs == start) {
                stages[stages.size - 1] = SleepStage(type, previous.startMs, end)
            } else {
                stages.add(SleepStage(type, start, end))
            }
        }
        return stages
    }
}
