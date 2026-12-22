package org.novrin.home.ui.look

import androidx.compose.ui.graphics.Color

/** The colours of one Novrin app: backdrop, accent, glow and the fill of a selected row. */
data class StylePalette(
    /** Backdrop base, linear 175deg at 0, 45%, 100%. */
    val base: List<Color>,
    /** Backdrop radial glows: top-left and bottom-right. */
    val glowA: Color,
    val glowB: Color,
    /** Accent gradient, 135deg at 0, 50%, 100%. */
    val accent: List<Color>,
    val glow: Color,
    val selected: Color,
)

/** Novrin Home is teal (docs/design.md, "Look"): main 2AA195, deep 14616B, dark 072A35, bright 9FFFF0. */
val HomePalette = StylePalette(
    base = listOf(Color(0xFF0E4350), Color(0xFF072A35), Color(0xFF051B23)),
    glowA = Color(0x662AA195), glowB = Color(0x4D14616B),
    accent = listOf(Color(0xFF3DBDAF), Color(0xFF1F857C), Color(0xFF14616B)),
    glow = Color(0xBF2AA195), selected = Color(0x732AA195),
)

/** The accent as a 135deg gradient. */
fun StylePalette.accentBrush() = cssLinear(135f, 0f to accent[0], .5f to accent[1], 1f to accent[2])
