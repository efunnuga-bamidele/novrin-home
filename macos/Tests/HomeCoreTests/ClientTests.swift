import Foundation
@testable import HomeCore
import Testing

struct ClientTests {
    func client(_ s: FakeServer, fingerprint: String? = nil, timeout: TimeInterval = 5) -> Client { Client(s.address, fingerprint: fingerprint ?? s.fingerprint, token: goodToken, timeout: timeout) }

    @Test func theRightCertificateIsAnswered() async throws {
        let s = try FakeServer(), c = client(s)
        try await c.hello()
        #expect(try await c.status().serverName == "novrin-server")
        #expect(try await c.history(hours: 24).points.count == 288)
        #expect(try await c.alerts().first?.id == 18)
        #expect(s.requests.last == "request GET /api/v1/alerts token=yes")
    }

    @Test func nothingReachesAServerWithAnotherCertificate() async throws {
        let s = try FakeServer()
        let wrong = client(s, fingerprint: String(repeating: "a", count: 64))
        await #expect(throws: Problem.otherCertificate) { try await wrong.status() }
        await #expect(throws: Problem.otherCertificate) { try await wrong.markSeen(upTo: 1) }
        #expect(s.log.contains("connect") && s.requests.isEmpty)
    }

    /// A resumed TLS session might skip the look at the certificate. This server offers it (openssl uses it and the log says
    /// "resumed"); URLSession on macOS 27 does not take it when an app decided about the certificate itself, and this has to stay harmless if it does.
    @Test func anotherClientsOpenConnectionDoesNotHelpAWrongCertificate() async throws {
        let s = try FakeServer(), right = client(s)
        try await right.hello()
        try await client(s).hello()
        let before = s.requests.count
        for _ in 0..<3 {
            await #expect(throws: Problem.otherCertificate) { try await client(s, fingerprint: String(repeating: "b", count: 64)).status() }
        }
        #expect(s.requests.count == before)
        try await right.hello()
        #expect(s.requests.count == before + 1)
    }

    @Test func anotherServerOnTheSamePortGetsNothing() async throws {
        let s = try FakeServer(), c = client(s)
        _ = try await c.status()
        s.stop()
        let thief = try FakeServer(port: s.port)
        #expect(thief.port == s.port && thief.fingerprint != s.fingerprint)
        await #expect(throws: Problem.otherCertificate) { try await c.status() }
        #expect(thief.log.contains("connect") && thief.requests.isEmpty)
        thief.stop()
        try s.start()
        _ = try await c.status()
    }

    @Test func theFingerprintIsReadWithoutAskingAnything() async throws {
        let s = try FakeServer()
        #expect(try await Client.fingerprint(of: s.address, timeout: 5) == s.fingerprint)
        #expect(s.log.contains("connect") && s.requests.isEmpty)
    }

    @Test(arguments: [("refused", .tokenRefused), ("redirect", .badAnswer), ("garbage", .badAnswer), ("big", .badAnswer), ("error", .serverTrouble("The disk list could not be read.")), ("outside", .notHomeNetwork)] as [(String, Problem)])
    func modes(mode: String, problem: Problem) async throws {
        let s = try FakeServer()
        try s.mode(mode)
        await #expect(throws: problem) { try await client(s).status() }
        // Also shows that a redirect was not followed
        #expect(s.requests == ["request GET /api/v1/status token=yes"])
    }

    @Test func whatIsNotThereIsNotReached() async throws {
        let s = try FakeServer()
        try s.mode("hang")
        let start = Date()
        await #expect(throws: Problem.notReached) { try await client(s, timeout: 1).status() }
        #expect(Date().timeIntervalSince(start) < 4)
        s.stop()
        await #expect(throws: Problem.notReached) { try await client(s).status() }
        await #expect(throws: Problem.notReached) { try await Client.fingerprint(of: s.address, timeout: 2) }
        await #expect(throws: Problem.fullName) { try await Client.fingerprint(of: ServerAddress(typed: "server.lan")!, timeout: 2) }
    }

    @Test func stoppingIsNotAProblemOfTheServer() async throws {
        let s = try FakeServer(), c = client(s)
        try s.mode("hang")
        let t = Task { try await c.status() }
        try await Task.sleep(for: .milliseconds(300))
        t.cancel()
        await #expect(throws: CancellationError.self) { try await t.value }
    }
}
