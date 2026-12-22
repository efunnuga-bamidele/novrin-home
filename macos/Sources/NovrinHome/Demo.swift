#if DEBUG
import AppKit
import HomeCore
import SwiftUI

/// `NOVRIN_DEMO=<fixtures folder>` shows the shared example answers without a server.
/// `NOVRIN_DEMO_STATE` picks how the server is doing: current (default), loading, never, since, pairagain, certificate, unknown, several.
@MainActor enum Demo {
    /// `NOVRIN_DEMO_ASK` opens a question: link, badlink, another, forget, remove.
    static func ask(_ navigation: Navigation) {
        guard let what = ProcessInfo.processInfo.environment["NOVRIN_DEMO_ASK"], let s = navigation.server else { return }
        switch what {
        case "link": navigation.open(URL(string: "novrinhome://pair?h=192.168.1.10&p=8686&f=\(String(repeating: "a", count: 64))&c=ABCDEFGHJK")!)
        case "badlink": navigation.open(URL(string: "novrinhome://pair?h=192.168.1.10")!)
        case "another": navigation.ask(.pairAnother(address: ""))
        case "forget": navigation.ask(.forget(s.id, name: s.name))
        case "remove": if let d = s.devices?.last { navigation.ask(.remove(d, s.id)) }
        default: print("BAD  no such question: \(what)")
        }
    }
    static func fill(_ model: HomeModel, from folder: String) throws {
        func read<T: Decodable>(_ type: T.Type, _ name: String) throws -> T { try Answers.decode(type, Data(contentsOf: URL(fileURLWithPath: folder).appendingPathComponent(name))) }
        let status = try read(Status.self, "status.json"), alerts = try read(AlertList.self, "alerts.json").alerts, history = try read(History.self, "history.json")
        let apps = try Answers.decode([PairedApp].self, Data(#"[{"id":"a","name":"This Mac","last_seen":1766412000,"this_one":true},{"id":"b","name":"Phone","last_seen":1766411000,"this_one":false}]"#.utf8))
        let address = ServerAddress(host: "192.168.1.10", port: 8686)!, server = model.pretend(name: "novrin-server", address: address)
        let then = Date().addingTimeInterval(-7200)
        func old(_ s: ServerModel.State) { server.pretend(s, status: status, reached: then, alerts: alerts, history: history, devices: apps) }
        switch ProcessInfo.processInfo.environment["NOVRIN_DEMO_STATE"] ?? "current" {
        case "loading": server.pretend(.loading)
        case "never": server.pretend(.neverReached(.notReached))
        case "since": old(.notReachedSince(then, .notReached))
        case "pairagain": old(.pairAgain)
        case "certificate": server.pretend(.otherCertificate)
        case "unknown": server.pretend(.current, status: try Answers.decode(Status.self, Data(#"{"time":1766412000,"disks":[{"id":"/"}],"temperatures":[],"backups":[{"id":"Photos"}],"services":[]}"#.utf8)), reached: Date(), alerts: [], history: try Answers.decode(History.self, Data(#"{"points":[]}"#.utf8)))
        case "several":
            old(.current)
            model.pretend(name: "attic", address: ServerAddress(host: "192.168.1.11", port: 8686)!).pretend(.neverReached(.notReached))
        default: old(.current)
        }
    }
}

/// `NOVRIN_SNAPSHOT=out.png` draws the window (with `NOVRIN_PANEL=1` the panel of the menu bar; its size is `smallest`) to a file and quits, without showing it. `NOVRIN_SIZE=1200x900` sets its size, `smallest` takes the smallest one people can make.
@MainActor enum Snapshot {
    static func runIfAsked(_ window: NSWindow) -> Bool {
        let e = ProcessInfo.processInfo.environment
        guard let path = e["NOVRIN_SNAPSHOT"] else { return false }
        NSApp.setActivationPolicy(.accessory)
        window.setFrameAutosaveName("")
        let least = window.contentMinSize
        guard least.width > 0, least.height > 0 else { print("BAD  the window has no smallest size"); exit(1) }
        let size = e["NOVRIN_SIZE"] == "smallest" ? [least.width, least.height] : (e["NOVRIN_SIZE"] ?? "1200x740").split(separator: "x").compactMap { Double($0) }
        if size.count == 2 { window.setContentSize(NSSize(width: size[0], height: size[1])) }
        window.alphaValue = 0
        window.ignoresMouseEvents = true
        window.orderFrontRegardless()
        Task {
            try? await Task.sleep(for: .seconds(1.5))
            write(window, to: path)
            exit(0)
        }
        return true
    }
    /// Holds the panel of the menu bar, in its own size.
    static func window(_ panel: PanelView) -> NSWindow {
        let host = NSHostingView(rootView: panel), w = NSWindow(contentRect: NSRect(origin: .zero, size: host.fittingSize), styleMask: .borderless, backing: .buffered, defer: false)
        w.isReleasedWhenClosed = false
        w.contentView = host
        w.contentMinSize = host.fittingSize
        return w
    }
    static func write(_ window: NSWindow, to path: String) {
        guard let view = window.contentView, let rep = view.bitmapImageRepForCachingDisplay(in: view.bounds) else { return }
        view.cacheDisplay(in: view.bounds, to: rep)
        try? rep.representation(using: .png, properties: [:])?.write(to: URL(fileURLWithPath: path))
    }
}
#endif
