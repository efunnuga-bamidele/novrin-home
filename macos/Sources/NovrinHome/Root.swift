import HomeCore
import NovrinUI
import SwiftUI

struct RootView: View {
    @Bindable var navigation: Navigation
    let around: Surroundings
    @State private var hidden: String?
    private var model: HomeModel { navigation.model }

    private var sections: [AppSection] {
        let new = navigation.server?.unseen ?? 0
        return [
            AppSection("home", "Overview", emblem: .home, palette: .teal), AppSection("disks", "Disks", emblem: .disks, palette: .teal),
            AppSection("temperatures", "Temperatures", emblem: .temperatures, palette: .teal), AppSection("services", "Services", emblem: .services, palette: .teal),
            AppSection("vpn", "VPN devices", emblem: .vpn, palette: .teal), AppSection("backups", "Backups", emblem: .backups, palette: .teal),
            AppSection("alerts", new > 0 ? "Alerts, \(new) new" : "Alerts", emblem: .alerts, palette: .teal), AppSection("settings", "Settings", emblem: .settings, palette: .teal, atBottom: true),
        ]
    }

    var body: some View {
        ZStack {
            Shell(sections, current: $navigation.section) { id in
                VStack(spacing: 10) {
                    if let t = model.trouble, t != hidden { Banner(symbol: "exclamationmark.triangle.fill", title: t) { Button("Dismiss") { hidden = t } } }
                    if let m = navigation.message { Banner(symbol: "info.circle.fill", title: m) { Button("Dismiss") { navigation.message = nil } } }
                    if model.servers.count > 1 { chooser }
                    if id == "settings" { SettingsPage(navigation: navigation, around: around) } else if let s = navigation.server { page(id, s).id(s.id) } else { PairPage(navigation: navigation) }
                }
            }
            .disabled(navigation.question != nil).accessibilityHidden(navigation.question != nil)
            if let q = navigation.question { QuestionView(question: q, navigation: navigation).foregroundStyle(.white).environment(\.palette, .teal).environment(\.colorScheme, .dark).ignoresSafeArea() }
        }
    }

    private var chooser: some View {
        Picker("Server", selection: Binding { navigation.server?.id } set: { navigation.chosen = $0 }) {
            ForEach(model.servers) { Text("\($0.name): \($0.sentence)").tag(Optional($0.id)) }
        }
        .frame(maxWidth: 460)
    }

    @ViewBuilder private func page(_ id: String, _ s: ServerModel) -> some View {
        if let status = s.status {
            if s.numbersAreOld {
                Banner(symbol: s.mark.symbol, title: s.sentence, text: why(s)) { action(s) }
            }
            Group {
                switch id {
                case "home": OverviewPage(server: s, status: status) { navigation.section = $0 }
                case "alerts": AlertsPage(server: s, isWatched: navigation.windowIsSeen)
                default: ListPage(section: id, server: s, status: status)
                }
            }
            .saturation(s.numbersAreOld ? 0 : 1).opacity(s.numbersAreOld ? 0.7 : 1)
        } else {
            VStack(spacing: 16) {
                if s.state == .loading { ProgressView() } else { Image(systemName: s.mark.symbol).font(.system(size: 44, weight: .light)).foregroundStyle(s.mark.colour).accessibilityHidden(true) }
                PageHead(title(s), note: "\(s.name), \(s.address.label)")
                if s.state != .loading { Note([s.sentence, why(s)].compactMap(\.self).joined(separator: " ")).multilineTextAlignment(.center).frame(maxWidth: 460) }
                action(s).buttonStyle(.chip)
            }
            .padding(40).frame(maxWidth: .infinity, maxHeight: .infinity)
        }
    }
    private func title(_ s: ServerModel) -> String {
        switch s.state {
        case .loading: "Asking the server"
        case .neverReached: "Not reached yet"
        case .pairAgain: "Pair again"
        case .otherCertificate: "Another server answered"
        case .current, .notReachedSince, .notMeasuredSince: "No numbers yet"
        }
    }
    private func why(_ s: ServerModel) -> String? {
        let old = s.status == nil ? "" : "These are the numbers from \((s.reached ?? .distantPast).formatted(date: .abbreviated, time: .shortened))."
        return switch s.state {
        case .notReachedSince(_, let p): p.text + (s.status == nil ? "" : " The numbers are from then.")
        case .notMeasuredSince: "It answers, but its numbers do not change. Starting Novrin Home again on the server can help."
        case .otherCertificate: "If you set up the server anew, forget it in Settings and pair again. \(old)"
        case .neverReached, .current: nil
        case .loading, .pairAgain: old.isEmpty || s.reached == nil ? nil : old
        }
    }
    @ViewBuilder private func action(_ s: ServerModel) -> some View {
        switch s.state {
        case .loading, .current: EmptyView()
        case .neverReached, .notReachedSince, .notMeasuredSince: Button("Try Again") { s.refresh() }
        case .pairAgain: Button("Pair Again…") { navigation.ask(.pairAnother(address: s.address.label)) }
        case .otherCertificate: Button("Open Settings") { navigation.section = "settings" }
        }
    }
}
