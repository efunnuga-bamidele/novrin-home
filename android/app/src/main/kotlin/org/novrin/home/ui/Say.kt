package org.novrin.home.ui

import org.novrin.home.core.Backup
import org.novrin.home.core.NO_BACKUP
import org.novrin.home.core.Vpn
import org.novrin.home.core.isMissing
import org.novrin.home.core.Disk
import org.novrin.home.core.Level
import org.novrin.home.core.Service
import org.novrin.home.core.Status
import org.novrin.home.core.VpnDevice
import org.novrin.home.core.Words
import org.novrin.home.core.ago
import org.novrin.home.core.connected
import org.novrin.home.core.troubles
import org.novrin.home.core.word
import org.novrin.home.model.Reach
import org.novrin.home.model.Server

// What the screens say, apart from how it looks. What is not known is said to be so: never 0, none or fine.

val Disk.title get() = name ?: id
val Backup.title get() = name ?: id
val Service.title get() = name ?: id
val VpnDevice.word get() = when (online) { true -> "Connected"; false -> "Not connected"; null -> Words.UNKNOWN }

val Disk.usedWords get() = percent?.let { Words.percent(it) + " used" } ?: Words.UNKNOWN

/** The worst of some levels. One that is not known is not hidden behind the good ones. Null when there are none. */
fun worst(levels: List<Level>): Level? = levels.filter { it.needsAttention }.maxByOrNull { it.rank }
    ?: levels.find { it == Level.Unknown } ?: levels.firstOrNull()

/** How a server is doing: the level for its mark, or null while it is being asked. */
val Server.level: Level? get() = when (reach) {
    Reach.Loading -> null
    Reach.Current -> status?.let { s -> worst(s.troubles.map { it.level } + s.level) } ?: Level.Unknown
    is Reach.NeverReached, is Reach.NotReachedSince, is Reach.NotMeasuredSince -> Level.Unknown
    Reach.PairAgain, Reach.OtherCertificate -> Level.Warning
}

/** What is wrong with the connection and what it means for the numbers below. Null when there is nothing to say. */
fun Server.reachWords(now: Long): Pair<String, List<String>>? {
    val old = if (status == null) null else "The numbers below are old: from ${Words.moment(reached?.let { it / 1000.0 })}."
    return when (val r = reach) {
        Reach.Current -> null
        Reach.Loading -> sentence(now) to listOfNotNull(old)
        is Reach.NeverReached -> "Never reached yet" to listOfNotNull(r.problem.text, old)
        is Reach.NotReachedSince -> sentence(now) to listOfNotNull(r.problem.text, if (old == null) null else "The numbers below are from then.")
        is Reach.NotMeasuredSince -> sentence(now) to listOf("It answers, but always with the same numbers. The numbers below are from then.")
        Reach.PairAgain -> "Pair again" to listOfNotNull(sentence(now), old)
        Reach.OtherCertificate -> "Another certificate" to listOfNotNull(sentence(now), "If the server was set up anew, pair again. If not, something else answers at its address.", old)
    }
}

/** Said above the devices of a VPN that is not known to be on: they look ready to connect otherwise. */
val Vpn.devicesNote: String? get() = when {
    devices.isEmpty() || (enabled == true && available != false) -> null
    enabled == null && available != false -> "It is not known whether the VPN is on, so these devices may not be able to connect."
    else -> "The VPN is off, so none of these devices can connect."
}

/** Said beside the chosen server, so that trouble elsewhere is not missed. */
fun othersWords(all: List<Server>, chosen: Server): String? {
    val n = all.count { it.id != chosen.id && (it.level?.needsAttention == true || it.reach is Reach.NeverReached || it.reach is Reach.NotReachedSince || it.reach is Reach.NotMeasuredSince) }
    return when (n) { 0 -> null; 1 -> "Another server needs a look"; else -> "$n other servers need a look" }
}

/** Alerts in a few words. [Server.unseen] cannot be used for this: it is 0 when nothing is known. */
val Server.alertWords: String get() {
    val list = countable
    val open = if (list != null) list.count { it.isOpen }.toLong() else status?.alerts?.open
    val new = if (list != null) list.count { it.seen == false }.toLong().takeIf { n -> n > 0 || list.none { it.seen == null } } else status?.alerts?.unseen
    if (list == null && open == null && new == null) return if (alertsFailed) "Could not be read" else "Not read yet"
    if (list?.isEmpty() == true) return "There were no alerts"
    return when (open) { null -> "Open ones: not known"; 0L -> "None open"; else -> "$open open" } +
        when (new) { null -> ", new ones: not known"; 0L -> ", none new"; else -> ", $new new" }
}

/** One line about a section, for the list on the overview. */
fun Server.summary(page: Page): String {
    if (page == Page.Alerts) return alertWords
    if (page == Page.History) return "Processor, memory, temperature and network"
    if (page == Page.Devices) return "Phones and computers that may see this server"
    return status?.summary(page) ?: "Not read yet"
}

private fun Status.summary(page: Page): String = when (page) {
    Page.Disks -> some(disks.map { "${it.title}: ${it.usedWords}" }, "No disks were found")
    Page.Temperatures -> mainTemperature?.let { "${it.name ?: it.id}: ${Words.celsius(it.celsius)}" } ?: "No sensors were found"
    Page.Backups -> some(backups.map { "${it.title}: ${if (it.isMissing) NO_BACKUP else ago(it.lastOk)}" }, "No backups are set up")
    Page.Services -> if (services.isEmpty()) "None are watched" else services.groupingBy { it.running }.eachCount().let { n ->
        listOfNotNull(n[false]?.let { "$it not running" }, n[true]?.let { "$it running" }, n[null]?.let { "$it not known" }).joinToString()
    }
    Page.Vpn -> vpn.let { v ->
        val unknown = v?.devices?.count { it.online == null } ?: 0
        when {
            v == null -> Words.UNKNOWN
            v.available == false || v.enabled != true -> v.word
            v.devices.isEmpty() -> "No devices are set up"
            unknown == v.devices.size -> "Not known which are connected"
            unknown > 0 -> "${v.connected} connected, $unknown not known"
            else -> "${v.connected} of ${v.devices.size} connected"
        }
    }
    else -> ""
}

private fun some(all: List<String>, none: String) = when {
    all.isEmpty() -> none
    all.size > 2 -> all.take(2).joinToString() + " and ${all.size - 2} more"
    else -> all.joinToString()
}

/** The mark of a section; null when it has nothing to mark. */
fun Server.level(page: Page): Level? = status?.run {
    when (page) {
        Page.Disks -> worst(disks.map { it.level })
        Page.Temperatures -> worst(temperatures.map { it.level })
        Page.Services -> worst(services.map { it.level })
        Page.Vpn -> vpn?.level ?: Level.Unknown
        Page.Backups -> worst(backups.map { it.level })
        else -> null
    }
}
