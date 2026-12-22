package org.novrin.home.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.launch
import org.novrin.home.core.Level
import org.novrin.home.core.Problem
import org.novrin.home.model.Asked
import org.novrin.home.ui.look.*

/** Something that went wrong, read aloud when it appears. */
@Composable
fun Trouble(words: String, modifier: Modifier = Modifier) = Row(modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }, Arrangement.spacedBy(10.dp)) {
    GlyphIcon(Level.Critical.glyph, Modifier.padding(top = 1.dp), 18.dp.withLetters, NovrinColors.Bad)
    Text(words, style = NovrinType.BodyStrong)
}

/** Work that people started: one at a time, with what went wrong. */
@Stable
class Work(private val scope: kotlinx.coroutines.CoroutineScope) {
    var isBusy by mutableStateOf(false)
        private set
    var problem by mutableStateOf<String?>(null)
        private set

    fun start(work: suspend () -> Unit) {
        if (isBusy) return
        isBusy = true
        problem = null
        scope.launch { try { work() } catch (p: Problem) { problem = p.text } finally { isBusy = false } }
    }
}

@Composable
fun rememberWork(vararg keys: Any?): Work { val scope = rememberCoroutineScope(); return remember(*keys) { Work(scope) } }

/** The window of a question. It takes no touches beside it: only its buttons and the back key answer. */
@Composable
private fun QuestionWindow(title: String, text: String, close: () -> Unit, mayClose: Boolean = true, content: @Composable ColumnScope.() -> Unit) =
    Dialog({ if (mayClose) close() }, DialogProperties(dismissOnClickOutside = false, usePlatformDefaultWidth = false)) {
        val shape = RoundedCornerShape(20.dp)
        Column(
            Modifier.padding(20.dp).widthIn(max = 440.dp).fillMaxWidth().clip(shape).background(NovrinBrushes.Sheet, shape).border(1.dp, NovrinColors.SheetBorder, shape)
                .verticalScroll(rememberScrollState()).padding(22.dp),
            Arrangement.spacedBy(14.dp),
        ) {
            Text(title, Modifier.semantics { heading() }, style = NovrinType.HeroTitle)
            Note(text)
            content()
        }
    }

/** Asks before [act]. It stays open while [act] works and when that fails, and says why; [act] closes it. */
@Composable
fun Question(title: String, text: String, yes: String, busy: String, close: () -> Unit, act: suspend () -> Unit) {
    val work = rememberWork()
    QuestionWindow(title, text, close, !work.isBusy) {
        work.problem?.let { Trouble(it) }
        if (work.isBusy) Note(busy, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Chip("Cancel", close, enabled = !work.isBusy)
            Chip(yes, { work.start(act) }, enabled = !work.isBusy)
        }
    }
}

@Composable
fun ForgetQuestion(name: String, close: () -> Unit, forget: suspend () -> Unit) = Question(
    "Forget $name?", "This phone then no longer sees the server or tells you about its alerts. To see it again, pair this phone again.",
    "Forget", "Telling the server", close, forget,
)

/**
 * A link wants this phone to pair. Any web page can open one, so nothing is asked of any server before a yes.
 * The model takes the question back when the server is paired; [pairing] is true until that server is shown.
 */
@Composable
fun LinkQuestion(asked: Asked, actions: HomeActions, pairing: (Boolean) -> Unit, go: (Nav) -> Unit) = key(asked) {
    val link = asked.link
    if (link == null) QuestionWindow("This link cannot be used", Problem.BadLink.text + " Copy the whole link from the server, or type the address and the code.", actions.askedIsDone) {
        Chip("Close", actions.askedIsDone)
    } else Question(
        "Pair with the server at ${link.address.label}?", "A link or a QR code asked for this. Go on only if you made it on your own server just now.",
        "Pair", "Asking the server", actions.askedIsDone,
    ) {
        pairing(true)
        try { go(Nav(actions.pairLink(link))) } finally { pairing(false) }
    }
}
