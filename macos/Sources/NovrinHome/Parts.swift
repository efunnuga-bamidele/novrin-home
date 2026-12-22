import HomeCore
import NovrinUI
import SwiftUI

extension Level {
    var symbol: String { switch self { case .ok: "checkmark.circle.fill"; case .warning: "exclamationmark.triangle.fill"; case .critical: "xmark.octagon.fill"; case .unknown: "questionmark.circle" } }
    var colour: Color { switch self { case .ok: Palette.teal.bright; case .warning: Tone.warning; case .critical: Color(hex: 0xFFB0A3); case .unknown: Tone.secondary } }
}
extension Mark {
    var symbol: String { switch self { case .fine: "checkmark.circle.fill"; case .attention: "exclamationmark.triangle.fill"; case .notKnown: "questionmark.circle.fill"; case .asking: "clock" } }
    var colour: Color { switch self { case .fine: Palette.teal.bright; case .attention: Tone.warning; case .notKnown, .asking: Tone.secondary } }
}

/// A symbol and a word, never a colour alone.
struct StateWord: View {
    let level: Level
    var word: String?
    var symbol: String?
    var body: some View {
        HStack(spacing: 6) {
            Image(systemName: symbol ?? level.symbol).foregroundStyle(level.colour).accessibilityHidden(true)
            Text(word ?? level.word)
        }
        .font(.system(size: 13, weight: .semibold)).fixedSize()
    }
}

/// The kit's glass card on a darker ground, so that small text stays readable on the light part of the backdrop.
struct Pane<Content: View>: View {
    var title: String?
    var emblem: Emblem?
    @ViewBuilder let content: Content
    var body: some View { Card(title, emblem: emblem) { content }.background(Palette.teal.dark.opacity(0.5), in: .rect(cornerRadius: 18, style: .continuous)) }
}

struct Note: View {
    let text: String
    init(_ text: String) { self.text = text }
    var body: some View { Text(text).font(.system(size: 13)).foregroundStyle(Color.white.opacity(0.78)).fixedSize(horizontal: false, vertical: true) }
}

/// One thing in a list: its name, what is known about it, and its state.
struct Line: View {
    let title: String
    let notes: [String]
    let level: Level
    var word: String?
    var symbol: String?
    var part: Double?
    var body: some View {
        HStack(spacing: 16) {
            VStack(alignment: .leading, spacing: 5) {
                Text(title).font(.system(size: 15, weight: .semibold))
                if let part { Bar(percent: part, level: level) }
                ForEach(Array(notes.enumerated()), id: \.offset) { Note($0.element) }
            }
            Spacer(minLength: 8)
            StateWord(level: level, word: word, symbol: symbol)
        }
        .accessibilityElement(children: .combine)
    }
}

struct Bar: View {
    let percent: Double
    let level: Level
    var body: some View {
        GeometryReader { g in
            Capsule().fill(.white.opacity(0.15)).overlay(alignment: .leading) {
                Capsule().fill(level.needsAttention ? level.colour : Palette.teal.bright).frame(width: max(6, g.size.width * min(max(percent, 0), 100) / 100))
            }
        }
        .frame(height: 6).accessibilityHidden(true)
    }
}

/// A text with a symbol above the page, and what can be done about it.
struct Banner<Buttons: View>: View {
    let symbol: String
    let title: String
    var text: String?
    @ViewBuilder let buttons: Buttons
    var body: some View {
        HStack(spacing: 14) {
            Image(systemName: symbol).font(.system(size: 16)).foregroundStyle(Tone.warning).accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 2) {
                Text(title).font(.system(size: 14, weight: .semibold))
                if let text { Note(text) }
            }
            .fixedSize(horizontal: false, vertical: true)
            Spacer(minLength: 0)
            buttons.buttonStyle(.chip)
        }
        .padding(.horizontal, 16).padding(.vertical, 10)
        .background(Palette.teal.dark.opacity(0.65), in: .rect(cornerRadius: 12)).padding(.horizontal, 28)
    }
}

/// A page's heading and its cards.
struct Scroll<Content: View>: View {
    let title: String
    var note: String?
    @ViewBuilder let content: Content
    var body: some View {
        ScrollView {
            VStack(spacing: 14) {
                PageHead(title, note: note).padding(.bottom, 6)
                content
            }
            .frame(maxWidth: 900).padding(.horizontal, 28).padding(.bottom, 32).frame(maxWidth: .infinity)
        }
    }
}
