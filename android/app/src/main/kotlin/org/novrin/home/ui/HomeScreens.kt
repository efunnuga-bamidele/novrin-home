package org.novrin.home.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import org.novrin.home.core.PairLink
import org.novrin.home.model.Asked
import org.novrin.home.model.HomeModel
import org.novrin.home.model.HomeState
import org.novrin.home.model.Server
import org.novrin.home.ui.look.*

/** What the screens ask of the model. Those that suspend may throw a [org.novrin.home.core.Problem]. */
class HomeActions(
    val refresh: suspend (String) -> Unit = {},
    val loadHistory: suspend (String) -> Unit = {},
    val markSeen: suspend (String) -> Unit = {},
    val showIsDone: () -> Unit = {},
    /** Both pair and give the id of the server. After the first, the link is no longer asked about. */
    val pairLink: suspend (PairLink) -> String = { "" },
    val pair: suspend (address: String, code: String) -> String = { _, _ -> "" },
    val ask: (String) -> Unit = {},
    val askedIsDone: () -> Unit = {},
    val troubleIsRead: () -> Unit = {},
    /** False when the server could not be told, so that it still lists this phone. */
    val forget: suspend (String) -> Boolean = { true },
    val loadDevices: suspend (String) -> Unit = {},
    val removeDevice: suspend (server: String, device: String) -> Unit = { _, _ -> },
    val setAlerts: suspend (Boolean) -> Unit = {},
    /** Whether Android shows this app's notifications at all. */
    val notificationsAllowed: () -> Boolean = { true },
    val now: () -> Long = System::currentTimeMillis,
) {
    constructor(model: HomeModel) : this(
        model::refresh, { model.loadHistory(it) }, model::markSeen, model::showIsDone,
        { model.pair(it) }, { address, code -> model.pair(address, code) }, model::ask, model::askedIsDone,
        model::troubleIsRead, model::forget, model::loadDevices, model::removeDevice, model::setAlerts, { model.notificationsAllowed },
    )
}

/** The whole app. */
@Composable
fun HomeScreens(state: HomeState, actions: HomeActions, start: Nav = Nav()) {
    var nav by rememberSaveable(stateSaver = Nav.Saver) { mutableStateOf(start) }
    val go = { n: Nav -> nav = n }
    val open = { p: Page -> nav = nav.open(p) }
    LaunchedEffect(state.toShow) {
        nav = Nav(state.toShow ?: return@LaunchedEffect, listOf(Page.Alerts))
        actions.showIsDone()
    }
    BackHandler(nav.canGoBack) { nav = nav.back() }
    val server = nav.serverOf(state.servers)
    // Both are kept here because the server leaves the state before it has answered, and with the last one its page
    var forgetting by remember { mutableStateOf<Server?>(null) }
    var notTold by rememberSaveable { mutableStateOf<String?>(null) }
    val left by rememberUpdatedState(state.servers)
    forgetting?.let { s ->
        ForgetQuestion(s.name, { forgetting = null }) {
            if (!actions.forget(s.id)) notTold = s.name
            forgetting = null
            if (left.none { it.id != s.id }) go(Nav())
        }
    }
    // Kept until its server is shown: it leaves the state before that, and with it would go the work that shows the server
    var pairing by remember { mutableStateOf<Asked?>(null) }
    (pairing ?: state.asked)?.let { a -> LinkQuestion(a, actions, { pairing = a.takeIf { _ -> it } }, go) }
    NovrinScaffold {
        state.trouble?.let { TroublePane("Something on this phone", it, actions.troubleIsRead) }
        notTold?.let {
            TroublePane("$it still lists this phone", "This phone has forgotten the server, but could not tell it. Remove this phone with another app that is paired with $it.") { notTold = null }
        }
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val two = server != null && hasTwoColumns(maxWidth.value, LocalDensity.current.fontScale)
            Row {
                if (two) Column(Modifier.width((280 * LocalDensity.current.fontScale.coerceIn(1f, 1.4f)).dp).fillMaxHeight().verticalScroll(rememberScrollState()).padding(8.dp)) {
                    Chooser(state.servers, server, { nav = nav.choose(it) }, { open(Page.Add) })
                    Page.entries.filter { it != Page.Add && it != Page.PairAgain }.forEach { SideRow(it, it == nav.page, server, open) }
                }
                Column(Modifier.weight(1f)) {
                    val page = nav.page
                    when {
                        server == null && page != Page.Add && page != Page.Settings -> { TitleBar("Novrin Home", null) { open(Page.Settings) }; NoServer { open(Page.Add) } }
                        page != Page.Overview || two -> TitleBar(page.title, if (nav.canGoBack && (!two || !page.isSection)) ({ nav = nav.back() }) else null, null)
                        else -> Row(Modifier.padding(start = 8.dp, end = 8.dp), verticalAlignment = Alignment.Top) {
                            Column(Modifier.weight(1f)) { Chooser(state.servers, server!!, { nav = nav.choose(it) }, { open(Page.Add) }) }
                            Box(Modifier.padding(top = 6.dp)) { SymbolButton(Glyph.Gear, "Settings", { open(Page.Settings) }) }
                        }
                    }
                    if (page == Page.Add) AddServerPage(null, actions, open, go)
                    else if (page == Page.PairAgain) server?.let { key(it.id) { AddServerPage(it, actions, open, go) } }
                    else if (page == Page.Settings) SettingsPage(state, actions, nav, go) { forgetting = it }
                    else if (page == Page.Devices) server?.let { key(it.id) { DevicesPage(it, actions, open) } }
                    // Another page or server starts at its own top
                    else if (server != null) key(page, server.id) { SectionPage(page, server, two, actions, open) }
                }
            }
        }
    }
}

@Composable
private fun TitleBar(title: String, back: (() -> Unit)?, settings: (() -> Unit)?) = Row(
    Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 8.dp), Arrangement.spacedBy(4.dp), Alignment.CenterVertically,
) {
    if (back != null) SymbolButton(Glyph.Chevron, "Back", back, turned = true) else Spacer(Modifier.width(4.dp))
    Text(title, Modifier.weight(1f).semantics { heading() }, style = NovrinType.SheetTitle)
    if (settings != null) SymbolButton(Glyph.Gear, "Settings", settings)
}

/** The name of the server; opens into the list of all servers and how each is doing. */
@Composable
private fun Chooser(all: List<Server>, chosen: Server, choose: (String) -> Unit, add: () -> Unit) {
    var isOpen by rememberSaveable { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 60.dp).clickable(onClickLabel = if (isOpen) "Close the list of servers" else "Show all servers") { isOpen = !isOpen }
            .semantics { stateDescription = if (isOpen) "Open" else "Closed" }.padding(8.dp),
        Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(chosen.name, Modifier.semantics { heading() }, style = NovrinType.SheetTitle)
            if (!isOpen) othersWords(all, chosen)?.let { Text(it, color = NovrinColors.Attention, style = NovrinType.Body) }
        }
        GlyphIcon(Glyph.Chevron, Modifier.turned(if (isOpen) 270f else 90f))
    }
    if (isOpen) Column(Modifier.padding(start = 8.dp, bottom = 8.dp), Arrangement.spacedBy(8.dp)) {
        all.forEach { s ->
            GlassCard(Modifier.fillMaxWidth(), onClick = { isOpen = false; choose(s.id) }) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    GlyphIcon(s.level.glyph, size = 20.dp.withLetters, color = s.level.colour)
                    Column { Text(s.name, style = NovrinType.BodyStrong); Note(if (s.id == chosen.id) "Shown now" else s.sentence(System.currentTimeMillis())) }
                }
            }
        }
        Chip("Add a server", { isOpen = false; add() })
    }
}

@Composable
private fun SideRow(page: Page, chosen: Boolean, server: Server, open: (Page) -> Unit) {
    val row: @Composable () -> Unit = {
        Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Emblem(page.emblem, size = 32.dp)
            Text(page.title, Modifier.weight(1f), style = NovrinType.BodyStrong)
            if (page == Page.Alerts && server.unseen > 0) Text("${server.unseen} new", color = NovrinColors.Attention, style = NovrinType.BodyStrong)
            server.level(page)?.takeIf { it != org.novrin.home.core.Level.Ok }?.let { GlyphIcon(it.glyph, Modifier.grey(server.numbersAreOld), 18.dp.withLetters, it.colour) }
        }
    }
    val said = Modifier.fillMaxWidth().semantics(mergeDescendants = true) { if (chosen) stateDescription = "Shown now" }
    if (chosen) GlassCard(said, contentPadding = PaddingValues(0.dp), onClick = { open(page) }) { row() }
    else Box(said.clickable { open(page) }) { row() }
}

@Composable
private fun TroublePane(title: String, words: String, read: () -> Unit) = Box(Modifier.heightIn(max = 260.dp).verticalScroll(rememberScrollState()).padding(16.dp)) {
    Pane {
        Line(title, listOf(words), org.novrin.home.core.Level.Warning)
        Chip("OK", read)
    }
}

@Composable
private fun NoServer(add: () -> Unit) = Scroll {
    Column(Modifier.fillMaxWidth().padding(top = 48.dp), Arrangement.spacedBy(16.dp), Alignment.CenterHorizontally) {
        Emblem(MiniEmblem.Overview, size = 96.dp)
        Text("No server yet", Modifier.semantics { heading() }, style = NovrinType.HeroTitle)
        Note("Pair this phone with your home server to see how it is doing.", style = NovrinType.Body.copy(textAlign = TextAlign.Center))
        Chip("Add a server", add)
    }
}
