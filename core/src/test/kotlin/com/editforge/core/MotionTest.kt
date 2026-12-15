package com.editforge.core

import com.editforge.core.model.MediaKind
import com.editforge.core.model.Motion
import com.editforge.core.model.Transition
import com.editforge.core.model.TransitionKind
import com.editforge.core.model.Transitions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

/** The numbers the phone's moving effects, transitions and sound ramps run on. */
class MotionTest {
    private fun near(want: Double, got: Double, tol: Double = 1e-9) = assertEquals(want, got, tol)

    @Test fun `moving effects follow the Windows filter expressions`() {
        // Shake at a = 0.5, t = 0.4 s: crop iw*0.94, x = (iw-ow)/2*(1+sin(t*31)*sin(t*7.3)).
        val s = Motion.shake(0.5, 0.4)
        near(0.94, s.w); near(0.03 * (1 + sin(0.4 * 31) * sin(0.4 * 7.3)), s.x); near(0.03 * (1 + cos(0.4 * 27) * sin(0.4 * 5.1)), s.y)
        // Zoom pulse: 1 + 0.3a at each beat, back to 1 by 0.45 s into it, on a 0.75 s beat.
        near(1.15, Motion.zoom(0.5, 0.0)); near(1.15, Motion.zoom(0.5, 1.5)); near(1.0, Motion.zoom(0.5, 0.5))
        near(1 + 0.15 * 0.25, Motion.zoom(0.5, 0.75 + 0.225))
        val z = Motion.zoomWindow(0.5, 0.0)
        near(1 / 1.15, z.w); near((1 - 1 / 1.15) / 2, z.x)
        // Flash: hue b = 9a at each second, gone after 0.3 s; one step of b is 25.5/219 of full scale.
        near(4.5 * 25.5 / 219, Motion.flash(0.5, 2.0)); near(0.0, Motion.flash(0.5, 2.35))
        // Glitch bursts in the first 0.14 s of every 0.9 s, and stays 94% wide (so it never shows an edge).
        assertTrue(Motion.glitchBurst(0.05)); assertTrue(Motion.glitchBurst(1.85)); assertFalse(Motion.glitchBurst(0.5))
        near(0.03, Motion.glitchWindow(0.5, 0.9).x); near(0.03 + 0.4 * 0.06, Motion.glitchWindow(0.05, 0.9).x)
        // VHS and old film sizes on a 1920×1080 frame.
        near(7.0 / 1920, Motion.vhsShift(0.5, 1920)); near(0.3 + 0.0015 * 1080 * 0.5, Motion.vhsSigma(0.5, 1080))
        assertEquals(6, Motion.vhsLinePeriod(1080)); assertEquals(9, Motion.vhsNoise(0.5)); assertEquals(15, Motion.filmNoise(0.5))
        val m = Motion.sepia(0.5)
        near(1 + (0.393 - 1) * 0.5, m[0]); near(0.769 * 0.5, m[1]); near(1 + (0.131 - 1) * 0.5, m[8])
        // noise c0s=20 measured on FFmpeg: ±10 luma levels, an RGB standard deviation of 6.5.
        near(20 / 2.0 / 219 * 255 / kotlin.math.sqrt(3.0), 6.72, 0.01)
    }

    @Test fun `clips that play at once go in different lanes, and sound ramps cross-fade`() {
        val ws = Workspace("pc")
        val e = ws.editor(ws.createProject("Lanes"))
        val main = e.snapshot().mainTrack!!.id
        val m = e.addMedia("a.mp4", MediaKind.VIDEO, 10_000_000, 1920, 1080, "x", 1)
        val a = e.addClip(main, 0, 3_000_000, m)
        val b = e.addClip(main, 3_000_000, 3_000_000, m)
        val c = e.addClip(main, 6_000_000, 3_000_000, m)
        val d = e.addClip(main, 9_000_000, 3_000_000, m)
        e.setTransitionForTrack(main, Transition(TransitionKind.DISSOLVE, 1_000_000))
        e.setTransition(c, Transition(TransitionKind.BLACK, 1_000_000))
        var spans = Transitions.spans(e.snapshot())
        var lanes = Transitions.lanes(spans.values)
        // A and B overlap, B and C overlap; C and D only touch (dip to black): two lanes do.
        assertNotEquals(lanes[a], lanes[b]); assertNotEquals(lanes[b], lanes[c])
        assertEquals(lanes[a], lanes[c]); assertEquals(lanes[c], lanes[d])
        assertEquals(setOf(0, 1), lanes.values.toSet())
        // Without transitions everything shares one lane.
        e.setTransitionForTrack(main, null)
        assertEquals(setOf(0), Transitions.lanes(Transitions.spans(e.snapshot()).values).values.toSet())
        e.setTransitionForTrack(main, Transition(TransitionKind.DISSOLVE, 1_000_000))
        e.setAudioFades(a, 500_000, 0)
        spans = Transitions.spans(e.snapshot()); lanes = Transitions.lanes(spans.values)

        // Sound: B rises 0 → 1 across 2.5–3.5 s while A falls; A also fades in over its first 0.5 s.
        val sa = spans[a]!!; val sb = spans[b]!!
        near(0.0, Motion.gain(sa, 0)); near(0.5, Motion.gain(sa, 250_000)); near(1.0, Motion.gain(sa, 1_000_000))
        near(0.75, Motion.gain(sa, 2_750_000)); near(0.25, Motion.gain(sb, 2_750_000))
        near(1.0, Motion.gain(sa, 2_750_000) + Motion.gain(sb, 2_750_000))
        near(0.0, Motion.gain(sa, 3_500_000)); near(1.0, Motion.gain(sb, 3_500_000))
        near(0.5, Motion.progress(sb.enter!!, 3_000_000))
    }
}
