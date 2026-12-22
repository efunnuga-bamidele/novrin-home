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

    private var menuBar: MenuBar?
    private var windowIsSeen = false { didSet { look() } }
    private var panelIsOpen = false { didSet { look() } }

    override init() {
        let e = ProcessInfo.processInfo.environment
        var demo: String?
        #if DEBUG
        demo = e["NOVRIN_DEMO"]
        #endif
        var timing = Timing(), test: AppFolder?
        #if DEBUG
        if let f = SelfTest.folder { (timing, test) = (SelfTest.timing, AppFolder(url: f.appendingPathComponent("data"))) }
        #endif
        let isPretend = demo != nil || test != nil || e["NOVRIN_DATA"]?.isEmpty == false || Bundle.main.bundleURL.pathExtension != "app"
        around = Surroundings(isPretend: isPretend)
        // An example never touches the real list of servers
        let folder = test ?? (demo == nil ? AppFolder(app: "Novrin Home") : AppFolder(url: FileManager.default.temporaryDirectory.appendingPathComponent("novrin-home-demo-\(UUID().uuidString)")))
        model = isPretend ? HomeModel(folder: folder, tokens: MemoryTokens(), notifier: pretendNotifier, timing: timing) : .standard()
        navigation = Navigation(model)
        #if DEBUG
        if let demo { do { try Demo.fill(model, from: demo); Demo.ask(navigation) } catch { print("BAD  the examples could not be read: \(error)") } }
        #endif
        super.init()
    }

    func applicationWillFinishLaunching(_ notification: Notification) {
        NSApp.mainMenu = MainMenu.make(app: "Novrin Home")
        if !around.isPretend { UNUserNotificationCenter.current().delegate = self }
    }
    func applicationDidFinishLaunching(_ notification: Notification) {
        model.start()
        for n in [NSWorkspace.didWakeNotification, NSWorkspace.sessionDidBecomeActiveNotification] {
            NSWorkspace.shared.notificationCenter.addObserver(forName: n, object: nil, queue: .main) { [model] _ in MainActor.assumeIsolated { model.wokeUp() } }
        }
        #if DEBUG
        if Snapshot.runIfAsked(ProcessInfo.processInfo.environment["NOVRIN_PANEL"] == nil ? window : Snapshot.window(panel)) { return }
        #endif
        menuBar = MenuBar(model) { [unowned self] in panel } opened: { [unowned self] in panelIsOpen = $0 }
        #if DEBUG
        if SelfTest.runIfAsked(self) { return }
        #endif
        let event = NSAppleEventManager.shared().currentAppleEvent
        let atLogin = event?.eventID == kAEOpenApplication && event?.paramDescriptor(forKeyword: keyAEPropData)?.enumCodeValue == keyAELaunchedAsLogInItem
        if !atLogin || model.trouble != nil { showWindow() }
    }
    func applicationWillTerminate(_ notification: Notification) { model.stop() }
    func applicationShouldHandleReopen(_ sender: NSApplication, hasVisibleWindows: Bool) -> Bool { showWindow(); return false }
    func windowDidChangeOcclusionState(_ notification: Notification) { windowIsSeen = window.occlusionState.contains(.visible) }
    func windowWillClose(_ notification: Notification) { NSApp.setActivationPolicy(.accessory) }

    /// Servers are asked more often while the window or the panel is open. Alerts only count as seen in the window.
    private func look() {
        #if DEBUG
        // Whether a window can be seen depends on the screen, which may be locked
        if SelfTest.isRunning { return }
        #endif
        navigation.windowIsSeen = windowIsSeen
        model.windowIsVisible = windowIsSeen || panelIsOpen
    }

    var symbolWords: String { menuBar?.words ?? "" }
    var panel: PanelView {
        PanelView(model: model) { [unowned self] server in
            menuBar?.close()
            if let server { navigation.open(server: server.id) }
            showWindow()
        }
    }

    /// The Dock icon is there while the window is.
    func showWindow() {
        #if DEBUG
        if SelfTest.isRunning { return window.orderFrontRegardless() }
        #endif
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
