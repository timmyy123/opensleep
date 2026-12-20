package app.opensleep.domain

import android.util.Log
import app.opensleep.data.local.SleepStage
import app.opensleep.data.local.SleepStageType
import app.opensleep.domain.sleep.HypnogramEngine
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import kotlin.math.max
import kotlin.math.sqrt

class SleepStageAnalyzer {

    companion object {
        private const val TAG = "SleepStageAnalyzer"
        private const val STATE_VERSION = 1
        const val EPOCH_MS = HypnogramEngine.FRAMERATE_MS
    }

    private val lock = Any()

    @Volatile
    var sensorMode: TrackingSensorMode = TrackingSensorMode.ACCELEROMETER

    @Volatile
    var currentStage: SleepStageType = SleepStageType.LIGHT
        private set

    private var sessionStartMs = 0L
    private var epochIndex = -1
    private var epochPeak = 0.0f
    private var firstSample = true
    private val history = ArrayList<Float>()
    private var lastActivityUpdateMs = 0L
    private var lastWatcherMs = 0L
    private var livePhase = SleepStageType.LIGHT
    private val awakeEvents = HypnogramEngine.AwakeEvents()
    private var accelAggregator = HypnogramEngine.AccelActivityAggregator()
    private var sonarAggregator = HypnogramEngine.SonarActivityAggregator()
    private var awakeWhenHighActivity = HypnogramEngine.AwakeWhenHighActivity()
    private var awakeWhenHighActivityFrequency = HypnogramEngine.AwakeWhenHighActivityFrequency()
    private var livePhaseDetector = HypnogramEngine.LivePhaseDetector()

    fun start(startMs: Long) {
        synchronized(lock) {
            sessionStartMs = startMs
            epochIndex = -1
            epochPeak = 0.0f
            firstSample = true
            history.clear()
            lastActivityUpdateMs = 0L
            lastWatcherMs = 0L
            livePhase = SleepStageType.LIGHT
            awakeEvents.clear()
            accelAggregator = HypnogramEngine.AccelActivityAggregator()
            sonarAggregator = HypnogramEngine.SonarActivityAggregator()
            awakeWhenHighActivity = HypnogramEngine.AwakeWhenHighActivity()
            awakeWhenHighActivityFrequency = HypnogramEngine.AwakeWhenHighActivityFrequency()
            livePhaseDetector = HypnogramEngine.LivePhaseDetector()
            currentStage = SleepStageType.LIGHT
        }
    }

    fun addSample(timestampMs: Long, x: Float, y: Float, z: Float) {
        synchronized(lock) {
            if (sessionStartMs == 0L) {
                sessionStartMs = timestampMs
            }
            val magnitude = if (firstSample) 0.0f else sqrt(x * x + y * y + z * z)
            firstSample = false
            val index = max(((timestampMs - sessionStartMs) / EPOCH_MS).toInt(), 0)
            if (epochIndex < 0) {
                epochIndex = index
            }
            if (index > epochIndex) {
                closeAccelEpoch(epochIndex, epochPeak)
                epochIndex = index
                epochPeak = magnitude
            } else {
                epochPeak = max(epochPeak, magnitude)
            }
        }
    }

    private fun closeAccelEpoch(index: Int, peak: Float) {
        val endMs = sessionStartMs + (index + 1) * EPOCH_MS
        val result = accelAggregator.update(peak)
        awakeWhenHighActivity.update(result.actigraph, endMs)
        if (sensorMode == TrackingSensorMode.SONAR) return
        appendHistory(result.actigraph, index, endMs, 0)
        livePhase = livePhaseDetector.update(result.isHighActivity, result.isSomeActivity)
        runWatcher(endMs)
    }

    fun addSonarSample(timestampMs: Long, activity: Float) {
        synchronized(lock) {
            if (sessionStartMs == 0L) {
                sessionStartMs = timestampMs - EPOCH_MS
            }
            val index = max(((timestampMs - sessionStartMs) / EPOCH_MS).toInt() - 1, 0)
            val result = sonarAggregator.update(activity)
            appendHistory(result.actigraph, index, timestampMs, 1)
            livePhase = livePhaseDetector.update(result.isHighActivity, result.isSomeActivity)
            runWatcher(timestampMs)
        }
    }

    private fun appendHistory(value: Float, index: Int, endMs: Long, slack: Int) {
        if (index - history.size > slack) {
            while (history.size < index) {
                history.add(HypnogramEngine.MISSING_VALUE)
            }
        }
        history.add(value)
        lastActivityUpdateMs = endMs
    }

    private fun runWatcher(nowMs: Long) {
        if (lastWatcherMs == 0L) {
            lastWatcherMs = sessionStartMs
        }
        val tick = (nowMs - sessionStartMs) / HypnogramEngine.WATCHER_RATE_MS
        if (tick <= (lastWatcherMs - sessionStartMs) / HypnogramEngine.WATCHER_RATE_MS) {
            if (currentStage != SleepStageType.AWAKE) {
                currentStage = livePhase
            }
            return
        }
        lastWatcherMs = nowMs
        val awake = awakeWhenHighActivity.isAwake(nowMs) ||
            awakeWhenHighActivityFrequency.isAwake(history.toFloatArray(), sessionStartMs, nowMs, awakeEvents)
        if (awake) {
            awakeEvents.add(nowMs - HypnogramEngine.WATCHER_RATE_MS, true)
            awakeEvents.add(nowMs, false)
        }
        currentStage = if (awake) SleepStageType.AWAKE else livePhase
    }

    fun computeStages(sleepStartMs: Long, endMs: Long? = null): List<SleepStage> {
        val historyCopy: ArrayList<Float>
        val eventsCopy: HypnogramEngine.AwakeEvents
        var lastUpdateMs: Long
        synchronized(lock) {
            historyCopy = ArrayList(history)
            eventsCopy = awakeEvents.copy()
            lastUpdateMs = lastActivityUpdateMs
        }
        val sessionEndMs = endMs ?: lastUpdateMs
        if (sessionEndMs <= sleepStartMs) return emptyList()

        val expected = ((sessionEndMs - sleepStartMs) / EPOCH_MS).toInt()
        if (expected - historyCopy.size > 1) {
            while (historyCopy.size < expected) {
                historyCopy.add(HypnogramEngine.MISSING_VALUE)
            }
            lastUpdateMs = sleepStartMs + historyCopy.size * EPOCH_MS
        }

        val stages = HypnogramEngine.buildHypnogram(historyCopy, sleepStartMs, sessionEndMs, eventsCopy, lastUpdateMs)
        logSummary(historyCopy, eventsCopy, stages)
        return stages
    }

    private fun logSummary(
        values: List<Float>,
        events: HypnogramEngine.AwakeEvents,
        stages: List<SleepStage>
    ) {
        val valid = values.filter { it >= 0.0f }.sorted()
        if (valid.isEmpty()) return
        fun quantile(q: Double) = valid[((valid.size - 1) * q).toInt()]
        val minutes = SleepStageType.entries.joinToString { type ->
            "$type=${stages.filter { it.type == type }.sumOf { it.endMs - it.startMs } / 60000}m"
        }
        Log.d(
            TAG,
            "mode=$sensorMode epochs=${values.size} missing=${values.size - valid.size} " +
                "median=${quantile(0.5)} p90=${quantile(0.9)} p99=${quantile(0.99)} max=${valid.last()} " +
                "awakeIntervals=${events.intervals().size} segments=${stages.size} $minutes"
        )
    }

    fun saveState(): ByteArray {
        val bytes = ByteArrayOutputStream()
        val out = DataOutputStream(bytes)
        synchronized(lock) {
            out.writeInt(STATE_VERSION)
            out.writeUTF(sensorMode.key)
            out.writeLong(sessionStartMs)
            out.writeLong(lastActivityUpdateMs)
            out.writeLong(lastWatcherMs)
            out.writeBoolean(awakeWhenHighActivityFrequency.beginningRecomputed)
            out.writeInt(history.size)
            for (value in history) {
                out.writeFloat(value)
            }
            val events = awakeEvents.toList()
            out.writeInt(events.size)
            for (event in events) {
                out.writeLong(event.timestamp)
                out.writeBoolean(event.isStart)
            }
        }
        out.flush()
        return bytes.toByteArray()
    }

    fun restoreState(bytes: ByteArray): Boolean {
        try {
            val input = DataInputStream(ByteArrayInputStream(bytes))
            if (input.readInt() != STATE_VERSION) return false
            val mode = input.readUTF()
            val startMs = input.readLong()
            val lastUpdateMs = input.readLong()
            val watcherMs = input.readLong()
            val recomputed = input.readBoolean()
            val values = ArrayList<Float>()
            repeat(input.readInt()) { values.add(input.readFloat()) }
            val events = ArrayList<HypnogramEngine.AwakeEvents.Event>()
            repeat(input.readInt()) {
                events.add(HypnogramEngine.AwakeEvents.Event(input.readLong(), input.readBoolean()))
            }
            synchronized(lock) {
                if (mode != sensorMode.key || startMs != sessionStartMs) return false
                history.clear()
                history.addAll(values)
                awakeEvents.restore(events)
                lastActivityUpdateMs = lastUpdateMs
                lastWatcherMs = watcherMs
                awakeWhenHighActivityFrequency.beginningRecomputed = recomputed
                epochIndex = -1
                epochPeak = 0.0f
            }
            return true
        } catch (e: Exception) {
            return false
        }
    }
}
