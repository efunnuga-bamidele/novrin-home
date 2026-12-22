package org.novrin.home.ui

import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Test
import org.junit.runner.RunWith
import org.novrin.home.model.HomeState
import org.novrin.home.model.Server
import org.novrin.home.ui.look.NovrinTheme
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Draws every section and every state to build/outputs/roborazzi/screen-*.png, to be looked at. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w390dp-h1100dp-mdpi")
class ScreenPicturesTest {
    private fun draw(name: String, state: HomeState, page: Page = Page.Overview) = captureRoboImage("build/outputs/roborazzi/screen-$name.png") {
        NovrinTheme(motion = false) { HomeScreens(state, HomeActions(now = { Samples.NOW }), Nav(null, listOf(page) - Page.Overview)) }
    }
    private fun draw(name: String, server: Server, page: Page = Page.Overview) = draw(name, HomeState(listOf(server)), page)

    @Test fun sections(): Unit = Page.entries.filter { it.isSection }.forEach { draw(it.route, Samples.good, it) }

    @Test fun unknown(): Unit = listOf(Page.Overview, Page.Disks, Page.Services, Page.Vpn, Page.Backups, Page.Alerts, Page.History).forEach { draw("unknown-${it.route}", Samples.blank, it) }

    @Test fun states(): Unit {
        draw("none", HomeState(trouble = "The list of servers on this phone could not be read."))
        draw("loading", Samples.loading)
        draw("never", HomeState(listOf(Samples.never, Samples.good)))
        draw("gone", Samples.gone)
        draw("not-measured", Samples.good.copy(reach = org.novrin.home.model.Reach.NotMeasuredSince(Samples.status.time)))
        draw("pair-again", Samples.pairAgain)
        draw("other-certificate", Samples.other)
    }

    @Test @Config(qualifiers = "w1280dp-h800dp-mdpi") fun tablet(): Unit = listOf(Page.Overview, Page.Disks).forEach { draw("tablet-${it.route}", Samples.good, it) }

    @Test fun large(): Unit {
        RuntimeEnvironment.setFontScale(2f)
        listOf(Page.Overview, Page.Disks, Page.History).forEach { draw("large-${it.route}", Samples.good, it) }
        draw("large-gone", Samples.gone)
    }
}
