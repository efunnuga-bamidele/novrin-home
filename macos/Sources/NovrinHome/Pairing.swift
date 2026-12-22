import HomeCore
import NovrinUI
import SwiftUI

/// The address and code, or the link, that `novrin-home-server pair` shows.
struct PairForm: View {
    let navigation: Navigation
    var prefilled = ""
    var cancel: (() -> Void)?
    @State private var address = ""
    @State private var code = ""
    @FocusState private var isTyping: Bool

    private var isLink: Bool { address.trimmingCharacters(in: .whitespaces).lowercased().hasPrefix("novrinhome:") }

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            field("Address or link", "192.168.1.10", $address).focused($isTyping)
            if !isLink { field("Code", "ABCDE-FGHJK", $code) }
            if isLink, let l = PairLink(address) { Note("This link is for the server at \(l.address.label).") }
            if let p = navigation.problem { Label(p, systemImage: "exclamationmark.triangle.fill").font(.system(size: 13, weight: .medium)).foregroundStyle(Tone.failure).fixedSize(horizontal: false, vertical: true) }
            HStack(spacing: 10) {
                Button("Pair", action: pair).keyboardShortcut(.defaultAction).disabled(address.isEmpty || (!isLink && code.isEmpty))
                if let cancel { Button("Cancel", action: cancel).keyboardShortcut(.cancelAction) }
                if navigation.isBusy { ProgressView().controlSize(.small); Text("Asking the server").font(.system(size: 13)) }
            }
            .buttonStyle(.chip).disabled(navigation.isBusy)
        }
        .frame(maxWidth: 380, alignment: .leading)
        .onAppear { address = prefilled; isTyping = true }
    }
    private func field(_ title: String, _ example: String, _ text: Binding<String>) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(title).font(.system(size: 13, weight: .medium)).accessibilityHidden(true)
            TextField(title, text: text, prompt: Text(example).foregroundStyle(.white.opacity(0.5))).textFieldStyle(.plain).font(.system(size: 15)).autocorrectionDisabled()
                .padding(.horizontal, 12).frame(height: 36).background(.black.opacity(0.28), in: .rect(cornerRadius: 9)).overlay(RoundedRectangle(cornerRadius: 9).strokeBorder(.white.opacity(0.3)))
        }
    }
    private func pair() {
        Task {
            // A link that is broken is treated as an address, which then says so
            if let l = PairLink(address) { await navigation.pair(l) } else { await navigation.pair(address: address, code: isLink ? "0000000000" : code) }
        }
    }
}

struct PairPage: View {
    let navigation: Navigation
    var body: some View {
        IntroPage(.home, title: "Home", tagline: "See how your home server is doing.", features: ["On the server, run: novrin-home-server pair", "Type the address and the code it shows"]) { PairForm(navigation: navigation) }
    }
}

/// What must be answered before the window goes on.
struct QuestionView: View {
    let question: Navigation.Question
    let navigation: Navigation
    var body: some View {
        ZStack {
            Color.black.opacity(0.55)
            VStack(alignment: .leading, spacing: 14) { content }
                .padding(26).frame(width: 440, alignment: .leading)
                .background(LinearGradient(colors: [Palette.teal.deep, Palette.teal.dark], startPoint: .topLeading, endPoint: .bottomTrailing), in: .rect(cornerRadius: 20))
                .overlay(RoundedRectangle(cornerRadius: 20).strokeBorder(Tone.edge))
        }
        .accessibilityElement(children: .contain).accessibilityAddTraits(.isModal)
        .onExitCommand { navigation.close() }
    }

    @ViewBuilder private var content: some View {
        switch question {
        case .pair(let link):
            head("Pair with the server at \(link.address.label)?", "A link asked for this. Go on only if you made the link on your own server just now.")
            buttons("Pair") { await navigation.pair(link) }
        case .badLink:
            head("This pairing link is not complete", "Copy the whole link from the server, or type the address and the code.")
            Button("Close") { navigation.close() }.buttonStyle(.chip).keyboardShortcut(.defaultAction)
        case .pairAnother(let address):
            head(address.isEmpty ? "Pair another server" : "Pair again", "On the server, run: novrin-home-server pair")
            PairForm(navigation: navigation, prefilled: address) { navigation.close() }
        case .forget(let id, let name):
            head("Forget \(name)?", "Its numbers and its key are removed from this Mac. To see it again, you pair again.")
            buttons("Forget") { if let s = navigation.model.servers.first(where: { $0.id == id }) { await navigation.forget(s) } else { navigation.close() } }
        case .remove(let app, let id):
            if let s = navigation.model.servers.first(where: { $0.id == id }) {
                head("Remove \(app.name ?? "this app")?", "It can no longer ask \(s.name) for anything until it is paired again.")
                buttons("Remove") { await navigation.remove(app, from: s) }
            }
        }
    }
    @ViewBuilder private func head(_ title: String, _ text: String) -> some View {
        Text(title).font(.system(size: 19, weight: .medium)).fixedSize(horizontal: false, vertical: true).accessibilityAddTraits(.isHeader)
        Note(text)
    }
    @ViewBuilder private func buttons(_ yes: String, _ action: @escaping () async -> Void) -> some View {
        if let p = navigation.problem { Label(p, systemImage: "exclamationmark.triangle.fill").font(.system(size: 13, weight: .medium)).foregroundStyle(Tone.failure).fixedSize(horizontal: false, vertical: true) }
        HStack(spacing: 10) {
            Button("Cancel") { navigation.close() }.keyboardShortcut(.cancelAction)
            Button(yes) { Task { await action() } }
            if navigation.isBusy { ProgressView().controlSize(.small) }
        }
        .buttonStyle(.chip).disabled(navigation.isBusy)
        if let m = navigation.message { Note(m) }
    }
}
