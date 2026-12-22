import Foundation

/// What can go wrong between this Mac and a server.
public enum Problem: Error, Equatable, Sendable {
    /// Something answered, but not in the way a Novrin Home server does.
    case badAnswer
}

public enum Level: String, Codable, Sendable, Comparable {
    case unknown, ok, warning, critical
    /// A level this version does not know is "unknown", never an error.
    public init(from decoder: Decoder) throws { self = (try? decoder.singleValueContainer().decode(String.self)).flatMap(Level.init) ?? .unknown }
    private var rank: Int { switch self { case .unknown, .ok: 0; case .warning: 1; case .critical: 2 } }
    public static func < (a: Level, b: Level) -> Bool { a.rank < b.rank }
    public var needsAttention: Bool { self == .warning || self == .critical }
}

/// A value that may be null, missing or of a kind this version does not understand: then it is "not known".
@propertyWrapper public struct Maybe<T: Codable & Sendable & Equatable>: Codable, Sendable, Equatable {
    public var wrappedValue: T?
    public init(wrappedValue: T?) { self.wrappedValue = wrappedValue }
    public init(from decoder: Decoder) throws { wrappedValue = try? decoder.singleValueContainer().decode(T.self) }
    public func encode(to encoder: Encoder) throws { var c = encoder.singleValueContainer(); try c.encode(wrappedValue) }
}
/// A list; entries that cannot be understood are left out.
@propertyWrapper public struct Each<T: Codable & Sendable & Equatable>: Codable, Sendable, Equatable {
    public var wrappedValue: [T]
    public init(wrappedValue: [T]) { self.wrappedValue = wrappedValue }
    public init(from decoder: Decoder) throws { wrappedValue = ((try? decoder.singleValueContainer().decode([Maybe<T>].self)) ?? []).compactMap(\.wrappedValue) }
    public func encode(to encoder: Encoder) throws { var c = encoder.singleValueContainer(); try c.encode(wrappedValue) }
}
extension KeyedDecodingContainer {
    func decode<T>(_ type: Maybe<T>.Type, forKey key: Key) throws -> Maybe<T> { try decodeIfPresent(type, forKey: key) ?? Maybe(wrappedValue: nil) }
    func decode<T>(_ type: Each<T>.Type, forKey key: Key) throws -> Each<T> { try decodeIfPresent(type, forKey: key) ?? Each(wrappedValue: []) }
    func decode(_ type: Level.Type, forKey key: Key) throws -> Level { try decodeIfPresent(type, forKey: key) ?? .unknown }
}

public struct Status: Codable, Sendable, Equatable {
    public struct Processor: Codable, Sendable, Equatable { @Maybe public var percent: Double?; @Maybe public var cores: Double?; @Each public var load: [Double]; @Maybe public var model: String?; public var level: Level }
    public struct Memory: Codable, Sendable, Equatable { @Maybe public var total: Double?; @Maybe public var used: Double?; @Maybe public var percent: Double?; @Maybe public var swapTotal: Double?; @Maybe public var swapUsed: Double?; public var level: Level }
    public struct Network: Codable, Sendable, Equatable { @Maybe public var receivedPerSecond: Double?; @Maybe public var sentPerSecond: Double?; @Maybe public var interface: String? }
    public struct Disk: Codable, Sendable, Equatable, Identifiable { public var id: String; @Maybe public var name: String?; @Maybe public var path: String?; @Maybe public var filesystem: String?; @Maybe public var total: Double?; @Maybe public var used: Double?; @Maybe public var free: Double?; @Maybe public var percent: Double?; public var level: Level }
    public struct Temperature: Codable, Sendable, Equatable, Identifiable { public var id: String; @Maybe public var name: String?; @Maybe public var celsius: Double?; @Maybe public var high: Double?; @Maybe public var critical: Double?; public var level: Level }
    public struct VPN: Codable, Sendable, Equatable {
        public struct Device: Codable, Sendable, Equatable { public var name: String; @Maybe public var lastSeen: Double?; @Maybe public var online: Bool? }
        @Maybe public var available: Bool?; @Maybe public var enabled: Bool?; public var level: Level; @Each public var devices: [Device]
    }
    public struct Backup: Codable, Sendable, Equatable, Identifiable { public var id: String; @Maybe public var name: String?; @Each public var targets: [String]; @Maybe public var lastOk: Double?; @Maybe public var maxAge: Double?; public var level: Level }
    public struct Service: Codable, Sendable, Equatable, Identifiable { public var id: String; @Maybe public var name: String?; @Maybe public var kind: String?; @Maybe public var running: Bool?; @Maybe public var detail: String?; public var level: Level }
    public struct Updates: Codable, Sendable, Equatable { @Maybe public var nextRun: String?; public var level: Level }
    public struct AlertCount: Codable, Sendable, Equatable { @Maybe public var open: Int?; @Maybe public var unseen: Int?; @Maybe public var latestId: Int? }

    /// The server's own clock. Without it this is not a status at all.
    public var time: Double
    @Maybe public var serverName: String?
    @Maybe public var version: String?
    @Maybe public var os: String?
    public var level: Level
    @Maybe public var uptimeSeconds: Double?
    @Maybe public var cpu: Processor?
    @Maybe public var memory: Memory?
    @Maybe public var network: Network?
    @Each public var disks: [Disk]
    @Each public var temperatures: [Temperature]
    @Maybe public var vpn: VPN?
    @Each public var backups: [Backup]
    @Each public var services: [Service]
    @Maybe public var updates: Updates?
    @Maybe public var alerts: AlertCount?

    /// How many parts the server calls a warning or critical.
    public var attention: Int {
        let single = [cpu?.level, memory?.level, vpn?.level, updates?.level].compactMap { $0 }
        return (single + disks.map(\.level) + temperatures.map(\.level) + backups.map(\.level) + services.map(\.level)).filter(\.needsAttention).count
    }
    public var sentence: String {
        switch (level, attention) {
        case (.ok, 0): "Everything is fine"
        case (.unknown, 0): "Not known how it is doing"
        case (_, 0), (_, 1): "1 thing needs attention"
        case (_, let n): "\(n) things need attention"
        }
    }
    /// The one to show when there is room for one: the worst, else the first.
    public var mainTemperature: Temperature? { temperatures.reduce(nil) { best, t in best.map { t.level > $0.level ? t : $0 } ?? t } }
}

public struct History: Codable, Sendable, Equatable {
    public struct Point: Codable, Sendable, Equatable { public var time: Double; @Maybe public var cpu: Double?; @Maybe public var memory: Double?; @Maybe public var temperature: Double?; @Maybe public var receivedPerSecond: Double?; @Maybe public var sentPerSecond: Double? }
    @Maybe public var stepSeconds: Double?
    public var points: [Point]

    public struct Piece: Identifiable, Sendable, Equatable { public let id: Int; public let values: [Value] }
    public struct Value: Sendable, Equatable { public let time: Date; public let value: Double }
    /// Unbroken stretches. Nothing is drawn where nothing was measured.
    public func pieces(_ value: (Point) -> Double?) -> [Piece] {
        var all: [[Value]] = [], last: Double?
        for p in points {
            guard let v = value(p) else { last = nil; continue }
            if let l = last, p.time - l <= (stepSeconds ?? 300) * 2.5 { all[all.count - 1].append(.init(time: Date(timeIntervalSince1970: p.time), value: v)) } else { all.append([.init(time: Date(timeIntervalSince1970: p.time), value: v)]) }
            last = p.time
        }
        return all.enumerated().map { Piece(id: $0.offset, values: $0.element) }
    }
}

public struct HomeAlert: Codable, Sendable, Equatable, Identifiable {
    public var id: Int
    @Maybe public var part: String?
    public var level: Level
    public var title: String
    @Maybe public var message: String?
    @Maybe public var started: Double?
    @Maybe public var ended: Double?
    @Maybe public var seen: Bool?
    public var isOpen: Bool { ended == nil }
}
public struct AlertList: Codable, Sendable, Equatable { public var alerts: [HomeAlert] }
public struct PairedApp: Codable, Sendable, Equatable, Identifiable { public var id: String; @Maybe public var name: String?; @Maybe public var added: Double?; @Maybe public var lastSeen: Double?; @Maybe public var thisOne: Bool? }
struct PairedApps: Codable { @Each var devices: [PairedApp] }
struct Hello: Codable { let app: String; let api: Int }
struct PairAnswer: Codable { let token, deviceId, serverName, proof: String }
struct Refusal: Codable { struct Inner: Codable { let code: String; @Maybe var message: String? }; let error: Inner }

public enum Answers {
    public static func decode<T: Decodable>(_ type: T.Type, _ data: Data) throws -> T {
        let d = JSONDecoder()
        d.keyDecodingStrategy = .convertFromSnakeCase
        do { return try d.decode(type, from: data) } catch { throw Problem.badAnswer }
    }
}
