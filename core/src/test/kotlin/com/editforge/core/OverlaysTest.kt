package com.editforge.core

import com.editforge.core.model.EffectKind
import com.editforge.core.model.Overlays
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Base64

class OverlaysTest {
    private val kinds = listOf(EffectKind.SNOW, EffectKind.SPARKLE, EffectKind.HEARTS, EffectKind.FIREWORKS, EffectKind.LIGHTNING)

    private fun covered(px: ByteArray) = (3 until px.size step 4).count { px[it].toInt() and 255 > 0 }

    @Test
    fun particlesMoveAndStayAroundTheFrame() {
        assertTrue(kinds.all { it.overlay && it.moving })
        assertEquals(20, Overlays.count(0.5))
        // Snow falls, hearts rise; each stays near the frame.
        val s0 = Overlays.sparks(EffectKind.SNOW, 0.5, 1.0, 1920, 1080); val s1 = Overlays.sparks(EffectKind.SNOW, 0.5, 1.1, 1920, 1080)
        assertTrue(s0.zip(s1).count { (a, b) -> b.y > a.y } > s0.size / 2)
        val h0 = Overlays.sparks(EffectKind.HEARTS, 0.5, 1.0, 1920, 1080); val h1 = Overlays.sparks(EffectKind.HEARTS, 0.5, 1.1, 1920, 1080)
        assertTrue(h0.zip(h1).count { (a, b) -> b.y < a.y } > h0.size / 2)
        for (k in kinds) for (t in listOf(0.0, 0.7, 3.3)) for (sp in Overlays.sparks(k, 1.0, t, 1920, 1080)) {
            assertTrue("$k at $t", sp.x in -200.0..2120.0 && sp.y in -200.0..1300.0 && sp.a in 0.0..1.0)
        }
        // Fireworks: a burst spreads out and fades within the second.
        fun spread(t: Double) = Overlays.sparks(EffectKind.FIREWORKS, 0.5, t, 1920, 1080).let { s -> s.maxOf { it.x } - s.minOf { it.x } }
        assertTrue(spread(2.5) > spread(2.1))
        assertTrue(Overlays.sparks(EffectKind.FIREWORKS, 0.5, 2.95, 1920, 1080).all { it.a == 0.0 })
        // Lightning only in the first 0.3 s of every 1.5 s, top to most of the way down.
        assertNotNull(Overlays.bolt(1.0, 1.55, 1920, 1080)); assertNull(Overlays.bolt(1.0, 1.9, 1920, 1080))
        assertEquals(0.85 * 1080, Overlays.bolt(1.0, 0.1, 1920, 1080)!!.points.last(), 1e-9)
    }

    @Test
    fun shapes() {
        for (s in listOf(Overlays.DOT, Overlays.STAR, Overlays.HEART)) {
            assertTrue("$s is solid in the middle", Overlays.shape(s, 0.0, 0.0, 10.0) > 0.9)
            assertEquals("$s ends inside its reach", 0.0, Overlays.shape(s, 10.0 * Overlays.reach(s) + 1, 10.0 * Overlays.reach(s) + 1, 10.0), 1e-9)
        }
        // A star's arms reach its radius; a dot's edge is soft.
        assertTrue(Overlays.shape(Overlays.STAR, 8.0, 0.0, 10.0) > 0.1 && Overlays.shape(Overlays.STAR, 6.0, 6.0, 10.0) == 0.0)
        assertTrue(Overlays.shape(Overlays.DOT, 8.0, 0.0, 10.0) in 0.1..0.9)
    }

    @Test
    fun framesAndHarnessCases() {
        val w = 320; val h = 180
        val cases = StringBuilder("[")
        for ((i, k) in kinds.withIndex()) {
            val t = if (k == EffectKind.LIGHTNING) 0.05 else 1.3
            val px = Overlays.Painter(w, h).frame(k, 0.6, t)
            assertTrue("$k draws something", covered(px) > 20)
            // What the phone shader is given for the same moment.
            val sp = Overlays.sparks(k, 0.6, t, w, h)
            val b = if (k == EffectKind.LIGHTNING) Overlays.bolt(0.6, t, w, h) else null
            fun arr(v: List<Double>) = v.joinToString(",", "[", "]")
            val p = (0 until Overlays.MAX).flatMap { j -> sp.getOrNull(j)?.let { listOf(it.x, it.y, it.r, it.a) } ?: listOf(0.0, 0.0, 0.0, 0.0) }
            val c = (0 until Overlays.MAX).flatMap { j -> sp.getOrNull(j)?.let { listOf(it.red, it.green, it.blue, it.shape.toDouble()) } ?: listOf(0.0, 0.0, 0.0, 0.0) }
            val bp = (0 until Overlays.BOLT_POINTS * 2).map { j -> b?.points?.get(j) ?: 0.0 }
            if (i > 0) cases.append(',')
            cases.append("{\"name\":\"${k.label.lowercase()}\",\"rgba\":\"${Base64.getEncoder().encodeToString(px)}\",\"u\":{\"uN\":${sp.size},\"uP\":${arr(p)},\"uC\":${arr(c)},\"uB\":${arr(bp)}," +
                "\"uBolt\":${b?.alpha ?: 0.0},\"uFlash\":${b?.flash ?: 0.0},\"uBoltRgb\":${arr(Overlays.BOLT_RGB.toList())},\"uSize\":[$w,$h]}}")
        }
        // The lightning between strikes draws nothing.
        assertEquals(0, covered(Overlays.Painter(w, h).frame(EffectKind.LIGHTNING, 0.6, 1.0)))
        File("build").mkdirs()
        File("build/overlay-cases.json").writeText(cases.append(']').toString())
    }
}
