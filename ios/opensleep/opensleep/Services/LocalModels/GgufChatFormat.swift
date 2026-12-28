import Foundation

/// How a GGUF model reads a conversation, following LLM Hub's formats. Most models use the chat template inside the
/// file, which llama.cpp applies; the ones here have a format llama.cpp does not know, or a switch for their reasoning.
/// The sleep coach answers directly, so reasoning is off where a model allows it.
nonisolated enum GgufChatFormat: Equatable, Sendable {
    /// The template in the file. `reasons`: the model always thinks first, so its turn is opened with "<think>".
    case template(reasons: Bool)
    case lfm3
    case granite42
    case gemma4(emptyThought: Bool)
    case gptOss
    case museGlimmer
    case museGlimmer15
    case mistral5
    case inkling
    case phi4

    struct Turn: Equatable, Sendable {
        enum Role: String, Sendable { case system, user, assistant }
        let role: Role
        let text: String
    }

    init(modelName: String) {
        // Names come from LLM Hub ("LFM-2.5 2.6B") or from the file ("LFM2.5-2.6B-Q4_0").
        let name = modelName.lowercased().replacingOccurrences(of: "[ _]", with: "-", options: .regularExpression)
        func has(_ parts: String...) -> Bool { parts.contains { name.contains($0) } }
        if has("muse-glimmer-1.5") { self = .museGlimmer15 }
        else if has("muse-glimmer") { self = .museGlimmer }
        else if has("granite-4.2") { self = .granite42 }
        else if has("gemma-4") { self = .gemma4(emptyThought: has("26b-a4b", "31b")) }
        else if has("lfm3", "lfm-3") { self = .lfm3 }
        else if has("inkling") { self = .inkling }
        else if has("mistral-5-nano", "nemochonk") { self = .mistral5 }
        else if has("gpt-oss") { self = .gptOss }
        else if has("phi-4", "phi4") { self = .phi4 }
        else {
            let lfm25 = has("lfm2.5", "lfm-2.5")
            self = .template(reasons: lfm25 && has("8b-a1b", "24b-a2b", "-2.6b", "thinking"))
        }
    }

    /// Text that ends the reply, beside the file's own end tokens.
    var stopSequences: [String] {
        switch self {
        case .phi4: ["<|end|>", "<|user|>", "<|system|>"]
        case .museGlimmer, .museGlimmer15: ["<|eot|>"]
        case .gemma4: ["<turn|>"]
        case .template, .lfm3, .granite42: ["<|im_end|>", "<|im_start|>"]
        case .gptOss, .mistral5, .inkling: []
        }
    }

    /// The whole prompt, up to where the model writes. Nil when the file's own template writes it.
    func prompt(_ turns: [Turn], today: Date = Date()) -> String? {
        let turns = turns
            .map { Turn(role: $0.role, text: $0.text.trimmingCharacters(in: .whitespacesAndNewlines)) }
            .filter { !$0.text.isEmpty }
        let system = turns.filter { $0.role == .system }.map(\.text).joined(separator: "\n\n")
        let chat = turns.filter { $0.role != .system }

        switch self {
        case .template:
            return nil

        case .lfm3:
            // The template writes the start token itself, and an empty think block turns reasoning off.
            return "<|startoftext|>" + Self.chatML(system: system, chat: chat, replyPrefix: "<think></think>")

        case .granite42:
            return Self.chatML(system: system, chat: chat, replyPrefix: "<think></think>")

        case .gemma4(let emptyThought):
            var text = system.isEmpty ? "" : "<|turn>system\n\(system)<turn|>\n"
            for turn in chat {
                text += "<|turn>\(turn.role == .user ? "user" : "model")\n\(turn.text)<turn|>\n"
            }
            // The larger models answer directly only after an empty thought.
            return text + "<|turn>model\n" + (emptyThought ? "<|channel>thought\n<channel|>" : "")

        case .gptOss:
            var text = "<|start|>system<|message|>You are ChatGPT, a large language model trained by OpenAI.\n"
                + "Knowledge cutoff: 2024-06\nCurrent date: \(Self.isoDate(today))\n\nReasoning: low\n\n"
                + "# Valid channels: analysis, commentary, final. Channel must be included for every message.<|end|>"
            if !system.isEmpty { text += "<|start|>developer<|message|># Instructions\n\n\(system)<|end|>" }
            for turn in chat {
                text += turn.role == .user
                    ? "<|start|>user<|message|>\(turn.text)<|end|>"
                    : "<|start|>assistant<|channel|>final<|message|>\(turn.text)<|end|>"
            }
            return text + "<|start|>assistant<|channel|>analysis<|message|><|end|><|start|>assistant<|channel|>final<|message|>"

        case .museGlimmer:
            return "<|begin_of_text|><|start|>system<|message|>\(system)\nKnowledge cutoff: 2026-01-04.\n"
                + "Current date: \(Self.isoDate(today)).\n\nReasoning strength: low.\n\n# Valid recipients: \"user\".<|eot|>"
                + Self.muse(chat) { $0 }

        case .museGlimmer15:
            // The template breaks "<|" in message text, so typed text can't be read as one of the model's own tokens.
            func escape(_ text: String) -> String { text.replacingOccurrences(of: "<|", with: "< |") }
            let parts = [
                "You are an open source large language model trained by Meta Superintelligence Labs",
                "Knowledge cutoff: 2026-02-28.",
                "Current date: \(Self.isoDate(today)).",
                escape(system),
                "Reasoning strength: 8.",
                "Use the appropriate recipient for each message:\n\n- \"user\": messages that end the assistant turn, such as "
                    + "a completed response or clarification question that waits for the user's reply; do not use for "
                    + "pre-tool updates or partial responses.\n\n# Valid recipients: \"user\".",
            ]
            return "<|start|>system<|message|>" + parts.filter { !$0.isEmpty }.joined(separator: "\n\n") + "<|eot|>"
                + Self.muse(chat, escape)

        case .mistral5:
            // Has no reasoning-off, only levels; the setting goes before the first user turn.
            var text = system.isEmpty ? "" : "[SYSTEM_PROMPT]\(system)[/SYSTEM_PROMPT]"
            text += "[MODEL_SETTINGS]{\"reasoning_effort\": \"low\"}[/MODEL_SETTINGS]"
            for turn in chat {
                text += turn.role == .user ? "[INST]\(turn.text)[/INST]" : "\(turn.text)</s>"
            }
            return text

        case .inkling:
            // One block per message, and no opening for the reply: the model opens its own block.
            var text = system.isEmpty ? "" : "<|message_system|><|content_text|>\(system)<|end_message|>"
            text += "<|message_system|><|content_text|>Thinking effort level: 0<|end_message|>"
            for turn in chat {
                text += turn.role == .user
                    ? "<|message_user|><|content_text|>\(turn.text)<|end_message|>"
                    : "<|message_model|><|content_text|>\(turn.text)<|end_message|><|content_model_end_sampling|>"
            }
            return text

        case .phi4:
            var text = system.isEmpty ? "" : "<|system|>\n\(system)<|end|>\n"
            for turn in chat { text += "<|\(turn.role.rawValue)|>\n\(turn.text)<|end|>\n" }
            return text + "<|assistant|>\n"
        }
    }

    /// Finishes what the file's template wrote, or writes ChatML for a file whose template llama.cpp cannot use.
    func finishTemplate(_ templated: String?, _ turns: [Turn]) -> String {
        let text = templated ?? Self.chatML(
            system: turns.filter { $0.role == .system }.map(\.text).joined(separator: "\n\n"),
            chat: turns.filter { $0.role != .system }, replyPrefix: ""
        )
        guard self == .template(reasons: true) else { return text }
        return text + (text.hasSuffix("\n") ? "" : "\n") + "<think>"
    }

    private static func chatML(system: String, chat: [Turn], replyPrefix: String) -> String {
        var text = system.isEmpty ? "" : "<|im_start|>system\n\(system)<|im_end|>\n"
        for turn in chat {
            text += "<|im_start|>\(turn.role.rawValue)\n\(turn.role == .assistant ? replyPrefix : "")\(turn.text)<|im_end|>\n"
        }
        return text + "<|im_start|>assistant\n" + replyPrefix
    }

    private static func muse(_ chat: [Turn], _ escape: (String) -> String) -> String {
        chat.map { turn in
            "<|start|>\(turn.role == .user ? "user" : "assistant to=user")<|message|>\(escape(turn.text))<|eot|>"
        }.joined() + "<|start|>assistant to=user<|message|>"
    }

    private static func isoDate(_ date: Date) -> String {
        let formatter = DateFormatter()
        formatter.calendar = Calendar(identifier: .gregorian)
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.dateFormat = "yyyy-MM-dd"
        return formatter.string(from: date)
    }
}

/// Keeps a model's reasoning and the control tokens around it out of the sleep coach's reply.
nonisolated enum ReplyCleaner {
    /// How each family opens and closes its reasoning.
    private static let thoughts: [(open: String, close: String)] = [
        ("<think>", "</think>"),
        ("[THINK]", "[/THINK]"),
        ("<|channel>thought", "<channel|>"),
        ("<|channel|>analysis<|message|>", "<|end|>"),
        ("to=self<|message|>", "<|eom|>"),
        ("<|content_thinking|>", "<|end_message|>"),
    ]

    /// Headers with words in them, then any control token that is left.
    private static let markup = [
        #"<\|start\|>assistant(\s*to=user)?"#, #"<\|channel\|>\w+"#, #"^\s*(assistant)?\s*to=user"#, #"<\|turn>\w*"#,
        #"<\|?/?[a-z][a-z_]*\|>"#, #"<\|[a-z][a-z_]*>"#, #"</?s>"#,
    ].joined(separator: "|")

    /// The answer in everything written so far; empty while the model is still reasoning.
    static func answer(in raw: String) -> String {
        var text = raw
        for (open, close) in thoughts {
            while let start = text.range(of: open) {
                guard let end = text.range(of: close, range: start.upperBound..<text.endIndex) else {
                    text.removeSubrange(start.lowerBound...)
                    break
                }
                text.removeSubrange(start.lowerBound..<end.upperBound)
            }
        }
        // Asked not to reason, some models do it anyway and mark only the end.
        for close in ["</think>", "[/THINK]"] {
            if let end = text.range(of: close, options: .backwards) { text.removeSubrange(..<end.upperBound) }
        }
        return strip(text)
    }

    /// The finished reply. A model cut off inside its reasoning shows what it wrote.
    static func finish(_ raw: String) -> String {
        let answer = answer(in: raw)
        guard answer.isEmpty else { return answer }
        var text = raw
        for (open, close) in thoughts {
            text = text.replacingOccurrences(of: open, with: "").replacingOccurrences(of: close, with: "")
        }
        return strip(text)
    }

    private static func strip(_ text: String) -> String {
        var text = text.replacingOccurrences(of: markup, with: "", options: .regularExpression)
        // A control token that is still arriving.
        if let partial = text.range(of: #"<[|/]?[a-z_|]{0,24}$"#, options: .regularExpression) { text.removeSubrange(partial) }
        return text.trimmingCharacters(in: .whitespacesAndNewlines)
    }
}
