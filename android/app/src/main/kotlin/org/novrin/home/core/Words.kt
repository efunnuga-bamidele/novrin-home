package org.novrin.home.core

import java.math.BigDecimal
import java.text.DateFormat
import java.text.NumberFormat
import java.util.Calendar
import java.util.Date

/** Numbers as people read them. What the server does not know is "Not known", never 0. */
object Words {
    const val UNKNOWN = "Not known"

    private fun number(v: Double, digits: Int = 1) = NumberFormat.getNumberInstance().apply { maximumFractionDigits = digits }.format(BigDecimal.valueOf(v))
    fun percent(v: Double?) = v?.let { number(it) + "\u00A0%" } ?: UNKNOWN
    fun celsius(v: Double?) = v?.let { number(it) + "\u00A0°C" } ?: UNKNOWN

    /** Sizes as disks are sold: 1 TB is 1000 GB. */
    fun bytes(v: Double?): String {
        var n = (v ?: return UNKNOWN).coerceIn(0.0, 9e18)
        if (n < 999.5) return number(n, 0).let { if (it == "1") "1\u00A0byte" else "$it\u00A0bytes" }
        for ((unit, digits) in listOf("kB" to 0, "MB" to 1, "GB" to 2, "TB" to 2)) {
            n /= 1000
            if (n < 999.5) return number(n, digits) + "\u00A0" + unit
        }
        return number(n / 1000, 2) + "\u00A0PB"
    }
    fun rate(v: Double?) = v?.let { bytes(it) + "/s" } ?: UNKNOWN

    /** The two largest parts: "12 days, 4 hours". */
    fun duration(seconds: Double?): String {
        val m = (seconds ?: return UNKNOWN).coerceIn(0.0, 1e11).toLong() / 60
        val parts = listOf(m / 1440 to "day", m / 60 % 24 to "hour", m % 60 to "minute").dropWhile { it.first == 0L }.take(2).filter { it.first > 0 }
        return if (parts.isEmpty()) "Less than a minute" else parts.joinToString { count(it.first, it.second) }
    }
    internal fun count(n: Long, unit: String) = "$n $unit${if (n == 1L) "" else "s"}"

    /** A time of the server, in seconds. */
    fun moment(time: Double?) = time?.let { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date((it.coerceIn(0.0, 1e11) * 1000).toLong())) } ?: UNKNOWN

    /** "Not reached since 14:02", with the day when it was not today. Both by this phone's clock, in milliseconds. */
    fun notReachedSince(then: Long, now: Long) = "Not reached since " + clock(then, now)
    /** [time] is by the server's clock, in seconds. */
    fun notMeasuredSince(time: Double, now: Long) = "The server has not measured since " + clock((time.coerceIn(0.0, 1e11) * 1000).toLong(), now)

    private fun clock(then: Long, now: Long): String {
        fun day(t: Long) = Calendar.getInstance().run { timeInMillis = t; get(Calendar.YEAR) to get(Calendar.DAY_OF_YEAR) }
        val format = if (day(then) == day(now)) DateFormat.getTimeInstance(DateFormat.SHORT) else DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
        return format.format(Date(then))
    }
}

val Level.word get() = when (this) { Level.Ok -> "Fine"; Level.Warning -> "Warning"; Level.Critical -> "Critical"; Level.Unknown -> Words.UNKNOWN }

val Service.word get() = when (running) {
    null -> Words.UNKNOWN
    true -> if (kind == "website") "Answers" else "Running"
    false -> if (kind == "website") "Does not answer" else "Stopped"
}

val Vpn.word get() = if (available == false) "This server has no VPN" else when (enabled) { true -> "The VPN is on"; false -> "The VPN is off"; null -> Words.UNKNOWN }
val Vpn.connected get() = devices.count { it.online == true }

const val NO_BACKUP = "No backup yet"
/** The server knows that there is none, which is more than not knowing when the last one was. */
val Backup.isMissing get() = lastOk == null && level.needsAttention

/** One thing the server says needs attention; [section] is the part of the app that tells more. */
data class Trouble(val level: Level, val title: String, val detail: String, val section: Section)
enum class Section { Home, Disks, Temperatures, Services, Vpn, Backups }

/** Every part the server calls a warning or critical, the worst first. */
val Status.troubles: List<Trouble> get() = buildList {
    cpu?.let { add(Trouble(it.level, "Processor", "Busy: " + Words.percent(it.percent), Section.Home)) }
    memory?.let { add(Trouble(it.level, "Memory", "Used: " + Words.percent(it.percent), Section.Home)) }
    disks.forEach { add(Trouble(it.level, it.name ?: it.id, "Used: ${Words.percent(it.percent)}. Free: ${Words.bytes(it.free)}", Section.Disks)) }
    temperatures.forEach { add(Trouble(it.level, it.name ?: it.id, Words.celsius(it.celsius), Section.Temperatures)) }
    services.forEach { add(Trouble(it.level, it.name ?: it.id, it.word, Section.Services)) }
    vpn?.let { add(Trouble(it.level, "VPN", it.word, Section.Vpn)) }
    backups.forEach { add(Trouble(it.level, it.name ?: it.id, if (it.isMissing) NO_BACKUP else "Last good backup: ${ago(it.lastOk)}", Section.Backups)) }
    updates?.let { add(Trouble(it.level, "Updates", "Next: ${it.nextRun ?: Words.UNKNOWN}", Section.Home)) }
}.filter { it.level.needsAttention }.sortedByDescending { it.level.rank }

val Status.sentence: String get() {
    val n = troubles.size
    return when {
        n == 0 && level == Level.Ok -> "Everything is fine"
        n == 0 && level == Level.Unknown -> "Not known how it is doing"
        n <= 1 -> "1 thing needs attention"
        else -> "$n things need attention"
    }
}

/** How long before these numbers something was, by the server's own clock: this phone's may be wrong. */
fun Status.ago(then: Double?): String {
    val s = (time - (then ?: return Words.UNKNOWN)).coerceIn(0.0, 1e11).toLong()
    return when {
        s < 60 -> "just now"
        s < 3600 -> Words.count(s / 60, "minute") + " ago"
        s < 86400 -> Words.count(s / 3600, "hour") + " ago"
        else -> Words.count(s / 86400, "day") + " ago"
    }
}

/** A graph for people who do not see it. */
fun History.words(name: String, value: (History.Point) -> Double?, say: (Double?) -> String): String {
    val all = points.mapNotNull(value)
    if (all.isEmpty()) return "$name: nothing was measured in the last 24 hours."
    val gaps = pieces(value).size - 1L
    val end = value(points.last())?.let { "Most recently ${say(it)}." } ?: "The newest measurements are missing."
    return "$name, last 24 hours: between ${say(all.min())} and ${say(all.max())}. $end" + if (gaps > 0) " ${Words.count(gaps, "gap")} where nothing was measured." else ""
}
