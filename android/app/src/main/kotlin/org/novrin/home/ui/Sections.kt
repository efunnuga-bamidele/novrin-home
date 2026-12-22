package org.novrin.home.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.withResumed
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.novrin.home.core.*
import org.novrin.home.model.Reach
import org.novrin.home.model.Server
import org.novrin.home.ui.look.*

/** One section of a server, under what there is to say about the connection. */
@Composable
fun SectionPage(page: Page, server: Server, twoColumns: Boolean, actions: HomeActions, open: (Page) -> Unit) = Scroll {
    ReachPane(server, actions, open)
    CompositionLocalProvider(LocalOld provides server.numbersAreOld) {
        val status = server.status
        when {
            page == Page.Alerts -> Alerts(server, actions)
            page == Page.History -> Graphs(server, actions, GraphKind.entries)
            status == null -> {}
            page == Page.Overview -> Overview(server, status, twoColumns, open)
            else -> Details(page, server, status, actions)
        }
    }
}

@Composable
private fun ReachPane(server: Server, actions: HomeActions, open: (Page) -> Unit) {
    val (title, notes) = server.reachWords(actions.now()) ?: return
    val scope = rememberCoroutineScope()
    var asking by remember(server.id) { mutableStateOf(false) }
    Pane {
        Row(Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }, Arrangement.spacedBy(12.dp)) {
            GlyphIcon(server.level.glyph, Modifier.padding(top = 1.dp), 20.dp.withLetters, server.level.colour)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title, style = NovrinType.TileValue)
                notes.forEach { Note(it) }
            }
        }
        when (server.reach) {
            Reach.PairAgain, Reach.OtherCertificate -> Chip("Pair again", { open(Page.PairAgain) })
            is Reach.NeverReached, is Reach.NotReachedSince -> Chip(if (asking) "Asking the server" else "Try again", {
                if (!asking) scope.launch { asking = true; try { actions.refresh(server.id) } finally { asking = false } }
            })
            else -> {}
        }
    }
}

@Composable
private fun Overview(server: Server, status: org.novrin.home.core.Status, twoColumns: Boolean, open: (Page) -> Unit) {
    if (server.reach == Reach.Current) Row(Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }, Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
        GlyphIcon(server.level.glyph, size = 24.dp.withLetters, color = server.level.colour)
        Text(server.sentence(0), style = NovrinType.HeroTitle)
    }
    Note(status.uptimeSeconds?.let { "On for ${Words.duration(it)}" } ?: "How long it has been on: not known", Modifier.grey(LocalOld.current))
    if (status.troubles.isNotEmpty()) Pane(title = "Needs attention") {
        status.troubles.forEach { t ->
            Line(t.title, listOf(t.detail), t.level)
            if (t.section != Section.Home) Chip("Show ${t.section.page.title.lowercase().replace("vpn", "VPN")}", { open(t.section.page) }, Modifier.padding(start = 32.dp))
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val width = maxWidth.value
        val cpu = status.cpu; val memory = status.memory; val net = status.network
        val tiles = listOf(
            Tile("Processor", Words.percent(cpu?.percent), cpu?.cores?.let { if (it == 1L) "1 core" else "$it cores" }),
            Tile("Memory", Words.percent(memory?.percent), memory?.used?.let { u -> memory.total?.let { "${Words.bytes(u)} of ${Words.bytes(it)}" } }),
            Tile("Temperature", Words.celsius(status.mainTemperature?.celsius), status.mainTemperature?.let { it.name ?: it.id }),
            Tile("Network", "↓ " + Words.rate(net?.receivedPerSecond), "↑ " + Words.rate(net?.sentPerSecond), "Received ${Words.rate(net?.receivedPerSecond)}, sent ${Words.rate(net?.sentPerSecond)}"),
        )
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            tiles.chunked(tileColumns(width, LocalDensity.current.fontScale)).forEach { row ->
                Row(Modifier.height(IntrinsicSize.Min), Arrangement.spacedBy(12.dp)) { row.forEach { it.Show(Modifier.weight(1f).fillMaxHeight()) } }
            }
        }
    }
    // With two columns the sections stand beside this page
    if (!twoColumns) (Page.entries.filter { it.isSection && it != Page.Overview } + Page.Devices).forEach { SectionRow(it, server, false, open) }
    else listOf(Page.Disks, Page.Backups, Page.Vpn).forEach { SectionRow(it, server, false, open) }
    Pane(title = "About this server") {
        Note(listOf(status.os ?: "System: not known", status.cpu?.model ?: "Processor: not known", "Novrin Home ${status.version ?: "of unknown version"}").joinToString())
        Note("Next automatic update: ${status.updates?.nextRun ?: Words.UNKNOWN}")
    }
}

private class Tile(val title: String, val value: String, val note: String?, val spoken: String = listOfNotNull(value, note).joinToString()) {
    @Composable fun Show(modifier: Modifier) = Pane(modifier.clearAndSetSemantics { contentDescription = "$title: $spoken" }) {
        Text(title, style = NovrinType.TileLabel)
        Text(value, style = NovrinType.TileValue)
        if (note != null) Note(note)
    }
}

/** Opens a section and says in one line how it is. */
@Composable
fun SectionRow(page: Page, server: Server, chosen: Boolean, open: (Page) -> Unit) = Pane(onClick = { open(page) }) {
    Row(Modifier.semantics(mergeDescendants = true) {}, Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Emblem(page.emblem, size = 36.dp)
        Column(Modifier.weight(1f)) {
            Text(page.title, style = NovrinType.BodyStrong)
            Note(server.summary(page))
        }
        server.level(page)?.let { GlyphIcon(it.glyph, Modifier.described(it.word), 20.dp.withLetters, it.colour) }
        if (!chosen) GlyphIcon(Glyph.Chevron)
    }
}

@Composable
private fun Details(page: Page, server: Server, s: org.novrin.home.core.Status, actions: HomeActions) = when (page) {
    Page.Disks -> Rows(s.disks, "The server found no disks.") { d ->
        Line(d.title, listOfNotNull("Used: ${Words.percent(d.percent)}. Free: ${Words.bytes(d.free)}. Size: ${Words.bytes(d.total)}", listOfNotNull(d.path, d.filesystem).joinToString().ifEmpty { null }), d.level)
        d.percent?.let { FullBar(it, d.level.colour) }
    }
    Page.Temperatures -> {
        Rows(s.temperatures, "The server found no temperature sensors.") { t ->
            Line(t.name ?: t.id, listOf("Now: ${Words.celsius(t.celsius)}", "High from: ${Words.celsius(t.high)}. Critical from: ${Words.celsius(t.critical)}"), t.level)
        }
        Graphs(server, actions, listOf(GraphKind.Temperature))
    }
    Page.Services -> Rows(s.services, "No apps or websites are watched on this server.") { v ->
        Line(v.title, listOfNotNull(when (v.kind) { "website" -> "Website"; "app" -> "App"; else -> "Service" }, v.detail.takeIf { it != v.word }), v.level, v.word)
    }
    Page.Vpn -> {
        val vpn = s.vpn
        Pane { Line("VPN", emptyList(), vpn?.level ?: Level.Unknown, vpn?.word ?: Words.UNKNOWN); vpn?.devicesNote?.let { Note(it) } }
        if (vpn != null && (vpn.available != false || vpn.devices.isNotEmpty())) Rows(vpn.devices, "No devices are set up for the VPN.") { d ->
            Line(d.name, listOf("Last seen: ${s.ago(d.lastSeen)}"), if (d.online == true) Level.Ok else Level.Unknown, d.word, if (d.online == false) Glyph.Close else (if (d.online == true) Level.Ok else Level.Unknown).glyph)
        }
        Unit
    }
    else -> Rows(s.backups, "No backups are set up on this server.") { b ->
        Line(b.title, listOfNotNull(
            b.detail, if (b.isMissing) NO_BACKUP else "Last good one: ${b.lastOk?.let { "${s.ago(it)}, ${Words.moment(it)}" } ?: Words.UNKNOWN}",
            if (b.targets.isEmpty()) null else "Kept on: ${b.targets.joinToString()}", b.maxAge?.let { "Expected at least every ${Words.duration(it)}" },
        ), b.level)
    }
}

@Composable
private fun <T> Rows(all: List<T>, none: String, row: @Composable (T) -> Unit) {
    if (all.isEmpty()) Pane { Note(none) }
    all.forEach { Pane { row(it) } }
}

@Composable
private fun Graphs(server: Server, actions: HomeActions, kinds: List<GraphKind>) {
    val owner = LocalLifecycleOwner.current
    val current = server.answers
    var problem by remember(server.id) { mutableStateOf<String?>(null) }
    LaunchedEffect(server.id, current, owner) {
        if (current) owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                problem = try { actions.loadHistory(server.id); null } catch (p: Problem) { p.text }
                delay(300_000)
            }
        }
    }
    if (current) problem?.let { Pane { Note("The graphs could not be read. $it") } }
    kinds.forEach { Graph(it, server.history, server.status?.time) }
}

@Composable
private fun Alerts(server: Server, actions: HomeActions) {
    val owner = LocalLifecycleOwner.current
    val all = server.alerts
    val unseen = all.orEmpty().filter { it.seen == false }.map { it.id }
    // Stay "new" for as long as the page is open
    var new by remember(server.id) { mutableStateOf(emptySet<Long>()) }
    var problem by remember(server.id) { mutableStateOf<String?>(null) }
    LaunchedEffect(server.id, unseen, server.answers, owner) {
        if (unseen.isEmpty() || !server.answers) return@LaunchedEffect
        // Not while the app is behind another one or the phone is locked: nobody saw them then
        owner.lifecycle.withResumed { new = new + unseen }
        problem = try { actions.markSeen(server.id); null } catch (p: Problem) { p.text }
    }
    problem?.let { Pane { Note("The alerts could not be marked as seen. $it") } }
    if (server.alertsFailed) Pane { Trouble("The alerts could not be read." + if (all != null) " Below are those from before." else "") }
    if (all == null) { if (!server.alertsFailed) Pane { Note("The alerts were not read yet.") } }
    else Rows(all, "There were no alerts.") { a ->
        Line(
            a.title + if (a.seen == false || a.id in new) " (new)" else "",
            listOfNotNull(a.message, if (a.isOpen) "Since ${Words.moment(a.started)}" else "${Words.moment(a.started)} to ${Words.moment(a.ended)}"),
            if (a.isOpen) a.level else Level.Ok, if (a.isOpen) "Open, ${a.level.word.lowercase()}" else "Over",
        )
    }
}
