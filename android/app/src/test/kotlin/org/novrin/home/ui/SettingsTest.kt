package org.novrin.home.ui

import android.Manifest
import android.app.Application
import android.provider.Settings
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.novrin.home.core.Problem
import org.novrin.home.model.HomeState
import org.novrin.home.model.Reach
import org.novrin.home.model.Server
import org.novrin.home.ui.look.NovrinTheme
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w390dp-h844dp-xhdpi")
class SettingsTest {
    @get:Rule val rule = createComposeRule()
    private val app: Application get() = RuntimeEnvironment.getApplication()

    private var state by mutableStateOf(HomeState())
    private val done = mutableListOf<String>()
    private var problem: Problem? = null
    /** What the server says when it is forgotten; null while it says nothing. */
    private var told = CompletableDeferred<Boolean>()
    private var isAllowed = false
    private var givesPermission = false

    private fun change(id: String, how: Server.() -> Server) { state = state.copy(servers = state.servers.map { if (it.id == id) it.how() else it }) }
    private val actions = HomeActions(
        forget = { id ->
            done += "forget $id"
            state = state.copy(servers = state.servers.filter { it.id != id })
            told.await()
        },
        loadDevices = { id -> done += "devices of $id"; problem?.let { throw it }; change(id) { copy(devices = Samples.devices) } },
        removeDevice = { id, device -> done += "remove $device from $id"; problem?.let { throw it }; change(id) { copy(devices = devices?.filter { it.id != device }) } },
        setAlerts = { done += "alerts $it"; state = state.copy(alertsOn = it) },
        notificationsAllowed = { isAllowed },
        now = { Samples.NOW },
    )

    private val android = object : ActivityResultRegistryOwner {
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
                assertTrue("$contract", contract is ActivityResultContracts.RequestPermission)
                done += "may I $input"
                if (givesPermission) { shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS); isAllowed = true }
                dispatchResult(requestCode, givesPermission)
            }
        }
    }
    private val screen = object : LifecycleOwner { override val lifecycle = LifecycleRegistry.createUnsafe(this).apply { currentState = Lifecycle.State.RESUMED } }
    private fun comeBack() {
        rule.runOnIdle { screen.lifecycle.currentState = Lifecycle.State.STARTED }
        rule.runOnIdle { screen.lifecycle.currentState = Lifecycle.State.RESUMED }
        rule.waitForIdle()
    }

    private fun show(first: HomeState, page: Page = Page.Settings) {
        state = first
        rule.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides android, LocalLifecycleOwner provides screen) {
                NovrinTheme(motion = false) { HomeScreens(state, actions, Nav(above = listOf(page))) }
            }
        }
        rule.waitForIdle()
    }
    private val two = HomeState(listOf(Samples.good, Samples.never))
    private fun sees(text: String) = rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
    private fun isTitle(text: String) = rule.onNode(hasText(text) and isHeading()).assertExists()
    private fun click(what: SemanticsMatcher) { rule.onNode(what and hasClickAction()).performScrollTo().performClick(); rule.waitForIdle() }
    private fun click(text: String) = click(hasText(text))
    private fun clickNamed(name: String) = click(hasContentDescription(name))
    private val inQuestion = hasAnyAncestor(isDialog())
    private fun notifications() = rule.onNode(isToggleable())

    // Servers

    @Test fun `every server has its own way to its apps and to pairing again`(): Unit {
        show(two)
        assertTrue(sees("192.168.1.10. ${Samples.good.sentence(Samples.NOW)}"))
        clickNamed("Apps paired with Summer house")
        assertEquals(listOf("devices of b"), done)
        isTitle("Apps paired with Summer house")
        rule.onNodeWithContentDescription("Back").performClick()
        clickNamed("Pair again with Summer house")
        rule.onNodeWithContentDescription("Address or link").assertTextContains(Samples.never.address.label)
    }

    @Test fun `without a server Settings offers to add one`(): Unit {
        show(HomeState())
        isTitle("Settings")
        click("Add a server")
        isTitle("Add a server")
    }

    @Test fun `nothing is forgotten before a yes`(): Unit {
        show(two)
        clickNamed("Forget Summer house")
        assertTrue(sees("Forget Summer house?"))
        click("Cancel")
        assertFalse(sees("Forget Summer house?"))
        assertEquals(emptyList<String>(), done)
    }

    @Test fun `the question keeps the name until the server has answered, then Settings is still there`(): Unit {
        show(two)
        clickNamed("Forget Summer house")
        click(hasText("Forget") and inQuestion)
        assertEquals(1, state.servers.size)
        assertTrue(sees("Forget Summer house?"))
        assertTrue(sees("Telling the server"))
        told.complete(true)
        rule.waitForIdle()
        assertEquals(listOf("forget b"), done)
        assertFalse(sees("Summer house"))
        isTitle("Settings")
    }

    @Test fun `after the last server the app starts anew, and still says that the server was not told`(): Unit {
        show(HomeState(listOf(Samples.good)))
        clickNamed("Forget novrin-server")
        click(hasText("Forget") and inQuestion)
        told.complete(false)
        rule.waitForIdle()
        assertTrue(sees("No server yet"))
        assertTrue(sees("novrin-server still lists this phone"))
        click("OK")
        assertFalse(sees("still lists this phone"))
    }

    // Notifications

    @Test fun `Android is asked before notifications are turned on`(): Unit {
        givesPermission = true
        show(two)
        notifications().assertIsOff()
        assertEquals(emptyList<String>(), done)
        notifications().performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals(listOf("may I ${Manifest.permission.POST_NOTIFICATIONS}", "alerts true"), done)
        notifications().assertIsOn()
        notifications().performClick()
        rule.waitForIdle()
        assertEquals("alerts false", done.last())
        notifications().assertIsOff()
    }

    @Test fun `when Android refuses the switch stays off, with a way to its settings`(): Unit {
        show(two)
        assertFalse(sees("Android does not let"))
        notifications().performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals(listOf("may I ${Manifest.permission.POST_NOTIFICATIONS}"), done)
        notifications().assertIsOff()
        assertTrue(sees("Android does not let this app show notifications"))
        click("Open the notification settings")
        val opened = shadowOf(app).nextStartedActivity
        assertEquals(Settings.ACTION_APP_NOTIFICATION_SETTINGS, opened.action)
        assertEquals(app.packageName, opened.getStringExtra(Settings.EXTRA_APP_PACKAGE))
        isAllowed = true
        comeBack()
        assertFalse(sees("Android does not let"))
    }

    @Test fun `notifications that are off in Android although they are allowed are not turned on`(): Unit {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        show(two)
        notifications().performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals(emptyList<String>(), done)
        assertTrue(sees("Android does not let"))
    }

    @Test fun `what was changed in Android's settings is seen on coming back`(): Unit {
        isAllowed = true
        show(two.copy(alertsOn = true))
        notifications().assertIsOn()
        isAllowed = false
        comeBack()
        notifications().assertIsOff()
        assertTrue(sees("Android does not let"))
        isAllowed = true
        comeBack()
        notifications().assertIsOn()
        assertEquals(emptyList<String>(), done)
    }

    // Paired apps

    @Test fun `this phone is marked and cannot be removed here`(): Unit {
        show(two, Page.Devices)
        assertTrue(sees("This phone"))
        assertTrue(sees("Last seen: 2 hours ago"))
        assertTrue(sees("Last seen: Not known"))
        rule.onNodeWithContentDescription("Remove Pixel 9").assertDoesNotExist()
        click("Open Settings")
        isTitle("Settings")
    }

    @Test fun `an app is removed after a yes, and a failure says why`(): Unit {
        show(two, Page.Devices)
        clickNamed("Remove MacBook of the living room")
        assertTrue(sees("Remove MacBook of the living room?"))
        assertEquals(listOf("devices of a"), done)
        problem = Problem.NotReached
        click(hasText("Remove") and inQuestion)
        assertTrue(sees(Problem.NotReached.text))
        problem = null
        click(hasText("Remove") and inQuestion)
        assertEquals("remove 2 from a", done.last())
        assertFalse(sees("MacBook"))
        assertTrue(sees("Pixel 9"))
    }

    @Test fun `a list that cannot be read says why and can be asked for again`(): Unit {
        problem = Problem.NotReached
        show(two, Page.Devices)
        assertTrue(sees("The list could not be read. ${Problem.NotReached.text}"))
        problem = null
        click("Try again")
        assertFalse(sees("could not be read"))
        assertTrue(sees("Pixel 9"))
    }

    @Test fun `the list is read again when the server answers again`(): Unit {
        problem = Problem.NotReached
        show(HomeState(listOf(Samples.gone.copy(devices = Samples.devices))), Page.Devices)
        assertTrue(sees("Below is the list from before."))
        problem = null
        change("a") { copy(reach = Reach.Current) }
        rule.waitForIdle()
        assertFalse(sees("could not be read"))
    }

    @Test fun `paired apps without a server offer to add one`(): Unit {
        show(HomeState(), Page.Devices)
        assertTrue(sees("No server yet"))
    }

    // Pictures, to be looked at: build/outputs/roborazzi/settings-*.png

    @OptIn(ExperimentalRoborazziApi::class)
    private fun draw(name: String) = captureScreenRoboImage("build/outputs/roborazzi/settings-$name.png")

    @Test fun `pictures of Settings`(): Unit {
        isAllowed = true
        show(two.copy(alertsOn = true))
        draw("phone")
        clickNamed("Forget novrin-server")
        draw("forget")
        click(hasText("Forget") and inQuestion)
        told.complete(false)
        rule.waitForIdle()
        draw("not-told")
    }

    @Test fun `picture of refused notifications`(): Unit { show(HomeState(listOf(Samples.good))); notifications().performScrollTo().performClick(); rule.waitForIdle(); draw("refused") }

    @Test fun `pictures of paired apps`(): Unit {
        show(two, Page.Devices)
        draw("devices")
        clickNamed("Remove MacBook of the living room")
        draw("remove")
    }

    @Test fun `picture of a list that cannot be read`(): Unit { problem = Problem.NotReached; show(two, Page.Devices); draw("devices-failed") }

    @Test fun `pictures of Settings with large letters`(): Unit {
        RuntimeEnvironment.setFontScale(2f)
        show(HomeState(listOf(Samples.good)))
        draw("large")
        notifications().performScrollTo().performClick()
        rule.onNodeWithText("Open the notification settings").performScrollTo()
        draw("large-refused")
        clickNamed("Forget novrin-server")
        draw("large-forget")
    }

    @Test fun `pictures of paired apps with large letters`(): Unit {
        RuntimeEnvironment.setFontScale(2f)
        show(two, Page.Devices)
        draw("large-devices")
        clickNamed("Remove MacBook of the living room")
        draw("large-remove")
    }

    @Config(qualifiers = "w1280dp-h800dp-mdpi")
    @Test fun `picture of Settings on a tablet`(): Unit { isAllowed = true; show(two.copy(alertsOn = true)); draw("tablet") }

    @Config(qualifiers = "w1280dp-h800dp-mdpi")
    @Test fun `picture of paired apps on a tablet`(): Unit { show(two, Page.Devices); draw("tablet-devices") }
}
