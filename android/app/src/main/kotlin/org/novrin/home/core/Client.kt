package org.novrin.home.core

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** The connection to one address that accepts one certificate. */
fun interface Wire {
    /** The text of a good answer; everything else is thrown as a [Problem]. With a [body] it is a POST. */
    suspend fun ask(path: String, token: String?, body: JsonObject?): String
}
interface Dial {
    fun to(address: ServerAddress, fingerprint: String): Wire
    /** The certificate a server shows. The connection ends there, before anything is asked. */
    suspend fun fingerprint(address: ServerAddress): String
}

class PairAnswer(val token: String, val serverName: String)

/** The calls of the API. */
class Client(private val wire: Wire, private val token: String? = null) {
    suspend fun hello() {
        val o = parseObject(wire.ask("hello", null, null))
        val api = o.whole("api")
        if (o.text("app") != "novrin-home" || api == null || api < 1) throw Problem.BadAnswer
        if (api > 1) throw Problem.NewerServer
    }
    suspend fun pair(code: String, fingerprint: String, name: String): PairAnswer {
        val clean = Proof.cleanName(name)
        val o = parseObject(wire.ask("pair", null, body("name" to JsonPrimitive(clean), "proof" to JsonPrimitive(Proof.app(code, fingerprint, clean)))))
        val token = o.text("token") ?: throw Problem.BadAnswer
        if (!Proof.serverIsRight(o.text("proof") ?: throw Problem.BadAnswer, code, fingerprint, token)) throw Problem.NotProven
        if (!Regex("[A-Za-z0-9_-]+").matches(token)) throw Problem.BadAnswer
        return PairAnswer(token, o.text("server_name") ?: throw Problem.BadAnswer)
    }
    suspend fun status() = Status.parse(get("status"))
    suspend fun history(hours: Int) = History.parse(get("history?hours=${hours.coerceIn(1, 720)}"))
    suspend fun alerts() = HomeAlert.parseList(get("alerts"))
    suspend fun markSeen(upTo: Long) { wire.ask("alerts/seen", token, body("up_to" to JsonPrimitive(upTo))) }
    suspend fun devices() = PairedApp.parseList(get("devices"))
    suspend fun removeDevice(id: String) { wire.ask("devices/remove", token, body("id" to JsonPrimitive(id))) }
    suspend fun logout() { wire.ask("logout", token, body()) }

    private suspend fun get(path: String) = wire.ask(path, token, null)
    private fun body(vararg pairs: Pair<String, JsonPrimitive>) = JsonObject(mapOf(*pairs))

    companion object {
        /** What an answer that is not 200 means. */
        fun refusal(status: Int, text: String): Problem {
            val error = try { parseObject(text).obj("error") } catch (_: Problem) { null }
            return when (error?.text("code")) {
                null -> if (status == 401) Problem.TokenRefused else Problem.BadAnswer
                "unauthorized" -> Problem.TokenRefused
                "wrong_code" -> Problem.WrongCode
                "code_expired" -> Problem.CodeExpired
                "too_many_tries" -> Problem.TooManyTries
                "not_found" -> Problem.NotFound
                "not_home_network" -> Problem.NotHomeNetwork
                else -> Problem.ServerTrouble(error.text("message")?.take(200))
            }
        }
    }
}
