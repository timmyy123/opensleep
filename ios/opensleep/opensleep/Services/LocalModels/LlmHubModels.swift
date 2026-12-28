import Foundation
import Combine

/// A language model the user downloaded in LLM Hub.
nonisolated struct SharedModel: Identifiable, Hashable, Sendable {
    /// LLM Hub's id for the model, which is also its folder's name.
    let id: String
    let name: String
    let url: URL
    let sizeBytes: Int64

    var path: String { url.path }
    var fileStem: String { url.deletingPathExtension().lastPathComponent }
    var isGguf: Bool { url.pathExtension.lowercased() == "gguf" }
}

/// LLM Hub's models, read where LLM Hub keeps them: Models/<model id>/ in the App Group both apps belong to.
/// OpenSleep only ever opens these files for reading; LLM Hub alone downloads and deletes there.
final class LlmHubModels: ObservableObject {
    static let appGroup = "group.llmhub"
    /// LLM Hub on the App Store.
    static let storeListing = URL(string: "https://apps.apple.com/app/id6762511820")!

    /// False until LLM Hub has been opened on this device.
    @Published private(set) var isInstalled = false
    @Published private(set) var models: [SharedModel] = []

    init() {
        refresh()
    }

    /// Models come and go in LLM Hub at any time, so screens that show them look again when they appear.
    func refresh() {
        let root = Self.root
        let installed = root.map { FileManager.default.fileExists(atPath: $0.path) } ?? false
        let found = root.map(Self.models(in:)) ?? []
        if installed != isInstalled { isInstalled = installed }
        if found != models { models = found }
    }

    func find(_ id: String) -> SharedModel? {
        refresh()
        return models.first { $0.id == id }
    }

    /// LLM Hub's download of the same file as `variant`, from the same commit.
    func copy(of variant: ModelVariant) -> SharedModel? {
        models.first { Self.isCopy($0, of: variant) }
    }

    /// The models OpenSleep does not list itself.
    var others: [SharedModel] {
        models.filter { model in !ModelVariant.allCases.contains { Self.isCopy(model, of: $0) } }
    }

    /// An imported file can have any content under that name.
    private static func isCopy(_ model: SharedModel, of variant: ModelVariant) -> Bool {
        !isImported(model.id) && model.url.lastPathComponent == variant.rawValue
    }

    /// Whether the file is one of LLM Hub's.
    static func owns(_ path: String) -> Bool {
        root.map { path.hasPrefix($0.path + "/") } ?? false
    }

    private static var root: URL? {
        FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: appGroup)?
            .appendingPathComponent("Models", isDirectory: true)
    }

    nonisolated static func models(in root: URL) -> [SharedModel] {
        let files = FileManager.default
        // Image and video models lie loose at the top; every other model has its own folder.
        let folders = (try? files.contentsOfDirectory(at: root, includingPropertiesForKeys: [.isDirectoryKey])) ?? []
        return folders.compactMap { folder -> SharedModel? in
            guard (try? folder.resourceValues(forKeys: [.isDirectoryKey]))?.isDirectory == true else { return nil }
            let id = folder.lastPathComponent
            // LLM Hub writes the marker when a download is complete; a file the user imported by hand has none.
            guard isImported(id) || files.fileExists(atPath: folder.appendingPathComponent("_downloaded").path) else { return nil }
            let contents = (try? files.contentsOfDirectory(at: folder, includingPropertiesForKeys: [.fileSizeKey])) ?? []
            guard let model = contents.filter(isLanguageModel).min(by: { $0.lastPathComponent < $1.lastPathComponent }) else { return nil }
            // A model split over several files is opened by its first one.
            let size = contents.filter(isLanguageModel).reduce(Int64(0)) {
                $0 + Int64((try? $1.resourceValues(forKeys: [.fileSizeKey]))?.fileSize ?? 0)
            }
            let name = displayName(id: id, fileStem: model.deletingPathExtension().lastPathComponent)
            return SharedModel(id: id, name: name, url: model, sizeBytes: size)
        }
        .sorted { $0.name.localizedStandardCompare($1.name) == .orderedAscending }
    }

    private nonisolated static func isImported(_ id: String) -> Bool { id.hasSuffix("_custom") }

    /// Leaves out image and audio projectors and embedding models, which cannot chat.
    private nonisolated static func isLanguageModel(_ file: URL) -> Bool {
        let name = file.lastPathComponent.lowercased()
        return (name.hasSuffix(".gguf") || name.hasSuffix(".litertlm"))
            && !name.contains("mmproj") && !name.contains("projector") && !name.contains("embedding")
    }

    /// The model's name as LLM Hub shows it. Its id is that name in lower case with "_" for spaces
    /// ("lfm3_1.7b_(q4_0)"), so the capitals come from the file's name, or from how such names are written.
    nonisolated static func displayName(id: String, fileStem: String) -> String {
        // The id of an imported model has lost its punctuation.
        if isImported(id) { return fileStem }
        let bracket = id.firstIndex(of: "(") ?? id.endIndex
        var name = ""
        var word = ""
        func endWord() {
            guard !word.isEmpty else { return }
            if let range = fileStem.range(of: word, options: .caseInsensitive), fileStem[range] != word[...] {
                name += fileStem[range]
            } else if word.count <= 3 || word.contains(where: \.isNumber) {
                name += word.uppercased()
            } else {
                name += word.prefix(1).uppercased() + word.dropFirst()
            }
            word = ""
        }
        for character in id[..<bracket] {
            if character.isLetter || character.isNumber || character == "." {
                word.append(character)
            } else {
                endWord()
                name.append(character == "_" ? " " : character)
            }
        }
        endWord()
        guard bracket < id.endIndex else { return name }
        // Quantizations keep their underscores: "(ud-iq2_xxs,_gguf)" is "(UD-IQ2_XXS, GGUF)".
        let details = id[bracket...].dropFirst().dropLast().components(separatedBy: ",_").map { detail in
            if let range = fileStem.range(of: detail, options: .caseInsensitive) { return String(fileStem[range]) }
            return detail.uppercased().replacingOccurrences(of: "LITERT", with: "LiteRT")
        }
        return name + "(" + details.joined(separator: ", ") + ")"
    }
}
