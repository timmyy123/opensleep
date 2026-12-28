import Foundation

/// Reads only GGUF header metadata, without mapping or loading model tensors. Copied from LLM Hub.
nonisolated enum GGUFLayerLimits {
    static let unknown = 999

    static func read(from url: URL) -> Int? {
        guard let blocks = readInteger(from: url, suffix: "block_count", offset: 1) else { return nil }
        return blocks + loopedLayers(url)
    }

    /// A looped architecture (Inkling 2: <arch>.loop.count passes over layers [loop.start, loop.end)) has llama.cpp
    /// layers for every extra pass: Inkling 2 Mini's 24 blocks are 48 layers, and offloading "all" 25 put half the
    /// model on the CPU, where its image input came out as noise.
    private static func loopedLayers(_ url: URL) -> Int {
        guard let passes = readInteger(from: url, suffix: "loop.count", offset: 0), passes > 1,
              let start = readInteger(from: url, suffix: "loop.start", offset: 0),
              let end = readInteger(from: url, suffix: "loop.end", offset: 0), end > start else { return 0 }
        return (passes - 1) * (end - start)
    }

    static func readContextLength(from url: URL) -> Int? {
        readInteger(from: url, suffix: "context_length", offset: 0)
    }

    /// True for a mixture-of-experts GGUF: its header lists more than one expert per layer.
    static func isMoe(_ url: URL) -> Bool {
        (readInteger(from: url, suffix: "expert_count", offset: 0) ?? 0) > 1
    }

    private static func readInteger(from url: URL, suffix: String, offset: Int) -> Int? {
        guard let header = header(of: url),
              let architecture = header.architecture,
              let count = header.integers["\(architecture).\(suffix)"],
              count > 0, count <= UInt64(Int.max - offset) else { return nil }
        // Full layer offload includes the output layer; context length needs no offset.
        return Int(count) + offset
    }

    /// The architecture and integer metadata of a GGUF header.
    private struct Header: Sendable {
        var architecture: String?
        var integers: [String: UInt64] = [:]
    }

    /// Reads the whole header once per file (cached while the file's size and date stay the same): a settings sheet
    /// asks for block count, loop count, context length and expert count, and a missing key (loop.count, expert_count)
    /// meant walking past the tokenizer's ~262k strings again for each one.
    private static func header(of url: URL) -> Header? {
        guard let attributes = try? FileManager.default.attributesOfItem(atPath: url.path),
              let size = (attributes[.size] as? NSNumber)?.uint64Value else {
            return nil
        }
        let modified = (attributes[.modificationDate] as? Date)?.timeIntervalSince1970 ?? 0
        let cacheKey = "\(url.path)|\(size)|\(modified)"
        if let cached = cache.value(for: cacheKey) { return cached }
        let header = readHeader(from: url, size: size)
        cache.store(header, for: cacheKey)
        return header
    }

    private static let cache = HeaderCache()

    private final class HeaderCache: @unchecked Sendable {
        private let lock = NSLock()
        private var values: [String: Header?] = [:]

        func value(for key: String) -> Header?? {
            lock.lock(); defer { lock.unlock() }
            return values[key]
        }

        func store(_ value: Header?, for key: String) {
            lock.lock(); defer { lock.unlock() }
            values[key] = value
        }
    }

    private static func readHeader(from url: URL, size: UInt64) -> Header? {
        guard let handle = try? FileHandle(forReadingFrom: url) else { return nil }
        defer { try? handle.close() }
        do {
            let reader = Reader(handle: handle, size: size)
            guard try reader.bytes(4) == Data("GGUF".utf8),
                  (2...3).contains(try reader.number(4)) else { return nil }
            _ = try reader.number(8) // tensor count
            let keyCount = try reader.number(8)
            guard keyCount <= 1_000_000 else { return nil }
            var header = Header()
            for _ in 0..<keyCount {
                let key = try reader.string()
                let type = try reader.number(4)
                if key == "general.architecture", type == 8 {
                    header.architecture = try reader.string()
                } else if type == 4 || type == 10 {
                    header.integers[key] = try reader.number(type == 4 ? 4 : 8)
                } else {
                    try reader.skipValue(type)
                }
            }
            return header
        } catch {
            return nil
        }
    }

    /// Reads the header through a 256 KB buffer. A tokenizer array holds up to ~262k strings; reading each length
    /// with its own file read made one missing key (loop.count, expert_count) cost hundreds of thousands of reads.
    private final class Reader {
        private let handle: FileHandle
        private let size: UInt64
        private var buffer = Data()
        private var bufferStart: UInt64 = 0
        private(set) var position: UInt64 = 0
        private static let chunkSize = 256 * 1024

        init(handle: FileHandle, size: UInt64) {
            self.handle = handle
            self.size = size
        }

        private func fill(_ count: Int) throws {
            guard count >= 0, position <= size, UInt64(count) <= size - position else {
                throw CocoaError(.fileReadCorruptFile)
            }
            if position >= bufferStart, position + UInt64(count) <= bufferStart + UInt64(buffer.count) { return }
            try handle.seek(toOffset: position)
            let data = try handle.read(upToCount: max(count, Self.chunkSize)) ?? Data()
            guard data.count >= count else { throw CocoaError(.fileReadCorruptFile) }
            buffer = Data(data)
            bufferStart = position
        }

        func bytes(_ count: Int) throws -> Data {
            try fill(count)
            let start = Int(position - bufferStart)
            let data = buffer.subdata(in: start..<(start + count))
            position += UInt64(count)
            return data
        }

        func number(_ width: Int) throws -> UInt64 {
            try fill(width)
            let start = Int(position - bufferStart)
            let value = buffer.withUnsafeBytes { raw -> UInt64 in
                var value: UInt64 = 0
                for index in 0..<width {
                    value |= UInt64(raw[start + index]) << (index * 8)
                }
                return value
            }
            position += UInt64(width)
            return value
        }

        func skip(_ count: UInt64) throws {
            guard position <= size, count <= size - position else { throw CocoaError(.fileReadCorruptFile) }
            position += count
        }

        /// Skips `count` strings (8-byte length, then the bytes), walking the buffer directly: one call per string
        /// cost seconds for a 262k-token vocabulary in a Debug build.
        func skipStrings(_ count: UInt64) throws {
            var remaining = count
            while remaining > 0 {
                try fill(8)
                let start = Int(position - bufferStart)
                let (skipped, end) = buffer.withUnsafeBytes { raw -> (UInt64, Int) in
                    var cursor = start
                    var skipped: UInt64 = 0
                    while skipped < remaining && cursor + 8 <= raw.count {
                        var length: UInt64 = 0
                        for index in 0..<8 { length |= UInt64(raw[cursor + index]) << (index * 8) }
                        // A string running past the buffer is skipped below, through the bounds-checked path.
                        guard length <= UInt64(raw.count - cursor - 8) else { break }
                        cursor += 8 + Int(length)
                        skipped += 1
                    }
                    return (skipped, cursor)
                }
                if skipped == 0 {
                    try skip(number(8))
                    remaining -= 1
                } else {
                    position += UInt64(end - start)
                    remaining -= skipped
                }
            }
        }

        func string() throws -> String {
            let length = try number(8)
            guard length <= 1_048_576,
                  let value = String(data: try bytes(Int(length)), encoding: .utf8) else {
                throw CocoaError(.fileReadCorruptFile)
            }
            return value
        }

        func skipValue(_ type: UInt64) throws {
            switch type {
            case 0, 1, 7: try skip(1)
            case 2, 3: try skip(2)
            case 4, 5, 6: try skip(4)
            case 8: try skip(number(8))
            case 10, 11, 12: try skip(8)
            case 9:
                let itemType = try number(4)
                let count = try number(8)
                let width: UInt64
                switch itemType {
                case 0, 1, 7: width = 1
                case 2, 3: width = 2
                case 4, 5, 6: width = 4
                case 10, 11, 12: width = 8
                case 8: width = 0
                default: throw CocoaError(.fileReadCorruptFile)
                }
                if width > 0 {
                    guard count <= (size - position) / width else { throw CocoaError(.fileReadCorruptFile) }
                    try skip(count * width)
                } else {
                    guard count <= 1_000_000 else { throw CocoaError(.fileReadCorruptFile) }
                    try skipStrings(count)
                }
            default: throw CocoaError(.fileReadCorruptFile)
            }
        }
    }
}
