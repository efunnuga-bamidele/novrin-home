import Charts
import HomeCore
import NovrinUI
import SwiftUI

/// One line of a graph. The two of the network differ in dashes and name too, not only in colour.
struct Series: Identifiable {
    let id: String
    let colour: Color
    var dashed = false
    let value: (History.Point) -> Double?
}

/// The last 24 hours, with gaps where nothing was measured.
struct Graph: View {
    let title: String
    let history: History?
    let series: [Series]
    let say: (Double?) -> String
    var top: Double?
    @State private var picked: Date?

    static func processor(_ h: History?) -> Graph { Graph(title: "Processor", history: h, series: [Series(id: "Processor", colour: Palette.teal.bright, value: \.cpu)], say: Words.percent, top: 100) }
    static func memory(_ h: History?) -> Graph { Graph(title: "Memory", history: h, series: [Series(id: "Memory", colour: Palette.teal.bright, value: \.memory)], say: Words.percent, top: 100) }
    static func temperature(_ h: History?) -> Graph { Graph(title: "Temperature", history: h, series: [Series(id: "Temperature", colour: Palette.teal.bright, value: \.temperature)], say: Words.celsius) }
    static func network(_ h: History?) -> Graph {
        Graph(title: "Network", history: h, series: [
            Series(id: "Received", colour: Color(hex: 0x24A093), value: \.receivedPerSecond), Series(id: "Sent", colour: Color(hex: 0x9B7BF2), dashed: true, value: \.sentPerSecond),
        ], say: Words.rate)
    }

    private var point: History.Point? { picked.flatMap { p in history?.points.min { abs($0.time - p.timeIntervalSince1970) < abs($1.time - p.timeIntervalSince1970) } } }
    private var words: String { history.map { h in series.map { h.words(series.count == 1 ? title : "\(title), \($0.id.lowercased())", $0.value, say) }.joined(separator: " ") } ?? "\(title): the graph is not here yet." }
    private var range: String {
        if let point { return Date(timeIntervalSince1970: point.time).formatted(date: .omitted, time: .shortened) + ": " + series.map { say($0.value(point)) }.joined(separator: ", ") }
        guard series.count == 1, let r = history?.range(series[0].value) else { return "" }
        return "\(say(r.lowerBound)) to \(say(r.upperBound))"
    }

    var body: some View {
        Pane {
            HStack {
                Text(title).font(.system(size: 14, weight: .semibold))
                if series.count > 1 {
                    ForEach(series) { s in
                        HStack(spacing: 5) {
                            Path { $0.move(to: .init(x: 0, y: 5)); $0.addLine(to: .init(x: 18, y: 5)) }.stroke(s.colour, style: .init(lineWidth: 2.5, dash: s.dashed ? [4, 3] : [])).frame(width: 18, height: 10)
                            Text(s.id).font(.system(size: 12))
                        }
                    }
                }
                Spacer()
                Text(range).font(.system(size: 12)).monospacedDigit().foregroundStyle(Color.white.opacity(0.78))
            }
            if let history, series.contains(where: { history.range($0.value) != nil }) { chart(history).frame(height: 130) } else {
                Note(history == nil ? "The graph is not here yet." : "Nothing was measured in the last 24 hours.").frame(maxWidth: .infinity, minHeight: 130)
            }
        }
        .accessibilityElement(children: .ignore).accessibilityLabel(words)
    }

    /// From 0, but temperatures from a little under the lowest: their changes would not be seen otherwise.
    private func domain(_ h: History) -> ClosedRange<Double> {
        let all = series.compactMap { h.range($0.value) }
        let low = all.map(\.lowerBound).min() ?? 0, high = all.map(\.upperBound).max() ?? 1
        if let top { return 0...max(top, high) }
        return series.count > 1 ? 0...max(high * 1.1, 1000) : (low - 5)...(high + 5)
    }

    private func chart(_ h: History) -> some View {
        Chart {
            ForEach(series) { s in
                ForEach(h.pieces(s.value)) { piece in
                    if piece.values.count == 1 {
                        PointMark(x: .value("Time", piece.values[0].time), y: .value(s.id, piece.values[0].value)).foregroundStyle(s.colour).symbolSize(16)
                    } else {
                        ForEach(Array(piece.values.enumerated()), id: \.offset) { _, v in
                            LineMark(x: .value("Time", v.time), y: .value(s.id, v.value), series: .value("Piece", "\(s.id) \(piece.id)"))
                        }
                        .foregroundStyle(s.colour).lineStyle(.init(lineWidth: 1.8, lineJoin: .round, dash: s.dashed ? [4, 3] : []))
                    }
                }
            }
            if let point { RuleMark(x: .value("Time", Date(timeIntervalSince1970: point.time))).foregroundStyle(.white.opacity(0.5)) }
        }
        .chartYScale(domain: domain(h))
        .chartXAxis { AxisMarks(values: .stride(by: .hour, count: 6)) { AxisGridLine().foregroundStyle(.white.opacity(0.12)); AxisValueLabel(format: .dateTime.hour().minute()).foregroundStyle(Color.white.opacity(0.78)) } }
        .chartYAxis { AxisMarks(values: .automatic(desiredCount: 3)) { v in AxisGridLine().foregroundStyle(.white.opacity(0.12)); AxisValueLabel { Text(say(v.as(Double.self))).foregroundStyle(Color.white.opacity(0.78)) } } }
        .chartXSelection(value: $picked)
    }
}
