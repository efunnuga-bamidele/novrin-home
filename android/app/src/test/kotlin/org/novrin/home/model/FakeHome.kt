package org.novrin.home.model

import java.io.File
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.serialization.json.JsonObject
import org.novrin.home.core.AlertNotice
import org.novrin.home.core.Dial
import org.novrin.home.core.Problem
import org.novrin.home.core.ServerAddress
import org.novrin.home.core.Wire
import org.novrin.home.core.hex
import org.novrin.home.core.text
import org.novrin.home.core.whole
import org.novrin.home.data.ServerStore
import org.novrin.home.data.SoftKeys

/** A server as docs/design.md describes it. */
class FakeServer(var name: String, letter: Char, val code: String = "7K3QMX9T2B") {
    var fingerprint = letter.toString().repeat(64)
    /** Thrown instead of an answer. */
    var trouble: Problem? = null
    var hangs = false
    var knowsTheCode = true
    var alerts = listOf<Long>()
    /** Those of [alerts] that are over. */
    var over = setOf<Long>()
    /** Thrown instead of an answer to one path. */
    val troubles = mutableMapOf<String, Problem>()
    /** Awaited after a path has done its work and before it is answered. */
    var afterwards: suspend (String) -> Unit = {}
    val tokens = mutableListOf<String>()
    val asked = mutableListOf<String>()
    private var made = 0

    fun link(host: String) = "novrinhome://pair?h=$host&p=8686&f=$fingerprint&c=$code"
    fun count(path: String) = asked.count { it == path }

    suspend fun answer(path: String, token: String?, body: JsonObject?) = work(path, token, body).also { afterwards(path) }
    private suspend fun work(path: String, token: String?, body: JsonObject?): String {
        asked += path
        if (hangs) awaitCancellation()
        (trouble ?: troubles[path])?.let { throw it }
        if (path == "hello") return """{"app":"novrin-home","api":1}"""
        if (path == "pair") {
            val new = "$name-token-${++made}".also { tokens += it }
            val proof = hmac(if (knowsTheCode) code else "0000000000", "novrin-home-server-v1|$fingerprint|$new")
            return """{"token":"$new","server_name":"$name","proof":"$proof"}"""
        }
        if (token !in tokens) throw Problem.TokenRefused
        return when (path.substringBefore('?')) {
            "status" -> """{"time":$time,"server_name":"$name","level":"ok","alerts":{"open":${(alerts - over).size},"unseen":${alerts.count { it > seen }},"latest_id":${alerts.maxOrNull() ?: 0}}}"""
            "alerts" -> alerts.joinToString(",", """{"alerts":[""", "]}") { """{"id":$it,"title":"Alert $it","started":1,"ended":${if (it in over) 2 else null},"seen":${it <= seen}}""" }
            "alerts/seen" -> { seen = body!!.whole("up_to")!!; "{}" }
            "history" -> """{"step_seconds":300,"points":[{"time":1,"cpu":2}]}"""
            "devices" -> devices.joinToString(",", """{"devices":[""", "]}") { """{"id":"$it"}""" }
            "devices/remove" -> body!!.text("id")!!.let { if (it !in devices) throw Problem.NotFound; devices -= it; "{}" }
            "logout" -> { tokens -= token!!; "{}" }
            else -> throw Problem.BadAnswer
        }
    }
    var seen = 0L
    /** Null: it measures anew for every answer. */
    var measuredAt: Long? = null
    private val time get() = measuredAt ?: (1_000_000L + asked.size)
    var devices = listOf("a", "b")

    private fun hmac(key: String, message: String) = Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(key.toByteArray(), "HmacSHA256")); doFinal(message.toByteArray()) }.hex()
}

class FakeDial(val servers: MutableMap<String, FakeServer>) : Dial {
    override fun to(address: ServerAddress, fingerprint: String) = Wire { path, token, body ->
        val s = servers[address.host] ?: throw Problem.NotReached
        if (s.fingerprint != fingerprint) throw Problem.OtherCertificate
        s.answer(path, token, body)
    }
    override suspend fun fingerprint(address: ServerAddress) = (servers[address.host] ?: throw Problem.NotReached).fingerprint
}

class FakeTeller : Teller {
    override var allowed = true
    val told = mutableListOf<AlertNotice>()
    val cleared = mutableListOf<String>()
    /** What was already on disk each time something was told. */
    var onTell: () -> Unit = {}
    override fun tell(notice: AlertNotice) { onTell(); told += notice }
    override fun clear(server: String) { cleared += server }
    val takenBack = mutableListOf<String>()
    override fun takeBack(notice: String) { takenBack += notice }
}

/** One phone. [start] is the app starting anew over the same files. */
class FakePhone(val folder: File, private val clock: () -> Long) {
    val dial = FakeDial(mutableMapOf())
    val teller = FakeTeller()
    val keys = mutableMapOf<String, SoftKeys>()
    var checks = mutableListOf<Boolean>()

    fun store() = ServerStore(folder) { alias -> keys.getOrPut(alias) { SoftKeys() } }
    fun start(scope: CoroutineScope) = HomeModel(store(), dial, teller, { checks += it }, "Test phone", scope, clock)
    fun files() = folder.list().orEmpty().sorted()
}
