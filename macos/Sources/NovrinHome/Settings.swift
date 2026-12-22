import HomeCore
import NovrinUI
import SwiftUI

struct SettingsPage: View {
    let navigation: Navigation
    let around: Surroundings
    @State private var problem: String?

    var body: some View {
        Scroll(title: "Settings") {
            Pane(title: "Servers") {
                ForEach(navigation.model.servers) { s in
                    SettingRow(s.name, note: "\(s.address.label). \(s.sentence)") {
                        Button("Forget…") { navigation.ask(.forget(s.id, name: s.name)) }.buttonStyle(.chip).accessibilityLabel("Forget \(s.name)")
                    }
                }
                Button("Pair Another Server…") { navigation.ask(.pairAnother(address: "")) }.buttonStyle(.chip)
            }
            if let s = navigation.server {
                Pane(title: "Apps paired with \(s.name)") {
                    if let problem { Note("The list could not be read. \(problem)") } else if s.devices == nil { Note("The list is not here yet.") }
                    ForEach(s.devices ?? []) { d in
                        SettingRow(d.name ?? "Name not known", note: d.thisOne == true ? "This Mac. To remove it, forget the server." : "Last seen: \(d.lastSeen == nil ? Words.unknown : s.status?.ago(d.lastSeen) ?? Words.moment(d.lastSeen))") {
                            if d.thisOne != true { Button("Remove…") { navigation.ask(.remove(d, s.id)) }.buttonStyle(.chip).accessibilityLabel("Remove \(d.name ?? "this app")") }
                        }
                    }
                }
                .task(id: s.id) { do { try await s.loadDevices(); problem = nil } catch { problem = error.localizedDescription } }
            }
            Pane(title: "This Mac") {
                SettingRow("Notifications", note: notices) {
                    switch around.notices {
                    case .notAsked: Button("Allow…") { Task { await around.askForNotices() } }.buttonStyle(.chip)
                    case .on, .off: Button("Open System Settings") { around.openNoticeSettings() }.buttonStyle(.chip)
                    case .notKnown: EmptyView()
                    }
                }
                SettingRow("Start at login", note: around.loginProblem ?? "Novrin Home can only tell you about alerts while it is running.") {
                    Toggle("Start at login", isOn: Binding { around.opensAtLogin } set: { around.setLogin($0) }).toggleStyle(.switch).labelsHidden()
                }
            }
        }
        .task { await around.look() }
        .onReceive(NotificationCenter.default.publisher(for: NSApplication.didBecomeActiveNotification)) { _ in Task { await around.look() } }
    }
    private var notices: String {
        switch around.notices {
        case .on: "On. Each new alert is shown once."
        case .off: "Off in System Settings. New alerts are only shown in this window."
        case .notAsked: "macOS has not asked you yet."
        case .notKnown: Words.unknown
        }
    }
}
