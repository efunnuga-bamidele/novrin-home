package org.novrin.home.core

import java.util.Locale
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class RulesTest {
    private val before = Locale.getDefault()
    @BeforeEach fun english() = Locale.setDefault(Locale.US)
    @AfterEach fun back() = Locale.setDefault(before)

    private fun alert(id: Long, open: Boolean = true) = HomeAlert(id, null, Level.Warning, "Alert $id", null, 1.0, if (open) null else 2.0, false)

    @Test fun `unknown is never zero`() {
        for (say in listOf<(Double?) -> String>(Words::percent, Words::celsius, Words::bytes, Words::rate, Words::duration, Words::moment)) {
            assertEquals("Not known", say(null))
            for (absurd in listOf(1e300, -1e300)) say(absurd)
        }
        assertEquals("0\u00A0%", Words.percent(0.0))
    }

    /** The same as the Mac app writes. */
    @Test fun sizes() = assertEquals(
        listOf("0 bytes", "1 byte", "340 kB", "1 MB", "1.2 MB", "1.8 MB", "480 GB", "3.52 TB", "1.26 GB", "9,000 PB"),
        listOf(0.0, 1.0, 340e3, 999_999.0, 1.25e6, 1.85e6, 480e9, 3.52e12, 1.256e9, 1e300).map { Words.bytes(it).replace('\u00A0', ' ') },
    )

    @Test fun durations() = assertEquals(
        listOf("12 days, 4 hours", "1 day", "1 hour, 1 minute", "Less than a minute", "1 day"),
        listOf(1_052_400.0, 86_400.0, 3_660.0, 5.0, 86_460.0).map(Words::duration),
    )

    @Test fun `ago goes by the server's clock`() {
        val s = Status.parse("""{"time":1000000}""")
        assertEquals(listOf("Not known", "just now", "just now", "1 minute ago", "1 hour ago", "3 days ago"), listOf(null, 1_000_500.0, 999_990.0, 999_940.0, 996_400.0, 740_000.0).map(s::ago))
    }

    @Test fun `everything that needs attention is named, the worst first`() {
        val s = Status.parse("""{"time":1000000,"level":"critical","cpu":{"level":"warning"},"memory":{"level":"warning"},"vpn":{"enabled":false,"level":"warning"},"updates":{"level":"warning"},"disks":[{"id":"/","level":"warning"},{"id":"/a","level":"ok"}],"temperatures":[{"id":"t","level":"warning"}],"backups":[{"id":"b","level":"warning"}],"services":[{"id":"s","running":false,"level":"critical"},{"id":"u","level":"unknown"}]}""")
        assertEquals("8 things need attention", s.sentence)
        assertEquals(Trouble(Level.Critical, "s", "Stopped", Section.Services), s.troubles.first())
        assertTrue(s.troubles.map { it.detail }.containsAll(listOf("No backup yet", "The VPN is off")))
    }

    @Test fun `alerts that were there before pairing are not news`() = assertEquals(AlertRules.Outcome(18, emptyList()), AlertRules.news(null, listOf(alert(18))))

    @Test fun `only new and open ones are told`() {
        val news = AlertRules.news(18, listOf(alert(18), alert(19, open = false), alert(20)))
        assertEquals(20L to listOf(20L), news.highest to news.toTell.map { it.id })
        assertEquals(emptyList<HomeAlert>(), AlertRules.news(news.highest, listOf(alert(20))).toTell)
    }

    @Test fun `one that was over when it was first seen is told once when it opens again`() {
        val over = AlertRules.news(17, listOf(alert(18, open = false)))
        assertEquals(AlertRules.Outcome(18, emptyList(), setOf(18)), over)
        assertEquals(over, AlertRules.news(18, listOf(alert(18, open = false)), over.passedOver), "remembered while it stays over")
        val again = AlertRules.news(18, listOf(alert(18)), over.passedOver)
        assertEquals(AlertRules.Outcome(18, listOf(alert(18))), again)
        assertEquals(emptyList<HomeAlert>(), AlertRules.news(18, listOf(alert(18)), again.passedOver).toTell)
        assertEquals(emptySet<Long>(), AlertRules.news(18, listOf(alert(19)), over.passedOver).passedOver, "gone from the list")
    }

    @Test fun `one that was told, or was open at pairing, is not told when it opens again`() {
        for (known in listOf(17L, null)) {
            val first = AlertRules.news(known, listOf(alert(18)))
            val over = AlertRules.news(first.highest, listOf(alert(18, open = false)), first.passedOver)
            assertEquals(AlertRules.Outcome(18, emptyList()), over)
            assertEquals(emptyList<HomeAlert>(), AlertRules.news(over.highest, listOf(alert(18)), over.passedOver).toTell)
        }
    }

    @Test fun `what is not there is a problem of its own`() =
        assertEquals(Problem.NotFound, Client.refusal(404, """{"error":{"code":"not_found","message":"There is no such device."}}"""))

    @Test fun `of ids that start again lower only those not seen are told`() {
        assertEquals(AlertRules.Outcome(3, listOf(alert(2)), setOf(3)), AlertRules.news(20, listOf(alert(3, open = false), alert(2), alert(1).copy(seen = true))))
        assertEquals(listOf(1L), AlertRules.news(AlertRules.news(20, emptyList()).highest, listOf(alert(1))).toTell.map { it.id })
    }

    @Test fun `more than three become one`() {
        assertEquals(3, AlertRules.notices((1L..3L).map { alert(it) }, "a", "Home").size)
        val one = AlertRules.notices(AlertRules.news(20, listOf(alert(22), alert(25), alert(24), alert(21))).toTell, "a", "Home").single()
        assertEquals(AlertNotice("a-25", "a", "Home", "4 new alerts", "Alert 25, Alert 24, Alert 22 and more"), one)
        assertEquals(listOf(25L, 21L, 26L), AlertRules.sorted(listOf(alert(26, false), alert(21), alert(25))).map { it.id })
    }
}
