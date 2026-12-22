package org.novrin.home.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.novrin.home.core.Level
import org.novrin.home.core.word
import org.novrin.home.ui.look.*

/** True under numbers that are not from now: every [Pane] is grey then. */
val LocalOld = staticCompositionLocalOf { false }

fun Modifier.grey(old: Boolean) = if (old) drawWithContent { withSaturation(0f, .75f) { this@drawWithContent.drawContent() } } else this

val Level?.glyph get() = when (this) { Level.Ok -> Glyph.Check; Level.Warning -> Glyph.Warning; Level.Critical -> Glyph.Critical; Level.Unknown -> Glyph.Unknown; null -> Glyph.Refresh }
val Level?.colour get() = when (this) { Level.Ok -> NovrinColors.Ok; Level.Warning -> NovrinColors.Attention; Level.Critical -> NovrinColors.Bad; else -> NovrinColors.Unknown }

/** A symbol beside words grows with them. */
val Dp.withLetters @Composable get() = this * LocalDensity.current.fontScale.coerceIn(1f, 1.6f)

/** A page that scrolls, never wider than is easy to read. */
@Composable
fun Scroll(content: @Composable ColumnScope.() -> Unit) = Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), Alignment.TopStart) {
    Column(Modifier.widthIn(max = 920.dp).fillMaxWidth().padding(NovrinSpace.Gutter), Arrangement.spacedBy(12.dp), content = content)
}

@Composable
fun Pane(modifier: Modifier = Modifier, title: String? = null, onClick: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) =
    GlassCard(modifier.fillMaxWidth().grey(LocalOld.current), contentPadding = PaddingValues(14.dp), onClick = onClick) {
        Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp)) {
            if (title != null) Text(title, Modifier.semantics { heading() }, style = NovrinType.TileLabel)
            content()
        }
    }

@Composable
fun Note(text: String, modifier: Modifier = Modifier, style: TextStyle = NovrinType.Body) = Text(text, modifier, NovrinColors.Text2, style = style)

/** One thing with its state as symbol and [word]. */
@Composable
fun Line(title: String, notes: List<String>, level: Level, word: String = level.word, glyph: Glyph = level.glyph, modifier: Modifier = Modifier) =
    Row(modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, Arrangement.spacedBy(12.dp)) {
        GlyphIcon(glyph, Modifier.padding(top = 1.dp), 20.dp.withLetters, level.colour)
        Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
            FlowRow(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                Text(title, Modifier.padding(end = 12.dp), style = NovrinType.BodyStrong)
                Text(word, color = level.colour, style = NovrinType.BodyStrong)
            }
            notes.forEach { Note(it) }
        }
    }

@Composable
fun Chip(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val shape = RoundedCornerShape(NovrinRadii.Button)
    Box(
        modifier.heightIn(min = 48.dp).clip(shape).background(NovrinColors.IconButton, shape).border(1.dp, NovrinColors.SheetBorder, shape)
            .clickable(enabled, role = Role.Button, onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp),
        Alignment.Center,
    ) { Text(text, color = if (enabled) NovrinColors.Text else NovrinColors.Text3, style = NovrinType.Button) }
}

/** A round button of 48 dp that is only a symbol; [label] is read aloud. */
@Composable
fun SymbolButton(glyph: Glyph, label: String, onClick: () -> Unit, turned: Boolean = false) = Box(
    Modifier.size(48.dp).clip(RoundedCornerShape(24.dp)).clickable(onClickLabel = label, role = Role.Button, onClick = onClick).described(label),
    Alignment.Center,
) { GlyphIcon(glyph, if (turned) Modifier.turned(180f) else Modifier, 22.dp.withLetters, NovrinColors.Text) }

/** How full something is. Only drawn when it is known. */
@Composable
fun FullBar(percent: Double, colour: Color) = Box(Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)).background(NovrinColors.RingTrack)) {
    Box(Modifier.fillMaxWidth((percent / 100).coerceIn(0.0, 1.0).toFloat()).fillMaxHeight().background(colour))
}
