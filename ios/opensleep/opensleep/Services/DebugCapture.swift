#if DEBUG
import Foundation

enum DebugCapture {
    private static var started = false

    static var directory: URL {
        FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
    }

    static func start() {
        guard !started else { return }
        started = true
        let path = directory.appendingPathComponent("tracking_log.txt").path
        freopen(path, "a", stdout)
        setvbuf(stdout, nil, _IOLBF, 0)
        print("[DebugCapture] started \(Date())")
    }

    static func writeSnapshot(_ text: String) {
        guard started else { return }
        try? text.write(to: directory.appendingPathComponent("tracking_state.txt"), atomically: true, encoding: .utf8)
    }
}
#endif
