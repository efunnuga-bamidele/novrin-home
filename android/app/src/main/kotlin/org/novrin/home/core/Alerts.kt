package org.novrin.home.core

data class AlertNotice(val id: String, val server: String, val serverName: String, val title: String, val body: String)

object AlertRules {
    /** [highest] and [passedOver] have to be saved before [toTell] is told: a crash in between loses a notification, but never repeats one. */
    data class Outcome(val highest: Long, val toTell: List<HomeAlert>, val passedOver: Set<Long> = emptySet())

    /**
     * [known] is the highest alert seen so far, null right after pairing: what is open then is not news.
     * [passedOver] are those that were already over when they were first seen. The server opens an alert again under the
     * same id when it comes back soon, and then such a one is told after all. One that was told, or was open when this
     * phone was paired, is not told again when it comes back: the server keeps the id so that a value that goes up and
     * down around its limit is told once, and gives a new id when it gets worse than before.
     */
    fun news(known: Long?, list: List<HomeAlert>, passedOver: Set<Long> = emptySet()): Outcome {
        val top = list.maxOfOrNull { it.id } ?: 0
        // Lower than before: the server's list began anew or was put back, so only "seen" says which of these are news
        val (open, over) = list.filter { if (known == null) true else if (top < known) it.seen == false else it.id > known || it.id in passedOver }.partition { it.isOpen }
        return Outcome(top, if (known == null) emptyList() else open.sortedByDescending { it.id }, over.map { it.id }.toSet())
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
