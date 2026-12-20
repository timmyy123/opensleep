import Foundation

final class ChirpProducer {
    static let cycleLength = 8192
    static let minimumSampleRate = 44_100
    static let frequencyFrom = 18000
    static let frequencyTo = 22000

    let sampleRate: Double
    let cycleData: [Float]

    init(sampleRate: Int) {
        self.sampleRate = Double(sampleRate)
        var cycle = [Float](repeating: 0.0, count: Self.cycleLength)

        if sampleRate >= Self.minimumSampleRate {
            for i in 0..<Self.cycleLength {
                let d = Double(i)
                let frequency = Double((Self.frequencyTo - Self.frequencyFrom) * i) / 8191.0 + Double(Self.frequencyFrom)
                cycle[i] = Float(cos(d * 6.283185307179586 * frequency / Double(sampleRate)) * sin(3.141592653589793 * d / 8192.0))
            }
        } else {
            print("[SleepTracker] Sonar disabled: sample rate \(sampleRate) Hz is too low for an ultrasonic chirp.")
        }
        self.cycleData = cycle
    }
}
