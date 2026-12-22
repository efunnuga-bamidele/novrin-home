import AppKit
import HomeCore
import NovrinUI
import SwiftUI

/// The symbol in the menu bar, and the small panel below it.
@MainActor final class MenuBar: NSObject, NSPopoverDelegate {
    private let item = NSStatusBar.system.statusItem(withLength: NSStatusItem.squareLength)
    private let popover = NSPopover()
    private let model: HomeModel
    private let content: () -> PanelView
    private let opened: (Bool) -> Void

    /// `opened` hears when the panel opens and closes.
    init(_ model: HomeModel, content: @escaping () -> PanelView, opened: @escaping (Bool) -> Void) {
        (self.model, self.content, self.opened) = (model, content, opened)
        super.init()
        popover.behavior = .transient
        popover.delegate = self
        popover.appearance = NSAppearance(named: .darkAqua)
        item.button?.target = self
        item.button?.action = #selector(toggle)
        update()
    }

    /// What VoiceOver says for the symbol; it is also the help text.
    var words: String { item.button?.accessibilityLabel() ?? "" }

    private func update() {
        withObservationTracking {
            let words = "Novrin Home. \(model.words)"
            item.button?.image = NSImage(systemSymbolName: model.mark.symbol, accessibilityDescription: words)
            item.button?.setAccessibilityLabel(words)
            item.button?.toolTip = words
        } onChange: { [weak self] in Task { @MainActor in self?.update() } }
    }

    @objc private func toggle() {
        if popover.isShown { return close() }
        guard let button = item.button else { return }
        let host = NSHostingController(rootView: content())
        host.sizingOptions = .preferredContentSize
        popover.contentViewController = host
        popover.show(relativeTo: button.bounds, of: button, preferredEdge: .minY)
        host.view.window?.makeKey()
        opened(true)
    }
    func close() { popover.performClose(nil) }
    func popoverDidClose(_ notification: Notification) {
        popover.contentViewController = nil
        opened(false)
    }
}

/// How the servers are, at a glance.
struct PanelView: View {
    let model: HomeModel
    /// Opens the window: at the alerts of a server, or where it was.
    let open: (ServerModel?) -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            if model.servers.isEmpty {
                VStack(alignment: .leading, spacing: 4) {
                    Text("No server yet").font(.system(size: 15, weight: .semibold)).accessibilityAddTraits(.isHeader)
                    Note("Open Novrin Home to pair with your home server.")
                }
            }
            ForEach(model.servers) { s in
                if s.id != model.servers.first?.id { Divider() }
                server(s)
            }
            Divider()
            HStack {
                Button("Open Novrin Home") { open(nil) }.keyboardShortcut(.defaultAction)
                Spacer()
                Button("Quit") { NSApp.terminate(nil) }.keyboardShortcut("q").accessibilityLabel("Quit Novrin Home")
            }
            .buttonStyle(.chip)
        }
        .padding(18).frame(width: 340, alignment: .leading)
        // Larger than the panel, so that its arrow has the same colour
        .background { LinearGradient(colors: [Palette.teal.deep, Palette.teal.dark], startPoint: .top, endPoint: .bottom).padding(-30) }
        .foregroundStyle(.white).environment(\.palette, .teal).environment(\.colorScheme, .dark)
    }

    @ViewBuilder private func server(_ s: ServerModel) -> some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack(alignment: .firstTextBaseline, spacing: 10) {
                Image(systemName: s.mark.symbol).font(.system(size: 15)).foregroundStyle(s.mark.colour).accessibilityHidden(true)
                VStack(alignment: .leading, spacing: 3) {
                    Text(s.name).font(.system(size: 15, weight: .semibold)).lineLimit(1)
                    Note(s.sentence)
                }
            }
            .accessibilityElement(children: .combine).accessibilityAddTraits(.isHeader)
            // With many servers there is only room for the sentences
            if let n = s.status, model.servers.count < 4 {
                HStack(alignment: .top, spacing: 8) {
                    number("Processor", Words.percent(n.cpu?.percent))
                    number("Memory", Words.percent(n.memory?.percent))
                    number("Temperature", Words.celsius(n.mainTemperature?.celsius))
                }
                .saturation(s.numbersAreOld ? 0 : 1).opacity(s.numbersAreOld ? 0.7 : 1)
            }
            if !s.openAlerts.isEmpty {
                HStack(alignment: .bottom) {
                    VStack(alignment: .leading, spacing: 6) {
                        Note(s.openAlerts.count == 1 ? "1 open alert" : "\(s.openAlerts.count) open alerts")
                        ForEach(s.openAlerts.prefix(3)) { a in
                            HStack(alignment: .firstTextBaseline, spacing: 8) {
                                Image(systemName: a.level.symbol).font(.system(size: 12)).foregroundStyle(a.level.colour).accessibilityLabel(a.level.word)
                                Text(a.title).font(.system(size: 13, weight: .medium)).lineLimit(2)
                            }
                            .accessibilityElement(children: .combine)
                        }
                        if s.openAlerts.count > 3 { Note("and \(s.openAlerts.count - 3) more") }
                    }
                    Spacer(minLength: 8)
                    Button("Show") { open(s) }.buttonStyle(.chip).accessibilityLabel("Show the alerts of \(s.name)")
                }
            }
        }
    }
    private func number(_ title: String, _ value: String) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(title).font(.system(size: 12)).foregroundStyle(.white.opacity(0.78))
            Text(value).font(.system(size: 17)).monospacedDigit().lineLimit(1).minimumScaleFactor(0.6)
        }
        .frame(maxWidth: .infinity, alignment: .leading).accessibilityElement(children: .combine)
    }
}
