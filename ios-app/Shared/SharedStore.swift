import Foundation

/// Persists pairing credentials and user preferences across the main app and Share Sheet Extension.
/// Uses App Group UserDefaults when entitled, with automatic fallback to standard defaults for free-account sideloading.
public final class SharedStore: @unchecked Sendable {
    public static let shared = SharedStore()

    private let defaults: UserDefaults
    private let encoder = JSONEncoder()
    private let decoder = JSONDecoder()

    private enum Keys {
        static let pairedPC = "continuum.pairedPC"
        static let deviceID = "continuum.deviceID"
        static let deviceDisplayName = "continuum.deviceDisplayName"
        static let autoAcceptTransfers = "continuum.autoAcceptTransfers"
        static let keepAwakeForeground = "continuum.keepAwakeForeground"
        static let trackpadSensitivity = "continuum.trackpadSensitivity"
        static let naturalScroll = "continuum.naturalScroll"
    }

    private init() {
        if let groupDefaults = UserDefaults(suiteName: ContinuumProtocol.appGroupID) {
            self.defaults = groupDefaults
        } else {
            self.defaults = .standard
        }
    }

    public var deviceID: String {
        if let existing = defaults.string(forKey: Keys.deviceID), !existing.isEmpty {
            return existing
        }
        let fresh = UUID().uuidString
        defaults.set(fresh, forKey: Keys.deviceID)
        return fresh
    }

    public var deviceDisplayName: String {
        get { defaults.string(forKey: Keys.deviceDisplayName) ?? "iPhone" }
        set { defaults.set(newValue, forKey: Keys.deviceDisplayName) }
    }

    public var pairedPC: PairedPC? {
        get {
            guard let data = defaults.data(forKey: Keys.pairedPC) else { return nil }
            return try? decoder.decode(PairedPC.self, from: data)
        }
        set {
            if let value = newValue, let data = try? encoder.encode(value) {
                defaults.set(data, forKey: Keys.pairedPC)
            } else {
                defaults.removeObject(forKey: Keys.pairedPC)
            }
        }
    }

    public var autoAcceptTransfers: Bool {
        get { defaults.object(forKey: Keys.autoAcceptTransfers) as? Bool ?? false }
        set { defaults.set(newValue, forKey: Keys.autoAcceptTransfers) }
    }

    public var keepAwakeForeground: Bool {
        get { defaults.object(forKey: Keys.keepAwakeForeground) as? Bool ?? true }
        set { defaults.set(newValue, forKey: Keys.keepAwakeForeground) }
    }

    public var trackpadSensitivity: Double {
        get {
            let v = defaults.double(forKey: Keys.trackpadSensitivity)
            return v > 0 ? v : 1.35
        }
        set { defaults.set(newValue, forKey: Keys.trackpadSensitivity) }
    }

    public var naturalScroll: Bool {
        get { defaults.object(forKey: Keys.naturalScroll) as? Bool ?? true }
        set { defaults.set(newValue, forKey: Keys.naturalScroll) }
    }

    private var chatHistoryURL: URL {
        let base = FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: ContinuumProtocol.appGroupID)
            ?? FileManager.default.urls(for: .documentDirectory, in: .userDomainMask).first
            ?? FileManager.default.temporaryDirectory
        return base.appendingPathComponent("chat_history.json")
    }

    public func loadChatMessages() -> [ChatMessage] {
        guard let data = try? Data(contentsOf: chatHistoryURL),
              let items = try? decoder.decode([ChatMessage].self, from: data) else {
            return []
        }
        return items
    }

    public func saveChatMessages(_ messages: [ChatMessage]) {
        let capped = Array(messages.sorted(by: { $0.timestamp < $1.timestamp }).suffix(200))
        if let data = try? encoder.encode(capped) {
            try? data.write(to: chatHistoryURL, options: .atomic)
        }
    }
}
