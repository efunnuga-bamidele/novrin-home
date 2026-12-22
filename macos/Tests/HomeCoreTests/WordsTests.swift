import Foundation
@testable import HomeCore
import Testing

@MainActor struct WordsTests {
    private func plain(_ s: String) -> String { s.replacingOccurrences(of: "\u{A0}", with: " ").replacingOccurrences(of: "\u{202F}", with: " ") }
    private func status(_ json: String) throws -> Status { try Answers.decode(Status.self, Data(json.utf8)) }

    @Test func aBackupThatNeverRanIsNotUnknown() throws {
        let s = try status(#"{"time":1000000,"level":"warning","backups":[{"id":"a","level":"warning"},{"id":"b","level":"unknown","detail":"The folder is not there."},{"id":"c","level":"unknown"},{"id":"d","level":"ok","last_ok":996400}]}"#)
        #expect(s.backups.map(s.lastGood) == ["No backup yet", "Not known. The folder is not there.", "Not known", "1 hour ago"])
        #expect(s.troubles.map(\.detail) == ["No backup yet"])
    }

    @Test func unknownIsNeverZero() {
        for w in [Words.percent(nil), Words.celsius(nil), Words.bytes(nil), Words.rate(nil), Words.duration(nil), Words.moment(nil)] { #expect(w == "Not known") }
        #expect(plain(Words.percent(0)) == "0 %")
        #expect(!Words.bytes(0).lowercased().contains("zero"))
    }
    @Test func durations() {
        #expect(Words.duration(1_052_400) == "12 days, 4 hours")
        #expect(Words.duration(86_400) == "1 day" && Words.duration(3_660) == "1 hour, 1 minute" && Words.duration(5) == "Less than a minute")
        #expect(Words.duration(86_460) == "1 day")
    }
    /// A server can send anything; Int(1e300) would stop the app.
    @Test func absurdNumbersDoNotStopTheApp() {
        for v in [1e300, -1e300] { _ = (Words.bytes(v), Words.rate(v), Words.duration(v), Words.moment(v), Words.percent(v), Words.celsius(v)) }
    }

    @Test func everythingThatNeedsAttentionIsNamed() throws {
        let s = try status(#"{"time":1000000,"level":"critical","cpu":{"level":"warning"},"memory":{"level":"warning"},"vpn":{"enabled":false,"level":"warning"},"updates":{"level":"warning"},"disks":[{"id":"/","level":"warning"},{"id":"/a","level":"ok"}],"temperatures":[{"id":"t","level":"warning"}],"backups":[{"id":"b","level":"warning"}],"services":[{"id":"s","running":false,"level":"critical"},{"id":"u","level":"unknown"}]}"#)
        #expect(s.troubles.count == s.attention && s.attention == 8)
        #expect(s.troubles.first == Trouble(level: .critical, title: "s", detail: "Stopped", section: "services"))
        #expect(s.troubles.contains { $0.detail == "No backup yet" } && s.troubles.contains { $0.detail == "The VPN is off" })
        let f = try Answers.decode(Status.self, Data(contentsOf: fixtures.appendingPathComponent("status.json")))
        #expect(f.troubles.map(\.title) == ["Media"] && f.troubles.count == f.attention)
    }
    @Test func servicesSayWhatTheyDo() throws {
        let s = try status(#"{"time":1,"level":"ok","services":[{"id":"a","kind":"website","running":true},{"id":"b","kind":"website","running":false},{"id":"c","kind":"app","running":null}]}"#)
        #expect(s.services.map(\.word) == ["Answers", "Does not answer", "Not known"])
    }

    @Test func graphsInWords() throws {
        let h = try Answers.decode(History.self, Data(contentsOf: fixtures.appendingPathComponent("history.json")))
        let t = plain(h.words("Temperature", \.temperature, Words.celsius))
        #expect(t == "Temperature, last 24 hours: between 48 °C and 59.2 °C. Most recently 52.9 °C. 1 gap where nothing was measured.")
        let none = try Answers.decode(History.self, Data(#"{"points":[{"time":1,"cpu":null}]}"#.utf8))
        #expect(none.words("Processor", \.cpu, Words.percent) == "Processor: nothing was measured in the last 24 hours.")
    }

    @Test func theMenuBarSaysTheWorst() async throws {
        let mac = PretendMac(), m = mac.open(), s = try FakeServer()
        #expect(m.mark == .fine && m.words == "No server yet")
        let server = try await m.pair(s.link, as: "Test Mac")
        #expect(m.mark == .asking)
        await server.poll()
        #expect(m.mark == .attention && m.words == "novrin-server: 1 thing needs attention" && server.openAlerts.count == 1)
        s.stop()
        await server.poll()
        #expect(m.mark == .notKnown && m.words.contains("Not reached since"))
    }
}
