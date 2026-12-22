package org.novrin.home.core

import java.io.File
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

fun fixture(name: String) = File(System.getProperty("novrin.fixtures")!!, name).readText()

class ContractTest {
    private val sample = parseObject(fixture("pairing.json"))
    private fun s(key: String) = sample.text(key)!!
    private val f = s("fingerprint")
    private val c = s("code")

    @Test fun `the shared sample comes out exactly`() {
        assertEquals(c, PairingCode.normalise(s("typed_code")))
        assertEquals(s("name"), Proof.cleanName(s("name")))
        assertEquals(s("app_proof"), Proof.app(c, f, s("name")))
        assertTrue(Proof.serverIsRight(s("server_proof"), c, f, s("token")))
        val link = PairLink.parse(s("link"))!!
        assertEquals(ServerAddress.of("10.66.0.1", 8686), link.address)
        assertEquals(f to c, link.fingerprint to link.code)
    }

    @Test fun `a wrong server proof is refused`() {
        for (bad in listOf("", s("app_proof"), s("server_proof").dropLast(1), s("server_proof") + "0")) assertFalse(Proof.serverIsRight(bad, c, f, s("token")))
        assertFalse(Proof.serverIsRight(s("server_proof"), "0000000000", f, s("token")))
    }

    @Test fun codes() {
        for ((typed, code) in listOf("oil00-oil00" to "0110001100", " 7K3QM – X9T2B\n" to c, "7k3qmx9t2" to null, "7k3qmx9t2bb" to null, "7k3qm-x9t2u" to null, "7k3qm-x9t2ß" to null, "７K3QMX9T2B" to null, "" to null))
            assertEquals(code, PairingCode.normalise(typed), typed)
    }

    @Test fun `names are cleaned as the server does`() {
        assertEquals("My phone", Proof.cleanName("\u202eMy\n\u0007phone\u2066"))
        assertEquals("Android", Proof.cleanName("\u0000 \u009f"))
        assertEquals("☎".repeat(60), Proof.cleanName("☎".repeat(90)))
    }

    @Test fun `hostile links are refused`() {
        fun q(h: String = "10.0.0.1", p: String = "8686", f: String = this.f, c: String = this.c) = "h=$h&p=$p&f=$f&c=$c"
        for (bad in listOf(
            "https://pair?${q()}", "novrinhome://other?${q()}", "novrinhome://pair/x?${q()}", "novrinhome://me@pair?${q()}", "novrinhome://pair:1?${q()}", "novrinhome:pair?${q()}",
            "novrinhome://pair?h=10.0.0.2&${q()}", "novrinhome://pair?${q()}#x", "novrinhome://pair?${q(h = "10.0.0.1/x")}", "novrinhome://pair?${q(h = "me@10.0.0.1")}",
            "novrinhome://pair?${q(h = "10.0.0.1%0d%0aX")}", "novrinhome://pair?${q(h = "10.0.0.1%zz")}", "novrinhome://pair?${q(h = "2130706433")}", "novrinhome://pair?${q(h = "")}", "novrinhome://pair?${q(h = "[fd00::1]")}",
            "novrinhome://pair?${q(p = "0")}", "novrinhome://pair?${q(p = "65536")}", "novrinhome://pair?${q(p = "-1")}", "novrinhome://pair?${q(p = "+1")}",
            "novrinhome://pair?${q(f = f.dropLast(1))}", "novrinhome://pair?${q(f = f.dropLast(1) + "g")}", "novrinhome://pair?${q(c = "123")}", "novrinhome://pair?h=10.0.0.1&p=8686&c=$c",
            "novrinhome://pair", "", "a".repeat(9000),
        )) assertNull(PairLink.parse(bad), bad)
        assertEquals("fd00::1", PairLink.parse("novrinhome://pair?${q(h = "fd00::1")}&later=1")?.address?.host)
    }

    @Test fun addresses() {
        for ((typed, label) in listOf("10.66.0.1" to "10.66.0.1", "https://Server.local:99/" to "server.local:99", "[fd00::1]:99" to "[fd00::1]:99", "fd00::1" to "[fd00::1]", "fe80::1%wlan0" to "[fe80::1%wlan0]", "::ffff:1.2.3.4" to "[::ffff:1.2.3.4]", "1:2:3:4:5:6:7:8" to "[1:2:3:4:5:6:7:8]",
            "http://10.0.0.1" to null, "10.0.0.1/admin" to null, "10.0.0" to null, "300.1.1.1" to null, "010.0.0.1" to null, "0x7f.1" to null, "a b" to null, "[10.0.0.1]" to null, "-x.local" to null, "" to null,
            "1::2::3" to null, "1:2:3" to null, "12345::1" to null, "fe80::1%" to null, ":::" to null))
            assertEquals(label, ServerAddress.typed(typed)?.label, typed)
    }

    @Test fun `the shared status is understood`() {
        val s = Status.parse(fixture("status.json"))
        assertEquals(listOf<Any?>("novrin-server", Level.Warning, 1_052_400.0), listOf(s.serverName, s.level, s.uptimeSeconds))
        assertEquals(listOf<Any?>(listOf(1.2, 0.9, 0.7), 16L, 8e9, 1_250_000.0), listOf(s.cpu?.load, s.cpu?.cores, s.memory?.swapTotal, s.network?.receivedPerSecond))
        assertEquals(listOf(Level.Ok, Level.Warning), s.disks.map { it.level })
        assertNull(s.temperatures[1].high)
        assertEquals("Processor", s.mainTemperature?.name)
        assertEquals(listOf(true, false, false), s.vpn?.devices?.map { it.online })
        assertNull(s.vpn!!.devices[2].lastSeen)
        assertEquals(listOf(true, true, null), s.services.map { it.running })
        assertEquals(AlertCount(1, 1, 18), s.alerts)
        assertEquals("1 thing needs attention", s.sentence)
        assertEquals("8 hours ago", s.ago(s.backups[0].lastOk))
        assertEquals(s, Status.parse(s.json))
    }

    @Test fun `the shared alerts and history are understood, with a gap`() {
        val a = HomeAlert.parseList(fixture("alerts.json"))
        assertEquals(listOf(18L to true, 17L to false, 16L to false), a.map { it.id to it.isOpen })
        val h = History.parse(fixture("history.json"))
        assertEquals(288 to 1, h.points.size to h.pieces { it.cpu }.size)
        assertEquals(2 to 283, h.pieces { it.temperature }.let { p -> p.size to p.sumOf { it.size } })
        assertEquals("Temperature, last 24 hours: between 48 °C and 59.2 °C. Most recently 52.9 °C. 1 gap where nothing was measured.", h.words("Temperature", { it.temperature }, Words::celsius).replace('\u00A0', ' '))
        assertEquals("Processor: nothing was measured in the last 24 hours.", History.parse("""{"points":[{"time":1,"cpu":null}]}""").words("Processor", { it.cpu }, Words::percent))
    }

    @Test fun `what is missing or new is not known instead of an error`() {
        val s = Status.parse("""{"time":1,"level":"purple","cpu":{"percent":"many","level":7,"cores":1e999},"disks":[{"id":"/","percent":null,"level":"odd","new":{}},{"name":"no id"},5],"memory":[],"vpn":null,"services":"none","future":[1]}""")
        assertEquals(Processor(null, null, emptyList(), null, Level.Unknown), s.cpu)
        assertEquals(listOf("/" to null), s.disks.map { it.id to it.percent })
        assertTrue(s.memory == null && s.vpn == null && s.services.isEmpty() && s.level == Level.Unknown)
        assertEquals("Not known how it is doing", s.sentence)
        assertEquals(listOf(2L), HomeAlert.parseList("""{"alerts":[{"id":2,"title":"x"},{"id":"3","title":"y"},7]}""").map { it.id })
    }

    @Test fun `damaged answers are refused`() {
        val bad = listOf("status.json", "alerts.json", "history.json").map { fixture(it).take(400) } + listOf("", "{}", "[]", "null", "<html>", "[".repeat(100_000))
        for (b in bad) for (read in listOf<(String) -> Any>(Status::parse, HomeAlert::parseList, History::parse)) assertThrows<Problem.BadAnswer>(b.take(40)) { read(b) }
    }
}
