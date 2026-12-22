package org.novrin.home.ui

import android.Manifest
import android.app.Activity
import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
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
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import com.journeyapps.barcodescanner.CaptureActivity
import com.journeyapps.barcodescanner.ScanContract
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.novrin.home.MainActivity
import org.novrin.home.core.PairLink
import org.novrin.home.core.Problem
import org.novrin.home.model.Asked
import org.novrin.home.model.HomeState
import org.novrin.home.model.Reach
import org.novrin.home.ui.look.NovrinTheme
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w390dp-h844dp-xhdpi")
class AddServerTest {
    @get:Rule val rule = createComposeRule()
    private val restoring = StateRestorationTester(rule)
    private val app: Application get() = RuntimeEnvironment.getApplication()

    private var state by mutableStateOf(HomeState())
    /** What was asked of the model, and of Android. */
    private val done = mutableListOf<String>()
    private var problem: Problem? = null
    private var answer: CompletableDeferred<Unit>? = null

    private suspend fun paired(what: String): String {
        done += what
        answer?.await()
        problem?.let { throw it }
        state = state.copy(servers = listOf(Samples.never, Samples.good))
        return "a"
    }
    private val actions = HomeActions(
        pairLink = { paired("link ${it.address.label}") },
        pair = { address, code -> paired("$address with $code") },
        ask = { done += "ask $it"; state = state.copy(asked = Asked(PairLink.parse(it))) },
        askedIsDone = { state = state.copy(asked = null) },
        now = { Samples.NOW },
    )

    /** Stands in for Android: the question about the camera, and the scanner. */
    private var givesCamera = false
    private var scanned: String? = null
    private val android = object : ActivityResultRegistryOwner {
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
                when (contract) {
                    is ActivityResultContracts.RequestPermission -> {
                        done += "may I $input"
                        if (givesCamera) shadowOf(app).grantPermissions(Manifest.permission.CAMERA)
                        dispatchResult(requestCode, givesCamera)
                    }
                    is ScanContract -> {
                        done += "scan"
                        val intent = contract.createIntent(app, input)
                        assertFalse("the scanner turns with the phone", intent.getBooleanExtra("SCAN_ORIENTATION_LOCKED", true))
                        assertEquals("QR_CODE", intent.getStringExtra("SCAN_FORMATS"))
                        dispatchResult(requestCode, if (scanned == null) Activity.RESULT_CANCELED else Activity.RESULT_OK, Intent().putExtra("SCAN_RESULT", scanned))
                    }
                    else -> fail("Unexpected: $contract")
                }
            }
        }
    }

    private val screen = object : LifecycleOwner { override val lifecycle = LifecycleRegistry.createUnsafe(this).apply { currentState = Lifecycle.State.RESUMED } }

    @Before fun camera(): Unit = shadowOf(app.packageManager).setSystemFeature(PackageManager.FEATURE_CAMERA_ANY, true)

    private fun show(first: HomeState = HomeState(), start: Nav = Nav(above = listOf(Page.Add))) {
        state = first
        restoring.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides android, LocalLifecycleOwner provides screen) { NovrinTheme(motion = false) { HomeScreens(state, actions, start) } }
        }
        rule.waitForIdle()
    }
    private fun sees(text: String) = rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
    private fun field(name: String) = rule.onNodeWithContentDescription(name)
    private fun type(name: String, text: String) = field(name).performTextReplacement(text)
    private fun click(text: String) { rule.onNode(hasText(text) and hasClickAction()).performScrollTo().performClick(); rule.waitForIdle() }

    // Typing

    @Test fun `an address and a code pair, then that server is shown`(): Unit {
        show()
        rule.onNodeWithText("Pair").assertIsNotEnabled()
        type("Address or link", " 192.168.1.20 ")
        rule.onNodeWithText("Pair").assertIsNotEnabled()
        type("Code", "ABCDE-FGHJK")
        click("Pair")
        assertEquals(listOf("192.168.1.20 with ABCDE-FGHJK"), done)
        assertTrue("the paired server is shown, not the first", sees("novrin-server"))
        field("Address or link").assertDoesNotExist()
    }

    @Test fun `a link needs no code`(): Unit {
        show()
        type("Address or link", " $LINK ")
        field("Code").assertDoesNotExist()
        assertTrue(sees("This link is for the server at 192.168.1.20."))
        click("Pair")
        assertEquals(listOf("link 192.168.1.20"), done)
        assertTrue(sees("novrin-server"))
    }

    @Test fun `a broken link says so and asks no server`(): Unit {
        show()
        type("Address or link", "NovrinHome://pair?h=1")
        click("Pair")
        assertTrue(sees(Problem.BadLink.text))
        assertEquals(emptyList<String>(), done)
    }

    @Test fun `a pairing that fails says why, keeps what was typed and can be tried again`(): Unit {
        problem = Problem.CodeExpired
        show()
        type("Address or link", "192.168.1.20")
        type("Code", "ABCDE-FGHJK")
        click("Pair")
        assertTrue(sees(Problem.CodeExpired.text))
        field("Address or link").assertTextContains("192.168.1.20")
        problem = null
        type("Code", "KKKKK-KKKKK")
        click("Pair")
        assertEquals("192.168.1.20 with KKKKK-KKKKK", done.last())
        assertTrue(sees("novrin-server"))
    }

    @Test fun `only one pairing at a time`(): Unit {
        answer = CompletableDeferred()
        show()
        type("Address or link", "192.168.1.20")
        type("Code", "ABCDE-FGHJK")
        click("Pair")
        assertTrue(sees("Asking the server"))
        rule.onNodeWithText("Pair").assertIsNotEnabled()
        rule.onNodeWithText("Scan the QR code").assertIsNotEnabled()
        field("Code").performImeAction()
        rule.waitForIdle()
        assertEquals(1, done.size)
        answer!!.complete(Unit)
        rule.waitForIdle()
        assertTrue(sees("novrin-server"))
    }

    @Test fun `the address outlives the screen, the code does not`(): Unit {
        show()
        type("Address or link", "192.168.1.20")
        type("Code", "KKKKK-KKKKK")
        restoring.emulateSavedInstanceStateRestore()
        field("Address or link").assertTextContains("192.168.1.20")
        assertFalse(sees("KKKKK-KKKKK"))
        rule.onNodeWithText("Pair").assertIsNotEnabled()
    }

    @Test fun `a link holds the code, so it does not outlive the screen`(): Unit {
        show()
        type("Address or link", LINK)
        restoring.emulateSavedInstanceStateRestore()
        assertFalse(sees("novrinhome:"))
    }

    @Test fun `text with a link anywhere in it does not outlive the screen`(): Unit {
        show()
        type("Address or link", "Pair here: ${LINK.replace("novrinhome", "NovrinHome")}")
        restoring.emulateSavedInstanceStateRestore()
        assertFalse(rule.onAllNodesWithText("novrinhome:", substring = true, ignoreCase = true).fetchSemanticsNodes().isNotEmpty())
    }

    // Again

    @Test fun `pair again knows the address and pairs with that server`(): Unit {
        show(HomeState(listOf(Samples.good.copy(reach = Reach.PairAgain))), Nav())
        click("Pair again")
        field("Address or link").assertTextContains(Samples.good.address.label)
        type("Code", "ABCDE-FGHJK")
        click("Pair")
        assertEquals(listOf("${Samples.good.address.label} with ABCDE-FGHJK"), done)
        field("Address or link").assertDoesNotExist()
    }

    @Test fun `with another certificate the old server is forgotten first`(): Unit {
        show(HomeState(listOf(Samples.good.copy(reach = Reach.OtherCertificate))), Nav())
        click("Pair again")
        assertTrue(sees("forget the old server in Settings first"))
        field("Code").assertDoesNotExist()
        click("Open Settings")
        rule.onNode(hasText("Settings") and isHeading()).assertExists()
    }

    @Test fun `pair again without a server offers to add one`(): Unit {
        show(start = Nav(above = listOf(Page.PairAgain)))
        assertTrue(sees("No server yet"))
        click("Add a server")
        field("Address or link").assertExists()
    }

    @Config(qualifiers = "w1280dp-h800dp-xhdpi")
    @Test fun `the side list has no row for pairing again`(): Unit {
        show(HomeState(listOf(Samples.good)), Nav())
        assertTrue(sees("Paired apps"))
        assertFalse(sees("Pair again"))
    }

    // The QR code

    @Test fun `the camera is asked for only when a code is scanned, and the code is asked about`(): Unit {
        givesCamera = true
        scanned = LINK
        show()
        assertEquals(emptyList<String>(), done)
        click("Scan the QR code")
        assertEquals(listOf("may I ${Manifest.permission.CAMERA}", "scan", "ask $LINK"), done)
        assertTrue(sees("Pair with the server at 192.168.1.20?"))
    }

    @Test fun `a camera that is allowed is not asked for again, and going back scans nothing`(): Unit {
        shadowOf(app).grantPermissions(Manifest.permission.CAMERA)
        show()
        click("Scan the QR code")
        assertEquals(listOf("scan"), done)
        assertNull(state.asked)
    }

    @Test fun `a refused camera is explained, with a way to the settings`(): Unit {
        show()
        assertFalse(sees("may not use the camera"))
        click("Scan the QR code")
        assertEquals(listOf("may I ${Manifest.permission.CAMERA}"), done)
        assertTrue(sees("may not use the camera"))
        click("Open the settings of the app")
        val opened = shadowOf(app).nextStartedActivity
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, opened.action)
        assertEquals("package:${app.packageName}", opened.dataString)
    }

    @Test fun `the refusal is gone when the camera was allowed in the settings`(): Unit {
        show()
        click("Scan the QR code")
        rule.runOnIdle { screen.lifecycle.currentState = Lifecycle.State.STARTED }
        shadowOf(app).grantPermissions(Manifest.permission.CAMERA)
        rule.runOnIdle { screen.lifecycle.currentState = Lifecycle.State.RESUMED }
        rule.waitForIdle()
        assertFalse(sees("may not use the camera"))
    }

    @Test fun `without a camera there is no button for it`(): Unit {
        shadowOf(app.packageManager).setSystemFeature(PackageManager.FEATURE_CAMERA_ANY, false)
        show()
        assertFalse(sees("QR code"))
        field("Address or link").assertExists()
    }

    // The manifest

    @Test fun `turning the phone does not build the screen again, and the scanner turns too`(): Unit {
        fun info(c: Class<*>) = app.packageManager.getActivityInfo(ComponentName(app, c), 0)
        val kept = ActivityInfo.CONFIG_ORIENTATION or ActivityInfo.CONFIG_SCREEN_SIZE or ActivityInfo.CONFIG_SMALLEST_SCREEN_SIZE or ActivityInfo.CONFIG_SCREEN_LAYOUT or
            ActivityInfo.CONFIG_UI_MODE or ActivityInfo.CONFIG_FONT_SCALE or ActivityInfo.CONFIG_DENSITY
        assertEquals(kept, info(MainActivity::class.java).configChanges and kept)
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED, info(CaptureActivity::class.java).screenOrientation)
    }

    // Pictures, to be looked at: build/outputs/roborazzi/add-*.png

    @OptIn(ExperimentalRoborazziApi::class)
    private fun draw(name: String) = captureScreenRoboImage("build/outputs/roborazzi/add-$name.png")

    @Test fun `picture of adding a server`(): Unit { show(); draw("phone") }

    @Test fun `picture of pairing again`(): Unit {
        show(HomeState(listOf(Samples.good.copy(reach = Reach.PairAgain))), Nav(above = listOf(Page.PairAgain)))
        draw("again")
    }

    @Test fun `picture of another certificate`(): Unit {
        show(HomeState(listOf(Samples.good.copy(reach = Reach.OtherCertificate))), Nav(above = listOf(Page.PairAgain)))
        draw("other-certificate")
    }

    @Test fun `picture of a failure`(): Unit {
        problem = Problem.CodeExpired
        show()
        type("Address or link", "192.168.1.20")
        type("Code", "ABCDE-FGHJK")
        click("Pair")
        draw("failed")
    }

    @Test fun `picture of a refused camera`(): Unit { show(); click("Scan the QR code"); draw("refused") }

    @Test fun `picture with large letters`(): Unit {
        RuntimeEnvironment.setFontScale(2f)
        show()
        draw("large")
        click("Scan the QR code")
        draw("refused-large")
    }

    @Config(qualifiers = "w1280dp-h800dp-xhdpi")
    @Test fun `picture on a tablet`(): Unit { show(HomeState(listOf(Samples.good)), Nav(above = listOf(Page.Add))); draw("tablet") }

    companion object {
        val LINK = PairingScreensTest.LINK_TEXT.replace("FINGERPRINT", "ab".repeat(32))
    }
}
