package org.novrin.home.model

import org.novrin.home.core.HomeAlert
import org.novrin.home.core.History
import org.novrin.home.core.PairLink
import org.novrin.home.core.PairedApp
import org.novrin.home.core.Problem
import org.novrin.home.core.ServerAddress
import org.novrin.home.core.Status
import org.novrin.home.core.Words
import org.novrin.home.core.sentence

sealed interface Reach {
    /** Not asked yet since the app was opened. [Server.status] may hold the numbers from last time. */
    data object Loading : Reach
    data object Current : Reach
    data class NeverReached(val problem: Problem) : Reach
    /** [at] is by this phone's clock, in milliseconds. */
    data class NotReachedSince(val at: Long, val problem: Problem) : Reach
    /** It answers, but its numbers stay those of [time], by its own clock and in seconds. */
    data class NotMeasuredSince(val time: Double) : Reach
    data object PairAgain : Reach
    data object OtherCertificate : Reach
}

/** One server as it is shown. It never changes: a newer one with the same [id] takes its place. */
data class Server(
    val id: String,
    val name: String,
    val address: ServerAddress,
    val reach: Reach = Reach.Loading,
    /** The last good numbers; grey them when [numbersAreOld]. */
    val status: Status? = null,
    /** When [status] was read, by this phone's clock, in milliseconds. */
    val reached: Long? = null,
    /** Open ones first, then newest first. Null until they were read; the same goes for the next two. */
    val alerts: List<HomeAlert>? = null,
    val history: History? = null,
    val devices: List<PairedApp>? = null,
    /** The server answered, but not about its alerts: [alerts] are older than [status], so the counts of that are used. */
    val alertsFailed: Boolean = false,
) {
    val numbersAreOld get() = reach != Reach.Current
    /** Its alerts and graphs can be asked for, also when it no longer measures. */
    val answers get() = reach == Reach.Current || reach is Reach.NotMeasuredSince
    /** The alerts to count; null when only [status] can say how many there are. */
    val countable get() = alerts.takeUnless { alertsFailed }
    val unseen: Long get() = countable?.count { it.seen == false }?.toLong() ?: status?.alerts?.unseen ?: 0

    fun sentence(now: Long): String = when (reach) {
        Reach.Loading -> "Asking the server"
        Reach.Current -> status?.sentence.orEmpty()
        is Reach.NeverReached -> reach.problem.text
        is Reach.NotReachedSince -> Words.notReachedSince(reach.at, now)
        is Reach.NotMeasuredSince -> Words.notMeasuredSince(reach.time, now)
        Reach.PairAgain -> Problem.TokenRefused.text
        Reach.OtherCertificate -> Problem.OtherCertificate.text
    }
}

/** A link that opened the app. Any web page can send one: pair only after the user said yes. [link] is null when it was not a pairing link. */
class Asked(val link: PairLink?)

data class HomeState(
    val servers: List<Server> = emptyList(),
    val alertsOn: Boolean = false,
    val asked: Asked? = null,
    /** The server whose alerts a tapped notification wants to show. */
    val toShow: String? = null,
    /** Something about this phone's own files that people should know. */
    val trouble: String? = null,
) {
    fun server(id: String?) = servers.find { it.id == id }
}
