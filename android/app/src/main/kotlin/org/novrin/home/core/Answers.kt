package org.novrin.home.core

import kotlin.math.abs
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

// Reading what a server says. A value that is null, missing or of a kind this version does not understand is null:
// "not known". Entries of a list that cannot be understood are left out.

internal fun parseObject(text: String): JsonObject = try {
    if (isTooDeep(text)) null else Json.parseToJsonElement(text) as? JsonObject
} catch (_: SerializationException) {
    null
} ?: throw Problem.BadAnswer

/** Thousands of nested lists would overflow the parser's stack and stop the app. */
private fun isTooDeep(text: String): Boolean {
    var depth = 0
    var quoted = false
    var i = 0
    while (i < text.length) {
        when (text[i]) {
            '\\' -> i++
            '"' -> quoted = !quoted
            '[', '{' -> if (!quoted && ++depth > 50) return true
            ']', '}' -> if (!quoted) depth--
        }
        i++
    }
    return false
}

private fun JsonElement?.plain(): JsonPrimitive? = (this as? JsonPrimitive)?.takeIf { it !is JsonNull }
private fun JsonElement?.number(): Double? = plain()?.takeIf { !it.isString }?.content?.toDoubleOrNull()?.takeIf { it.isFinite() }
private fun JsonElement?.text(): String? = plain()?.takeIf { it.isString }?.content
internal fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
internal fun JsonObject.number(key: String): Double? = this[key].number()
internal fun JsonObject.whole(key: String): Long? = number(key)?.takeIf { it % 1.0 == 0.0 && abs(it) < 9e15 }?.toLong()
internal fun JsonObject.wholes(key: String): Set<Long> = (this[key] as? JsonArray).orEmpty().mapNotNull { it.number()?.toLong() }.toSet()
internal fun JsonObject.text(key: String): String? = this[key].text()
internal fun JsonObject.flag(key: String): Boolean? = this[key].plain()?.takeIf { !it.isString }?.content?.toBooleanStrictOrNull()
private fun JsonObject.level(key: String = "level") = Level.entries.find { it.name.lowercase() == text(key) } ?: Level.Unknown
internal fun <T : Any> JsonObject.each(key: String, make: (JsonObject) -> T?): List<T> =
    (this[key] as? JsonArray).orEmpty().mapNotNull { e -> (e as? JsonObject)?.let(make) }

/** The server decides about levels; an unknown one counts as fine. */
enum class Level(internal val rank: Int) {
    Unknown(0), Ok(0), Warning(1), Critical(2);

    val needsAttention get() = rank > 0
}

data class Processor(val percent: Double?, val cores: Long?, val load: List<Double>, val model: String?, val level: Level)
data class Memory(val total: Double?, val used: Double?, val percent: Double?, val swapTotal: Double?, val swapUsed: Double?, val level: Level)
data class Network(val receivedPerSecond: Double?, val sentPerSecond: Double?, val interfaceName: String?)
data class Disk(val id: String, val name: String?, val path: String?, val filesystem: String?, val total: Double?, val used: Double?, val free: Double?, val percent: Double?, val level: Level)
data class Temperature(val id: String, val name: String?, val celsius: Double?, val high: Double?, val critical: Double?, val level: Level)
data class VpnDevice(val name: String, val lastSeen: Double?, val online: Boolean?)
data class Vpn(val available: Boolean?, val enabled: Boolean?, val level: Level, val devices: List<VpnDevice>)
/** [detail] says why a backup is not known. */
data class Backup(val id: String, val name: String?, val targets: List<String>, val lastOk: Double?, val maxAge: Double?, val level: Level, val detail: String?)
data class Service(val id: String, val name: String?, val kind: String?, val running: Boolean?, val detail: String?, val level: Level)
data class Updates(val nextRun: String?, val level: Level)
data class AlertCount(val open: Long?, val unseen: Long?, val latestId: Long?)

/** Everything a server says about itself. [json] is the answer it was read from, as it is kept for next time. */
class Status private constructor(val json: String, o: JsonObject) {
    /** The server's own clock. Without it this is not a status at all. */
    val time: Double = o.number("time") ?: throw Problem.BadAnswer
    val serverName = o.text("server_name")
    val version = o.text("version")
    val os = o.text("os")
    val level = o.level()
    val uptimeSeconds = o.number("uptime_seconds")
    val cpu = o.obj("cpu")?.run { Processor(number("percent"), whole("cores"), (this["load"] as? JsonArray).orEmpty().mapNotNull { it.number() }, text("model"), level()) }
    val memory = o.obj("memory")?.run { Memory(number("total"), number("used"), number("percent"), number("swap_total"), number("swap_used"), level()) }
    val network = o.obj("network")?.run { Network(number("received_per_second"), number("sent_per_second"), text("interface")) }
    val disks = o.each("disks") { it.run { Disk(text("id") ?: return@each null, text("name"), text("path"), text("filesystem"), number("total"), number("used"), number("free"), number("percent"), level()) } }
    val temperatures = o.each("temperatures") { it.run { Temperature(text("id") ?: return@each null, text("name"), number("celsius"), number("high"), number("critical"), level()) } }
    val vpn = o.obj("vpn")?.run { Vpn(flag("available"), flag("enabled"), level(), each("devices") { d -> d.text("name")?.let { VpnDevice(it, d.number("last_seen"), d.flag("online")) } }) }
    val backups = o.each("backups") { it.run { Backup(text("id") ?: return@each null, text("name"), (this["targets"] as? JsonArray).orEmpty().mapNotNull { t -> t.text() }, number("last_ok"), number("max_age"), level(), text("detail")) } }
    val services = o.each("services") { it.run { Service(text("id") ?: return@each null, text("name"), text("kind"), flag("running"), text("detail"), level()) } }
    val updates = o.obj("updates")?.run { Updates(text("next_run"), level()) }
    val alerts = o.obj("alerts")?.run { AlertCount(whole("open"), whole("unseen"), whole("latest_id")) }

    /** The temperature to show when there is room for one: the worst, else the first. */
    val mainTemperature get() = temperatures.maxByOrNull { it.level.rank }

    override fun equals(other: Any?) = other is Status && other.json == json
    override fun hashCode() = json.hashCode()

    companion object {
        fun parse(text: String) = Status(text, parseObject(text))
    }
}

data class History(val stepSeconds: Double?, val points: List<Point>) {
    data class Point(val time: Double, val cpu: Double?, val memory: Double?, val temperature: Double?, val receivedPerSecond: Double?, val sentPerSecond: Double?)
    data class Value(val time: Double, val value: Double)

    /** Unbroken stretches. Nothing is drawn where nothing was measured. */
    fun pieces(value: (Point) -> Double?): List<List<Value>> {
        val all = mutableListOf<MutableList<Value>>()
        var last: Double? = null
        for (p in points) {
            val v = value(p)
            if (v == null) { last = null; continue }
            if (last == null || p.time - last > (stepSeconds ?: 300.0) * 2.5) all += mutableListOf<Value>()
            all.last() += Value(p.time, v)
            last = p.time
        }
        return all
    }

    companion object {
        fun parse(text: String): History {
            val o = parseObject(text)
            if (o["points"] !is JsonArray) throw Problem.BadAnswer
            return History(o.number("step_seconds"), o.each("points") { p ->
                p.number("time")?.let { Point(it, p.number("cpu"), p.number("memory"), p.number("temperature"), p.number("received_per_second"), p.number("sent_per_second")) }
            })
        }
    }
}

data class HomeAlert(val id: Long, val part: String?, val level: Level, val title: String, val message: String?, val started: Double?, val ended: Double?, val seen: Boolean?) {
    val isOpen get() = ended == null

    companion object {
        fun parseList(text: String): List<HomeAlert> {
            val o = parseObject(text)
            if (o["alerts"] !is JsonArray) throw Problem.BadAnswer
            return o.each("alerts") { it.run { HomeAlert(whole("id") ?: return@each null, text("part"), level(), text("title") ?: return@each null, text("message"), number("started"), number("ended"), flag("seen")) } }
        }
    }
}

data class PairedApp(val id: String, val name: String?, val added: Double?, val lastSeen: Double?, val thisOne: Boolean?) {
    companion object {
        fun parseList(text: String) = parseObject(text).each("devices") { d -> d.text("id")?.let { PairedApp(it, d.text("name"), d.number("added"), d.number("last_seen"), d.flag("this_one")) } }
    }
}
