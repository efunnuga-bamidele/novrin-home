import HomeCore
import NovrinUI
import SwiftUI

struct OverviewPage: View {
    let server: ServerModel
    let status: Status
    let go: (String) -> Void
    var body: some View {
        Scroll(title: server.name, note: status.uptimeSeconds == nil ? "How long it has been on: not known" : "On for \(Words.duration(status.uptimeSeconds))") {
            if server.state == .current {
                HStack(spacing: 10) {
                    Image(systemName: server.mark.symbol).foregroundStyle(server.mark.colour).accessibilityHidden(true)
                    Text(server.sentence)
                }
                .font(.system(size: 18, weight: .medium)).padding(.bottom, 4)
            }
            if !status.troubles.isEmpty {
                Pane(title: "Needs attention") {
                    ForEach(Array(status.troubles.enumerated()), id: \.offset) { _, t in
                        HStack { Line(title: t.title, notes: [t.detail], level: t.level); if t.section != "home" { Button("Show") { go(t.section) }.buttonStyle(.chip).accessibilityLabel("Show \(t.title)") } }
                    }
                }
            }
            HStack(alignment: .top, spacing: 14) {
                tile("Processor", Words.percent(status.cpu?.percent), status.cpu?.cores.map { "\(Words.whole($0)) cores" })
                tile("Memory", Words.percent(status.memory?.percent), status.memory?.used == nil || status.memory?.total == nil ? nil : "\(Words.bytes(status.memory?.used)) of \(Words.bytes(status.memory?.total))")
                tile("Temperature", Words.celsius(status.mainTemperature?.celsius), status.mainTemperature.map { $0.name ?? $0.id })
                tile("Network", "↓ " + Words.rate(status.network?.receivedPerSecond), "↑ " + Words.rate(status.network?.sentPerSecond), spoken: "Received \(Words.rate(status.network?.receivedPerSecond)), sent \(Words.rate(status.network?.sentPerSecond))")
            }
            .fixedSize(horizontal: false, vertical: true)
            HStack(alignment: .top, spacing: 14) {
                card("Disks", "disks", status.disks.map { ($0.name ?? $0.id, $0.percent == nil ? Words.unknown : "\(Words.percent($0.percent)) used", $0.level) }, none: "No disks were found.")
                card("Backups", "backups", status.backups.map { ($0.name ?? $0.id, status.lastGood($0), $0.level) }, none: "No backups are set up.")
                card("VPN devices", "vpn", (status.vpn.map { $0.enabled == true || $0.devices.isEmpty ? [] : [("VPN", $0.word, $0.level)] } ?? []) + (status.vpn?.devices ?? []).map { ($0.name, $0.online == true ? "Connected" : $0.online == false ? "Not connected" : Words.unknown, nil) }, none: status.vpn?.word ?? Words.unknown)
            }
            .fixedSize(horizontal: false, vertical: true)
            Graphs(server: server)
            Pane(title: "About this server") {
                Note([status.os ?? "System: not known", status.cpu?.model ?? "Processor: not known", "Novrin Home \(status.version ?? "of unknown version")"].joined(separator: ", "))
                Note("Next automatic update: \(status.updates?.nextRun ?? Words.unknown)")
            }
        }
    }

    private func tile(_ title: String, _ value: String, _ note: String?, spoken: String? = nil) -> some View {
        Pane(title: title) {
            Text(value).font(.system(size: 22, weight: .light)).monospacedDigit().lineLimit(1).minimumScaleFactor(0.6)
            if let note { Note(note) }
        }
        .accessibilityElement(children: .ignore).accessibilityLabel("\(title): \(spoken ?? [value, note].compactMap(\.self).joined(separator: ", "))")
    }
    private func card(_ title: String, _ section: String, _ rows: [(String, String, Level?)], none: String) -> some View {
        Pane(title: title) {
            if rows.isEmpty { Note(none) }
            ForEach(Array(rows.prefix(4).enumerated()), id: \.offset) { _, r in
                HStack(alignment: .firstTextBaseline, spacing: 8) {
                    if let l = r.2 { Image(systemName: l.symbol).font(.system(size: 12)).foregroundStyle(l.colour).accessibilityLabel(l.word) }
                    VStack(alignment: .leading, spacing: 1) { Text(r.0).font(.system(size: 14, weight: .medium)); Note(r.1) }
                }
                .accessibilityElement(children: .combine)
            }
            if rows.count > 4 { Note("and \(rows.count - 4) more") }
            Spacer(minLength: 0)
            Button("Show") { go(section) }.buttonStyle(.chip).accessibilityLabel("Show \(title)")
        }
    }
}

struct Graphs: View {
    let server: ServerModel
    var only: String?
    @State private var problem: String?
    var body: some View {
        VStack(spacing: 14) {
            if let problem, server.state == .current { Note("The graphs could not be read. \(problem)") }
            if only == nil {
                HStack(spacing: 14) { Graph.processor(server.history); Graph.memory(server.history) }
                HStack(spacing: 14) { Graph.temperature(server.history); Graph.network(server.history) }
            } else { Graph.temperature(server.history) }
        }
        .task(id: server.state == .current) {
            while server.state == .current, !Task.isCancelled {
                do { try await server.loadHistory(); problem = nil } catch { problem = error.localizedDescription }
                try? await Task.sleep(for: .seconds(300))
            }
        }
    }
}

/// Disks, temperatures, services, VPN devices and backups in full.
struct ListPage: View {
    let section: String
    let server: ServerModel
    let status: Status
    var body: some View {
        switch section {
        case "disks":
            Scroll(title: "Disks") {
                rows(status.disks, none: "The server found no disks.") { d in
                    Line(title: d.name ?? d.id, notes: ["Used: \(Words.percent(d.percent)). Free: \(Words.bytes(d.free)). Size: \(Words.bytes(d.total))", [d.path, d.filesystem].compactMap(\.self).joined(separator: ", ")], level: d.level, part: d.percent)
                }
            }
        case "temperatures":
            Scroll(title: "Temperatures") {
                rows(status.temperatures, none: "The server found no temperature sensors.") { t in
                    Line(title: t.name ?? t.id, notes: ["Now: \(Words.celsius(t.celsius))", "High from: \(Words.celsius(t.high)). Critical from: \(Words.celsius(t.critical))"], level: t.level)
                }
                Graphs(server: server, only: "temperature")
            }
        case "services":
            Scroll(title: "Services") {
                rows(status.services, none: "No apps or websites are watched on this server.") { s in
                    Line(title: s.name ?? s.id, notes: [s.kind == "website" ? "Website" : s.kind == "app" ? "App" : "Service", s.detail == s.word ? nil : s.detail].compactMap(\.self), level: s.level, word: s.word)
                }
            }
        case "vpn":
            Scroll(title: "VPN devices", note: status.vpn?.word ?? Words.unknown) {
                if let v = status.vpn, v.level.needsAttention { StateWord(level: v.level) }
                rows(status.vpn?.devices ?? [], none: "No devices are set up for the VPN.") { d in
                    Line(title: d.name, notes: ["Last seen: \(d.lastSeen == nil ? Words.unknown : status.ago(d.lastSeen))"], level: d.online == true ? .ok : .unknown, word: d.online == true ? "Connected" : d.online == false ? "Not connected" : Words.unknown, symbol: d.online == false ? "circle" : nil)
                }
            }
        default:
            Scroll(title: "Backups") {
                rows(status.backups, none: "No backups are set up on this server.") { b in
                    Line(title: b.name ?? b.id, notes: ["Last good one: \(status.lastGood(b))\(b.lastOk == nil ? "" : ", \(Words.moment(b.lastOk))")", b.lastOk == nil ? nil : b.detail, b.targets.isEmpty ? nil : "Kept on: \(b.targets.joined(separator: ", "))", b.maxAge.map { "Expected at least every \(Words.duration($0))" }].compactMap(\.self), level: b.level)
                }
            }
        }
    }
    @ViewBuilder private func rows<T>(_ all: [T], none: String, @ViewBuilder row: @escaping (T) -> Line) -> some View {
        if all.isEmpty { Pane { Note(none) } }
        ForEach(Array(all.enumerated()), id: \.offset) { _, x in Pane { row(x) } }
    }
}

struct AlertsPage: View {
    let server: ServerModel
    let isWatched: Bool
    /// Stays "New" for as long as the page is open.
    @State private var new: Set<Int> = []
    @State private var problem: String?
    var body: some View {
        Scroll(title: "Alerts") {
            if let problem { Note("The alerts could not be marked as seen. \(problem)") }
            if let all = server.alerts {
                if all.isEmpty { Pane { Note("There were no alerts.") } }
                ForEach(all) { a in
                    Pane {
                        Line(title: a.title + (new.contains(a.id) ? " (new)" : ""), notes: [a.message, a.isOpen ? "Since \(Words.moment(a.started))" : "\(Words.moment(a.started)) to \(Words.moment(a.ended))"].compactMap(\.self), level: a.isOpen ? a.level : .ok, word: a.isOpen ? "Open, \(a.level.word.lowercased())" : "Over")
                    }
                }
            } else { Pane { Note("The alerts were not read yet.") } }
        }
        .task(id: isWatched ? [server.unseen, server.state == .current ? 1 : 0] : []) {
            guard isWatched, server.unseen > 0 else { return }
            new.formUnion(server.alerts?.filter { $0.seen == false }.map(\.id) ?? [])
            do { try await server.markAlertsSeen(); problem = nil } catch { problem = error.localizedDescription }
        }
    }
}
