import Foundation
@testable import HomeCore
import NovrinKit
import os
import Testing

final class Told: AlertNotifier {
    private let all = OSAllocatedUnfairLock<[AlertNotice]>(initialState: [])
    /// Runs before a notice counts as told.
    let check: @Sendable () -> Void
    init(check: @escaping @Sendable () -> Void = {}) { self.check = check }
    var notices: [AlertNotice] { all.withLock { $0 } }
    func prepare() {}
    func post(_ notice: AlertNotice) { check(); all.withLock { $0.append(notice) } }
}

/// A Mac: files, tokens and notifications that outlive one run of the app.
@MainActor final class PretendMac {
    let folder = AppFolder(url: FileManager.default.temporaryDirectory.appendingPathComponent("novrin-home-mac-\(UUID().uuidString)"))
    let tokens = MemoryTokens(), told: Told
    var timing = Timing()
    init(told: Told = Told()) {
        self.told = told
        (timing.watched, timing.hidden, timing.timeout) = (.milliseconds(100), .milliseconds(300), 3)
    }
    deinit { try? FileManager.default.removeItem(at: folder.url) }
    func open() -> HomeModel { HomeModel(folder: folder, tokens: tokens, notifier: told, timing: timing) }
    var files: [String] { ((try? FileManager.default.contentsOfDirectory(atPath: folder.url.path)) ?? []).sorted() }
}

/// A Keychain that is closed.
final class ShyTokens: TokenStore, @unchecked Sendable {
    private let real: MemoryTokens
    var isOpen = false, asked = 0
    init(_ real: MemoryTokens) { self.real = real }
    func token(for id: UUID) throws -> String? { asked += 1; guard isOpen else { throw Problem.keychain }; return real.token(for: id) }
    func save(_ token: String, for id: UUID) throws { real.save(token, for: id) }
    func remove(for id: UUID) throws { real.remove(for: id) }
}

@MainActor struct ModelTests {
    let mac = PretendMac()

    // MARK: Pairing

    @Test func pairingWithALink() async throws {
        let s = try FakeServer(), m = mac.open()
        let server = try await m.pair(s.link, as: "Test Mac")
        #expect(m.servers.count == 1 && server.name == "novrin-server" && server.state == .loading)
        #expect(mac.tokens.token(for: server.id) == goodToken)
        #expect(s.requests == ["request GET /api/v1/hello token=no", "request POST /api/v1/pair token=no"])
        #expect(try !String(contentsOf: mac.folder.file("servers.json"), encoding: .utf8).contains(goodToken))
        await server.poll()
        #expect(server.state == .current && server.sentence == "1 thing needs attention" && !server.numbersAreOld)
    }

    @Test func pairingWithAnAddressAndACode() async throws {
        let s = try FakeServer(), m = mac.open()
        let server = try await m.pair(address: " https://127.0.0.1:\(s.port)/ ", code: "7K3QM X9T2B", as: "Test Mac")
        #expect(server.saved.fingerprint == s.fingerprint && s.requests.count == 2)
        await server.poll()
        #expect(server.state == .current)
        await #expect(throws: Problem.badAddress) { try await m.pair(address: "http://x", code: goodCode) }
        await #expect(throws: Problem.badCode) { try await m.pair(address: "127.0.0.1", code: "123") }
        await #expect(throws: Problem.fullName) { try await m.pair(address: "server.lan", code: goodCode) }
    }

    @Test(arguments: [("badproof", .notProven), ("expired", .codeExpired), ("many", .tooManyTries), ("other", .badAnswer), ("new", .newerServer), ("outside", .notHomeNetwork), ("redirect", .badAnswer), ("garbage", .badAnswer)] as [(String, Problem)])
    func pairingThatFailsKeepsNothing(mode: String, problem: Problem) async throws {
        let s = try FakeServer(), m = mac.open(), tokens = Counting()
        try s.mode(mode)
        let counted = HomeModel(folder: mac.folder, tokens: tokens, notifier: mac.told, timing: mac.timing)
        await #expect(throws: problem) { try await counted.pair(s.link) }
        await #expect(throws: problem) { try await m.pair(address: "127.0.0.1:\(s.port)", code: goodCode) }
        #expect(counted.servers.isEmpty && m.servers.isEmpty && tokens.saves == 0 && mac.files.isEmpty)
    }

    @Test func aWrongCodeOrCertificateKeepsNothing() async throws {
        let s = try FakeServer(), m = mac.open()
        await #expect(throws: Problem.wrongCode) { try await m.pair(address: "127.0.0.1:\(s.port)", code: "0000000000") }
        let before = s.requests.count
        let wrong = PairLink("novrinhome://pair?h=127.0.0.1&p=\(s.port)&f=\(String(repeating: "0", count: 64))&c=\(goodCode)")!
        await #expect(throws: Problem.otherCertificate) { try await m.pair(wrong) }
        #expect(s.requests.count == before && m.servers.isEmpty && mac.files.isEmpty)
    }

    @Test func pairingAgainKeepsThePlaceAndGivesTheOldTokenBack() async throws {
        let s = try FakeServer(), m = mac.open()
        let first = try await m.pair(s.link)
        let second = try await m.pair(s.link)
        #expect(m.servers.count == 1 && m.servers[0] === second && first.id == second.id)
        #expect(await eventually { s.requests.last == "request POST /api/v1/logout token=yes" })
    }

    @Test func aTokenThatCannotBeKeptMeansNotPaired() async throws {
        let s = try FakeServer()
        let m = HomeModel(folder: mac.folder, tokens: Locked(), notifier: mac.told, timing: mac.timing)
        await #expect(throws: Problem.keychain) { try await m.pair(s.link) }
        #expect(m.servers.isEmpty && mac.files.isEmpty)
    }

    // MARK: States

    @Test func aRestartRemembersWhenItWasReached() async throws {
        let s = try FakeServer(), first = mac.open()
        try await first.pair(s.link).poll()
        let reached = try #require(first.servers[0].reached)
        s.stop()
        await first.servers[0].poll()
        #expect(first.servers[0].state == .notReachedSince(reached, .notReached))

        let server = try #require(mac.open().servers.first)
        #expect(server.state == .loading && server.status?.uptimeSeconds == 1_052_400 && server.numbersAreOld)
        await server.poll()
        guard case .notReachedSince(let since, .notReached) = server.state else { Issue.record("\(server.state)"); return }
        #expect(abs(since.timeIntervalSince(reached)) < 1)
        #expect(server.sentence == "Not reached since " + since.formatted(date: .omitted, time: .shortened))
        try s.start()
        await server.poll()
        #expect(server.state == .current)
    }

    @Test func statesAreNotMixedUp() async throws {
        let s = try FakeServer(), m = mac.open()
        let server = try await m.pair(s.link)
        try s.mode("garbage")
        await server.poll()
        #expect(server.state == .neverReached(.badAnswer))
        try s.mode("ok")
        await server.poll()
        #expect(server.state == .current)
        try s.mode("refused")
        await server.poll()
        #expect(server.state == .pairAgain && server.numbersAreOld && server.status != nil)
        s.stop()
        let other = try FakeServer(port: s.port)
        await server.poll()
        #expect(server.state == .otherCertificate && other.requests.isEmpty)
        // A token that is gone from the Keychain is the same as one the server refuses
        mac.tokens.remove(for: server.id)
        let again = mac.open().servers[0]
        await again.poll()
        #expect(again.state == .pairAgain)
    }

    @Test func aHangingServerDoesNotDelayTheOther() async throws {
        let slow = try FakeServer(), quick = try FakeServer(), m = mac.open()
        let a = try await m.pair(slow.link), b = try await m.pair(quick.link)
        try slow.mode("hang")
        m.start()
        m.windowIsVisible = true
        #expect(await eventually(within: 2.5) { quick.requests.filter { $0.contains("status") }.count >= 3 })
        #expect(b.state == .current && a.state == .loading)
        #expect(await eventually { a.state == .neverReached(.notReached) })
        m.stop()
    }

    @Test func aVisibleWindowAsksAtOnceAndMoreOften() async throws {
        mac.timing.hidden = .seconds(60)
        let s = try FakeServer(), m = mac.open()
        let server = try await m.pair(s.link)
        func asked() -> Int { s.requests.filter { $0.contains("status") }.count }
        m.start()
        #expect(await eventually { server.alerts != nil })
        try await Task.sleep(for: .milliseconds(400))
        #expect(asked() == 1)
        m.windowIsVisible = true
        #expect(await eventually(within: 3) { asked() >= 3 })
        m.stop()
        try await Task.sleep(for: .milliseconds(300))
        let after = asked()
        try await Task.sleep(for: .milliseconds(400))
        #expect(asked() == after)
    }

    // MARK: Alerts

    @Test func eachNewAlertIsToldOnce() async throws {
        let folder = mac.folder
        // At the moment of telling, the file already knows
        let told = Told { #expect((try? FileManager.default.contentsOfDirectory(atPath: folder.url.path))?.contains { $0.hasPrefix("last-") && ((try? String(contentsOf: folder.file($0), encoding: .utf8)) ?? "").contains(#""highestAlert" : 2"#) } == true) }
        func open() -> ServerModel {
            let m = HomeModel(folder: folder, tokens: mac.tokens, notifier: told, timing: mac.timing)
            m.windowIsVisible = true
            return m.servers.first!
        }
        let s = try FakeServer()
        let m = HomeModel(folder: folder, tokens: mac.tokens, notifier: told, timing: mac.timing)
        try await m.pair(s.link)
        var server = open()
        await server.poll()
        #expect(told.notices.isEmpty && server.unseen == 1)

        try s.alerts([(20, true), (19, false), (18, true)])
        await server.poll()
        await server.poll()
        #expect(told.notices.map(\.title) == ["Alert 20"] && told.notices[0].subtitle == "novrin-server")
        server = open()
        await server.poll()
        #expect(told.notices.count == 1)

        try s.alerts([(25, true), (24, true), (23, false), (22, true), (21, true), (20, true)])
        await server.poll()
        #expect(told.notices.count == 2 && told.notices[1].title == "4 new alerts")
        #expect(told.notices[1].body == "Alert 25, Alert 24, Alert 22 and more")
        #expect(server.alerts?.map(\.id) == [25, 24, 22, 21, 20, 23])
        server = open()
        await server.poll()
        #expect(told.notices.count == 2)
    }

    @Test func anAlertThatWasOverIsToldWhenItOpensAgain() async throws {
        let s = try FakeServer(), m = mac.open(), server = try await m.pair(s.link)
        await server.poll()
        let time = server.status!.time
        func list(_ ended: String) throws {
            try s.write(#"{"alerts":[{"id":19,"level":"warning","title":"Disk full","message":"m","started":1,"ended":\#(ended),"seen":false}]}"#, to: "alerts.json")
        }
        try list("\(Int(time) - 60)")
        m.windowIsVisible = true
        await server.poll()
        #expect(mac.told.notices.isEmpty)
        m.windowIsVisible = false
        try list("null")
        await server.poll()
        await server.poll()
        #expect(mac.told.notices.map(\.title) == ["Disk full"])
        m.windowIsVisible = true
        try list("\(Int(time) - 30)")
        await server.poll()
        try list("null")
        await server.poll()
        #expect(mac.told.notices.count == 1, "told before: opening and closing all day is not news")
    }

    @Test func aHiddenWindowStillLearnsOfNewAlerts() async throws {
        let s = try FakeServer(), m = mac.open()
        let server = try await m.pair(s.link)
        await server.poll()
        try s.alerts([(19, true)])
        await server.poll()
        #expect(mac.told.notices.isEmpty, "the count did not change, so the list was not asked for")
        try s.write(String(decoding: fixture("status.json"), as: UTF8.self).replacingOccurrences(of: #""latest_id": 18"#, with: #""latest_id": 19"#), to: "status.json")
        await server.poll()
        #expect(mac.told.notices.map(\.title) == ["Alert 19"])
    }

    @Test func alertNumbersThatBeginAnew() async throws {
        let s = try FakeServer(), m = mac.open()
        try await m.pair(s.link).poll()
        // Put back from an older copy: 18 was the highest
        try s.write(#"{"alerts":[{"id":12,"level":"warning","title":"New","message":"m","started":1,"ended":null,"seen":false},{"id":11,"level":"warning","title":"Old","message":"m","started":1,"ended":null,"seen":true}]}"#, to: "alerts.json")
        m.windowIsVisible = true
        await m.servers[0].poll()
        await m.servers[0].poll()
        #expect(mac.told.notices.map(\.title) == ["New"])
        try s.alerts([(13, true), (12, true)])
        await m.servers[0].poll()
        #expect(mac.told.notices.map(\.title) == ["New", "Alert 13"])
    }

    @Test func numbersThatDoNotChangeAreOld() async throws {
        mac.timing.stuck = .milliseconds(200)
        let s = try FakeServer(), m = mac.open(), server = try await m.pair(s.link)
        await server.poll()
        #expect(server.state == .current)
        try await Task.sleep(for: .milliseconds(300))
        await server.poll()
        #expect(server.state == .notMeasuredSince(Date(timeIntervalSince1970: server.status!.time)) && server.numbersAreOld && server.mark == .notKnown)
        #expect(server.sentence.hasPrefix("The server has not measured since"))
        try s.write(String(decoding: fixture("status.json"), as: UTF8.self).replacingOccurrences(of: "\"time\": \(Int(server.status!.time))", with: "\"time\": \(Int(server.status!.time) + 10)"), to: "status.json")
        await server.poll()
        #expect(server.state == .current)
    }

    @Test func afterSleepNumbersAreNotCurrent() async throws {
        mac.timing.stale = 0.2
        let s = try FakeServer(), m = mac.open(), server = try await m.pair(s.link)
        await server.poll()
        m.wokeUp()
        #expect(server.state == .current)
        try await Task.sleep(for: .milliseconds(300))
        m.wokeUp()
        #expect(server.state == .loading && server.status != nil)
        await server.poll()
        #expect(server.state == .current)
    }

    @Test func aClosedKeychainIsAskedAgainWhenSomebodyLooks() async throws {
        let s = try FakeServer()
        try await mac.open().pair(s.link)
        let shy = ShyTokens(mac.tokens), m = HomeModel(folder: mac.folder, tokens: shy, notifier: mac.told, timing: mac.timing), server = m.servers[0]
        await server.poll()
        await server.poll()
        #expect(server.state == .neverReached(.keychain) && shy.asked == 1 && server.sentence == Problem.keychain.text)
        shy.isOpen = true
        m.windowIsVisible = true
        await server.poll()
        #expect(server.state == .current && shy.asked == 2)
    }

    // MARK: What people ask for

    @Test func historyDevicesAndSeen() async throws {
        let s = try FakeServer(), m = mac.open()
        let server = try await m.pair(s.link)
        await server.poll()
        try await server.loadHistory()
        #expect(server.history?.points.count == 288 && s.requests.last?.contains("hours=24") == true)
        try await server.loadDevices()
        #expect(server.devices?.map(\.id) == ["mac", "phone"] && server.devices?[0].thisOne == true)
        try await server.removeDevice(#require(server.devices?.last))
        #expect(server.devices?.map(\.id) == ["mac"])
        #expect(server.unseen == 1)
        try await server.markAlertsSeen()
        #expect(server.unseen == 0)
        await server.poll()
        #expect(server.unseen == 0)
        #expect(m.servers[0].status?.ago(1_766_382_000) == "8 hours ago")
    }

    @Test func forgetting() async throws {
        let s = try FakeServer(), m = mac.open()
        let server = try await m.pair(s.link)
        await server.poll()
        #expect(mac.files.count == 2)
        #expect(await m.forget(server))
        #expect(s.requests.last == "request POST /api/v1/logout token=yes")
        #expect(m.servers.isEmpty && mac.tokens.token(for: server.id) == nil && mac.files == ["servers.json"] && mac.open().servers.isEmpty)

        let again = try await m.pair(s.link)
        s.stop()
        #expect(await !m.forget(again))
        #expect(m.servers.isEmpty && mac.tokens.token(for: again.id) == nil && mac.open().servers.isEmpty)
        await again.poll()
        #expect(mac.files == ["servers.json"])
    }

    @Test func aDamagedListIsKeptAndSaid() throws {
        try mac.folder.write(Data("{".utf8), to: "servers.json")
        let m = mac.open()
        #expect(m.servers.isEmpty && m.trouble?.contains("servers.json.damaged-") == true)
    }

    @Test func agoIsMeasuredByTheServersClock() throws {
        let s = try Answers.decode(Status.self, Data(#"{"time":1000000}"#.utf8))
        #expect([nil, 1_000_500, 999_990, 999_940, 996_400, 740_000].map(s.ago) == ["Not known", "just now", "just now", "1 minute ago", "1 hour ago", "3 days ago"])
    }
}

final class Counting: TokenStore {
    private let n = OSAllocatedUnfairLock(initialState: 0)
    var saves: Int { n.withLock { $0 } }
    func token(for server: UUID) -> String? { nil }
    func save(_ token: String, for server: UUID) { n.withLock { $0 += 1 } }
    func remove(for server: UUID) {}
}
struct Locked: TokenStore {
    func token(for server: UUID) throws -> String? { throw Problem.keychain }
    func save(_ token: String, for server: UUID) throws { throw Problem.keychain }
    func remove(for server: UUID) throws { throw Problem.keychain }
}
