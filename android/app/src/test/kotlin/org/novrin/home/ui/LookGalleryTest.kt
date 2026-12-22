package org.novrin.home.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Test
import org.junit.runner.RunWith
import org.novrin.home.ui.look.ActionMode
import org.novrin.home.ui.look.Backdrop
import org.novrin.home.ui.look.Emblem
import org.novrin.home.ui.look.GlassCard
import org.novrin.home.ui.look.Glyph
import org.novrin.home.ui.look.GlyphIcon
import org.novrin.home.ui.look.MiniEmblem
import org.novrin.home.ui.look.NovrinSwitch
import org.novrin.home.ui.look.NovrinTheme
import org.novrin.home.ui.look.NovrinType
import org.novrin.home.ui.look.RoundActionButton
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Renders the look kit in Home's teal to build/outputs/roborazzi/home-android-kit.png. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w390dp-h844dp-xhdpi")
class LookGalleryTest {
    @OptIn(ExperimentalLayoutApi::class)
    @Test
    fun kit() = captureRoboImage("build/outputs/roborazzi/home-android-kit.png") {
        NovrinTheme(motion = false) {
            Backdrop(Modifier.size(390.dp, 844.dp)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Text("Novrin Home", style = NovrinType.Hero)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        MiniEmblem.entries.forEach { Emblem(it, size = 56.dp) }
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) { Glyph.entries.forEach { GlyphIcon(it, size = 28.dp) } }
                    GlassCard(Modifier.fillMaxWidth()) {
                        Column {
                            Text("Memory", style = NovrinType.TileLabel)
                            Text("Not known", style = NovrinType.TileValue)
                            Text("Caption", style = NovrinType.Caption)
                        }
                    }
                    Row { NovrinSwitch(true, {}); NovrinSwitch(false, {}) }
                    Row {
                        RoundActionButton("Check now", ActionMode.Idle, {})
                        RoundActionButton("Checking", ActionMode.Running, {}, progress = .4f)
                    }
                }
            }
        }
    }
}
