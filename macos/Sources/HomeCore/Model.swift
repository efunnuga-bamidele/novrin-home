import Foundation
import NovrinKit
import Observation
import SystemConfiguration

/// How often servers are asked, and how long an answer may take.
public struct Timing: Sendable {
    public var watched: Duration = .seconds(10)
    public var hidden: Duration = .seconds(30)
    public var timeout: TimeInterval = 8
    /// A server that answers for this long with the same numbers has stopped measuring.
    public var stuck: Duration = .seconds(180)
    /// Numbers older than this, as after sleep, are not current until there is an answer.
    public var stale: TimeInterval = 90
    public init() {}
}

/// All servers this Mac is paired with.
@MainActor @Observable public final class HomeModel {
    public private(set) var servers: [ServerModel] = []
    /// Something about this Mac's own files that people should know.
    public private(set) var trouble: String?
    /// Asks more often while somebody is looking, and at once when they begin to.
    public var windowIsVisible = false {
        didSet { for s in servers { s.isWatched = windowIsVisible; if windowIsVisible, !oldValue { s.refresh() } } }
    }

    @ObservationIgnored private let folder: AppFolder
    @ObservationIgnored private let tokens: any TokenStore
    @ObservationIgnored private let notifier: any AlertNotifier
    @ObservationIgnored private let timing: Timing
    @ObservationIgnored private var running = false
    /// Not after a list that is there but cannot be read: saving would lose it.
    @ObservationIgnored private var maySave = true
    private var list: JSONStore<[SavedServer]> { JSONStore(folder: folder, name: "servers.json") }

    /// The one for the app. With NOVRIN_DATA set, tokens live only as long as the program does.
    public static func standard() -> HomeModel {
        let trying = ProcessInfo.processInfo.environment["NOVRIN_DATA"]?.isEmpty == false
        return HomeModel(folder: AppFolder(app: "Novrin Home"), tokens: trying ? MemoryTokens() : KeychainTokens(), notifier: SystemNotifier())
    }

    public init(folder: AppFolder, tokens: any TokenStore, notifier: any AlertNotifier, timing: Timing = Timing()) {
        (self.folder, self.tokens, self.notifier, self.timing) = (folder, tokens, notifier, timing)
        do {
            switch try list.load() {
            case .value(let saved): servers = saved.filter { ServerAddress(host: $0.address.host, port: $0.address.port) != nil }.map(make)
            case .missing: break
            case .damaged(let kept): trouble = "The list of servers was damaged. Pair again; the old list was kept as \(kept.lastPathComponent)."
            }
        } catch {
            maySave = false
            trouble = "The list of servers could not be read: \(error.localizedDescription)"
        }
    }

    public func start() { running = true; for s in servers { s.start() } }
    /// After sleep: numbers may be old, and the Keychain may be open again.
    public func wokeUp() { for s in servers { s.fade(); s.refresh() } }
    public func stop() { running = false; for s in servers { s.stop() } }

    /// The name other apps see for this Mac.
    public static var macName: String { SCDynamicStoreCopyComputerName(nil, nil) as String? ?? "Mac" }

    @discardableResult public func pair(_ link: PairLink, as name: String = macName) async throws -> ServerModel {
        try await pair(link.address, fingerprint: link.fingerprint, code: link.code, name: name)
    }
    /// What people type: an address and a code.
    @discardableResult public func pair(address typed: String, code: String, as name: String = macName) async throws -> ServerModel {
        guard let address = ServerAddress(typed: typed) else { throw Problem.badAddress }
        guard let code = PairingCode.normalise(code) else { throw Problem.badCode }
        return try await pair(address, fingerprint: nil, code: code, name: name)
    }

    private func pair(_ address: ServerAddress, fingerprint: String?, code: String, name: String) async throws -> ServerModel {
        guard maySave else { throw Problem.notSaved }
        let print = if let fingerprint { fingerprint } else { try await Client.fingerprint(of: address, timeout: timing.timeout) }
        let client = Client(address, fingerprint: print, timeout: timing.timeout)
        try await client.hello()
        let answer = try await client.pair(code: code, fingerprint: print, name: name)

        // The same server again keeps its place, its numbers and the alerts that were told. Its old token is given back.
        let previous = try? await servers.first { $0.saved.fingerprint == print }?.connect()
        let old = servers.firstIndex { $0.saved.fingerprint == print }
        let saved = SavedServer(id: old.map { servers[$0].id } ?? UUID(), name: answer.serverName, address: address, fingerprint: print)
        try tokens.save(answer.token, for: saved.id)
        var all = servers.map(\.saved)
        if let old { all[old] = saved } else { all.append(saved) }
        do { try list.save(all) } catch {
            if old == nil { try? tokens.remove(for: saved.id) }
            throw Problem.notSaved
        }
        if let old { servers[old].close() }
        let new = make(saved)
        if let old { servers[old] = new } else { servers.append(new) }
        if running { new.start() }
        Task { [notifier] in
            try? await previous?.logout()
            await notifier.prepare()
        }
        return new
    }

    /// Takes the server and its token off this Mac first, then tells the server.
    /// False when it could not be told: this Mac then stays in the server's own list until it is removed there.
    @discardableResult public func forget(_ server: ServerModel) async -> Bool {
        guard servers.contains(where: { $0 === server }) else { return false }
        let client = try? await server.connect()
        server.close()
        servers.removeAll { $0 === server }
        do { try tokens.remove(for: server.id) } catch { trouble = Problem.keychain.text }
        do { try list.save(servers.map(\.saved)) } catch { trouble = Problem.notSaved.text }
        try? FileManager.default.removeItem(at: folder.file(server.memory.name))
        guard let client else { return false }
        return (try? await client.logout()) != nil
    }

    private func make(_ saved: SavedServer) -> ServerModel {
        let s = ServerModel(saved, folder: folder, tokens: tokens, notifier: notifier, timing: timing)
        s.isWatched = windowIsVisible
        return s
    }
}

/// One server: how it is doing, and what can be asked of it.
@MainActor @Observable public final class ServerModel: Identifiable {
    public enum State: Equatable, Sendable {
        /// Not asked yet since the app started. `status` may hold the numbers from last time.
        case loading
        case current
        case neverReached(Problem)
        case notReachedSince(Date, Problem)
        /// It answers, but its numbers stay those of this time by its own clock.
        case notMeasuredSince(Date)
        case pairAgain
        case otherCertificate
    }

    public nonisolated let id: UUID
    public private(set) var state = State.loading
    /// The last good numbers; grey them when `numbersAreOld`.
    public private(set) var status: Status?
    public private(set) var reached: Date?
    /// Open ones first, then newest first. Nil until they were read.
    public private(set) var alerts: [HomeAlert]?
    public private(set) var history: History?
    public private(set) var devices: [PairedApp]?

    public var name: String { status?.serverName ?? saved.name }
    public var address: ServerAddress { saved.address }
    public var numbersAreOld: Bool { state != .current }
    public var unseen: Int { alerts?.filter { $0.seen == false }.count ?? status?.alerts?.unseen ?? 0 }
    public var sentence: String {
        switch state {
        case .loading: "Asking the server"
        case .current: status?.sentence ?? ""
        case .neverReached(let p): p.text
        // The server was not even asked
        case .notReachedSince(_, .keychain): Problem.keychain.text
        case .notReachedSince(let d, _): "Not reached since " + Self.moment(d)
        case .notMeasuredSince(let d): "The server has not measured since " + Self.moment(d)
        case .pairAgain: Problem.tokenRefused.text
        case .otherCertificate: Problem.otherCertificate.text
        }
    }

    private static func moment(_ d: Date) -> String { d.formatted(date: Calendar.current.isDateInToday(d) ? .omitted : .abbreviated, time: .shortened) }

    @ObservationIgnored let saved: SavedServer
    @ObservationIgnored let memory: JSONStore<Remembered>
    @ObservationIgnored var isWatched = false
    @ObservationIgnored private let tokens: any TokenStore
    @ObservationIgnored private let notifier: any AlertNotifier
    @ObservationIgnored private let timing: Timing
    @ObservationIgnored private var highestAlert: Int?
    @ObservationIgnored private var passedAlerts: [Int] = []
    @ObservationIgnored private var counted: Status.AlertCount?
    /// When the server's own time last changed.
    @ObservationIgnored private var measured: (time: Double, at: ContinuousClock.Instant)?
    @ObservationIgnored private var writtenAt = Date.distantPast
    /// Kept also when it failed: asking the Keychain again would show its question every ten seconds.
    @ObservationIgnored private var client: Result<Client, Problem>?
    @ObservationIgnored private var closed = false
    /// Only `pretend` sets it: this one shows made-up numbers and never asks anybody.
    @ObservationIgnored fileprivate var isPretend = false
    @ObservationIgnored private var loop: Task<Void, Never>?
    @ObservationIgnored private var pause: Task<Void, Never>?

    init(_ saved: SavedServer, folder: AppFolder, tokens: any TokenStore, notifier: any AlertNotifier, timing: Timing) {
        (id, self.saved, self.tokens, self.notifier, self.timing) = (saved.id, saved, tokens, notifier, timing)
        memory = JSONStore(folder: folder, name: "last-\(saved.id.uuidString).json")
        if case .value(let last)? = try? memory.load() { (status, reached, highestAlert, passedAlerts) = (last.status, last.reached, last.highestAlert, last.passedAlerts ?? []) }
    }

    // MARK: Asking again and again

    func start() {
        guard loop == nil, !closed, !isPretend else { return }
        loop = Task { [weak self] in
            while !Task.isCancelled {
                await self?.poll()
                guard let rest = self?.rest() else { return }
                await withTaskCancellationHandler { await rest.value } onCancel: { rest.cancel() }
            }
        }
    }
    func stop() { loop?.cancel(); loop = nil }
    func close() { closed = true; stop() }
    func wake() { pause?.cancel() }
    private func rest() -> Task<Void, Never> {
        let t = Task { [length = isWatched ? timing.watched : timing.hidden] in _ = try? await Task.sleep(for: length) }
        pause = t
        return t
    }

    /// Asks now instead of at the next turn.
    public func refresh() {
        if case .failure = client { client = nil }
        wake()
    }

    /// Numbers from before a long pause are not shown as current.
    func fade() { if state == .current, let reached, Date().timeIntervalSince(reached) > timing.stale { state = .loading } }

    func poll() async {
        fade()
        do {
            let client = try await connect()
            // The time of the question: an answer may have waited while the Mac slept
            let asked = Date(), new = try await client.status()
            guard !closed else { return }
            if measured?.time != new.time { measured = (new.time, .now) }
            (status, reached) = (new, asked)
            state = measured!.at.duration(to: .now) > timing.stuck ? .notMeasuredSince(Date(timeIntervalSince1970: new.time)) : .current
            fade()
            if isWatched || alerts == nil || new.alerts != counted || !passedAlerts.isEmpty, let list = try? await client.alerts(), !closed {
                counted = new.alerts
                await take(list)
            }
            if !closed, Date().timeIntervalSince(writtenAt) > 60 { remember() }
        } catch let p as Problem {
            guard !closed else { return }
            // The time that "not reached since" shows has to survive a restart
            if state == .current { remember() }
            state = switch p {
            case .tokenRefused: .pairAgain
            case .otherCertificate: .otherCertificate
            default: if let reached { .notReachedSince(reached, p) } else { .neverReached(p) }
            }
        } catch {}
    }

    private func take(_ list: [HomeAlert]) async {
        alerts = list.sorted { ($0.isOpen ? 1 : 0, $0.id) > ($1.isOpen ? 1 : 0, $1.id) }
        let top = list.map(\.id).max() ?? 0
        let untold = alerts!.filter { a in
            // The first look says nothing about what is open already
            guard let known = highestAlert else { return !a.isOpen }
            // Lower numbers: the server's list began anew or was put back, so nothing says which of these were told
            return top < known ? a.seen == false : a.id > known || passedAlerts.contains(a.id)
        }
        let news = untold.filter(\.isOpen)
        // The server opens an alert again, with its old number, when it comes back within half an hour
        let passed = untold.filter { a in a.ended.map { (status?.time ?? 0) - $0 < 3600 } ?? false }.map(\.id)
        guard top != highestAlert || passed != passedAlerts else { return }
        (highestAlert, passedAlerts) = (top, passed)
        remember()
        // Saved first: a crash in between loses one notification, but never repeats one
        for n in AlertNotice.about(news, server: id, name: name) { await notifier.post(n) }
    }

    private func remember() {
        writtenAt = Date()
        try? memory.save(Remembered(status: status, reached: reached, highestAlert: highestAlert, passedAlerts: passedAlerts))
    }

    func connect() async throws -> Client {
        if let client { return try client.get() }
        let found: Result<Client, Problem>
        do {
            found = if let token = try await Self.read(tokens, id) { .success(Client(saved.address, fingerprint: saved.fingerprint, token: token, timeout: timing.timeout)) } else { .failure(.tokenRefused) }
        } catch { found = .failure(.keychain) }
        client = found
        return try found.get()
    }
    /// Away from the main thread: the Keychain may wait for an answer from the user.
    private nonisolated static func read(_ tokens: any TokenStore, _ id: UUID) async throws -> String? { try tokens.token(for: id) }

    // MARK: What people ask for

    public func loadHistory(hours: Int = 24) async throws {
        guard !isPretend else { return }
        history = try await connect().history(hours: hours)
    }
    public func loadDevices() async throws {
        guard !isPretend else { return }
        devices = try await connect().devices()
    }
    public func removeDevice(_ device: PairedApp) async throws {
        try await connect().removeDevice(device.id)
        try await loadDevices()
    }
    /// All alerts that are shown now, on this Mac only.
    public func markAlertsSeen() async throws {
        guard !isPretend, let top = alerts?.map(\.id).max(), unseen > 0 else { return }
        try await connect().markSeen(upTo: top)
        alerts = alerts?.map { var a = $0; if a.id <= top { a.seen = true }; return a }
    }
}

extension Status {
    /// How long before these numbers something was, by the server's own clock: this Mac's may be wrong.
    public func ago(_ then: Double?) -> String {
        guard let then else { return "Not known" }
        let s = Int(max(0, min(time - then, 1e11)))
        func say(_ n: Int, _ unit: String) -> String { "\(n) \(unit)\(n == 1 ? "" : "s") ago" }
        switch s {
        case ..<60: return "just now"
        case ..<3600: return say(s / 60, "minute")
        case ..<86400: return say(s / 3600, "hour")
        default: return say(s / 86400, "day")
        }
    }
}

#if DEBUG
/// For looking at the window without a server.
extension HomeModel {
    public func pretend(name: String, address: ServerAddress) -> ServerModel {
        let s = make(SavedServer(id: UUID(), name: name, address: address, fingerprint: String(repeating: "0", count: 64)))
        s.isPretend = true
        servers.append(s)
        return s
    }
}
extension ServerModel {
    public func pretend(_ state: State, status: Status? = nil, reached: Date? = nil, alerts: [HomeAlert]? = nil, history: History? = nil, devices: [PairedApp]? = nil) {
        (self.state, self.status, self.reached, self.alerts, self.history, self.devices) = (state, status, reached, alerts, history, devices)
    }
}
#endif
