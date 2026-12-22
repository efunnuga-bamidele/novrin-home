import AppKit
import HomeCore
import NovrinKit
import NovrinUI
import UserNotifications

@MainActor final class AppDelegate: NSObject, NSApplicationDelegate, NSWindowDelegate, UNUserNotificationCenterDelegate {
    let around: Surroundings
    let model: HomeModel
    let navigation: Navigation
    let pretendNotifier = PretendNotifier()
    private(set) lazy var window: NSWindow = {
        let w = AppWindow.make(title: "Novrin Home", content: RootView(navigation: navigation, around: around))
        w.delegate = self
        return w
    }()

    override init() {
        let e = ProcessInfo.processInfo.environment
        var demo: String?
        #if DEBUG
        demo = e["NOVRIN_DEMO"]
        #endif
        let isPretend = demo != nil || e["NOVRIN_DATA"]?.isEmpty == false || Bundle.main.bundleURL.pathExtension != "app"
        around = Surroundings(isPretend: isPretend)
        // An example never touches the real list of servers
        let folder = demo == nil ? AppFolder(app: "Novrin Home") : AppFolder(url: FileManager.default.temporaryDirectory.appendingPathComponent("novrin-home-demo-\(UUID().uuidString)"))
        model = isPretend ? HomeModel(folder: folder, tokens: MemoryTokens(), notifier: pretendNotifier) : .standard()
        navigation = Navigation(model)
        #if DEBUG
        if let demo { do { try Demo.fill(model, from: demo) } catch { print("BAD  the examples could not be read: \(error)") } }
        #endif
        super.init()
    }

    func applicationWillFinishLaunching(_ notification: Notification) {
        NSApp.mainMenu = MainMenu.make(app: "Novrin Home")
        if !around.isPretend { UNUserNotificationCenter.current().delegate = self }
    }
    func applicationDidFinishLaunching(_ notification: Notification) {
        model.start()
        #if DEBUG
        if Snapshot.runIfAsked(window) { return }
        #endif
        showWindow()
    }
    func applicationWillTerminate(_ notification: Notification) { model.stop() }
    func applicationShouldHandleReopen(_ sender: NSApplication, hasVisibleWindows: Bool) -> Bool { showWindow(); return false }
    func windowDidChangeOcclusionState(_ notification: Notification) { model.windowIsVisible = window.occlusionState.contains(.visible) }

    func showWindow() {
        NSApp.setActivationPolicy(.regular)
        window.makeKeyAndOrderFront(nil)
        NSApp.activate()
    }

    /// `novrinhome:` links only open a question.
    func application(_ application: NSApplication, open urls: [URL]) {
        guard let url = urls.first else { return }
        navigation.open(url)
        showWindow()
    }

    nonisolated func userNotificationCenter(_ center: UNUserNotificationCenter, willPresent notification: UNNotification) async -> UNNotificationPresentationOptions { [.banner, .list, .sound] }
    nonisolated func userNotificationCenter(_ center: UNUserNotificationCenter, didReceive response: UNNotificationResponse) async {
        let server = (response.notification.request.content.userInfo["server"] as? String).flatMap(UUID.init)
        await MainActor.run { navigation.open(server: server); showWindow() }
    }
}

IconExport.runIfAsked(emblem: .home, palette: .teal)
let delegate = AppDelegate()
NSApplication.shared.delegate = delegate
NSApp.setActivationPolicy(.accessory)
NSApp.run()
