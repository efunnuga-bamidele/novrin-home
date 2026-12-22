package org.novrin.home.ui

import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.activity.OnBackPressedDispatcher
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import android.content.res.Configuration
import android.view.View
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.novrin.home.core.Level
import org.novrin.home.core.Problem
import org.novrin.home.core.Status
import org.novrin.home.core.troubles
import org.novrin.home.model.HomeState
import org.novrin.home.model.Reach
import org.novrin.home.model.Server
import org.novrin.home.ui.look.NovrinTheme
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w390dp-h844dp-xhdpi")
class ScreensTest {
    @get:Rule val rule = createComposeRule()

    private var state by mutableStateOf(HomeState())
    private val marked = mutableListOf<String>()
    private var shown = 0
    private lateinit var back: OnBackPressedDispatcher

    private fun show(first: HomeState, start: Nav = Nav(), markSeen: suspend (String) -> Unit = { marked += it }) {
        state = first
        rule.setContent {
            back = LocalOnBackPressedDispatcherOwner.current!!.onBackPressedDispatcher
            NovrinTheme(motion = false) { HomeScreens(state, HomeActions(markSeen = markSeen, showIsDone = { shown++; state = state.copy(toShow = null) }, now = { Samples.NOW }), start) }
        }
        rule.waitForIdle()
    }
    private fun sees(text: String) = rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    @Test fun `other letters and another density are drawn without building the screen again`(): Unit {
        lateinit var view: View
        lateinit var density: Density
        rule.setContent { view = LocalView.current; density = LocalDensity.current }
        rule.waitForIdle()
        val before = density.density
        // What Android does with an activity that says it handles these itself
        val new = Configuration(view.resources.configuration).apply { fontScale = 2f; densityDpi = densityDpi * 3 / 2 }
        @Suppress("DEPRECATION")
        rule.runOnIdle { view.resources.updateConfiguration(new, null); view.rootView.dispatchConfigurationChanged(new) }
        rule.waitForIdle()
        assertEquals(2f, density.fontScale)
        assertEquals(before * 1.5f, density.density)
    }

    @Test fun `alerts that could not be read are said, with those from before`(): Unit {
        val failed = Samples.good.copy(alertsFailed = true)
        assertEquals("1 open, 1 new", failed.copy(alerts = emptyList()).alertWords)
        assertEquals("Could not be read", Samples.blank.copy(alertsFailed = true).alertWords)
        show(HomeState(listOf(failed)), Nav("a", listOf(Page.Alerts)))
        assertTrue(sees("The alerts could not be read. Below are those from before."))
        state = HomeState(listOf(failed.copy(alerts = null)))
        rule.waitForIdle()
        assertTrue(sees("The alerts could not be read."))
        assertFalse(sees("not read yet"))
    }

    // Where people are

    @Test fun `back always leads to the overview`(): Unit {
        val n = Nav("a").open(Page.Disks).open(Page.Alerts)
        assertEquals(listOf(Page.Alerts), n.above)
        assertEquals(Page.Overview, n.back().page)
        assertFalse(n.back().canGoBack)
        assertEquals(Page.Alerts, n.open(Page.Settings).open(Page.Add).back().back().page)
    }

    @Test fun `a chosen server that was forgotten gives way to the first`(): Unit {
        assertEquals("b", Nav("b").serverOf(listOf(Samples.good, Samples.never))?.id)
        assertEquals("a", Nav("gone").serverOf(listOf(Samples.good, Samples.never))?.id)
        assertNull(Nav("gone").serverOf(emptyList()))
    }

    @Test fun `large letters take the second column away`(): Unit {
        assertTrue(hasTwoColumns(800f, 1f))
        assertFalse(hasTwoColumns(800f, 2f))
        assertTrue(hasTwoColumns(1280f, 2f))
        assertFalse(hasTwoColumns(390f, 1f))
        assertEquals(listOf(4, 2, 1), listOf(tileColumns(700f, 1f), tileColumns(358f, 1f), tileColumns(358f, 2f)))
    }

    // What is not known

    @Test fun `alerts that were not read are not none`(): Unit {
        assertEquals("Not read yet", Samples.never.alertWords)
        assertEquals("Not read yet", Samples.blank.alertWords)
        assertEquals("1 open, 1 new", Samples.good.alertWords)
        assertEquals("1 open, 1 new", Samples.good.copy(alerts = null).alertWords)
        assertEquals("1 open, new ones: not known", Samples.good.copy(alerts = Samples.alerts.map { it.copy(seen = null) }).alertWords)
        assertEquals("There were no alerts", Samples.good.copy(alerts = emptyList()).alertWords)
    }

    @Test fun `what is not known is said`(): Unit {
        val s = Samples.blank
        assertEquals("System: Not known", s.summary(Page.Disks))
        assertEquals("Photos: Not known", s.summary(Page.Backups))
        assertEquals("1 not known", s.summary(Page.Services))
        assertEquals("Not known", s.summary(Page.Vpn))
        assertEquals("Not read yet", Samples.never.summary(Page.Disks))
        assertEquals(Level.Unknown, s.level(Page.Backups))
        assertEquals("1 of 3 connected", Samples.good.summary(Page.Vpn))
        assertEquals("2 running, 1 not known", Samples.good.summary(Page.Services))
    }

    @Test fun `one that is not known is not hidden behind good ones`(): Unit {
        assertEquals(Level.Unknown, worst(listOf(Level.Ok, Level.Unknown)))
        assertEquals(Level.Critical, worst(listOf(Level.Unknown, Level.Warning, Level.Critical)))
        assertNull(worst(emptyList()))
    }

    @Test fun `why a backup is not known is read`(): Unit {
        assertEquals(Samples.WHY, Samples.unknown.backups[0].detail)
        assertNull(Status.parse("""{"time":1,"backups":[{"id":"b","detail":7}]}""").backups[0].detail)
    }

    @Test fun `the backups page says why one is not known`(): Unit {
        show(HomeState(listOf(Samples.blank)), Nav("a", listOf(Page.Backups)))
        assertTrue(sees(Samples.WHY))
        assertTrue(sees("Last good one: Not known"))
    }

    @Test fun `no backup yet is not the same as not known`(): Unit {
        fun server(level: String) = Samples.good.copy(status = Status.parse("""{"time":1000,"backups":[{"id":"b","name":"Photos","last_ok":null,"level":"$level"}]}"""))
        for (level in listOf("warning", "critical")) {
            assertEquals("Photos: No backup yet", server(level).summary(Page.Backups))
            assertEquals("No backup yet", server(level).status!!.troubles.single().detail)
        }
        assertEquals("Photos: Not known", server("unknown").summary(Page.Backups))
        show(HomeState(listOf(server("critical"))), Nav("a", listOf(Page.Backups)))
        assertTrue(sees("No backup yet"))
        assertFalse(sees("Last good one"))
    }

    @Test fun `devices of a VPN that is not on are not shown as ready`(): Unit {
        fun server(enabled: String) = Samples.good.copy(status = Status.parse("""{"time":1000,"vpn":{"available":true,"enabled":$enabled,"devices":[{"name":"Phone","online":false}]}}"""))
        show(HomeState(listOf(server("false"))), Nav("a", listOf(Page.Vpn)))
        assertTrue(sees("The VPN is off, so none of these devices can connect."))
        state = HomeState(listOf(server("null")))
        rule.waitForIdle()
        assertTrue(sees("It is not known whether the VPN is on"))
        state = HomeState(listOf(server("true")))
        rule.waitForIdle()
        assertFalse(sees("these devices"))
    }

    @Test fun `alerts are still marked while the server does not measure`(): Unit {
        val stuck = Samples.good.copy(reach = Reach.NotMeasuredSince(Samples.status.time))
        show(HomeState(listOf(stuck)), Nav("a", listOf(Page.Alerts)))
        assertTrue(sees("The server has not measured since"))
        assertEquals(listOf("a"), marked)
        assertEquals("Another server needs a look", othersWords(listOf(Samples.good, stuck.copy(id = "c")), Samples.good))
    }

    // Graphs

    @Test fun `steps of a graph are round`(): Unit {
        assertEquals(listOf(0.0, 50.0, 100.0), roundSteps(0.0..100.0))
        assertEquals(listOf(50.0, 60.0), roundSteps(43.0..63.5))
        val zone = ZoneId.of("UTC")
        assertEquals(listOf(21600.0, 43200.0, 64800.0, 86400.0), clockSteps(3600.0, 90000.0, zone))
    }

    @Test fun `a graph is told in words, with its gaps`(): Unit {
        val words = GraphKind.Network.spoken(Samples.history)
        assertTrue(words, "Network, received" in words && "Network, sent" in words && "1 gap" in words)
        assertEquals("Memory: the graph is not here yet.", GraphKind.Memory.spoken(null))
        show(HomeState(listOf(Samples.good)), Nav("a", listOf(Page.History)))
        rule.onNodeWithContentDescription("Processor, last 24 hours", substring = true).assertExists()
    }

    // Connection

    @Test fun `every state of the connection has its words`(): Unit {
        fun words(s: Server) = s.reachWords(Samples.NOW)?.let { (a, b) -> a + " " + b.joinToString(" ") }
        assertNull(words(Samples.good))
        assertTrue(words(Samples.loading)!!.startsWith("Asking the server The numbers below are old"))
        assertEquals("Asking the server ", words(Samples.never.copy(reach = Reach.Loading)))
        assertEquals("Never reached yet " + Problem.NotReached.text, words(Samples.never))
        assertTrue(words(Samples.gone)!!.let { it.startsWith("Not reached since") && it.endsWith("from then.") })
        assertTrue(words(Samples.pairAgain)!!.startsWith("Pair again"))
        assertTrue(words(Samples.other)!!.startsWith("Another certificate"))
        assertEquals("Another server needs a look", othersWords(listOf(Samples.good, Samples.never), Samples.good))
        assertNull(othersWords(listOf(Samples.good), Samples.good))
    }

    // The frame

    @Test fun `without a server people can add one`(): Unit {
        show(HomeState(trouble = "The list could not be read."))
        assertTrue(sees("No server yet") && sees("The list could not be read."))
        rule.onNodeWithText("Add a server").performClick()
        assertTrue(sees("On the server, run: novrin-home-server pair"))
        rule.runOnIdle { back.onBackPressed() }
        rule.waitForIdle()
        assertTrue(sees("No server yet"))
    }

    @Test fun `a section opens and the back key returns`(): Unit {
        show(HomeState(listOf(Samples.good)))
        rule.onNodeWithText("Backups").performScrollTo().performClick()
        assertTrue(sees("Kept on: usb"))
        rule.runOnIdle { back.onBackPressed() }
        rule.waitForIdle()
        assertTrue(sees("1 thing needs attention"))
    }

    @Test fun `another server can be chosen`(): Unit {
        show(HomeState(listOf(Samples.good, Samples.never)))
        rule.onNodeWithText("novrin-server").performClick()
        rule.onNodeWithText("Summer house").performClick()
        assertTrue(sees("Never reached yet"))
        assertFalse(sees("Processor"))
    }

    @Test fun `a tapped notification leads to the alerts of its server`(): Unit {
        show(HomeState(listOf(Samples.never, Samples.good), toShow = "a"), Nav("b", listOf(Page.Settings)))
        assertTrue(sees("Media is almost full (new)"))
        assertEquals(1, shown)
    }

    // Seen

    @Test fun `alerts are seen only once their page is open`(): Unit {
        show(HomeState(listOf(Samples.good)))
        assertEquals(emptyList<String>(), marked)
        rule.onNodeWithText("Alerts").performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals(listOf("a"), marked)
        state = state.copy(servers = listOf(Samples.good.copy(alerts = Samples.alerts.map { it.copy(seen = true) })))
        rule.waitForIdle()
        assertTrue("stays new while the page is open", sees("Media is almost full (new)"))
        assertEquals(listOf("a"), marked)
    }

    @Test fun `old alerts are not marked, and unread ones are not none`(): Unit {
        show(HomeState(listOf(Samples.gone)), Nav("a", listOf(Page.Alerts)))
        assertEquals(emptyList<String>(), marked)
        state = HomeState(listOf(Samples.loading))
        rule.waitForIdle()
        assertTrue(sees("The alerts were not read yet."))
        assertFalse(sees("There were no alerts"))
    }

    @Test fun `people hear when alerts could not be marked`(): Unit {
        show(HomeState(listOf(Samples.good)), Nav("a", listOf(Page.Alerts))) { throw Problem.NotReached }
        assertTrue(sees("could not be marked as seen"))
    }
}
