import Foundation
import UserNotifications

public struct AlertNotice: Sendable, Equatable {
    public let id: String
    public let server: UUID
    public let title, subtitle, body: String

    /// One for each, or one for all when there are more than three.
    static func about(_ alerts: [HomeAlert], server: UUID, name: String) -> [AlertNotice] {
        guard alerts.count > 3 else { return alerts.map { AlertNotice(id: "\(server)-\($0.id)", server: server, title: $0.title, subtitle: name, body: $0.message ?? "") } }
        return [AlertNotice(id: "\(server)-\(alerts.map(\.id).max()!)", server: server, title: "\(alerts.count) new alerts", subtitle: name, body: alerts.prefix(3).map(\.title).joined(separator: ", ") + " and more")]
    }
}

public protocol AlertNotifier: Sendable {
    /// After pairing: the moment to ask whether notifications are wanted.
    func prepare() async
    func post(_ notice: AlertNotice) async
}

/// Only for the real app: the notification centre stops a program that has no bundle.
public struct SystemNotifier: AlertNotifier {
    public init() {}
    public func prepare() async { _ = try? await UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound]) }
    public func post(_ notice: AlertNotice) async {
        let content = UNMutableNotificationContent()
        content.title = notice.title
        content.subtitle = notice.subtitle
        content.body = notice.body
        content.sound = .default
        content.threadIdentifier = notice.server.uuidString
        content.userInfo = ["server": notice.server.uuidString]
        try? await UNUserNotificationCenter.current().add(UNNotificationRequest(identifier: notice.id, content: content, trigger: nil))
    }
}
