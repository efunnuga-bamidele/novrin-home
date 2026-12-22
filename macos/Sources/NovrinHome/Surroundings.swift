import AppKit
import HomeCore
import NovrinKit
import os
import UserNotifications

/// What the app asks of macOS itself. While something is tried out, all of it is pretended.
@MainActor @Observable final class Surroundings {
    enum Notices: Equatable { case notKnown, on, off, notAsked }
    let isPretend: Bool
    private(set) var notices = Notices.notKnown
    private(set) var opensAtLogin = false
    private(set) var loginProblem: String?

    /// The notification centre stops a program that is not in a bundle.
    init(isPretend: Bool) {
        self.isPretend = isPretend
        if isPretend { notices = .on }
    }

    func look() async {
        guard !isPretend else { return }
        opensAtLogin = LoginItem.isOn
        notices = switch await UNUserNotificationCenter.current().notificationSettings().authorizationStatus {
        case .notDetermined: .notAsked
        case .denied: .off
        default: .on
        }
    }

    func setLogin(_ on: Bool) {
        loginProblem = nil
        guard !isPretend else { return opensAtLogin = on }
        do { try LoginItem.set(on) } catch { loginProblem = "macOS did not accept this: \(error.localizedDescription)" }
        if on, LoginItem.needsApproval { loginProblem = "Allow Novrin Home in Login Items to finish."; LoginItem.openSettings() }
        opensAtLogin = LoginItem.isOn
    }

    func askForNotices() async {
        guard !isPretend else { return notices = .on }
        await SystemNotifier().prepare()
        await look()
    }
    func openNoticeSettings() {
        guard !isPretend, let url = URL(string: "x-apple.systempreferences:com.apple.Notifications-Settings.extension?id=\(Bundle.main.bundleIdentifier ?? "")") else { return }
        NSWorkspace.shared.open(url)
    }
}

/// Keeps what would have been a notification.
final class PretendNotifier: AlertNotifier {
    private let all = OSAllocatedUnfairLock<[AlertNotice]>(initialState: [])
    var told: [AlertNotice] { all.withLock { $0 } }
    func prepare() async {}
    func post(_ notice: AlertNotice) async { all.withLock { $0.append(notice) } }
}
