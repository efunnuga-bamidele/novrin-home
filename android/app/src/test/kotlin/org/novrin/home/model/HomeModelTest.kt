package org.novrin.home.model

import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.novrin.home.core.PairLink
import org.novrin.home.core.Problem
import org.novrin.home.data.Remembered

@OptIn(ExperimentalCoroutinesApi::class)
class HomeModelTest {
    @TempDir lateinit var folder: File
    private val home = FakeServer("Home", 'a')
    private val shed = FakeServer("Shed", 'b')

    private inner class Run(private val test: TestScope) {
        val phone = FakePhone(folder) { START + test.currentTime }.also { it.dial.servers += mapOf("10.0.0.1" to home, "10.0.0.2" to shed) }
        private var life: CoroutineScope = test.backgroundScope + Job(test.backgroundScope.coroutineContext[Job])
        var model = phone.start(life).also { test.runCurrent() }

        /** The process ends and the app is opened again. */
        fun restart() {
            life.cancel()
            life = test.backgroundScope + Job(test.backgroundScope.coroutineContext[Job])
            model = phone.start(life)
            test.runCurrent()
        }
        suspend fun pair(server: FakeServer, host: String) = model.pair(PairLink.parse(server.link(host))!!).also { test.runCurrent() }
        fun visible(yes: Boolean = true) { model.setVisible(yes); test.runCurrent() }
        fun wait(seconds: Int) { test.advanceTimeBy(seconds * 1000L); test.runCurrent() }
        fun server(id: String) = model.state.value.server(id)!!
        val told get() = phone.teller.told.map { it.title }
    }
    private fun run(work: suspend Run.() -> Unit) { runTest { Run(this).work() } }

    private suspend fun problem(work: suspend () -> Unit): Problem? = try { work(); null } catch (p: Problem) { p }

    // Pairing

    @Test fun `pairs by link and shows the numbers`(): Unit = run {
        visible()
        val id = pair(home, "10.0.0.1")
        assertEquals(Reach.Current, server(id).reach)
        assertEquals("Everything is fine", server(id).sentence(START))
        assertEquals("Home", server(id).name)
        assertEquals(listOf("$id.last.json", "$id.token", "servers.json"), phone.files())
        for (f in folder.listFiles()!!) assertFalse(String(f.readBytes(), Charsets.ISO_8859_1).contains("Home-token"), f.name)
    }

    @Test fun `pairs by what people type`(): Unit = run {
        val id = model.pair(" https://10.0.0.1/ ", "7k3qm-x9t2b")
        assertEquals(home.fingerprint, phone.store().servers.single { it.id == id }.fingerprint)
        assertEquals(Problem.BadAddress, problem { model.pair("not an address", home.code) })
        assertEquals(Problem.BadCode, problem { model.pair("10.0.0.1", "123") })
        assertEquals(Problem.NotReached, problem { model.pair("10.0.0.9", home.code) })
    }

    @Test fun `the address that is shown can be used to pair again`(): Unit = run {
        phone.dial.servers += mapOf("server.local" to shed, "fd00::1" to home)
        for ((typed, label) in listOf("server.local:9000" to "server.local:9000", "[fd00::1]:9000" to "[fd00::1]:9000", "fd00::1" to "[fd00::1]")) {
            val server = server(model.pair(typed, home.code))
            assertEquals(label, server.address.label)
            assertEquals(server.id, model.pair(server.address.label, home.code))
            assertEquals(server.address, server(server.id).address)
        }
    }

    @Test fun `without the right proof nothing stays on the phone`(): Unit = run {
        home.knowsTheCode = false
        assertEquals(Problem.NotProven, problem { model.pair("10.0.0.1", home.code) })
        assertEquals(emptyList<String>(), phone.files())
        assertEquals(emptyList<Server>(), model.state.value.servers)
        assertTrue(phone.keys.values.all { it.key == null })
    }

    @Test fun `another certificate than in the link is asked nothing`(): Unit = run {
        val link = PairLink.parse(home.link("10.0.0.2"))!!
        assertEquals(Problem.OtherCertificate, problem { model.pair(link) })
        assertEquals(emptyList<String>(), shed.asked)
    }

    @Test fun `the same certificate again keeps its place, numbers and told alerts, and gives the old token back`(): Unit = run {
        model.setAlerts(true)
        home.alerts = listOf(5)
        visible()
        val id = pair(home, "10.0.0.1")
        pair(shed, "10.0.0.2")
        phone.dial.servers["10.0.0.7"] = home
        home.alerts = listOf(6, 5)
        assertEquals(id, pair(home, "10.0.0.7"))
        assertEquals(listOf("Home", "Shed"), model.state.value.servers.map { it.name })
        assertEquals("10.0.0.7", server(id).address.host)
        assertEquals(Reach.Current, server(id).reach)
        assertEquals(listOf("Home-token-2"), home.tokens)
        assertEquals(listOf("Alert 6"), told)
        restart()
        assertEquals(listOf("10.0.0.7", "10.0.0.2"), model.state.value.servers.map { it.address.host })
    }

    @Test fun `pairing again helps although the old address hangs`(): Unit = run {
        val id = pair(home, "10.0.0.1")
        phone.dial.servers["10.0.0.1"] = FakeServer("Home", 'a').also { it.hangs = true }
        phone.dial.servers["10.0.0.7"] = home
        visible()
        assertEquals(id, pair(home, "10.0.0.7"))
        assertEquals(Reach.Current, server(id).reach)
    }

    @Test fun `when the list cannot be saved the token goes back`(): Unit = run {
        File(folder, "servers.json/x").mkdirs()
        restart()
        assertNotNull(model.state.value.trouble)
        assertEquals(Problem.NotSaved, problem { model.pair("10.0.0.1", home.code) })
        assertEquals(0, home.count("pair"))
    }

    @Test fun `when the list stops being writable pairing leaves nothing behind`(): Unit = run {
        File(folder, "servers.json/x").mkdirs()
        assertEquals(Problem.NotSaved, problem { model.pair("10.0.0.1", home.code) })
        testRun()
        assertEquals(listOf("servers.json"), phone.files())
        assertEquals(emptyList<String>(), home.tokens)
        assertTrue(phone.keys.values.all { it.key == null })
    }
    private fun Run.testRun() = wait(0)

    @Test fun `a link is only asked about`(): Unit = run {
        model.ask(home.link("10.0.0.1"))
        wait(60)
        assertEquals("10.0.0.1", model.state.value.asked!!.link!!.address.host)
        assertEquals(emptyList<String>(), home.asked)
        model.ask("novrinhome://pair?h=nonsense")
        assertEquals("10.0.0.1", model.state.value.asked!!.link?.address?.host, "another link does not change the question")
        model.askedIsDone()
        assertNull(model.state.value.asked)
        model.ask("novrinhome://pair?h=nonsense")
        assertNull(model.state.value.asked!!.link)
    }

    @Test fun `a pairing goes on when the screen that asked is gone`(): Unit = run {
        // The server has accepted and used the code; its answer comes only after the screen is gone
        home.afterwards = { if (it == "pair") delay(5000) }
        model.ask(home.link("10.0.0.1"))
        val screen = testJob { model.pair(model.state.value.asked!!.link!!) }
        wait(1)
        assertEquals(1, home.tokens.size)
        screen.cancel()
        wait(10)
        assertEquals(listOf("Home"), model.state.value.servers.map { it.name })
        assertNull(model.state.value.asked, "the link is not asked about again")
        restart()
        model.refresh(model.state.value.servers.single().id)
        assertEquals(Reach.Current, model.state.value.servers.single().reach)
    }

    @Test fun `a pairing that fails leaves the question and stops nothing else`(): Unit = run {
        model.ask(home.link("10.0.0.1"))
        home.knowsTheCode = false
        assertEquals(Problem.NotProven, problem { model.pair(model.state.value.asked!!.link!!) })
        assertNotNull(model.state.value.asked)
        pair(shed, "10.0.0.2")
        visible()
        assertEquals(Reach.Current, model.state.value.servers.single().reach)
    }

    // How a server is doing

    @Test fun `asks every ten seconds, and only while visible`(): Unit = run {
        pair(home, "10.0.0.1")
        wait(60)
        assertEquals(0, home.count("status"))
        visible()
        assertEquals(1, home.count("status"))
        wait(30)
        assertEquals(4, home.count("status"))
        visible(false)
        wait(600)
        assertEquals(4, home.count("status"))
    }

    @Test fun `loading, then never reached`(): Unit = run {
        val id = pair(home, "10.0.0.1")
        assertEquals(Reach.Loading, server(id).reach)
        home.trouble = Problem.NotReached
        visible()
        assertEquals(Reach.NeverReached(Problem.NotReached), server(id).reach)
        assertNull(server(id).status)
    }

    @Test fun `not reached since keeps the old numbers and survives a restart`(): Unit = run {
        visible()
        val id = pair(home, "10.0.0.1")
        wait(20)
        home.trouble = Problem.NotHomeNetwork
        wait(20)
        val since = Reach.NotReachedSince(START + 20_000, Problem.NotHomeNetwork)
        assertEquals(since, server(id).reach)
        assertTrue(server(id).numbersAreOld)
        assertNotNull(server(id).status)
        restart()
        assertEquals(Reach.Loading, server(id).reach)
        assertNotNull(server(id).status)
        visible()
        assertEquals(since, server(id).reach)
        home.trouble = null
        wait(10)
        assertEquals(Reach.Current, server(id).reach)
    }

    @Test fun `pair again and another certificate are states of their own`(): Unit = run {
        visible()
        val id = pair(home, "10.0.0.1")
        val token = home.tokens.single()
        home.tokens.clear()
        wait(10)
        assertEquals(Reach.PairAgain, server(id).reach)
        home.tokens += token
        home.fingerprint = "c".repeat(64)
        val before = home.asked.size
        wait(10)
        assertEquals(Reach.OtherCertificate, server(id).reach)
        assertEquals(before, home.asked.size)
    }

    @Test fun `without its key a server has to be paired again`(): Unit = run {
        val id = pair(home, "10.0.0.1")
        phone.keys.values.forEach { it.key = null }
        restart()
        visible()
        assertEquals(Reach.PairAgain, server(id).reach)
    }

    @Test fun `after a long time away the numbers are old until the server answers`(): Unit = run {
        visible()
        val id = pair(home, "10.0.0.1")
        visible(false)
        wait(5)
        model.setVisible(true)
        assertEquals(Reach.Current, server(id).reach)
        visible(false)
        wait(3600)
        model.setVisible(true)
        assertEquals(Reach.Loading, server(id).reach)
        assertTrue(server(id).numbersAreOld)
        wait(0)
        assertEquals(Reach.Current, server(id).reach)
    }

    @Test fun `one that hangs does not hold up the other`(): Unit = run {
        val a = pair(home, "10.0.0.1")
        val b = pair(shed, "10.0.0.2")
        home.hangs = true
        visible()
        wait(20)
        assertEquals(Reach.Loading, server(a).reach)
        assertEquals(Reach.Current, server(b).reach)
        assertEquals(1, home.count("status"))
        assertEquals(3, shed.count("status"))
        assertTrue(model.forget(b))
    }

    @Test fun `refresh asks at once`(): Unit = run {
        val id = pair(home, "10.0.0.1")
        model.refresh(id)
        assertEquals(Reach.Current, server(id).reach)
    }

    // What people ask for

    @Test fun `history, devices and removing one`(): Unit = run {
        val id = pair(home, "10.0.0.1")
        model.loadHistory(id)
        assertEquals(1, server(id).history!!.points.size)
        assertEquals(1, home.count("history?hours=24"))
        model.loadDevices(id)
        assertEquals(listOf("a", "b"), server(id).devices!!.map { it.id })
        model.removeDevice(id, "a")
        assertEquals(listOf("b"), server(id).devices!!.map { it.id })
        home.trouble = Problem.NotReached
        assertEquals(Problem.NotReached, problem { model.loadHistory(id) })
    }

    @Test fun `a removed app is gone at once, although the list cannot be read after it`(): Unit = run {
        val id = pair(home, "10.0.0.1")
        model.loadDevices(id)
        home.troubles["devices"] = Problem.NotReached
        assertNull(problem { model.removeDevice(id, "a") })
        wait(0)
        assertEquals(listOf("b"), server(id).devices!!.map { it.id })
        home.troubles["devices/remove"] = Problem.NotReached
        assertEquals(Problem.NotReached, problem { model.removeDevice(id, "b") })
        assertEquals(listOf("b"), server(id).devices!!.map { it.id })
    }

    @Test fun `an app that was already removed elsewhere counts as removed`(): Unit = run {
        val id = pair(home, "10.0.0.1")
        model.loadDevices(id)
        home.devices = listOf("b", "c")
        assertNull(problem { model.removeDevice(id, "a") })
        wait(0)
        assertEquals(listOf("b", "c"), server(id).devices!!.map { it.id }, "the list is read again")
    }

    @Test fun `alerts that cannot be read are marked, and the counts of the status are used`(): Unit = run {
        home.alerts = listOf(1)
        visible()
        val id = pair(home, "10.0.0.1")
        assertFalse(server(id).alertsFailed)
        home.alerts = listOf(3, 2, 1)
        home.troubles["alerts"] = Problem.BadAnswer
        wait(10)
        assertTrue(server(id).alertsFailed)
        assertEquals(Reach.Current, server(id).reach)
        assertEquals(1, server(id).alerts!!.size)
        assertEquals(3, server(id).unseen)
        home.troubles.clear()
        wait(10)
        assertFalse(server(id).alertsFailed)
        assertEquals(3, server(id).alerts!!.size)
    }

    @Test fun `alerts are marked as seen`(): Unit = run {
        home.alerts = listOf(4, 3)
        visible()
        val id = pair(home, "10.0.0.1")
        assertEquals(2, server(id).unseen)
        model.markSeen(id)
        assertEquals(4, home.seen)
        assertEquals(0, server(id).unseen)
        assertEquals(listOf(id), phone.teller.cleared)
        model.markSeen(id)
        assertEquals(1, home.count("alerts/seen"))
    }

    @Test fun `forgetting tells the server`(): Unit = run {
        val id = pair(home, "10.0.0.1")
        assertTrue(model.forget(id))
        assertEquals(emptyList<String>(), home.tokens)
        assertEquals(listOf("servers.json"), phone.files())
        assertEquals(emptyList<Server>(), model.state.value.servers)
        assertFalse(model.forget(id))
    }

    @Test fun `forgetting without the server still deletes the token, also while it hangs`(): Unit = run {
        val a = pair(home, "10.0.0.1")
        val b = pair(shed, "10.0.0.2")
        home.trouble = Problem.NotReached
        assertFalse(model.forget(a))
        shed.hangs = true
        visible()
        val leaving = Job()
        val scope = CoroutineScope(kotlin.coroutines.coroutineContext + leaving)
        scope.launch { model.forget(b) }
        wait(1)
        leaving.cancel()
        assertEquals(listOf("servers.json"), phone.files())
        assertTrue(phone.keys.values.all { it.key == null })
        restart()
        assertEquals(emptyList<Server>(), model.state.value.servers)
    }

    @Test fun `one that cannot be forgotten on disk is gone all the same, and the next save leaves it out`(): Unit = run {
        val id = pair(home, "10.0.0.1")
        val list = File(folder, "servers.json")
        list.delete()
        File(list, "x").mkdirs()
        assertTrue(model.forget(id))
        assertEquals(emptyList<Server>(), model.state.value.servers)
        assertTrue("may reappear" in model.state.value.trouble!!)
        list.deleteRecursively()
        pair(shed, "10.0.0.2")
        assertEquals(listOf("Shed"), phone.store().servers.map { it.name })
    }

    @Test fun `a damaged list is said and what belonged to it is removed`(): Unit = run {
        val id = pair(home, "10.0.0.1")
        File(folder, "servers.json").writeText("{")
        restart()
        assertNotNull(model.state.value.trouble)
        assertFalse("$id.token" in phone.files())
        pair(home, "10.0.0.1")
        restart()
        assertNull(model.state.value.trouble)
        assertEquals(1, model.state.value.servers.size)
    }

    @Test fun `a server that answers with the same numbers for three minutes has stopped measuring`(): Unit = run {
        visible()
        val id = pair(home, "10.0.0.1")
        wait(300)
        assertEquals(Reach.Current, server(id).reach)
        home.measuredAt = 1_000_500
        wait(180)
        assertEquals(Reach.Current, server(id).reach)
        wait(20)
        assertEquals(Reach.NotMeasuredSince(1_000_500.0), server(id).reach)
        assertTrue(server(id).numbersAreOld)
        assertTrue(server(id).sentence(START).startsWith("The server has not measured since "))
        visible(false)
        restart()
        wait(200)
        visible()
        assertEquals(Reach.NotMeasuredSince(1_000_500.0), server(id).reach, "known at once after a restart")
        home.measuredAt = null
        wait(10)
        assertEquals(Reach.Current, server(id).reach)
    }

    // Alerts

    @Test fun `a server that was put back tells its open alerts that were not seen`(): Unit = run {
        model.setAlerts(true)
        home.alerts = listOf(40)
        val id = pair(home, "10.0.0.1")
        model.checkAlerts()
        home.alerts = listOf(12, 11)
        home.seen = 11
        repeat(2) { model.checkAlerts() }
        assertEquals(listOf("Alert 12"), told)
        assertEquals(12L, phone.store().last(id).highestAlert)
        home.alerts = listOf(13, 12, 11)
        model.checkAlerts()
        assertEquals(listOf("Alert 12", "Alert 13"), told)
    }

    @Test fun `the first pairing is silent and each alert is told once, by the screens or the job`(): Unit = run {
        model.setAlerts(true)
        home.alerts = listOf(5)
        val id = pair(home, "10.0.0.1")
        model.checkAlerts()
        assertEquals(emptyList<String>(), told)
        home.alerts = listOf(6, 5)
        phone.teller.onTell = { assertEquals(home.alerts.first(), phone.store().last(id).highestAlert) }
        model.checkAlerts()
        assertEquals(listOf("Alert 6"), told)
        visible()
        home.alerts = listOf(7, 6, 5)
        val job = testJob { model.checkAlerts() }
        wait(10)
        job.join()
        restart()
        model.checkAlerts()
        visible()
        assertEquals(listOf("Alert 6", "Alert 7"), told)
        assertEquals(id, phone.teller.told.last().server)
    }
    private suspend fun testJob(work: suspend () -> Unit) = CoroutineScope(kotlin.coroutines.coroutineContext).launch { work() }

    @Test fun `an alert that was over when it was first seen is told once when it opens again, also after a restart`(): Unit = run {
        model.setAlerts(true)
        home.alerts = listOf(17)
        val id = pair(home, "10.0.0.1")
        model.checkAlerts()
        home.alerts = listOf(18, 17)
        home.over = setOf(18)
        model.checkAlerts()
        restart()
        visible()
        assertEquals(emptyList<String>(), told)
        assertEquals(setOf(18L), phone.store().last(id).passedOver)
        // The latest id stays the same, so only the list can tell
        home.over = emptySet()
        phone.teller.onTell = { assertEquals(emptySet<Long>(), phone.store().last(id).passedOver) }
        val before = home.count("alerts")
        wait(20)
        assertEquals(before + 2, home.count("alerts"), "the list is asked for each time")
        assertEquals(listOf("Alert 18"), told)
        restart()
        model.checkAlerts()
        home.over = setOf(18)
        model.checkAlerts()
        home.over = emptySet()
        model.checkAlerts()
        assertEquals(listOf("Alert 18"), told)
    }

    @Test fun `what was remembered before there were passed over alerts still loads`(): Unit = run {
        val id = pair(home, "10.0.0.1")
        File(folder, "$id.last.json").writeText("""{"status":null,"reached":5,"highest_alert":17,"stop_told":true}""")
        assertEquals(Remembered(null, 5, 17, emptySet(), true), phone.store().last(id))
    }

    @Test fun `what cannot be saved is not told yet`(): Unit = run {
        model.setAlerts(true)
        val id = pair(home, "10.0.0.1")
        model.checkAlerts()
        home.alerts = listOf(1)
        val last = File(folder, "$id.last.json")
        last.delete()
        File(last, "x").mkdirs()
        model.checkAlerts()
        assertEquals(emptyList<String>(), told)
        last.deleteRecursively()
        model.checkAlerts()
        assertEquals(listOf("Alert 1"), told)
    }

    @Test fun `the job asks all servers although one hangs`(): Unit = run {
        model.setAlerts(true)
        pair(home, "10.0.0.1")
        pair(shed, "10.0.0.2")
        model.checkAlerts()
        home.hangs = true
        shed.alerts = listOf(1)
        val job = testJob { model.checkAlerts() }
        wait(1)
        assertEquals(listOf("Alert 1"), told)
        job.cancel()
    }

    @Test fun `without a wish for alerts nothing is told, and without permission none is lost`(): Unit = run {
        pair(home, "10.0.0.1")
        visible()
        home.alerts = listOf(1)
        wait(10)
        visible(false)
        val before = home.asked.size
        model.checkAlerts()
        assertEquals(before, home.asked.size)
        model.setAlerts(true)
        phone.teller.allowed = false
        home.alerts = listOf(2, 1)
        model.checkAlerts()
        assertEquals(before, home.asked.size)
        phone.teller.allowed = true
        model.checkAlerts()
        assertEquals(listOf("Alert 2"), told)
    }

    @Test fun `the job is planned only with alerts turned on and a server to ask`(): Unit = run {
        assertEquals(false, phone.checks.last())
        model.setAlerts(true)
        assertEquals(false, phone.checks.last())
        val id = pair(home, "10.0.0.1")
        assertEquals(true, phone.checks.last())
        phone.checks.clear()
        restart()
        assertTrue(model.state.value.alertsOn)
        assertEquals(listOf(true), phone.checks)
        model.setAlerts(false)
        assertEquals(false, phone.checks.last())
        model.setAlerts(true)
        model.forget(id)
        assertEquals(false, phone.checks.last())
    }

    @Test fun `a tapped notification shows its server`(): Unit = run {
        val id = pair(home, "10.0.0.1")
        model.show("unknown")
        assertNull(model.state.value.toShow)
        model.show(id)
        assertEquals(id, model.state.value.toShow)
        model.forget(id)
        assertNull(model.state.value.toShow)
    }

    private companion object { const val START = 1_766_404_800_000 }

    // The alerts have stopped

    private val stopped = "Alerts from Home have stopped"

    @Test fun `in the background it is told once that the server no longer knows this phone`(): Unit = run {
        model.setAlerts(true)
        val id = pair(home, "10.0.0.1")
        model.checkAlerts()
        assertEquals(emptyList<String>(), told)
        home.tokens.clear()
        phone.teller.onTell = { assertTrue(phone.store().last(id).stopTold) }
        repeat(3) { model.checkAlerts() }
        restart()
        model.checkAlerts()
        assertEquals(listOf(stopped), told)
        assertEquals(id, phone.teller.told.single().server)
        assertTrue("pair again" in phone.teller.told.single().body)
    }

    @Test fun `another certificate is told again only after it had worked in between`(): Unit = run {
        model.setAlerts(true)
        val id = pair(home, "10.0.0.1")
        val real = home.fingerprint
        repeat(2) { home.fingerprint = "c".repeat(64); model.checkAlerts() }
        // Being off is not working
        home.trouble = Problem.NotReached
        home.fingerprint = real
        model.checkAlerts()
        home.trouble = null
        home.fingerprint = "c".repeat(64)
        model.checkAlerts()
        assertEquals(listOf(stopped), told)
        assertEquals(emptyList<String>(), phone.teller.takenBack)

        home.fingerprint = real
        model.checkAlerts()
        assertEquals(listOf("$id-stopped"), phone.teller.takenBack)
        home.fingerprint = "c".repeat(64)
        repeat(2) { model.checkAlerts() }
        assertEquals(listOf(stopped, stopped), told)
    }

    @Test fun `pairing again takes the notice back, and it can be told again`(): Unit = run {
        model.setAlerts(true)
        val id = pair(home, "10.0.0.1")
        home.tokens.clear()
        model.checkAlerts()
        assertEquals(id, pair(home, "10.0.0.1"))
        assertEquals(listOf("$id-stopped"), phone.teller.takenBack)
        home.tokens.clear()
        model.checkAlerts()
        assertEquals(listOf(stopped, stopped), told)
    }

    @Test fun `a server that is off, or alerts that are off, are not told about`(): Unit = run {
        pair(home, "10.0.0.1")
        home.tokens.clear()
        model.checkAlerts()
        model.setAlerts(true)
        phone.teller.allowed = false
        model.checkAlerts()
        phone.teller.allowed = true
        home.trouble = Problem.NotReached
        model.checkAlerts()
        assertEquals(emptyList<String>(), told)
        // Nothing of it was lost
        home.trouble = null
        model.checkAlerts()
        assertEquals(listOf(stopped), told)
    }
}
