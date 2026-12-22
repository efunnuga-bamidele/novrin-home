package org.novrin.home.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import java.text.DateFormat
import java.time.Instant
import java.time.ZoneId
import java.util.Date
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow
import org.novrin.home.core.History
import org.novrin.home.core.Words
import org.novrin.home.core.words
import org.novrin.home.ui.look.NovrinColors
import org.novrin.home.ui.look.NovrinType

fun Modifier.described(words: String) = semantics { contentDescription = words }
fun Modifier.turned(degrees: Float) = rotate(degrees)

/** One line of a graph. The two of the network differ in dashes and name too, not only in colour. */
class Series(val name: String, val colour: Color, val dashed: Boolean = false, val value: (History.Point) -> Double?)

enum class GraphKind(val title: String, val series: List<Series>, val say: (Double?) -> String, val top: Double? = null) {
    Processor("Processor", listOf(Series("Processor", NovrinColors.Teal) { it.cpu }), Words::percent, 100.0),
    Memory("Memory", listOf(Series("Memory", NovrinColors.Teal) { it.memory }), Words::percent, 100.0),
    Temperature("Temperature", listOf(Series("Temperature", NovrinColors.Teal) { it.temperature }), Words::celsius),
    Network("Network", listOf(Series("Received", NovrinColors.Teal) { it.receivedPerSecond }, Series("Sent", Color(0xFFB49CF8), true) { it.sentPerSecond }), Words::rate);

    /** The whole graph in words, for people who do not see it. */
    fun spoken(h: History?) = if (h == null) "$title: the graph is not here yet."
        else series.joinToString(" ") { h.words(if (series.size == 1) title else "$title, ${it.name.lowercase()}", it.value, say) }

    fun range(h: History, s: Series) = h.points.mapNotNull(s.value).let { if (it.isEmpty()) null else it.min()..it.max() }

    /** From 0, but temperatures from a little under the lowest: their changes would not be seen otherwise. */
    fun domain(h: History): ClosedFloatingPointRange<Double> {
        val all = series.mapNotNull { range(h, it) }
        val low = all.minOfOrNull { it.start } ?: 0.0
        val high = all.maxOfOrNull { it.endInclusive } ?: 1.0
        return when {
            top != null -> 0.0..maxOf(top, high)
            series.size > 1 -> 0.0..maxOf(high * 1.1, 1000.0)
            else -> (low - 5)..(high + 5)
        }
    }
}

/** Two to five round numbers inside a range. */
fun roundSteps(range: ClosedFloatingPointRange<Double>): List<Double> {
    val raw = (range.endInclusive - range.start) / 2
    val ten = 10.0.pow(floor(log10(raw)))
    val step = listOf(5.0, 2.0, 1.0).first { it * ten <= raw } * ten
    return generateSequence(kotlin.math.ceil(range.start / step) * step) { it + step }.takeWhile { it <= range.endInclusive + step / 1e6 }.toList()
}

/** 0, 6, 12 and 18 o'clock between two times of the server, in seconds. */
fun clockSteps(from: Double, to: Double, zone: ZoneId): List<Double> {
    var t = Instant.ofEpochSecond(from.toLong()).atZone(zone).toLocalDate().atStartOfDay()
    return buildList { while (true) { val s = t.atZone(zone).toEpochSecond().toDouble(); if (s > to) break; if (s >= from) add(s); t = t.plusHours(6) } }
}

/** The last 24 hours, with gaps where nothing was measured. [now] is the server's clock. */
@Composable
fun Graph(kind: GraphKind, h: History?, now: Double?, modifier: Modifier = Modifier) = Pane(modifier.clearAndSetSemantics { contentDescription = kind.spoken(h) }) {
    val known = h != null && kind.series.any { kind.range(h, it) != null }
    Text(kind.title, style = NovrinType.BodyStrong)
    if (h == null || !known) {
        Note(if (h == null) "The graph is not here yet." else "Nothing was measured in the last 24 hours.")
        return@Pane
    }
    kind.series.forEach { s ->
        val range = kind.range(h, s)?.let { "${kind.say(it.start)} to ${kind.say(it.endInclusive)}" } ?: Words.UNKNOWN
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (kind.series.size > 1) Canvas(Modifier.size(20.dp, 10.dp)) { drawLine(s.colour, Offset(0f, center.y), Offset(size.width, center.y), 2.5.dp.toPx(), pathEffect = dashes(s, density)) }
            Note(if (kind.series.size > 1) "${s.name}: $range" else range)
        }
    }
    val measurer = rememberTextMeasurer()
    Canvas(Modifier.fillMaxWidth().padding(top = 6.dp).height(170.dp.withLetters)) {
        val style = NovrinType.Caption.copy(color = NovrinColors.Text2)
        val foot = measurer.measure("0", style).size.height + 4.dp.toPx()
        val floor = size.height - foot
        val domain = kind.domain(h)
        val end = maxOf(h.points.last().time, now ?: 0.0)
        val start = end - 86400
        // The numbers stand beside the lines, not on them
        val marks = roundSteps(domain).map { it to measurer.measure(kind.say(it), style, softWrap = false) }
        val side = marks.maxOf { it.second.size.width } + 6.dp.toPx()
        fun x(t: Double) = (side + (t - start) / 86400 * (size.width - side)).toFloat()
        fun y(v: Double) = (floor - (v - domain.start) / (domain.endInclusive - domain.start) * floor).toFloat()
        val grid = Color(0x1FFFFFFF)
        var free = 0f
        clockSteps(start, end, ZoneId.systemDefault()).forEach { t ->
            drawLine(grid, Offset(x(t), 0f), Offset(x(t), floor), 1f)
            val label = measurer.measure(DateFormat.getTimeInstance(DateFormat.SHORT).format(Date((t * 1000).toLong())), style, softWrap = false)
            val left = (x(t) - label.size.width / 2).coerceIn(0f, maxOf(0f, size.width - label.size.width))
            if (left >= free) { drawText(label, topLeft = Offset(left, floor + 4.dp.toPx())); free = left + label.size.width + 8.dp.toPx() }
        }
        clipRect(side, 0f, size.width, floor + 2.dp.toPx()) {
            kind.series.forEach { s ->
                h.pieces(s.value).forEach { piece ->
                    if (piece.size == 1) drawCircle(s.colour, 2.5.dp.toPx(), Offset(x(piece[0].time), y(piece[0].value)))
                    else drawPath(Path().apply { piece.forEachIndexed { i, v -> if (i == 0) moveTo(x(v.time), y(v.value)) else lineTo(x(v.time), y(v.value)) } },
                        s.colour, style = Stroke(1.8.dp.toPx(), join = StrokeJoin.Round, pathEffect = dashes(s, density)))
                }
            }
        }
        marks.forEach { (v, label) ->
            drawLine(grid, Offset(side, y(v)), Offset(size.width, y(v)), 1f)
            drawText(label, topLeft = Offset(0f, (y(v) - label.size.height / 2).coerceIn(0f, maxOf(0f, floor - label.size.height))))
        }
    }
}

private fun dashes(s: Series, density: Float) = if (s.dashed) PathEffect.dashPathEffect(floatArrayOf(4 * density, 3 * density)) else null
