import Foundation
import Combine
import OSLog

#if canImport(LiteRTLM)
import LiteRTLM
import LlamaCppRuntime
#endif

enum LiteRtState: Equatable {
    case unloaded
    case loading
    case ready
    case error(String)
}

#if canImport(LiteRTLM)
/// The sleep coach's downloaded models: .litertlm files on LiteRT-LM and .gguf files on LLM Hub's llama.cpp.
/// One is loaded at a time.
class LiteRtManager: ObservableObject {

    @MainActor @Published var state: LiteRtState = .unloaded

    private enum Loaded {
        case liteRt(Engine)
        case gguf(GgufChatFormat, contextSize: Int, flashStreaming: Bool)
    }

    /// What a load depends on: any change needs a new one.
    private struct Request: Equatable {
        let path: String
        let contextSize: Int
        let gpuLayers: Int?
        let flashStreaming: Bool
    }

    private var loaded: Loaded?
    private var current: Request?
    private var replyTask: Task<Void, Never>?
    /// Counts unloads, so a load that was overtaken by one does not come back as ready.
    private var unloads = 0
    /// Whether llama.cpp was started. Its first use compiles its GPU code, which can take longer than the 10 seconds
    /// iOS gives an app that is going to the background, so nothing but loading a .gguf file may start it.
    private var usesLlamaCpp = false

    /// `gpuLayers` (nil for all) and `flashStreaming` (for a mixture-of-experts model) apply to .gguf files.
    @MainActor
    func loadModel(at path: String, contextSize: Int, gpuLayers: Int? = nil, flashStreaming: Bool = true) async {
        let request = Request(path: path, contextSize: contextSize, gpuLayers: gpuLayers, flashStreaming: flashStreaming)
        if current == request, state == .ready { return }

        await unload()
        let unloadsBefore = unloads
        state = .loading
        if path.lowercased().hasSuffix(".gguf") { usesLlamaCpp = true }

        do {
            let model: Loaded = path.lowercased().hasSuffix(".gguf")
                ? try await Self.loadGguf(request)
                : .liteRt(try await Self.loadLiteRt(path, contextSize: contextSize))
            guard unloads == unloadsBefore else { return }
            loaded = model
            current = request
            state = .ready
        } catch {
            guard unloads == unloadsBefore else { return }
            state = .error(error.localizedDescription)
        }
    }

    private static func loadLiteRt(_ path: String, contextSize: Int) async throws -> Engine {
        #if DEBUG
        ExperimentalFlags.enableBenchmark = true
        #endif
        let info = ModelInfo(modelPath: path)
        let supportsSpeculative = info?.llm?.hasSpeculativeDecodingSupport() == true
        let largestContext = info?.maxContextTokens() ?? 0

        let config = try EngineConfig(
            modelPath: path,
            backend: .gpu,
            visionBackend: nil,
            audioBackend: nil,
            maxNumTokens: largestContext > 0 ? min(contextSize, largestContext) : contextSize,
            // LiteRT-LM keeps its cache beside the model unless told otherwise, and LLM Hub's folder is only read.
            cacheDir: LlmHubModels.owns(path) ? try sharedModelCache().path : nil,
            speculativeDecodingConfig: SpeculativeDecodingConfig(mode: supportsSpeculative ? .on : .off)
        )
        let engine = Engine(engineConfig: config)
        try await engine.initialize()
        return engine
    }

    private static func sharedModelCache() throws -> URL {
        let folder = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("LiteRTLM", isDirectory: true)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        return folder
    }

    private static func loadGguf(_ request: Request) async throws -> Loaded {
        let file = URL(fileURLWithPath: request.path)
        // Reading a header walks the whole vocabulary, so not on the main thread.
        let (isMoe, layers, largestContext) = await Task.detached {
            (GGUFLayerLimits.isMoe(file), GGUFLayerLimits.read(from: file), GGUFLayerLimits.readContextLength(from: file))
        }.value
        let size = min(request.contextSize, largestContext ?? request.contextSize)
        // As in LLM Hub: flash streaming reads the prompt on the GPU and writes the reply on the CPU, with no layers on
        // the GPU.
        let flashStreaming = isMoe && request.flashStreaming
        let allLayers = layers ?? GGUFLayerLimits.unknown
        // The first use starts the engine: not on the main thread.
        try await Task.detached { DirectLlamaCppBackend.shared }.value.load(
            path: request.path, projector: nil, contextSize: size,
            gpuLayers: flashStreaming ? 0 : min(request.gpuLayers ?? allLayers, allLayers),
            flashStreaming: flashStreaming, gpuPrefill: true
        )
        // LLM Hub's folder carries the model's name; the file's own name can be a different one.
        let name = file.deletingLastPathComponent().lastPathComponent + " " + file.deletingPathExtension().lastPathComponent
        return .gguf(GgufChatFormat(modelName: name), contextSize: size, flashStreaming: flashStreaming)
    }

    /// Streams the reply written so far, without the model's reasoning: each value replaces the one before.
    @MainActor
    func sendMessage(
        history: [(role: ChatRole, content: String)],
        newMessage: String,
        systemPrompt: String
    ) -> AsyncStream<String> {
        AsyncStream { continuation in
            replyTask = Task {
                var raw = ""
                do {
                    switch loaded {
                    case .liteRt(let engine):
                        let initialMessages = history.map { Message($0.content, role: $0.role == .user ? .user : .model) }
                        let sysMsg = systemPrompt.isEmpty ? nil : Message(systemPrompt, role: .system)
                        let convConfig = ConversationConfig(systemMessage: sysMsg, initialMessages: initialMessages)
                        let conversation = try await engine.createConversation(with: convConfig)
                        for try await chunk in conversation.sendMessageStream(Message(newMessage)) {
                            try Task.checkCancellation()
                            raw += chunk.toString
                            continuation.yield(ReplyCleaner.answer(in: raw))
                        }
                        // Only measured in a debug build.
                        if let info = try? conversation.getBenchmarkInfo() {
                            Self.logSpeed(prefill: info.lastPrefillTokensPerSecond, decode: info.lastDecodeTokensPerSecond)
                        }
                    case .gguf(let format, let contextSize, let flashStreaming):
                        let turns = [GgufChatFormat.Turn(role: .system, text: systemPrompt)]
                            + history.map { .init(role: $0.role == .user ? .user : .assistant, text: $0.content) }
                            + [.init(role: .user, text: newMessage)]
                        let prompt = await Self.prompt(turns, format: format)
                        // An opened "<think>" belongs to the prompt, so the reply only has its end.
                        let opening = prompt.hasSuffix("<think>") ? "<think>" : ""
                        let stream = await DirectLlamaCppBackend.shared.stream(
                            prompt: prompt, maxTokens: contextSize, temperature: 0.7, topK: 40, topP: 0.9,
                            stopSequences: format.stopSequences, renderSpecialTokens: true
                        )
                        var decode = 0.0
                        for try await update in stream {
                            try Task.checkCancellation()
                            raw = opening + update.text
                            decode = update.tokensPerSecond
                            continuation.yield(ReplyCleaner.answer(in: raw))
                        }
                        let runtime = DirectLlamaCppBackend.shared
                        if let read = flashStreaming ? await runtime.lastFlashPrompt : await runtime.lastPrompt {
                            Self.logSpeed(prefill: Double(read.tokens) / max(read.seconds, 0.001), decode: decode)
                        }
                    case nil:
                        break
                    }
                    continuation.yield(ReplyCleaner.finish(raw))
                } catch is CancellationError {
                    // The model was unloaded; what it wrote stays.
                } catch {
                    let answer = ReplyCleaner.finish(raw)
                    continuation.yield((answer.isEmpty ? "" : answer + "\n\n") + "[Error: \(error.localizedDescription)]")
                }
                continuation.finish()
            }
        }
    }

    /// For benchmarks, in debug builds only.
    private static func logSpeed(prefill: Double, decode: Double) {
        #if DEBUG
        Logger(subsystem: "tech.opensleep", category: "speed")
            .notice("prefill \(prefill, format: .fixed(precision: 1), privacy: .public) tok/s, decode \(decode, format: .fixed(precision: 1), privacy: .public) tok/s")
        #endif
    }

    private static func prompt(_ turns: [GgufChatFormat.Turn], format: GgufChatFormat) async -> String {
        if let prompt = format.prompt(turns) { return prompt }
        let templated = await DirectLlamaCppBackend.shared.applyChatTemplate(turns: turns.map { ($0.role.rawValue, $0.text) })
        return format.finishTemplate(templated, turns)
    }

    @MainActor
    func isLoaded() -> Bool { state == .ready }

    @MainActor
    func unload() async {
        unloads += 1
        replyTask?.cancel()
        replyTask = nil
        loaded = nil
        current = nil
        state = .unloaded
        if usesLlamaCpp { await Task.detached { await DirectLlamaCppBackend.shared.unload() }.value }
    }
}
#else
// Graceful fallback mock if SPM dependency is not yet added in Xcode
class LiteRtManager: ObservableObject {

    @MainActor @Published var state: LiteRtState = .unloaded
    private var currentPath: String?

    @MainActor
    func loadModel(at path: String, contextSize: Int, gpuLayers: Int? = nil, flashStreaming: Bool = true) async {
        if currentPath == path, state == .ready { return }
        state = .loading
        try? await Task.sleep(nanoseconds: 1_000_000_000) // simulated load time
        currentPath = path
        state = .ready
    }

    @MainActor
    func sendMessage(
        history: [(role: ChatRole, content: String)],
        newMessage: String,
        systemPrompt: String
    ) -> AsyncStream<String> {
        AsyncStream { continuation in
            Task {
                try? await Task.sleep(nanoseconds: 500_000_000)
                let sampleChunks = [
                    "Isso é uma simulação de resposta porque a dependência do framework LiteRT-LM ainda não foi adicionada no Xcode.\n\n",
                    "Por favor, siga estas etapas para adicionar o pacote real:\n",
                    "1. No Xcode, selecione **File > Add Package Dependencies...**\n",
                    "2. Insira a URL: `https://github.com/google-ai-edge/LiteRT-LM`\n",
                    "3. Selecione o produto **LiteRTLM** e adicione-o ao seu target **opensleep**."
                ]
                var text = ""
                for chunk in sampleChunks {
                    text += chunk
                    continuation.yield(text)
                    try? await Task.sleep(nanoseconds: 100_000_000)
                }
                continuation.finish()
            }
        }
    }

    @MainActor
    func isLoaded() -> Bool { state == .ready }
    @MainActor
    func unload() async {
        currentPath = nil
        state = .unloaded
    }
}
#endif
