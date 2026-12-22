package org.novrin.home.ui

import androidx.compose.runtime.saveable.listSaver
import org.novrin.home.core.Section
import org.novrin.home.model.Server
import org.novrin.home.ui.look.MiniEmblem

/** Everything people can open. A section belongs to the chosen server; the others lie on top of what was open. */
enum class Page(val route: String, val title: String, val emblem: MiniEmblem, val isSection: Boolean = true) {
    Overview("overview", "Overview", MiniEmblem.Overview),
    Alerts("alerts", "Alerts", MiniEmblem.Alerts),
    Disks("disks", "Disks", MiniEmblem.Disks),
    Temperatures("temperatures", "Temperatures", MiniEmblem.Temperatures),
    Services("services", "Apps and services", MiniEmblem.Services),
    Vpn("vpn", "VPN devices", MiniEmblem.Vpn),
    Backups("backups", "Backups", MiniEmblem.Backups),
    History("history", "Last 24 hours", MiniEmblem.Activity),
    Devices("devices", "Paired apps", MiniEmblem.PairedApps, isSection = false),
    Add("add", "Add a server", MiniEmblem.PairedApps, isSection = false),
    PairAgain("pair-again", "Pair again", MiniEmblem.PairedApps, isSection = false),
    Settings("settings", "Settings", MiniEmblem.Settings, isSection = false),
}

/** The page that tells more about a trouble of this section. */
val Section.page get() = when (this) {
    Section.Home -> Page.Overview
    Section.Disks -> Page.Disks
    Section.Temperatures -> Page.Temperatures
    Section.Services -> Page.Services
    Section.Vpn -> Page.Vpn
    Section.Backups -> Page.Backups
}

/**
 * Where people are: the chosen server (null: the first one) and what lies on top of its overview, the newest last.
 * `Nav(id)` is the overview of a server.
 */
data class Nav(val server: String? = null, val above: List<Page> = emptyList()) {
    val page get() = above.lastOrNull() ?: Page.Overview
    val canGoBack get() = above.isNotEmpty()

    /** A section takes the place of the one before it, so that back always leads to the overview. */
    fun open(page: Page) = copy(above = when {
        page == Page.Overview -> emptyList()
        page.isSection -> listOf(page)
        else -> above - page + page
    })

    fun back() = copy(above = above.dropLast(1))

    /** Another server, in the same section. */
    fun choose(server: String) = Nav(server, above.filter { it.isSection })

    /** The chosen server, or the first one when it was forgotten. */
    fun serverOf(all: List<Server>) = all.find { it.id == server } ?: all.firstOrNull()

    companion object {
        val Saver = listSaver<Nav, String>(
            save = { n -> listOf(n.server.orEmpty()) + n.above.map { it.route } },
            restore = { l -> Nav(l[0].ifEmpty { null }, l.drop(1).mapNotNull { r -> Page.entries.find { it.route == r } }) },
        )
    }
}

/** Whether the list of sections has room beside the page. Large letters need more room. */
fun hasTwoColumns(widthDp: Float, fontScale: Float) = widthDp >= 720 && widthDp / fontScale >= 480

/** How many tiles stand side by side: 1, 2 or 4, never three and a lonely one. */
fun tileColumns(widthDp: Float, fontScale: Float) = when {
    widthDp / fontScale >= 640 -> 4
    widthDp / fontScale >= 280 -> 2
    else -> 1
}
