package org.novrin.home.ui

import java.io.File
import org.novrin.home.core.History
import org.novrin.home.core.HomeAlert
import org.novrin.home.core.PairedApp
import org.novrin.home.core.Problem
import org.novrin.home.core.ServerAddress
import org.novrin.home.core.Status
import org.novrin.home.model.Reach
import org.novrin.home.model.Server

/** The shared sample answers as servers in every state. */
object Samples {
    private fun read(name: String) = File(System.getProperty("novrin.fixtures"), name).readText()
    /** A minute after the sample status was measured. */
    const val NOW = 1766412060_000L
    const val WHY = "The backup disk is not connected, so its log cannot be read."

    val status = Status.parse(read("status.json"))
    val alerts = HomeAlert.parseList(read("alerts.json"))
    /** Without the hours 6 to 9, and without the newest hour. */
    val history = History.parse(read("history.json")).let { h -> h.copy(points = h.points.filterIndexed { i, _ -> i !in 72..108 && i < 276 }) }

    /** A server that could measure next to nothing. */
    val unknown = Status.parse("""{"time":1766412000,"level":"unknown","disks":[{"id":"/","name":"System"}],"vpn":{"level":"unknown","devices":[{"name":"3 devices"}]},
        "backups":[{"id":"b","name":"Photos","level":"unknown","detail":"$WHY"}],"services":[{"id":"apps","name":"Apps of Novrin Server","kind":"app"}]}""")

    val devices = listOf(
        PairedApp("1", "Pixel 9", 1766000000.0, 1766412000.0, true),
        PairedApp("2", "MacBook of the living room", 1766000000.0, 1766404800.0, false),
        PairedApp("3", null, null, null, null),
    )

    val good = Server("a", "novrin-server", ServerAddress.of("192.168.1.10", 8686)!!, Reach.Current, status, NOW, alerts, history)
    val loading = good.copy(reach = Reach.Loading, alerts = null, history = null)
    val never = Server("b", "Summer house", good.address, Reach.NeverReached(Problem.NotReached))
    val gone = good.copy(reach = Reach.NotReachedSince(NOW - 7200_000, Problem.NotReached), reached = NOW - 7200_000)
    val pairAgain = good.copy(reach = Reach.PairAgain)
    val other = good.copy(reach = Reach.OtherCertificate)
    val blank = good.copy(status = unknown, alerts = null, history = null)
}
