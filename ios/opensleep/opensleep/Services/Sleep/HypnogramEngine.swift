import Foundation

enum HypnogramEngine {

    static let framerateMs: Int64 = 10_000
    static let watcherRateMs: Int64 = 30_000
    static let missingValue: Float = -0.001

    private static let deepSleepThreshold: Float = 3.1
    private static let minDeepSleepMs: Int64 = 900_000
    private static let minHypnogramMs: Int64 = 1_200_000
    private static let awakeMergeGapMs: Int64 = 300_000
    private static let awakeExclusionMarginMs: Int64 = 60_000
    private static let longAwakeMs: Int64 = 360_000
    private static let minuteMs: Int64 = 60_000

    enum RawPhase {
        case deep, light, broken
    }

    struct Interval: Equatable {
        let from: Int64
        let to: Int64

        var length: Int64 { to - from }

        func intersection(_ other: Interval) -> Interval? {
            if from >= other.from && to <= other.to { return self }
            if other.from >= from && other.to <= to { return other }
            if from >= other.from && from <= other.to { return Interval(from: from, to: other.to) }
            if other.from < from { return nil }
            if other.from <= to { return Interval(from: other.from, to: to) }
            return nil
        }
    }

    struct PhaseInterval {
        let from: Int64
        let to: Int64
        let phase: RawPhase

        var length: Int64 { to - from }
    }

    final class AwakeEvents {
        struct Event: Equatable {
            let timestamp: Int64
            let isStart: Bool
        }

        private var events: [Event] = []

        func copy() -> AwakeEvents {
            let other = AwakeEvents()
            other.events = events
            return other
        }

        func clear() {
            events.removeAll()
        }

        func toList() -> [Event] {
            events
        }

        func add(_ timestamp: Int64, isStart: Bool) {
            add(timestamp, isStart: isStart, retry: 0)
        }

        private func add(_ timestamp: Int64, isStart: Bool, retry: Int) {
            let ordinal = isStart ? 0 : 1
            var i = events.count
            while i > 0 {
                let previous = events[i - 1]
                if previous.isStart == isStart && previous.timestamp == timestamp {
                    if retry < 30 {
                        add(timestamp + 1, isStart: isStart, retry: retry + 1)
                    } else {
                        events.insert(Event(timestamp: timestamp, isStart: isStart), at: i)
                    }
                    return
                }
                let previousOrdinal = previous.isStart ? 0 : 1
                if previous.timestamp >= timestamp && (previous.timestamp != timestamp || previousOrdinal <= ordinal) {
                    i -= 1
                    continue
                }
                events.insert(Event(timestamp: timestamp, isStart: isStart), at: i)
                return
            }
            events.insert(Event(timestamp: timestamp, isStart: isStart), at: 0)
        }

        func intervals() -> [Interval] {
            var result: [Interval] = []
            var starts: [Int64] = []
            for event in events {
                if event.isStart {
                    starts.append(event.timestamp)
                } else if let start = starts.popLast() {
                    result.append(Interval(from: start, to: event.timestamp))
                }
            }
            return result
        }
    }

    struct ActivityResult {
        let rawActivity: Float
        let actigraph: Float
        let isSomeActivity: Bool
        let isHighActivity: Bool
    }

    final class HighActivityDetector {
        private var callCount = 0
        private let median = Moving.quantileScalable(period: 720, quantile: 0.5)
        private let maximum = Moving.quantileScalable(period: 720, quantile: 0.995)

        func update(_ value: Float) -> (isSomeActivity: Bool, isHighActivity: Bool) {
            callCount += 1
            let result = evaluate(value)
            return callCount >= 30 ? result : (false, false)
        }

        private func evaluate(_ value: Float) -> (isSomeActivity: Bool, isHighActivity: Bool) {
            var amplitude = abs(value)
            let medianValue = median(amplitude)
            if medianValue != 0.0 {
                amplitude /= medianValue
            }
            var maxValue = maximum(amplitude)
            if maxValue <= 1.0 { return (false, false) }
            if callCount < 360 {
                maxValue = max(100.0, maxValue)
            }
            let score = Float(pow(Double(min(maxValue, amplitude)), 1.0 / log10(Double(maxValue))))
            return (score > 2.5, score > 3.3)
        }
    }

    final class AccelActivityAggregator {
        private let baseline = Moving.quantilePrecise(period: 6, quantile: 0.5)
        private let highActivityDetector = HighActivityDetector()

        func update(_ value: Float) -> ActivityResult {
            let actigraph = abs(value - baseline(value))
            let result = highActivityDetector.update(actigraph)
            return ActivityResult(
                rawActivity: value,
                actigraph: actigraph,
                isSomeActivity: result.isSomeActivity,
                isHighActivity: result.isHighActivity
            )
        }
    }

    final class SonarActivityAggregator {
        private let highActivityDetector = HighActivityDetector()

        func update(_ value: Float) -> ActivityResult {
            let result = highActivityDetector.update(value)
            return ActivityResult(
                rawActivity: value,
                actigraph: value,
                isSomeActivity: result.isSomeActivity,
                isHighActivity: result.isHighActivity
            )
        }
    }

    final class LivePhaseDetector {
        private let sensitivityChecks: Int
        private let highActivityCount = Moving.sum(period: 6)
        private let someActivityCount = Moving.sum(period: 30)
        private var pointsCount = 0

        init(sensitivityChecks: Int = 3) {
            self.sensitivityChecks = sensitivityChecks
        }

        func update(isHighActivity: Bool, isSomeActivity: Bool) -> SleepStageType {
            let highCount = highActivityCount(isHighActivity ? 1.0 : 0.0)
            let someCount = someActivityCount(isSomeActivity ? 1.0 : 0.0)
            pointsCount += 1
            if pointsCount < 12 { return .light }
            let isDeep = Int(highCount.rounded()) < 1 || Int(someCount.rounded()) < sensitivityChecks
            return isDeep ? .deep : .light
        }
    }

    final class AverageActivityOverThreshold {
        private let threshold: Float
        private var callCount = 0
        private var looksLikeMilliG = false
        private let averageActivity = Moving.avg(period: 30)

        init(threshold: Float) {
            self.threshold = threshold
        }

        func update(_ activity: Float) -> Bool {
            callCount += 1
            if activity > 150.0 && !looksLikeMilliG {
                looksLikeMilliG = true
            }
            let limit = (looksLikeMilliG ? 100.0 : 1.0) * threshold
            let average = averageActivity(activity)
            return callCount >= 30 && average > limit
        }
    }

    final class AwakeWhenHighActivity {
        private let classifier: AverageActivityOverThreshold
        private var lastAwakeDetected: Int64 = 0

        init(threshold: Float = 1.5) {
            classifier = AverageActivityOverThreshold(threshold: threshold)
        }

        func update(_ activity: Float, nowMs: Int64) {
            if classifier.update(activity) {
                lastAwakeDetected = nowMs
            }
        }

        func isAwake(nowMs: Int64) -> Bool {
            nowMs - lastAwakeDetected < 60_000
        }
    }

    final class AwakeWhenHighActivityFrequency {
        private let threshold: Float
        private let windowSize: Int
        var beginningRecomputed = false

        init(threshold: Float = 0.35, windowSize: Int = 30) {
            self.threshold = threshold
            self.windowSize = windowSize
        }

        func isAwake(history: [Float], sessionStartMs: Int64, nowMs: Int64, events: AwakeEvents) -> Bool {
            if history.count < windowSize { return false }
            let flags = AdaptiveNormalizationFilter.normalizeAmplitudes(history).getHighActivityFlagsFloat(threshold: 3.0)
            let result = HypnogramEngine.average(flags, flags.count - windowSize, flags.count) >= threshold
            recomputeBeginning(flags: flags, sessionStartMs: sessionStartMs, nowMs: nowMs, events: events)
            return result
        }

        private func recomputeBeginning(flags: [Float], sessionStartMs: Int64, nowMs: Int64, events: AwakeEvents) {
            if beginningRecomputed || flags.count < 720 { return }
            let millisPerPoint = (nowMs - sessionStartMs) / Int64(flags.count)
            if millisPerPoint < 9000 || millisPerPoint > 11000 {
                beginningRecomputed = true
                return
            }
            let sum = Moving.sum(period: windowSize)
            var awake = false
            for i in 0..<flags.count {
                let over = sum(flags[i]) >= threshold * Float(windowSize)
                if awake && !over {
                    events.add(Int64(i) * millisPerPoint + sessionStartMs, isStart: false)
                    awake = false
                }
                if !awake && over {
                    events.add(Int64(i) * millisPerPoint + sessionStartMs, isStart: true)
                    awake = true
                }
            }
            if awake {
                events.add(Int64(flags.count) * millisPerPoint + sessionStartMs, isStart: false)
            }
            beginningRecomputed = true
        }
    }

    fileprivate static func average(_ values: [Float], _ from: Int, _ to: Int) -> Float {
        if to - from == 0 { return 0.0 }
        var sum: Float = 0.0
        var count = 0
        var i = from
        while i < to {
            sum += values[i]
            count += 1
            i += 1
        }
        if count == 0 { return 0.0 }
        return sum / Float(count)
    }

    static func buildHypnogram(
        rawHistory: [Float],
        sessionStartMs: Int64,
        sessionEndMs: Int64,
        awakeEvents: AwakeEvents,
        lastActivityUpdateMs: Int64
    ) -> [SleepStage] {
        if sessionEndMs <= sessionStartMs { return [] }
        let events = awakeEvents.copy()
        let size = rawHistory.count
        var filtered = rawHistory
        var highActivityFlags: IndexSet?

        if size != 0 && (sessionEndMs - sessionStartMs) / Int64(size) <= 15_000 && size >= 12 {
            let aggregation = size < 90 ? 3 : (size < 360 ? 6 : 30)
            let excluded = computeExcludedIndices(events.intervals(), size, lastActivityUpdateMs)
            let normalized = AdaptiveNormalizationFilter.normalizeAmplitudes(filtered, excluded: excluded)
            highActivityFlags = normalized.getHighActivityFlags(threshold: 2.5)
            filtered = normalized.aggregateOutput(aggregation)
        }

        var base: [PhaseInterval] = []
        var rem: [Interval] = []
        if let flags = highActivityFlags, !filtered.isEmpty {
            let perPoint = millisPerPoint(sessionStartMs, sessionEndMs, filtered.count)
            let aggregation = Int(perPoint / framerateMs)
            if Int64(filtered.count) * perPoint > minHypnogramMs {
                let frequency = highActivityFrequency(flags, filtered.count, aggregation)
                base = postProcessDeepIntervals(
                    classifyActivitySegments(filtered, frequency, sessionStartMs, sessionEndMs, perPoint)
                )
                rem = detectRem(base)
            }
        }

        clearRecordOverlaps(events, sessionStartMs, sessionEndMs)
        mergeOverlaps(events, awakeMergeGapMs)
        let awake = events.intervals()
        let clearedRem = rem.flatMap { clearRemAtAwake($0, awake) }.filter { $0.length >= 5 * minuteMs }
        return toStages(sessionStartMs, sessionEndMs, base, clearedRem, awake)
    }

    private static func timestampToHistoryIndex(_ timestamp: Int64, _ size: Int, _ lastActivityUpdateMs: Int64) -> Int {
        (size - 1) - Int((lastActivityUpdateMs - timestamp) / framerateMs)
    }

    private static func computeExcludedIndices(_ awake: [Interval], _ size: Int, _ lastActivityUpdateMs: Int64) -> IndexSet {
        var indexSet = IndexSet()
        for interval in awake {
            let last = min(
                timestampToHistoryIndex(interval.to + awakeExclusionMarginMs, size, lastActivityUpdateMs),
                size - 1
            )
            if last < 0 { continue }
            var i = max(timestampToHistoryIndex(interval.from - awakeExclusionMarginMs, size, lastActivityUpdateMs), 0)
            while i <= last {
                indexSet.insert(i)
                i += 1
            }
        }
        let leading = min(size / 5, 60)
        if leading > 0 {
            indexSet.insert(integersIn: 0..<leading)
        }
        if Double(indexSet.count) > Double(size) * 0.66 {
            indexSet.removeAll()
        }
        return indexSet
    }

    private static func millisPerPoint(_ fromMs: Int64, _ toMs: Int64, _ points: Int) -> Int64 {
        let perPoint = (toMs - fromMs) / Int64(points)
        if perPoint <= 25_000 { return 10_000 }
        if perPoint <= 50_000 { return 30_000 }
        return perPoint <= 100_000 ? 60_000 : 300_000
    }

    private static func highActivityFrequency(_ indexSet: IndexSet, _ targetSize: Int, _ aggregation: Int) -> [Float] {
        let total = targetSize * aggregation
        var flags = [Float](repeating: 0.0, count: total)
        let limit = min((indexSet.last ?? -1) + 1, total)
        var i = 0
        while i < limit {
            if indexSet.contains(i) {
                flags[i] = 1.0
            }
            i += 1
        }
        for index in 0..<total {
            flags[index] = average(flags, index, min(index + aggregation, total))
        }
        if aggregation == 1 { return flags }
        let length = total / aggregation
        return (0..<length).map { flags[$0 * aggregation] }
    }

    private static func classifyActivitySegments(
        _ history: [Float],
        _ highActivityFrequency: [Float],
        _ fromMs: Int64,
        _ toMs: Int64,
        _ millisPerPoint: Int64
    ) -> [PhaseInterval] {
        let minFrequency = min(Float(3 / Int(millisPerPoint / framerateMs)), 0.1)
        let phases: [RawPhase] = history.indices.map { i in
            let value = history[i]
            if value < 0.0 {
                return .broken
            } else if value >= deepSleepThreshold {
                let frequency = highActivityFrequency[i]
                return (frequency <= 0.0 || frequency >= minFrequency) ? .light : .deep
            } else {
                return .deep
            }
        }
        var intervals: [PhaseInterval] = []
        var runStart = 0
        for i in phases.indices {
            if i == phases.count - 1 || phases[i + 1] != phases[i] {
                intervals.append(
                    PhaseInterval(
                        from: Int64(runStart) * millisPerPoint + fromMs,
                        to: Int64(i + 1) * millisPerPoint + fromMs,
                        phase: phases[i]
                    )
                )
                runStart = i + 1
            }
        }
        if let last = intervals.last, last.to < toMs {
            intervals[intervals.count - 1] = PhaseInterval(from: last.from, to: toMs, phase: last.phase)
        }
        return intervals
    }

    private static func postProcessDeepIntervals(_ intervals: [PhaseInterval]) -> [PhaseInterval] {
        let converted = intervals.map { interval -> PhaseInterval in
            if interval.phase == .deep && interval.length < minDeepSleepMs {
                return PhaseInterval(from: interval.from, to: interval.to, phase: .light)
            }
            return interval
        }
        var result: [PhaseInterval] = []
        var lightStart: Int64 = 0
        for i in converted.indices {
            let current = converted[i]
            if current.phase == .light {
                let previous = i == 0 ? nil : converted[i - 1]
                let next = i == converted.count - 1 ? nil : converted[i + 1]
                if previous == nil || previous!.phase != .light {
                    lightStart = current.from
                }
                if next == nil || next!.phase != .light {
                    result.append(PhaseInterval(from: lightStart, to: current.to, phase: .light))
                }
            } else {
                result.append(current)
            }
        }
        return result
    }

    private static func detectRem(_ intervals: [PhaseInterval]) -> [Interval] {
        let minDeep = 10 * minuteMs
        let minLight = 15 * minuteMs
        let delay = 10 * minuteMs
        let step = 5 * minuteMs
        let maxLength = 50 * minuteMs
        var result: [Interval] = []
        var i = 1
        while i < intervals.count {
            defer { i += 1 }
            let previous = intervals[i - 1]
            if previous.phase != .deep || previous.length < minDeep { continue }
            let current = intervals[i]
            if current.phase != .light || current.length < minLight { continue }
            let start = current.from + delay
            let available = current.length - delay
            let end = start + min(available, min(maxLength, max(step, (((available / step) + 1) / 2) * step)))
            let earliest = intervals[0].from + 50 * minuteMs
            if earliest <= start {
                result.append(Interval(from: start, to: end))
            } else if end - earliest >= step {
                result.append(Interval(from: earliest, to: end))
            }
        }
        return result
    }

    private static func clearRecordOverlaps(_ events: AwakeEvents, _ fromMs: Int64, _ toMs: Int64) {
        let intervals = events.intervals()
        events.clear()
        let record = Interval(from: fromMs, to: toMs)
        for interval in intervals {
            guard let intersection = record.intersection(interval) else { continue }
            events.add(intersection.from, isStart: true)
            events.add(intersection.to, isStart: false)
        }
    }

    private static func mergeOverlaps(_ events: AwakeEvents, _ maxGapMs: Int64) {
        let intervals = events.intervals()
        if intervals.count <= 1 { return }
        events.clear()
        var merged: [Interval] = []
        var current = intervals[0]
        for i in 1..<intervals.count {
            let next = intervals[i]
            if next.from - current.to <= maxGapMs {
                current = Interval(from: current.from, to: next.to)
            } else {
                merged.append(current)
                current = next
            }
        }
        merged.append(current)
        for interval in merged {
            events.add(interval.from, isStart: true)
            events.add(interval.to, isStart: false)
        }
    }

    private static func clearRemAtAwake(_ rem: Interval, _ awake: [Interval]) -> [Interval] {
        var current = rem
        var last: Interval?
        var result: [Interval] = []
        for interval in awake {
            if current.to <= interval.from { break }
            if interval.intersection(current) == nil { continue }
            if interval.from <= current.from && interval.to >= current.to {
                last = Interval(from: 0, to: 0)
                break
            }
            if interval.from > current.from {
                if interval.to >= current.to {
                    last = Interval(from: current.from, to: interval.from)
                    break
                }
                result.append(Interval(from: current.from, to: interval.from))
            }
            if interval.length >= longAwakeMs {
                last = Interval(from: 0, to: 0)
                break
            }
            current = Interval(from: interval.to, to: current.to)
        }
        let remainder = last ?? current
        if remainder.length > 0 {
            result.append(remainder)
        }
        return result
    }

    private static func toStages(
        _ fromMs: Int64,
        _ toMs: Int64,
        _ base: [PhaseInterval],
        _ rem: [Interval],
        _ awake: [Interval]
    ) -> [SleepStage] {
        func clamp(_ value: Int64) -> Int64 { min(max(value, fromMs), toMs) }
        var boundaries: Set<Int64> = [fromMs, toMs]
        for interval in base {
            boundaries.insert(clamp(interval.from))
            boundaries.insert(clamp(interval.to))
        }
        for interval in rem {
            boundaries.insert(clamp(interval.from))
            boundaries.insert(clamp(interval.to))
        }
        for interval in awake {
            boundaries.insert(clamp(interval.from))
            boundaries.insert(clamp(interval.to))
        }
        let points = boundaries.sorted()
        var stages: [(type: SleepStageType, start: Int64, end: Int64)] = []
        var i = 0
        while i < points.count - 1 {
            defer { i += 1 }
            let start = points[i]
            let end = points[i + 1]
            let middle = (start + end) / 2
            let type: SleepStageType
            if awake.contains(where: { $0.from <= middle && middle < $0.to }) {
                type = .awake
            } else if rem.contains(where: { $0.from <= middle && middle < $0.to }) {
                type = .rem
            } else if let phase = base.first(where: { $0.from <= middle && middle < $0.to })?.phase {
                switch phase {
                case .deep: type = .deep
                case .light: type = .light
                case .broken: continue
                }
            } else {
                continue
            }
            if let previous = stages.last, previous.type == type, previous.end == start {
                stages[stages.count - 1] = (type, previous.start, end)
            } else {
                stages.append((type, start, end))
            }
        }
        return stages.map {
            SleepStage(
                type: $0.type,
                startDate: Date(timeIntervalSince1970: Double($0.start) / 1000.0),
                endDate: Date(timeIntervalSince1970: Double($0.end) / 1000.0)
            )
        }
    }
}
