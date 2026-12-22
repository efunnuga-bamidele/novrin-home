import Foundation
@testable import HomeCore
import Testing

let fixtures = URL(fileURLWithPath: #filePath).deletingLastPathComponent().appendingPathComponent("../../../fixtures").standardizedFileURL
func fixture(_ name: String) throws -> Data { try Data(contentsOf: fixtures.appendingPathComponent(name)) }

struct PairingTests {
    struct Sample: Decodable { let typedCode, code, fingerprint, name, appProof, token, serverProof, link: String }
    let s: Sample
    init() throws { s = try Answers.decode(Sample.self, fixture("pairing.json")) }

    @Test func theSharedSampleComesOutExactly() throws {
        #expect(PairingCode.normalise(s.typedCode) == s.code)
        #expect(Proof.app(code: s.code, fingerprint: s.fingerprint, name: s.name) == s.appProof)
        #expect(Proof.serverIsRight(s.serverProof, code: s.code, fingerprint: s.fingerprint, token: s.token))
        let link = try #require(PairLink(s.link))
        #expect(link.address == ServerAddress(host: "10.66.0.1", port: 8686))
        #expect(link.fingerprint == s.fingerprint && link.code == s.code)
    }

    @Test func aWrongServerProofIsRefused() {
        for bad in ["", s.appProof, String(s.serverProof.dropLast()), s.serverProof + "0"] { #expect(!Proof.serverIsRight(bad, code: s.code, fingerprint: s.fingerprint, token: s.token)) }
        #expect(!Proof.serverIsRight(s.serverProof, code: "0000000000", fingerprint: s.fingerprint, token: s.token))
    }

    @Test(arguments: [("oil00-oil00", "0110001100"), (" 7K3QM – X9T2B\n", "7K3QMX9T2B"), ("7k3qmx9t2", nil), ("7k3qmx9t2bb", nil), ("7k3qm-x9t2u", nil), ("7k3qm-x9t2ß", nil), ("７K3QMX9T2B", nil), ("", nil)] as [(String, String?)])
    func codes(typed: String, code: String?) { #expect(PairingCode.normalise(typed) == code) }

    @Test func hostileLinksAreRefused() {
        let f = s.fingerprint, c = s.code
        for bad in [
            "https://pair?h=10.0.0.1&p=8686&f=\(f)&c=\(c)", "novrinhome://other?h=10.0.0.1&p=8686&f=\(f)&c=\(c)", "novrinhome://pair/x?h=10.0.0.1&p=8686&f=\(f)&c=\(c)",
            "novrinhome://me@pair?h=10.0.0.1&p=8686&f=\(f)&c=\(c)", "novrinhome://pair?h=10.0.0.1&h=10.0.0.2&p=8686&f=\(f)&c=\(c)", "novrinhome://pair?h=10.0.0.1/x&p=8686&f=\(f)&c=\(c)",
            "novrinhome://pair?h=me@10.0.0.1&p=8686&f=\(f)&c=\(c)", "novrinhome://pair?h=10.0.0.1%0d%0aX&p=8686&f=\(f)&c=\(c)", "novrinhome://pair?h=2130706433&p=8686&f=\(f)&c=\(c)",
            "novrinhome://pair?h=&p=8686&f=\(f)&c=\(c)", "novrinhome://pair?h=10.0.0.1&p=0&f=\(f)&c=\(c)", "novrinhome://pair?h=10.0.0.1&p=65536&f=\(f)&c=\(c)", "novrinhome://pair?h=10.0.0.1&p=-1&f=\(f)&c=\(c)",
            "novrinhome://pair?h=10.0.0.1&p=8686&f=\(f.dropLast())&c=\(c)", "novrinhome://pair?h=10.0.0.1&p=8686&f=\(f.dropLast())g&c=\(c)", "novrinhome://pair?h=10.0.0.1&p=8686&c=\(c)",
            "novrinhome://pair?h=10.0.0.1&p=8686&f=\(f)&c=123", "novrinhome://pair?h=10.0.0.1&p=8686&f=\(f)&c=\(c)#x", "novrinhome://pair", "", String(repeating: "a", count: 9000),
        ] { #expect(PairLink(bad) == nil, "\(bad)") }
        #expect(PairLink("novrinhome://pair?h=fd00::1&p=8686&f=\(f)&c=\(c)&later=1")?.address.host == "fd00::1")
    }

    @Test(arguments: [("10.66.0.1", "https://10.66.0.1:8686/api/v1/hello"), ("https://Server.local:99/", "https://server.local:99/api/v1/hello"), ("[fd00::1]:99", "https://[fd00::1]:99/api/v1/hello"), ("fe80::1%en0", "https://[fe80::1%25en0]:8686/api/v1/hello"),
                      ("http://10.0.0.1", nil), ("10.0.0.1/admin", nil), ("10.0.0", nil), ("300.1.1.1", nil), ("0x7f.1", nil), ("a b", nil), ("[10.0.0.1]", nil), ("-x.local", nil), ("", nil)] as [(String, String?)])
    func addresses(typed: String, url: String?) { #expect(ServerAddress(typed: typed)?.url("hello").absoluteString == url) }
}

struct AnswerTests {
    @Test func theSharedStatusIsUnderstood() throws {
        let s = try Answers.decode(Status.self, fixture("status.json"))
        #expect(s.serverName == "novrin-server" && s.level == .warning && s.uptimeSeconds == 1_052_400)
        #expect(s.cpu?.load == [1.2, 0.9, 0.7] && s.memory?.swapTotal == 8e9 && s.network?.receivedPerSecond == 1_250_000)
        #expect(s.disks.map(\.level) == [.ok, .warning] && s.disks[1].free == 4.8e11)
        #expect(s.temperatures[1].high == nil && s.mainTemperature?.name == "Processor")
        #expect(s.vpn?.devices.map(\.online) == [true, false, false] && s.vpn?.devices[2].lastSeen == nil)
        #expect(s.backups[0].lastOk == 1_766_382_000 && s.services[2].running == nil && s.services[2].level == .unknown)
        #expect(s.alerts?.latestId == 18 && s.updates?.level == .ok)
        #expect(s.attention == 1 && s.sentence == "1 thing needs attention")
        // The last numbers are kept on disk
        #expect(try JSONDecoder().decode(Status.self, from: JSONEncoder().encode(s)) == s)
    }

    @Test func theSharedAlertsAreUnderstood() throws {
        let a = try Answers.decode(AlertList.self, fixture("alerts.json")).alerts
        #expect(a.map(\.id) == [18, 17, 16] && a.map(\.isOpen) == [true, false, false] && a.map(\.seen) == [false, true, true])
    }

    @Test func theGraphHasAGapWhereNothingWasMeasured() throws {
        let h = try Answers.decode(History.self, fixture("history.json"))
        #expect(h.points.count == 288 && h.pieces(\.cpu).count == 1)
        let t = h.pieces(\.temperature)
        #expect(t.count == 2 && t.map(\.values.count).reduce(0, +) == 283)
    }

    @Test func whatIsMissingOrNewIsNotKnownInsteadOfAnError() throws {
        let s = try Answers.decode(Status.self, Data(#"{"time":1,"level":"purple","cpu":{"percent":"many","level":7},"disks":[{"id":"/","percent":null,"level":"odd","new":{}},{"name":"no id"},5],"memory":[],"vpn":null,"services":"none","future":[1]}"#.utf8))
        #expect(s.level == .unknown && s.cpu?.percent == nil && s.cpu?.level == .unknown && s.memory == nil && s.vpn == nil)
        #expect(s.disks.count == 1 && s.disks[0].percent == nil && s.disks[0].level == .unknown && s.services.isEmpty)
        #expect(s.sentence == "Not known how it is doing")
    }

    @Test func damagedAnswersAreRefused() throws {
        for name in ["status.json", "alerts.json", "history.json"] {
            let half = try fixture(name).prefix(400)
            #expect(throws: Problem.badAnswer) { try Answers.decode(Status.self, half) }
            #expect(throws: Problem.badAnswer) { try Answers.decode(AlertList.self, half) }
            #expect(throws: Problem.badAnswer) { try Answers.decode(History.self, half) }
        }
        for bad in ["", "{}", "[]", "null", "<html>"] { #expect(throws: Problem.badAnswer) { try Answers.decode(Status.self, Data(bad.utf8)) } }
    }
}
