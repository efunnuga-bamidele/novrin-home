import Foundation

/// Numbers as people read them. What the server does not know is "Not known", never 0.
public enum Words {
    public static let unknown = "Not known"

    private static func number(_ v: Double, _ digits: Int = 1) -> String { v.formatted(.number.precision(.fractionLength(0...digits))) }
    public static func percent(_ v: Double?) -> String { v.map { number($0) + "\u{A0}%" } ?? unknown }
    public static func celsius(_ v: Double?) -> String { v.map { number($0) + "\u{A0}°C" } ?? unknown }
    public static func whole(_ v: Double) -> String { number(v, 0) }
    /// Sizes as disks are sold: 1 TB is 1000 GB.
    public static func bytes(_ v: Double?) -> String { v.map { Int64(max(0, min($0, 9e18))).formatted(.byteCount(style: .decimal, spellsOutZero: false)) } ?? unknown }
    public static func rate(_ v: Double?) -> String { v.map { bytes($0) + "/s" } ?? unknown }

    /// The two largest parts: "12 days, 4 hours".
    public static func duration(_ seconds: Double?) -> String {
        guard let seconds else { return unknown }
        let m = Int(max(0, min(seconds, 1e11))) / 60
        let parts = [(m / 1440, "day"), (m / 60 % 24, "hour"), (m % 60, "minute")].drop { $0.0 == 0 }.prefix(2).filter { $0.0 > 0 }
        return parts.isEmpty ? "Less than a minute" : parts.map { "\($0.0) \($0.1)\($0.0 == 1 ? "" : "s")" }.joined(separator: ", ")
    }
    public static func moment(_ time: Double?) -> String {
        time.map { Date(timeIntervalSince1970: max(0, min($0, 1e11))).formatted(date: .abbreviated, time: .shortened) } ?? unknown
    }
}

extension Level {
    public var word: String { switch self { case .ok: "Fine"; case .warning: "Warning"; case .critical: "Critical"; case .unknown: Words.unknown } }
}

/// One thing the server says needs attention.
public struct Trouble: Equatable, Sendable {
    public let level: Level
    public let title, detail: String
    /// The section of the window that tells more.
    public let section: String
}

extension Status.Service {
    public var word: String {
        switch (running, kind == "website") {
        case (true?, false): "Running"
        case (true?, true): "Answers"
        case (false?, false): "Stopped"
        case (false?, true): "Does not answer"
        case (nil, _): Words.unknown
        }
    }
}

extension Status.VPN {
    public var word: String {
        if available == false { return "This server has no VPN" }
        return switch enabled { case true?: "The VPN is on"; case false?: "The VPN is off"; case nil: "It is not known whether the VPN is on" }
    }
    public var connected: Int { devices.filter { $0.online == true }.count }
}

extension Status {
    /// Without a time, a warning means that it is set up and never worked; otherwise nobody knows.
    public func lastGood(_ b: Backup) -> String {
        if b.lastOk != nil { return ago(b.lastOk) }
        return b.level.needsAttention ? "No backup yet" : [Words.unknown, b.detail].compactMap(\.self).joined(separator: ". ")
    }

    /// Everything that `attention` counts, the worst first.
    public var troubles: [Trouble] {
        var all: [Trouble] = []
        func add(_ level: Level?, _ title: String, _ detail: String, _ section: String) {
            if let level, level.needsAttention { all.append(Trouble(level: level, title: title, detail: detail, section: section)) }
        }
        add(cpu?.level, "Processor", "Busy: " + Words.percent(cpu?.percent), "home")
        add(memory?.level, "Memory", "Used: " + Words.percent(memory?.percent), "home")
        for d in disks { add(d.level, d.name ?? d.id, "Used: \(Words.percent(d.percent)). Free: \(Words.bytes(d.free))", "disks") }
        for t in temperatures { add(t.level, t.name ?? t.id, Words.celsius(t.celsius), "temperatures") }
        for s in services { add(s.level, s.name ?? s.id, s.word, "services") }
        add(vpn?.level, "VPN", vpn?.word ?? Words.unknown, "vpn")
        for b in backups { add(b.level, b.name ?? b.id, b.lastOk == nil ? lastGood(b) : "Last good backup: \(lastGood(b))", "backups") }
        add(updates?.level, "Updates", "Next: \(updates?.nextRun ?? Words.unknown)", "home")
        return all.enumerated().sorted { ($0.element.level, -$0.offset) > ($1.element.level, -$1.offset) }.map(\.element)
    }
}

extension History {
    /// Lowest and highest, or nil when nothing was measured.
    public func range(_ value: (Point) -> Double?) -> ClosedRange<Double>? {
        let all = points.compactMap(value)
        return all.min().map { $0...all.max()! }
    }
    /// A graph for people who do not see it.
    public func words(_ name: String, _ value: (Point) -> Double?, _ say: (Double?) -> String) -> String {
        guard let r = range(value), let last = points.last(where: { value($0) != nil }) else { return "\(name): nothing was measured in the last 24 hours." }
        let gaps = pieces(value).count - 1
        let end = points.last?.time == last.time ? "Most recently \(say(value(last)))." : "The newest measurements are missing."
        return "\(name), last 24 hours: between \(say(r.lowerBound)) and \(say(r.upperBound)). \(end)" + (gaps > 0 ? " \(gaps) gap\(gaps == 1 ? "" : "s") where nothing was measured." : "")
    }
}

/// How things are, in the order of how much they matter. Each has its own symbol and words.
public enum Mark: Int, Comparable, Sendable {
    case fine, asking, notKnown, attention
    public static func < (a: Mark, b: Mark) -> Bool { a.rawValue < b.rawValue }
}
extension ServerModel {
    public var mark: Mark {
        switch state {
        case .loading: .asking
        case .neverReached, .notReachedSince, .notMeasuredSince: .notKnown
        case .pairAgain, .otherCertificate: .attention
        case .current: status.map { $0.level.needsAttention || $0.attention > 0 ? .attention : $0.level == .unknown ? .notKnown : .fine } ?? .notKnown
        }
    }
    public var openAlerts: [HomeAlert] { alerts?.filter(\.isOpen) ?? [] }
}
extension HomeModel {
    public var mark: Mark { servers.map(\.mark).max() ?? .fine }
    /// For the menu bar: what the symbol says, in words.
    public var words: String { servers.isEmpty ? "No server yet" : servers.map { "\($0.name): \($0.sentence)" }.joined(separator: ". ") }
}
