package org.novrin.home.core

data class AlertNotice(val id: String, val server: String, val serverName: String, val title: String, val body: String)

object AlertRules {
    /** [highest] has to be saved before [toTell] is told: a crash in between loses a notification, but never repeats one. */
    data class Outcome(val highest: Long, val toTell: List<HomeAlert>)

    /** [known] is the highest alert seen so far, null right after pairing: what was there before is not news. */
    fun news(known: Long?, list: List<HomeAlert>): Outcome {
        val top = list.maxOfOrNull { it.id } ?: 0
        // Lower than before: the server's list began anew or was put back, so only "seen" says which of these are news
        return Outcome(top, if (known == null) emptyList() else list.filter { it.isOpen && if (top < known) it.seen == false else it.id > known }.sortedByDescending { it.id })
    }

    /** One for each, or one for all when there are more than three. */
    fun notices(alerts: List<HomeAlert>, server: String, name: String): List<AlertNotice> =
        if (alerts.size <= 3) alerts.map { AlertNotice("$server-${it.id}", server, name, it.title, it.message.orEmpty()) }
        else listOf(AlertNotice("$server-${alerts.maxOf { it.id }}", server, name, "${alerts.size} new alerts", alerts.take(3).joinToString { it.title } + " and more"))

    /** Null for a [problem] that may pass by itself, such as a server that is off. */
    fun stopped(problem: Problem, server: String, name: String): AlertNotice? = when (problem) {
        Problem.TokenRefused -> "The server no longer knows this phone. Open Novrin Home and pair again."
        Problem.OtherCertificate -> "Another server answers at its address. Nothing was sent to it. If you set up your server anew, forget it in Novrin Home and pair again."
        else -> null
    }?.let { AlertNotice(stoppedId(server), server, name, "Alerts from $name have stopped", it) }
    fun stoppedId(server: String) = "$server-stopped"

    /** Open ones first, then newest first. */
    fun sorted(list: List<HomeAlert>) = list.sortedWith(compareByDescending<HomeAlert> { it.isOpen }.thenByDescending { it.id })
}
