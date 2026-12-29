import CoreData
import SwiftData

/// Sleep records and chats, kept in OpenSleep's own folder. Left to choose, SwiftData puts them in the App Group as
/// soon as the app belongs to one, and that group is only for LLM Hub's models.
enum SleepStore {
    static func open() throws -> ModelContainer {
        let configuration = ModelConfiguration(groupContainer: .none)
        #if DEBUG
        let shared = FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: LlmHubModels.appGroup)?
            .appendingPathComponent("Library/Application Support/default.store")
        return try open(configuration, movingFrom: shared)
        #else
        return try open(configuration)
        #endif
    }

    private static func open(_ configuration: ModelConfiguration) throws -> ModelContainer {
        try ModelContainer(for: SleepSession.self, ChatMessage.self, configurations: configuration)
    }

    #if DEBUG
    /// Test builds from late December 2026 kept the records in the App Group; no released version did. Brings them back
    /// once, and deletes the shared copy only after the records have opened from their own folder.
    static func open(_ configuration: ModelConfiguration, movingFrom shared: URL?) throws -> ModelContainer {
        guard let shared, FileManager.default.fileExists(atPath: shared.path) else { return try open(configuration) }
        try NSPersistentStoreCoordinator(managedObjectModel: NSManagedObjectModel())
            .replacePersistentStore(at: configuration.url, withPersistentStoreFrom: shared, type: .sqlite)
        let container = try open(configuration)
        for suffix in ["", "-wal", "-shm"] {
            try? FileManager.default.removeItem(atPath: shared.path + suffix)
        }
        return container
    }
    #endif
}
