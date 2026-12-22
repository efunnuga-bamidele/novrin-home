package org.novrin.home.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import kotlinx.coroutines.delay
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.novrin.home.core.PairLink
import org.novrin.home.core.Problem
import org.novrin.home.model.Asked
import org.novrin.home.model.HomeState
import org.novrin.home.ui.look.NovrinTheme
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w390dp-h844dp-xhdpi")
class PairingScreensTest {
    @get:Rule val rule = createComposeRule()

    private var state by mutableStateOf(HomeState())
    /** What was asked of the model. */
    private val done = mutableListOf<String>()
    private var problem: Problem? = null

    private fun paired(what: String): String {
        done += what
        problem?.let { throw it }
        state = state.copy(servers = listOf(Samples.never, Samples.good))
        return "a"
    }
    private val actions = HomeActions(
        // Like the model: the question is taken back first, and the caller hears of it later
        pairLink = { link -> paired("link ${link.address.label}").also { state = state.copy(asked = null); delay(100) } },
        pair = { address, code -> paired("$address with $code") },
        ask = { done += "ask $it" },
        askedIsDone = { state = state.copy(asked = null) },
        now = { Samples.NOW },
    )
    private fun show(first: HomeState, start: Nav = Nav()) {
        state = first
        rule.setContent { NovrinTheme(motion = false) { HomeScreens(state, actions, start) } }
        rule.waitForIdle()
    }
    private fun sees(text: String) = rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    // A link that opened the app

    @Test fun `a link pairs only after a yes, then shows that server`(): Unit {
        show(HomeState(asked = Asked(LINK)))
        assertTrue(sees("Pair with the server at 192.168.1.20?"))
        assertEquals(emptyList<String>(), done)
        rule.onNodeWithText("Pair").performClick()
        rule.waitForIdle()
        assertEquals(listOf("link 192.168.1.20"), done)
        assertNull(state.asked)
        rule.mainClock.advanceTimeBy(200)
        rule.waitForIdle()
        assertTrue("the paired server is shown, not the first", sees("novrin-server"))
        assertFalse(sees("Pair with"))
    }

    @Test fun `a link that is not wanted pairs nothing`(): Unit {
        show(HomeState(asked = Asked(LINK)))
        rule.onNodeWithText("Cancel").performClick()
        rule.waitForIdle()
        assertNull(state.asked)
        assertEquals(emptyList<String>(), done)
        assertFalse(sees("Pair with"))
    }

    @Test fun `a broken link is explained`(): Unit {
        show(HomeState(asked = Asked(null)))
        assertTrue(sees(Problem.BadLink.text))
        rule.onNodeWithText("Close").performClick()
        rule.waitForIdle()
        assertNull(state.asked)
    }

    @Test fun `a link that fails says why and can be tried again`(): Unit {
        problem = Problem.CodeExpired
        show(HomeState(asked = Asked(LINK)))
        rule.onNodeWithText("Pair").performClick()
        rule.waitForIdle()
        assertTrue(sees(Problem.CodeExpired.text))
        assertNotNull(state.asked)
        problem = null
        rule.onNodeWithText("Pair").performClick()
        rule.waitForIdle()
        assertNull(state.asked)
    }

    // Pictures of the questions, to be looked at: build/outputs/roborazzi/question-*.png

    @OptIn(ExperimentalRoborazziApi::class)
    private fun draw(name: String) = captureScreenRoboImage("build/outputs/roborazzi/question-$name.png")

    @Test fun `picture of the question about a link`(): Unit {
        problem = Problem.CodeExpired
        show(HomeState(listOf(Samples.good), asked = Asked(LINK)))
        draw("link")
        rule.onNodeWithText("Pair").performClick()
        rule.waitForIdle()
        draw("link-failed")
    }

    @Test fun `picture of a broken link with large letters`(): Unit {
        RuntimeEnvironment.setFontScale(2f)
        show(HomeState(listOf(Samples.good), asked = Asked(null)))
        draw("bad-link-large")
    }

    companion object {
        const val LINK_TEXT = "novrinhome://pair?h=192.168.1.20&p=8686&f=FINGERPRINT&c=ABCDEFGHJK"
        val LINK = PairLink.parse(LINK_TEXT.replace("FINGERPRINT", "ab".repeat(32)))!!
    }
}
