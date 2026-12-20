import Foundation

final class SonarReceiver {
    static let framesBeforeChirp = 15
    static let framesDiscardedAfterChirp = 51

    let aggregator: LowLevelActivityAggregator

    private let consumer: FftSonarConsumer
    private let frameLength: Int
    private var frame: [Float]
    private var filled = 0
    private var framesSeen = 0
    private var signalBeforeChirp = 0.0
    private var signalAfterChirp = 0.0
    private var strengthFrames = 0

    init(sampleRate: Int, frameLength: Int = ChirpProducer.cycleLength) {
        self.frameLength = frameLength
        self.frame = [Float](repeating: 0.0, count: frameLength)
        self.consumer = FftSonarConsumer(sampleRate: sampleRate)
        self.aggregator = LowLevelActivityAggregator(sampleRate: sampleRate)
    }

    func process(_ samples: [Float]) {
        var offset = 0
        while offset < samples.count {
            let take = min(frameLength - filled, samples.count - offset)
            frame.replaceSubrange(filled..<(filled + take), with: samples[offset..<(offset + take)])
            filled += take
            offset += take
            if filled == frameLength {
                filled = 0
                handle(consumer.processAndGetResult(frame))
            }
        }
    }

    private func handle(_ result: FftSonarConsumer.ConsumerResult) {
        framesSeen += 1
        if framesSeen <= Self.framesBeforeChirp {
            signalBeforeChirp += result.signal
            return
        }
        if framesSeen <= Self.framesBeforeChirp + Self.framesDiscardedAfterChirp {
            return
        }
        if strengthFrames < 60 {
            signalAfterChirp += result.signal
            strengthFrames += 1
        } else if strengthFrames == 60 {
            let before = signalBeforeChirp / 15.0
            let after = signalAfterChirp / 60.0
            print("[SleepTracker] Sonar signal before chirp \(before) / after \(after), strength \(after / before)")
            strengthFrames = 61
        }
        _ = aggregator.update(result.activity)
    }

    func discardPartialFrame() {
        filled = 0
    }
}
