package org.novrin.home.data

import java.io.File
import java.io.IOException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.novrin.home.core.Problem
import org.novrin.home.core.ServerAddress
import org.novrin.home.core.Status
import org.novrin.home.core.each
import org.novrin.home.core.flag
import org.novrin.home.core.parseObject
import org.novrin.home.core.text
import org.novrin.home.core.whole
import org.novrin.home.core.wholes

/** A server this phone is paired with. Its token is not here but in a [SealedFile] of its own. */
data class SavedServer(val id: String, val name: String, val address: ServerAddress, val fingerprint: String)

/** What is known about a server from last time. [reached] is by this phone's clock, in milliseconds. */
data class Remembered(
    val status: Status? = null,
    val reached: Long? = null,
    /** Alerts up to this one were told, or were there before pairing. */
    val highestAlert: Long? = null,
    /** Those of them that were already over, so that they were not told: see [org.novrin.home.core.AlertRules.news]. */
    val passedOver: Set<Long> = emptySet(),
    /** It was told that the alerts of this server have stopped, and nothing worked since. */
    val stopTold: Boolean = false,
)

/**
 * Everything on disk, in [folder]: `servers.json`, and for each server `<id>.token` (sealed with a key of its own) and
 * `<id>.last.json`. Calls that write come one at a time: the model holds one lock around them.
 */
class ServerStore(private val folder: File, private val keys: (alias: String) -> KeySource) {
    private val list = File(folder, "servers.json")
    private val alerts = File(folder, "alerts.on")
    private fun tokenFile(id: String) = File(folder, "$id.token")
    private fun lastFile(id: String) = File(folder, "$id.last.json")
    private fun sealed(id: String) = SealedFile(tokenFile(id), keys("novrin-home-$id"), 1)

    var servers: List<SavedServer> = emptyList()
        private set
    /** Something about the files that people should know. */
    var trouble: String? = null
        private set
    /** Not after a list that is there but cannot be read: saving would lose it. */
    var maySave = true
        private set

    init {
        try {
            if (list.exists()) servers = parse(list.readText())
        } catch (_: Problem) {
            maySave = list.renameTo(File(folder, "servers.damaged.json"))
            trouble = "The list of servers was damaged. Pair again."
        } catch (_: IOException) {
            maySave = false
            trouble = "The list of servers could not be read."
        }
    }

    private fun parse(text: String): List<SavedServer> {
        val o = parseObject(text)
        if (o["servers"] !is JsonArray) throw Problem.BadAnswer
        return o.each("servers") { s ->
            val address = ServerAddress.of(s.text("host") ?: return@each null, s.whole("port")?.toInt() ?: return@each null)
            SavedServer(s.text("id") ?: return@each null, s.text("name").orEmpty(), address ?: return@each null, s.text("fingerprint") ?: return@each null)
        }
    }

    private fun write(file: File, content: JsonObject) = try { writeAtomically(file, content.toString().toByteArray()); true } catch (_: IOException) { false }

    private fun save(all: List<SavedServer>): Boolean {
        val entries = all.map { s ->
            JsonObject(mapOf("id" to JsonPrimitive(s.id), "name" to JsonPrimitive(s.name), "host" to JsonPrimitive(s.address.host), "port" to JsonPrimitive(s.address.port), "fingerprint" to JsonPrimitive(s.fingerprint)))
        }
        if (!maySave || !write(list, JsonObject(mapOf("servers" to JsonArray(entries))))) return false
        servers = all
        return true
    }

    /** Adds a server, or replaces the one with the same id in its place. When it throws, everything is as before. */
    fun keep(server: SavedServer, token: String) {
        val file = sealed(server.id)
        // One that the Keystore cannot open now may open later, so it is put back as it was
        val wasMissing = file.read() == SealedFile.Opened.Missing
        val before = if (wasMissing) null else try { tokenFile(server.id).readBytes() } catch (_: IOException) { null }
        if (!file.seal(token.toByteArray())) {
            if (wasMissing) file.remove()
            throw Problem.Keystore
        }
        val known = servers.any { it.id == server.id }
        if (save(if (known) servers.map { if (it.id == server.id) server else it } else servers + server)) return
        if (wasMissing) file.remove() else if (before != null) try { writeAtomically(tokenFile(server.id), before) } catch (_: IOException) {}
        throw Problem.NotSaved
    }

    /** Null when there is none, or none that can ever be opened again. */
    fun token(id: String): String? = when (val found = sealed(id).read()) {
        is SealedFile.Opened.Bytes -> String(found.bytes)
        SealedFile.Opened.Missing -> null
        SealedFile.Opened.Unreadable -> throw Problem.Keystore
    }

    /**
     * The token goes first, whatever happens to the rest. False when something stayed: the server is then still in the
     * file and is back after a restart, unless the list was saved in between, which leaves it out.
     */
    fun forget(id: String): Boolean {
        sealed(id).remove()
        lastFile(id).delete()
        servers = servers.filter { it.id != id }
        return save(servers) && !tokenFile(id).exists()
    }

    fun last(id: String): Remembered = try {
        val o = parseObject(lastFile(id).readText())
        val status = o.text("status")?.let { try { Status.parse(it) } catch (_: Problem) { null } }
        Remembered(status, o.whole("reached"), o.whole("highest_alert"), o.wholes("passed_over"), o.flag("stop_told") == true)
    } catch (_: IOException) { Remembered() } catch (_: Problem) { Remembered() }

    fun remember(id: String, last: Remembered) = write(lastFile(id), JsonObject(mapOf(
        "status" to JsonPrimitive(last.status?.json), "reached" to JsonPrimitive(last.reached), "highest_alert" to JsonPrimitive(last.highestAlert),
        "passed_over" to JsonArray(last.passedOver.map { JsonPrimitive(it) }), "stop_told" to JsonPrimitive(last.stopTold),
    )))

    /** What a crash in the middle of pairing or forgetting left behind. */
    fun removeLeftovers() {
        if (!maySave) return
        val known = servers.map { it.id }
        for (name in folder.list().orEmpty()) {
            val id = name.substringBefore('.')
            if (id in known) continue
            if (name.endsWith(".token")) sealed(id).remove()
            if (name.endsWith(".last.json")) lastFile(id).delete()
        }
    }

    /** Whether people want to be told about new alerts. Off until they say so. */
    var alertsOn: Boolean
        get() = alerts.exists()
        set(on) { if (on) try { writeAtomically(alerts, ByteArray(0)) } catch (_: IOException) {} else alerts.delete() }
}
