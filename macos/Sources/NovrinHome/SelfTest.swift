#if DEBUG
import AppKit
import HomeCore
import SwiftUI

/// `NOVRIN_SELFTEST=<empty folder>` drives the app against `Tests/Support/fake-server.py`, draws what it shows into the folder, and quits.
/// Exit code 0 when everything was right. Nothing is shown, and nothing of the real app is touched.
@MainActor enum SelfTest {
    static let folder = ProcessInfo.processInfo.environment["NOVRIN_SELFTEST"].map { URL(fileURLWithPath: $0, isDirectory: true) }
    static var isRunning: Bool { folder != nil }
    static var timing: Timing {
        var t = Timing()
        (t.watched, t.hidden, t.timeout) = (.milliseconds(400), .milliseconds(800), 3)
        return t
    }
    private static var bad = 0

    static func runIfAsked(_ app: AppDelegate) -> Bool {
        guard let folder else { return false }
        NSApp.setActivationPolicy(.accessory)
        Task {
            try? await Task.sleep(for: .seconds(60))
            say("done within a minute", false)
            exit(1)
        }
        Task {
            do {
                // The app's own data goes into this folder when it starts
                let there = try FileManager.default.contentsOfDirectory(atPath: folder.path).filter { $0 != "data" }
                if there.isEmpty { try await run(app, folder) } else { say("the folder is empty", false) }
            } catch { say("\(error)", false) }
            print(bad == 0 ? "ok   all of it" : "BAD  \(bad) wrong")
            exit(bad == 0 ? 0 : 1)
        }
        return true
    }
    private static func say(_ what: String, _ ok: Bool) { if !ok { bad += 1 }; print(ok ? "ok  " : "BAD ", what); fflush(stdout) }
    private static func rest(_ s: Double = 0.3) async { try? await Task.sleep(for: .seconds(s)) }
    /// Waits for it, for a few seconds.
    private static func expect(_ what: String, _ check: () -> Bool) async {
        let end = Date().addingTimeInterval(6)
        while !check(), Date() < end { await rest(0.05) }
        say(what, check())
    }

    /// A click with the mouse, counted from the top left of the window.
    private static func click(_ x: Double, _ y: Double, _ w: NSWindow) async {
        let p = NSPoint(x: x, y: w.contentView!.bounds.height - y)
        for t in [NSEvent.EventType.leftMouseDown, .leftMouseUp] {
            w.sendEvent(NSEvent.mouseEvent(with: t, location: p, modifierFlags: [], timestamp: ProcessInfo.processInfo.systemUptime, windowNumber: w.windowNumber, context: nil, eventNumber: 0, clickCount: 1, pressure: 1)!)
            await rest(0.05)
        }
        await rest()
    }
    /// The text fields of the window from top to bottom, as they are on the screen.
    private static func fields(_ v: NSView) -> [NSTextField] {
        ((v as? NSTextField).map { $0.isEditable ? [$0] : [] } ?? []) + v.subviews.flatMap(fields)
    }
    private static func place(_ f: NSTextField, _ w: NSWindow) -> NSRect {
        let r = f.convert(f.bounds, to: nil)
        return NSRect(x: r.minX, y: w.contentView!.bounds.height - r.maxY, width: r.width, height: r.height)
    }
    /// Types into the pairing form that is shown, and presses Pair below it, or Return.
    private static func pair(_ address: String, _ code: String, _ w: NSWindow, withReturn: Bool = false) async {
        let all = fields(w.contentView!).sorted { place($0, w).minY < place($1, w).minY }
        guard all.count == 2 else { return say("the form has two fields, not \(all.count)", false) }
        for (f, text) in zip(all, [address, code]) {
            let r = place(f, w)
            await click(r.midX, r.midY, w)
            guard let editor = w.firstResponder as? NSTextView else { return say("a click into a field starts typing", false) }
            editor.selectAll(nil)
            editor.insertText(text, replacementRange: editor.selectedRange())
            await rest(0.1)
        }
        if withReturn {
            _ = w.performKeyEquivalent(with: NSEvent.keyEvent(with: .keyDown, location: .zero, modifierFlags: [], timestamp: ProcessInfo.processInfo.systemUptime, windowNumber: w.windowNumber, context: nil, characters: "\r", charactersIgnoringModifiers: "\r", isARepeat: false, keyCode: 36)!)
            return await rest()
        }
        let last = place(all[1], w)
        await click(last.minX + 12, last.midY + 45, w)
    }

    /// `fake-server.py` in its own folder.
    private final class Server {
        let folder: URL
        private(set) var port = 0, fingerprint = ""
        private var process = Process(), input = Pipe()
        init(_ folder: URL, port: Int? = nil) throws {
            self.folder = folder
            try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
            if let port { try write("\(port)", "port") }
            try start()
        }
        func start() throws {
            let macos = URL(fileURLWithPath: #filePath).deletingLastPathComponent().appendingPathComponent("../..").standardizedFileURL, output = Pipe()
            (process, input) = (Process(), Pipe())
            process.executableURL = URL(fileURLWithPath: "/usr/bin/python3")
            process.arguments = [macos.appendingPathComponent("Tests/Support/fake-server.py").path, folder.path, macos.appendingPathComponent("../fixtures").standardizedFileURL.path]
            (process.standardInput, process.standardOutput) = (input, output)
            try process.run()
            let words = String(decoding: output.fileHandleForReading.availableData, as: UTF8.self).split(whereSeparator: \.isWhitespace)
            guard words.count == 2, let p = Int(words[0]) else { throw CocoaError(.executableLoad) }
            (port, fingerprint) = (p, String(words[1]))
        }
        func stop() { process.terminate(); process.waitUntilExit() }
        func write(_ text: String, _ name: String) throws { try Data(text.utf8).write(to: folder.appendingPathComponent(name), options: .atomic) }
        func alert(_ id: Int, seen: Bool) throws { try write(#"{"alerts":[{"id":\#(id),"level":"critical","title":"Photos stopped","message":"The app does not run.","started":1766411000,"ended":null,"seen":\#(seen)}]}"#, "alerts.json") }
        var log: [String] { ((try? String(contentsOf: folder.appendingPathComponent("log"), encoding: .utf8)) ?? "").split(separator: "\n").map(String.init) }
        func asked(_ what: String) -> Bool { log.contains { $0.contains(what) } }
        func link(_ code: String) -> URL { URL(string: "novrinhome://pair?h=127.0.0.1&p=\(port)&f=\(fingerprint)&c=\(code)")! }
    }

    private static func run(_ app: AppDelegate, _ out: URL) async throws {
        let w = app.window, model = app.model, navigation = app.navigation, code = "7k3qm-x9t2b"
        say("nothing real is touched", app.around.isPretend && model.servers.isEmpty)
        w.setFrameAutosaveName("")
        say("the window cannot get too small", w.contentMinSize == NSSize(width: 940, height: 620))
        w.setContentSize(NSSize(width: 1200, height: 740))
        w.alphaValue = 0
        w.orderFrontRegardless()
        model.windowIsVisible = true
        navigation.windowIsSeen = true
        func shoot(_ n: String) async { await rest(0.6); Snapshot.write(w, to: out.appendingPathComponent(n + ".png").path) }
        // The buttons of a question in the middle of a 1200 x 740 window
        func confirm() async { await click(517, 411, w) }
        func cancel() async { await click(441, 411, w) }

        let s = try Server(out.appendingPathComponent("server")), address = "127.0.0.1:\(s.port)"
        await shoot("1 no server")
        say("the symbol has words", app.symbolWords == "Novrin Home. No server yet")

        // A link asks first
        app.application(NSApp, open: [URL(string: "novrinhome://pair?h=127.0.0.1")!])
        say("a broken link says so", navigation.question == .badLink)
        await rest()
        await click(437, 411, w)
        say("Close closes it", navigation.question == nil)
        app.application(NSApp, open: [s.link(code)])
        await shoot("2 a link asks")
        say("the server hears nothing before the answer", s.log.isEmpty && navigation.question != nil)
        app.application(NSApp, open: [URL(string: "novrinhome://pair?h=127.0.0.1")!])
        say("a second link does not take its place", navigation.question != .badLink && navigation.message != nil)
        navigation.message = nil
        await rest()
        await cancel()
        say("Cancel leaves everything as it was", navigation.question == nil && s.log.isEmpty && model.servers.isEmpty)

        await pair(address, "00000-00000", w)
        await expect("a wrong code says so") { navigation.problem == Problem.wrongCode.text && !navigation.isBusy }
        say("and keeps nothing", model.servers.isEmpty)
        await shoot("3 wrong code")
        await pair(address, code, w, withReturn: true)
        await expect("paired by address and code") { model.servers.first?.state == .current }
        guard let first = model.servers.first else { return s.stop() }
        await expect("the symbol says how it is") { app.symbolWords == "Novrin Home. novrin-server: \(first.sentence)" && app.symbolWords.contains("attention") }

        app.application(NSApp, open: [s.link(code)])
        await rest()
        await confirm()
        await expect("paired by link, still one server") { navigation.question == nil && model.servers.count == 1 && model.servers[0] !== first && model.servers[0].state == .current }
        guard let server = model.servers.first else { return s.stop() }
        await expect("the old key is given back") { s.asked("POST /api/v1/logout") }

        // Every section, with the mouse
        for (n, id) in ["home", "disks", "temperatures", "services", "vpn", "backups"].enumerated() {
            await click(110, 84 + 52 * Double(n), w)
            say("section \(id)", navigation.section == id)
            await shoot("4 \(id)")
        }
        say("the graphs are there", server.history?.points.isEmpty == false)

        // A new alert is told once, and seen when the page is open
        await expect("the first alerts are read") { server.alerts != nil }
        say("alerts from before are not told", app.pretendNotifier.told.isEmpty)
        let id = (server.alerts?.map(\.id).max() ?? 0) + 1
        try s.alert(id, seen: false)
        await expect("a new alert is told") { app.pretendNotifier.told.map(\.title) == ["Photos stopped"] }
        await rest(1.5)
        say("only once", app.pretendNotifier.told.count == 1)
        say("not seen yet", server.unseen == 1 && !s.asked("alerts/seen"))
        await click(110, 84 + 52 * 6, w)
        await expect("section alerts marks it as seen") { navigation.section == "alerts" && s.asked("POST /api/v1/alerts/seen") }
        try s.alert(id, seen: true)
        await expect("nothing is new") { server.unseen == 0 }
        await shoot("5 alerts")

        // The panel of the menu bar, without opening it
        let panel = Snapshot.window(app.panel)
        panel.alphaValue = 0
        panel.orderFrontRegardless()
        await rest()
        Snapshot.write(panel, to: out.appendingPathComponent("6 panel.png").path)
        say("the panel knows the open alert", server.openAlerts.map(\.id) == [id])
        navigation.section = "home"
        await click(panel.frame.width - 45, panel.frame.height - 85, panel)
        say("Show in the panel goes to the alerts", navigation.section == "alerts")
        panel.close()

        // Settings
        await click(110, 740 - 38, w)
        say("section settings", navigation.section == "settings")
        await expect("the paired apps are listed") { server.devices?.count == 2 }
        await shoot("7 settings")
        guard let phone = server.devices?.first(where: { $0.thisOne != true }) else { return s.stop() }
        navigation.ask(.remove(phone, server.id))
        await rest()
        await confirm()
        await expect("a paired app is removed") { navigation.question == nil && server.devices?.count == 1 && s.asked("devices/remove") }

        // Gone and back
        navigation.section = "home"
        s.stop()
        await expect("a server that is gone: not reached since") { if case .notReachedSince = server.state { server.status != nil } else { false } }
        await shoot("8 gone")
        let other = try Server(out.appendingPathComponent("other"), port: s.port)
        await expect("another certificate is refused") { server.state == .otherCertificate }
        await shoot("9 other certificate")
        say("and gets no request", !other.asked("request"))
        other.stop()
        try s.start()
        server.refresh()
        await expect("back again") { server.state == .current }

        try s.write("refused", "mode")
        await expect("a refused key: pair again") { server.state == .pairAgain }
        await shoot("10 pair again")
        try s.write("ok", "mode")
        navigation.ask(.pairAnother(address: ""))
        app.application(NSApp, open: [s.link(code)])
        if case .pair = navigation.question { say("a link takes the place of the pairing form", true) } else { say("a link takes the place of the pairing form", false) }
        navigation.close()
        navigation.ask(.pairAnother(address: server.address.label))
        await rest()
        await pair(address, code, w)
        await expect("paired again, still one server") { navigation.question == nil && model.servers.count == 1 && model.servers[0].state == .current }
        say("the same alert is not told again", app.pretendNotifier.told.count == 1)

        // Closed, and still there
        w.performClose(nil)
        await rest()
        say("closing leaves the app in the menu bar", !w.isVisible && NSApp.isRunning && NSApp.activationPolicy() == .accessory)
        let before = s.log.count
        await expect("and it goes on asking") { s.log.count > before + 3 }
        _ = app.applicationShouldHandleReopen(NSApp, hasVisibleWindows: false)
        say("it opens again", w.isVisible)

        let logouts = s.log.filter { $0.contains("logout") }.count
        navigation.ask(.forget(model.servers[0].id, name: model.servers[0].name))
        await rest()
        await confirm()
        await expect("forgotten") { navigation.question == nil && model.servers.isEmpty && navigation.message == nil }
        say("and the server was told", s.log.filter { $0.contains("logout") }.count == logouts + 1)
        await shoot("11 forgotten")
        s.stop()
    }
}
#endif
