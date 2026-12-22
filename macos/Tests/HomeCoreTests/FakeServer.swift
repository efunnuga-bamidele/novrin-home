import Foundation
@testable import HomeCore
import Testing

let goodCode = "7k3qm-x9t2b", goodToken = "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8"

/// `Tests/Support/fake-server.py`, with its own folder and certificate.
final class FakeServer {
    let folder: URL
    private(set) var port = 0, fingerprint = ""
    private var process = Process(), input = Pipe(), ended = DispatchSemaphore(value: 0)
    var address: ServerAddress { ServerAddress(host: "127.0.0.1", port: port)! }
    var link: PairLink { PairLink("novrinhome://pair?h=127.0.0.1&p=\(port)&f=\(fingerprint)&c=\(goodCode)")! }

    /// On a given port to stand in for another server that has stopped.
    init(port: Int? = nil) throws {
        folder = FileManager.default.temporaryDirectory.appendingPathComponent("novrin-home-server-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        if let port { try write("\(port)", to: "port") }
        try start()
    }
    deinit { stop(); try? FileManager.default.removeItem(at: folder) }

    func start() throws {
        (process, input, ended) = (Process(), Pipe(), DispatchSemaphore(value: 0))
        let output = Pipe()
        process.terminationHandler = { [ended] _ in ended.signal() }
        process.executableURL = URL(fileURLWithPath: "/usr/bin/python3")
        process.arguments = [URL(fileURLWithPath: #filePath).deletingLastPathComponent().appendingPathComponent("../Support/fake-server.py").standardizedFileURL.path, folder.path, fixtures.path]
        (process.standardInput, process.standardOutput) = (input, output)
        try process.run()
        let words = String(decoding: output.fileHandleForReading.availableData, as: UTF8.self).split(whereSeparator: \.isWhitespace)
        try #require(words.count == 2)
        (port, fingerprint) = (Int(words[0])!, String(words[1]))
    }
    /// `waitUntilExit` waits for ever now and then when it is called away from the main thread.
    func stop() { if process.isRunning { process.terminate(); _ = ended.wait(timeout: .now() + 10) } }

    func write(_ text: String, to name: String) throws { try Data(text.utf8).write(to: folder.appendingPathComponent(name), options: .atomic) }
    func mode(_ mode: String) throws { try write(mode, to: "mode") }
    func alerts(_ list: [(id: Int, open: Bool)]) throws {
        try write(#"{"alerts":["# + list.map { #"{"id":\#($0.id),"level":"warning","title":"Alert \#($0.id)","message":"m","started":1,"ended":\#($0.open ? "null" : "2"),"seen":false}"# }.joined(separator: ",") + "]}", to: "alerts.json")
    }
    var log: [String] { ((try? String(contentsOf: folder.appendingPathComponent("log"), encoding: .utf8)) ?? "").split(separator: "\n").map(String.init) }
    var requests: [String] { log.filter { $0.hasPrefix("request") } }
}

@MainActor func eventually(within seconds: Double = 8, _ what: () -> Bool) async -> Bool {
    let end = Date().addingTimeInterval(seconds)
    while !what() { if Date() > end { return false }; try? await Task.sleep(for: .milliseconds(20)) }
    return true
}
