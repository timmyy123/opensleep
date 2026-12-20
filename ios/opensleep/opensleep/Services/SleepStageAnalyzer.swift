import Foundation

final class SleepStageAnalyzer {

    static let epochMs: Int64 = HypnogramEngine.framerateMs

    private let lock = NSRecursiveLock()

    var sensorMode: TrackingSensorMode {
        get { lock.lock(); defer { lock.unlock() }; return _sensorMode }
        set { lock.lock(); _sensorMode = newValue; lock.unlock() }
    }
    private var _sensorMode: TrackingSensorMode = .accelerometer

    var currentStage: SleepStageType {
        lock.lock(); defer { lock.unlock() }; return _currentStage
    }
    private var _currentStage: SleepStageType = .light

    private var sessionStartMs: Int64 = 0
    private var epochIndex = -1
    private var epochPeak: Float = 0.0
    private var firstSample = true
    private var history: [Float] = []
    private var lastActivityUpdateMs: Int64 = 0
    private var lastWatcherMs: Int64 = 0
    private var livePhase: SleepStageType = .light
    private var awakeEvents = HypnogramEngine.AwakeEvents()
    private var accelAggregator = HypnogramEngine.AccelActivityAggregator()
    private var sonarAggregator = HypnogramEngine.SonarActivityAggregator()
    private var awakeWhenHighActivity = HypnogramEngine.AwakeWhenHighActivity()
    private var awakeWhenHighActivityFrequency = HypnogramEngine.AwakeWhenHighActivityFrequency()
    private var livePhaseDetector = HypnogramEngine.LivePhaseDetector()

    init() {}

    static func milliseconds(_ date: Date) -> Int64 {
        Int64((date.timeIntervalSince1970 * 1000.0).rounded(.down))
    }

    func start(sessionStart: Date) {
        lock.lock()
        defer { lock.unlock() }
        sessionStartMs = Self.milliseconds(sessionStart)
        epochIndex = -1
        epochPeak = 0.0
        firstSample = true
        history.removeAll()
        lastActivityUpdateMs = 0
        lastWatcherMs = 0
        livePhase = .light
        awakeEvents = HypnogramEngine.AwakeEvents()
        accelAggregator = HypnogramEngine.AccelActivityAggregator()
        sonarAggregator = HypnogramEngine.SonarActivityAggregator()
        awakeWhenHighActivity = HypnogramEngine.AwakeWhenHighActivity()
        awakeWhenHighActivityFrequency = HypnogramEngine.AwakeWhenHighActivityFrequency()
        livePhaseDetector = HypnogramEngine.LivePhaseDetector()
        _currentStage = .light
    }

    func addSample(timestamp: Date, x: Double, y: Double, z: Double) {
        addSample(timestampMs: Self.milliseconds(timestamp), x: Float(x), y: Float(y), z: Float(z))
    }

    func addSample(timestampMs: Int64, x: Float, y: Float, z: Float) {
        lock.lock()
        defer { lock.unlock() }
        if sessionStartMs == 0 {
            sessionStartMs = timestampMs
        }
        let magnitude: Float = firstSample ? 0.0 : (x * x + y * y + z * z).squareRoot()
        firstSample = false
        let index = max(Int((timestampMs - sessionStartMs) / Self.epochMs), 0)
        if epochIndex < 0 {
            epochIndex = index
        }
        if index > epochIndex {
            closeAccelEpoch(index: epochIndex, peak: epochPeak)
            epochIndex = index
            epochPeak = magnitude
        } else {
            epochPeak = max(epochPeak, magnitude)
        }
    }

    private func closeAccelEpoch(index: Int, peak: Float) {
        let endMs = sessionStartMs + Int64(index + 1) * Self.epochMs
        let result = accelAggregator.update(peak)
        awakeWhenHighActivity.update(result.actigraph, nowMs: endMs)
        if _sensorMode == .sonar { return }
        appendHistory(result.actigraph, index: index, endMs: endMs, slack: 0)
        livePhase = livePhaseDetector.update(isHighActivity: result.isHighActivity, isSomeActivity: result.isSomeActivity)
        runWatcher(nowMs: endMs)
    }

    func addSonarSample(timestamp: Date, activity: Float) {
        addSonarSample(timestampMs: Self.milliseconds(timestamp), activity: activity)
    }

    func addSonarSample(timestampMs: Int64, activity: Float) {
        lock.lock()
        defer { lock.unlock() }
        if sessionStartMs == 0 {
            sessionStartMs = timestampMs - Self.epochMs
        }
        let index = max(Int((timestampMs - sessionStartMs) / Self.epochMs) - 1, 0)
        if activity < 0.0 {
            appendHistory(activity, index: index, endMs: timestampMs, slack: 1)
            return
        }
        let result = sonarAggregator.update(activity)
        appendHistory(result.actigraph, index: index, endMs: timestampMs, slack: 1)
        livePhase = livePhaseDetector.update(isHighActivity: result.isHighActivity, isSomeActivity: result.isSomeActivity)
        runWatcher(nowMs: timestampMs)
    }

    private func appendHistory(_ value: Float, index: Int, endMs: Int64, slack: Int) {
        if index - history.count > slack {
            while history.count < index {
                history.append(HypnogramEngine.missingValue)
            }
        }
        history.append(value)
        lastActivityUpdateMs = endMs
    }

    private func runWatcher(nowMs: Int64) {
        if lastWatcherMs == 0 {
            lastWatcherMs = sessionStartMs
        }
        let tick = (nowMs - sessionStartMs) / HypnogramEngine.watcherRateMs
        if tick <= (lastWatcherMs - sessionStartMs) / HypnogramEngine.watcherRateMs {
            if _currentStage != .awake {
                _currentStage = livePhase
            }
            return
        }
        lastWatcherMs = nowMs
        let awake = awakeWhenHighActivity.isAwake(nowMs: nowMs) ||
            awakeWhenHighActivityFrequency.isAwake(
                history: history,
                sessionStartMs: sessionStartMs,
                nowMs: nowMs,
                events: awakeEvents
            )
        if awake {
            awakeEvents.add(nowMs - HypnogramEngine.watcherRateMs, isStart: true)
            awakeEvents.add(nowMs, isStart: false)
        }
        _currentStage = awake ? .awake : livePhase
    }

    func computeStages(sleepStart: Date, end: Date? = nil) -> [SleepStage] {
        let endMs: Int64? = end == nil ? nil : Self.milliseconds(end!)
        return computeStages(sleepStartMs: Self.milliseconds(sleepStart), endMs: endMs)
    }

    func computeStages(sleepStartMs: Int64, endMs: Int64? = nil) -> [SleepStage] {
        lock.lock()
        var historyCopy = history
        let eventsCopy = awakeEvents.copy()
        var lastUpdateMs = lastActivityUpdateMs
        let mode = _sensorMode
        lock.unlock()

        let sessionEndMs = endMs ?? lastUpdateMs
        if sessionEndMs <= sleepStartMs { return [] }

        let expected = Int((sessionEndMs - sleepStartMs) / Self.epochMs)
        if expected - historyCopy.count > 1 {
            while historyCopy.count < expected {
                historyCopy.append(HypnogramEngine.missingValue)
            }
            lastUpdateMs = sleepStartMs + Int64(historyCopy.count) * Self.epochMs
        }

        let stages = HypnogramEngine.buildHypnogram(
            rawHistory: historyCopy,
            sessionStartMs: sleepStartMs,
            sessionEndMs: sessionEndMs,
            awakeEvents: eventsCopy,
            lastActivityUpdateMs: lastUpdateMs
        )
        logSummary(mode: mode, values: historyCopy, events: eventsCopy, stages: stages)
        return stages
    }

    #if DEBUG
    func debugSnapshot() -> String {
        lock.lock()
        defer { lock.unlock() }
        var text = "mode \(_sensorMode.rawValue)\nstart \(sessionStartMs)\nlast \(lastActivityUpdateMs)\nwatcher \(lastWatcherMs)\n"
        text += "history " + history.map { String($0) }.joined(separator: " ") + "\n"
        text += "events " + awakeEvents.toList().map { "\($0.timestamp):\($0.isStart ? 1 : 0)" }.joined(separator: " ") + "\n"
        return text
    }
    #endif

    private func logSummary(
        mode: TrackingSensorMode,
        values: [Float],
        events: HypnogramEngine.AwakeEvents,
        stages: [SleepStage]
    ) {
        let valid = values.filter { $0 >= 0.0 }.sorted()
        guard !valid.isEmpty else { return }
        func quantile(_ q: Double) -> Float { valid[Int(Double(valid.count - 1) * q)] }
        let minutes = SleepStageType.allCases.map { type in
            "\(type.rawValue)=\(Int(stages.filter { $0.type == type }.reduce(0.0) { $0 + $1.durationSeconds } / 60.0))m"
        }.joined(separator: ", ")
        print(
            "[SleepStageAnalyzer] \(Date()) mode=\(mode.rawValue) epochs=\(values.count) missing=\(values.count - valid.count) " +
            "median=\(quantile(0.5)) p90=\(quantile(0.9)) p99=\(quantile(0.99)) max=\(valid[valid.count - 1]) " +
            "awakeIntervals=\(events.intervals().count) segments=\(stages.count) \(minutes)"
        )
    }
}
