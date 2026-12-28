import Foundation
import Combine
import CoreMotion
import BackgroundTasks
import SwiftData
import AVFoundation
import UIKit

/// Manages sleep tracking on iOS supporting both Sonar (Contactless) and
/// Accelerometer (Mattress) tracking modes.
class SleepTrackerService: ObservableObject {

    static let bgTaskId = "app.opensleep.sleepanalysis"
    private static let trackingModeKey = "tracking_sensor_mode"

    @MainActor @Published var isTracking = false
    @MainActor @Published var activeSession: SleepSession?
    @MainActor @Published var currentStage: SleepStageType = .light
    @MainActor @Published var trackingMode: TrackingSensorMode = .accelerometer

    private let motionManager = CMMotionManager()
    private let analyzer = SleepStageAnalyzer()
    private var modelContext: ModelContext?

    // Audio / Sonar components
    private var audioEngine: AVAudioEngine?
    private var audioSourceNode: AVAudioSourceNode?
    private let audioRebuildQueue = DispatchQueue(label: "app.opensleep.audioRebuild", qos: .userInitiated)
    private let sonarLock = NSLock()
    private var sonarReceiver: SonarReceiver?
    private var pendingSonarSamples = 0
    private let sonarOutputGain: Float = 1.0

    private let analysisQueue = DispatchQueue(label: "app.opensleep.analysisQueue", qos: .userInitiated)
    private var motionOpQueue: OperationQueue?
    private var interruptionObserver: AnyObject?
    private var routeChangeObserver: AnyObject?
    private var mediaResetObserver: AnyObject?

    // Timers
    private let sampleInterval: TimeInterval = 0.05 // ~20 Hz
    private var stageFlushTimer: DispatchSourceTimer?
    private var sonarPollTimer: DispatchSourceTimer?

    init() {
        if let savedMode = UserDefaults.standard.string(forKey: Self.trackingModeKey),
           let mode = TrackingSensorMode(rawValue: savedMode) {
            self.trackingMode = mode
        } else {
            self.trackingMode = .accelerometer
        }
        registerBackgroundTask()
    }

    @MainActor
    func setTrackingMode(_ mode: TrackingSensorMode) {
        self.trackingMode = mode
        UserDefaults.standard.set(mode.rawValue, forKey: Self.trackingModeKey)
    }

    @MainActor
    func configure(modelContext: ModelContext) {
        self.modelContext = modelContext
        guard !isTracking else { return }

        let descriptor = FetchDescriptor<SleepSession>()
        if let sessions = try? modelContext.fetch(descriptor) {
            let orphaned = sessions.filter { $0.endDate == nil }
            if !orphaned.isEmpty {
                for session in orphaned {
                    print("[SleepTracker] Found orphaned active session: \(session.id). Closing it.")
                    session.endDate = session.stages.map(\.endDate).max() ?? session.startDate
                }
                try? modelContext.save()
            }
        }
    }

    /// Request required sensor permissions
    func requestPermissions() {
        AVAudioApplication.requestRecordPermission { granted in
            print("[SleepTracker] Microphone permission granted: \(granted)")
        }
        if !motionManager.isAccelerometerAvailable {
            print("[SleepTracker] WARNING: Accelerometer is not available on this device.")
        }
    }

    @MainActor
    func startTracking() {
        #if DEBUG
        // Here and not at launch, so a night started from the app's icon is logged too.
        DebugCapture.start()
        #endif
        print("[SleepTracker] startTracking() called. mode=\(trackingMode), isTracking=\(isTracking)")
        guard !isTracking else { return }

        // Create and persist new SleepSession
        let session = SleepSession(startDate: Date())
        modelContext?.insert(session)
        try? modelContext?.save()
        activeSession = session
        currentStage = .light
        print("[SleepTracker] Created new SleepSession: \(session.id)")

        let sessionStart = session.startDate
        analysisQueue.sync { [weak self] in
            self?.analyzer.start(sessionStart: sessionStart)
        }
        isTracking = true

        let activeMode = self.trackingMode
        if activeMode == .sonar {
            startSonarTracking()
        } else {
            startAccelerometerTracking()
        }

        setupLifecycleObservers()

        // Periodic 30-second stage flush to SwiftData
        let flush = DispatchSource.makeTimerSource(queue: analysisQueue)
        flush.schedule(deadline: .now() + 30, repeating: 30)
        flush.setEventHandler { [weak self] in
            DispatchQueue.main.async { self?.flushStages() }
        }
        flush.resume()
        stageFlushTimer = flush

        scheduleBackgroundTask()
    }

    @MainActor
    func stopTracking() {
        print("[SleepTracker] stopTracking() called. isTracking=\(isTracking)")
        guard isTracking else { return }
        isTracking = false

        // Remove observers immediately so no further audio or lifecycle events fire
        removeLifecycleObservers()

        // Stop motion sensors and timers
        motionManager.stopAccelerometerUpdates()
        motionOpQueue = nil
        stageFlushTimer?.cancel(); stageFlushTimer = nil
        sonarPollTimer?.cancel(); sonarPollTimer = nil

        // Teardown audio engine and deactivate session asynchronously on the rebuild queue
        audioRebuildQueue.async { [weak self] in
            self?.teardownAudioEngine()
        }

        guard let session = activeSession else { return }
        let endDate = Date()
        session.endDate = endDate
        let startDate = session.startDate
        let analyzer = self.analyzer
        let modelContext = self.modelContext

        print("[SleepTracker] Computing final 4-phase stages for session: \(session.id)")
        let stages = analyzer.computeStages(sleepStart: startDate, end: endDate)
        if !stages.isEmpty {
            session.stages = stages
        }
        try? modelContext?.save()
        print("[SleepTracker] Saved \(stages.count) final stages to session.")

        // Sync with HealthKit if available
        Task {
            let hk = HealthKitManager()
            if hk.isAvailable {
                _ = await hk.writeSleepSession(session)
            }
        }

        activeSession = nil
    }

    // MARK: - Accelerometer Mode

    private func startAccelerometerTracking() {
        analyzer.sensorMode = .accelerometer
        guard motionManager.isAccelerometerAvailable else {
            print("[SleepTracker] Accelerometer not available.")
            return
        }

        // Start silent audio keep-alive so iOS keeps CMMotionManager alive in background
        setupAudioSession(category: .playback, mode: .default, options: [.mixWithOthers])
        startSilentAudioEngine()

        let queue = OperationQueue()
        queue.name = "app.opensleep.motionQueue"
        queue.maxConcurrentOperationCount = 1
        motionOpQueue = queue

        motionManager.accelerometerUpdateInterval = sampleInterval
        motionManager.startAccelerometerUpdates(to: queue) { [weak self] data, _ in
            guard let self, let data else { return }
            let x = data.acceleration.x * 9.80665
            let y = data.acceleration.y * 9.80665
            let z = data.acceleration.z * 9.80665
            let timestamp = Date(timeIntervalSinceNow: data.timestamp - ProcessInfo.processInfo.systemUptime)

            self.analysisQueue.async {
                self.analyzer.addSample(timestamp: timestamp, x: x, y: y, z: z)
                let liveStage = self.analyzer.currentStage
                DispatchQueue.main.async {
                    if self.currentStage != liveStage {
                        self.currentStage = liveStage
                    }
                }
            }
        }
    }

    // MARK: - Sonar Mode

    private func startSonarTracking() {
        analyzer.sensorMode = .sonar
        setupAudioSession(category: .playAndRecord, mode: .measurement, options: [.mixWithOthers, .allowBluetoothHFP, .defaultToSpeaker])
        buildAndStartSonarEngine()

        if motionManager.isAccelerometerAvailable {
            let queue = OperationQueue()
            queue.name = "app.opensleep.motionQueue"
            queue.maxConcurrentOperationCount = 1
            motionOpQueue = queue
            motionManager.accelerometerUpdateInterval = 0.25
            motionManager.startAccelerometerUpdates(to: queue) { [weak self] data, _ in
                guard let self, let data else { return }
                let x = data.acceleration.x * 9.80665
                let y = data.acceleration.y * 9.80665
                let z = data.acceleration.z * 9.80665
                let timestamp = Date(timeIntervalSinceNow: data.timestamp - ProcessInfo.processInfo.systemUptime)
                self.analysisQueue.async {
                    self.analyzer.addSample(timestamp: timestamp, x: x, y: y, z: z)
                }
            }
        }

        // 10-second sonar epoch aggregator timer
        let pollTimer = DispatchSource.makeTimerSource(queue: analysisQueue)
        pollTimer.schedule(deadline: .now() + 10.0, repeating: 10.0)
        pollTimer.setEventHandler { [weak self] in
            guard let self else { return }
            self.sonarLock.lock()
            let receiver = self.sonarReceiver
            self.sonarLock.unlock()
            let act = receiver?.aggregator.getAggregatedActivity() ?? HypnogramEngine.missingValue
            let now = Date()
            self.analyzer.addSonarSample(timestamp: now, activity: act)
            let liveStage = self.analyzer.currentStage
            DispatchQueue.main.async {
                if self.currentStage != liveStage {
                    self.currentStage = liveStage
                }
            }
        }
        pollTimer.resume()
        sonarPollTimer = pollTimer
    }

    private func buildAndStartSonarEngine() {
        audioRebuildQueue.async { [weak self] in
            guard let self, self.isTracking else {
                print("[SleepTracker] Sonar engine build aborted: tracking inactive.")
                return
            }
            self.teardownAudioEngine()
            guard self.isTracking else { return }

            let engine = AVAudioEngine()
            self.audioEngine = engine

            let inputNode = engine.inputNode
            let recordingFormat = inputNode.outputFormat(forBus: 0)
            guard recordingFormat.sampleRate > 0 else {
                print("[SleepTracker] Invalid input format, skipping sonar engine start.")
                return
            }

            let actualRate = Int(recordingFormat.sampleRate)
            let chirp = ChirpProducer(sampleRate: actualRate)
            let receiver = SonarReceiver(sampleRate: actualRate)
            self.sonarLock.lock()
            self.sonarReceiver = receiver
            self.pendingSonarSamples = 0
            self.sonarLock.unlock()
            print("[SleepTracker] Sonar audio engine configured at \(actualRate) Hz")

            let maxPendingSamples = actualRate * 2
            let analysisQueue = self.analysisQueue
            inputNode.installTap(onBus: 0, bufferSize: 4096, format: recordingFormat) { [weak self] buffer, _ in
                guard let self, let channelData = buffer.floatChannelData?[0] else { return }
                let count = Int(buffer.frameLength)
                guard count > 0 else { return }

                self.sonarLock.lock()
                let isCurrent = self.sonarReceiver === receiver
                let overloaded = self.pendingSonarSamples > maxPendingSamples
                if isCurrent && !overloaded { self.pendingSonarSamples += count }
                self.sonarLock.unlock()

                guard isCurrent else { return }
                if overloaded {
                    analysisQueue.async { receiver.discardPartialFrame() }
                    return
                }
                let samples = Array(UnsafeBufferPointer(start: channelData, count: count))
                analysisQueue.async { [weak self] in
                    receiver.process(samples)
                    guard let self else { return }
                    self.sonarLock.lock()
                    if self.sonarReceiver === receiver { self.pendingSonarSamples -= count }
                    self.sonarLock.unlock()
                }
            }

            let cycleData = chirp.cycleData
            let cycleCount = cycleData.count
            var cycleIndex = 0
            var silentFrames = SonarReceiver.framesBeforeChirp * cycleCount
            let gain = self.sonarOutputGain

            let sourceNode = AVAudioSourceNode { (_, _, frameCount, audioBufferList) -> OSStatus in
                let abl = UnsafeMutableAudioBufferListPointer(audioBufferList)
                let frames = Int(frameCount)
                if silentFrames > 0 {
                    silentFrames -= frames
                    for buffer in abl {
                        guard let ptr = buffer.mData?.assumingMemoryBound(to: Float.self) else { continue }
                        for frame in 0..<frames {
                            ptr[frame] = 0.0
                        }
                    }
                    return noErr
                }
                for buffer in abl {
                    guard let ptr = buffer.mData?.assumingMemoryBound(to: Float.self) else { continue }
                    var index = cycleIndex
                    for frame in 0..<frames {
                        ptr[frame] = cycleData[index] * gain
                        index += 1
                        if index == cycleCount { index = 0 }
                    }
                }
                cycleIndex = (cycleIndex + frames) % cycleCount
                return noErr
            }
            self.audioSourceNode = sourceNode
            engine.attach(sourceNode)

            guard let playFormat = AVAudioFormat(standardFormatWithSampleRate: Double(actualRate), channels: 1) else { return }
            engine.connect(sourceNode, to: engine.mainMixerNode, format: playFormat)

            guard self.isTracking else {
                self.teardownAudioEngine()
                return
            }

            do {
                try AVAudioSession.sharedInstance().setActive(true)
                try engine.start()
                print("[SleepTracker] Sonar audio engine started successfully.")
            } catch {
                print("[SleepTracker] Failed to start sonar audio engine: \(error)")
                self.teardownAudioEngine()
            }
        }
    }

    // MARK: - Silent Audio (Accelerometer Background Keep-Alive)

    private func startSilentAudioEngine() {
        audioRebuildQueue.async { [weak self] in
            guard let self, self.isTracking else {
                return
            }
            self.teardownAudioEngine()
            guard self.isTracking else { return }

            let engine = AVAudioEngine()
            self.audioEngine = engine

            let sourceNode = AVAudioSourceNode { [weak self] (_, _, frameCount, audioBufferList) -> OSStatus in
                guard let self, self.isTracking else { return noErr }
                let abl = UnsafeMutableAudioBufferListPointer(audioBufferList)
                for buffer in abl {
                    if let ptr = buffer.mData?.assumingMemoryBound(to: Float.self) {
                        for frame in 0..<Int(frameCount) { ptr[frame] = 0.0 }
                    }
                }
                return noErr
            }
            self.audioSourceNode = sourceNode
            engine.attach(sourceNode)

            let format = AVAudioFormat(standardFormatWithSampleRate: 44100, channels: 1)!
            engine.connect(sourceNode, to: engine.mainMixerNode, format: format)

            guard self.isTracking else {
                self.teardownAudioEngine()
                return
            }

            do {
                try AVAudioSession.sharedInstance().setActive(true)
                try engine.start()
                print("[SleepTracker] Silent keep-alive audio engine started.")
            } catch {
                print("[SleepTracker] Failed to start silent audio: \(error)")
                self.teardownAudioEngine()
            }
        }
    }

    private func setupAudioSession(category: AVAudioSession.Category, mode: AVAudioSession.Mode, options: AVAudioSession.CategoryOptions) {
        do {
            let session = AVAudioSession.sharedInstance()
            try session.setCategory(category, mode: mode, options: options)
            try session.setActive(true)
        } catch {
            print("[SleepTracker] Failed to configure AVAudioSession: \(error)")
        }

        // Clean up any existing session observers before adding new ones
        if let obs = interruptionObserver { NotificationCenter.default.removeObserver(obs); interruptionObserver = nil }
        if let obs = routeChangeObserver { NotificationCenter.default.removeObserver(obs); routeChangeObserver = nil }
        if let obs = mediaResetObserver { NotificationCenter.default.removeObserver(obs); mediaResetObserver = nil }

        interruptionObserver = NotificationCenter.default.addObserver(
            forName: AVAudioSession.interruptionNotification,
            object: nil,
            queue: nil
        ) { [weak self] notification in
            self?.handleAudioInterruption(notification)
        }

        routeChangeObserver = NotificationCenter.default.addObserver(
            forName: AVAudioSession.routeChangeNotification,
            object: nil,
            queue: nil
        ) { [weak self] notification in
            self?.handleAudioRouteChange(notification)
        }

        mediaResetObserver = NotificationCenter.default.addObserver(
            forName: AVAudioSession.mediaServicesWereResetNotification,
            object: nil,
            queue: nil
        ) { [weak self] _ in
            self?.restartAudio()
        }
    }

    private func teardownAudioEngine() {
        if let engine = audioEngine {
            if engine.isRunning {
                engine.stop()
            }
            if trackingMode == .sonar {
                engine.inputNode.removeTap(onBus: 0)
            }
            if let node = audioSourceNode {
                engine.disconnectNodeOutput(node)
                engine.detach(node)
            }
            engine.reset()
        }
        audioSourceNode = nil
        audioEngine = nil
        sonarLock.lock()
        sonarReceiver = nil
        pendingSonarSamples = 0
        sonarLock.unlock()

        do {
            try AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
        } catch {
            print("[SleepTracker] Deactivating AVAudioSession: \(error)")
        }
    }

    private func handleAudioInterruption(_ notification: Notification) {
        guard let userInfo = notification.userInfo,
              let typeValue = userInfo[AVAudioSessionInterruptionTypeKey] as? UInt,
              let type = AVAudioSession.InterruptionType(rawValue: typeValue) else { return }

        print("[SleepTracker] \(Date()) audio interruption type=\(typeValue)")
        if type == .ended {
            restartAudio()
        }
    }

    private func restartAudio() {
        DispatchQueue.main.async { [weak self] in
            guard let self, self.isTracking else { return }
            print("[SleepTracker] \(Date()) restarting audio")
            if self.trackingMode == .sonar {
                self.buildAndStartSonarEngine()
            } else {
                self.startSilentAudioEngine()
            }
        }
    }

    private func handleAudioRouteChange(_ notification: Notification) {
        guard let userInfo = notification.userInfo,
              let reasonValue = userInfo[AVAudioSessionRouteChangeReasonKey] as? UInt,
              let reason = AVAudioSession.RouteChangeReason(rawValue: reasonValue) else { return }

        // Only handle hardware device changes (e.g. headphones plugged or unplugged)
        // Never handle categoryChange or routeConfigurationChange which we trigger ourselves
        guard reason == .newDeviceAvailable || reason == .oldDeviceUnavailable else { return }

        audioRebuildQueue.async { [weak self] in
            guard let self, self.isTracking else { return }
            if self.trackingMode == .sonar {
                self.buildAndStartSonarEngine()
            } else {
                self.startSilentAudioEngine()
            }
        }
    }

    // MARK: - Lifecycle & Observers

    private func setupLifecycleObservers() {}

    private func removeLifecycleObservers() {
        if let obs = interruptionObserver { NotificationCenter.default.removeObserver(obs); interruptionObserver = nil }
        if let obs = routeChangeObserver { NotificationCenter.default.removeObserver(obs); routeChangeObserver = nil }
        if let obs = mediaResetObserver { NotificationCenter.default.removeObserver(obs); mediaResetObserver = nil }
    }

    // MARK: - Stage Flushing & Awake

    @MainActor
    private func flushStages() {
        guard let session = activeSession else { return }
        let startDate = session.startDate
        let analyzer = self.analyzer
        let modelContext = self.modelContext
        let capturedSession = self.activeSession

        analysisQueue.async {
            let stages = analyzer.computeStages(sleepStart: startDate)
            #if DEBUG
            DebugCapture.writeSnapshot(analyzer.debugSnapshot())
            #endif
            DispatchQueue.main.async {
                if let active = capturedSession, !stages.isEmpty {
                    active.stages = stages
                    try? modelContext?.save()
                }
            }
        }
        if isTracking { scheduleBackgroundTask() }
    }

    // MARK: - Background Tasks

    private func registerBackgroundTask() {
        BGTaskScheduler.shared.register(forTaskWithIdentifier: Self.bgTaskId, using: nil) { [weak self] task in
            self?.handleBackgroundTask(task)
        }
    }

    private func scheduleBackgroundTask() {
        let request = BGProcessingTaskRequest(identifier: Self.bgTaskId)
        request.requiresNetworkConnectivity = false
        request.requiresExternalPower = false
        request.earliestBeginDate = Date(timeIntervalSinceNow: 15 * 60)
        try? BGTaskScheduler.shared.submit(request)
    }

    private func handleBackgroundTask(_ task: BGTask) {
        scheduleBackgroundTask()
        task.expirationHandler = { [weak self] in
            Task { @MainActor in
                self?.flushStages()
                task.setTaskCompleted(success: true)
            }
        }
        Task { @MainActor in
            self.flushStages()
            task.setTaskCompleted(success: true)
        }
    }
}
