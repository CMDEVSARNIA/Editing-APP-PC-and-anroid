package com.editforge.core

import com.editforge.core.model.EffectKind
import com.editforge.core.model.FxMath
import com.editforge.core.model.Look
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FxMathTest {
    @Test
    fun splitStrobeAndBars() {
        assertEquals(listOf(2, 2, 3, 4, 4), listOf(0.0, 0.25, 0.5, 0.7, 1.0).map { FxMath.splitCount(it) })
        // Six blinks a second: light for the first half of each, dark for the second.
        assertFalse(FxMath.strobeDark(0.05)); assertTrue(FxMath.strobeDark(0.1)); assertFalse(FxMath.strobeDark(1 / 6.0 + 0.01))
        assertEquals(70, FxMath.barHeight(0.5, 1080))
        assertEquals(0, FxMath.barHeight(0.0, 1080))
    }

    @Test
    fun swingNeverShowsACorner() {
        // At every angle the zoomed, turned frame still covers the whole picture (16:9 and 9:16).
        for ((w, h) in listOf(1920 to 1080, 1080 to 1920)) for (a in listOf(0.3, 1.0)) {
            val z = FxMath.swingZoom(a, w, h)
            for (i in 0..120) {
                val ang = FxMath.swingAngle(a, i / 100.0)
                for ((x, y) in listOf(w / 2.0 to h / 2.0, -w / 2.0 to h / 2.0)) {
                    // Where this output corner reads from in the source, measured from its centre.
                    val sx = (cos(ang) * x + sin(ang) * y) / z; val sy = (-sin(ang) * x + cos(ang) * y) / z
                    assertTrue("corner shows at $a, $ang on ${w}x$h", abs(sx) <= w / 2.0 + 1e-6 && abs(sy) <= h / 2.0 + 1e-6)
                }
            }
        }
    }

    @Test
    fun lightsAndBlends() {
        // The leak's light is coming in on the right as the effect starts, and moves left.
        val start = FxMath.leakScroll(0.0)
        assertTrue(FxMath.leak(start + 0.98, 0.4)[0] > 0.5)
        assertTrue(FxMath.leak(FxMath.leakScroll(0.6) + 0.5, 0.4)[0] > FxMath.leak(start + 0.5, 0.4)[0])
        // A rainbow sweeps one spectrum per width, seamlessly.
        (0..2).forEach { assertEquals("period", FxMath.rainbow(0.1)[it], FxMath.rainbow(1.1)[it], 1e-9) }
        assertEquals(1.0, FxMath.rainbow(0.0)[0], 1e-9)
        // FFmpeg blend's screen lightens, and lights up black too.
        assertEquals(0.75, FxMath.screen(0.5, 0.5), 1e-9)
        assertEquals(0.9, FxMath.screen(0.0, 0.9), 1e-9)
        // Glow only from the bright half.
        assertEquals(0.0, FxMath.glowSource(0.4), 1e-9); assertTrue(FxMath.glowSource(1.0) > 0.99)
    }

    @Test
    fun newEffectsSaveAndLoad() {
        val l = EffectKind.entries.fold(Look()) { acc, k -> acc.withEffect(k, k.defaultAmount) }
        assertEquals(EffectKind.BARS, l.effects.last { !it.kind.person }.kind) // person effects run first, on the footage itself
        assertEquals(l, Look.decode(l.encode()))
        assertTrue(EffectKind.entries.filter { it.moving }.containsAll(listOf(EffectKind.STROBE, EffectKind.SWING, EffectKind.RAINBOW, EffectKind.LIGHT_LEAK)))
    }
}
