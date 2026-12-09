package com.editforge.core

import com.editforge.core.model.MediaKind
import com.editforge.core.model.Transition
import com.editforge.core.model.TransitionKind
import com.editforge.core.model.Transitions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TransitionTest {
    @Test fun `a dissolve is centred on the cut and holds frames where there is no spare footage`() {
        val ws = Workspace("pc")
        val e = ws.editor(ws.createProject("T"))
        val main = e.snapshot().mainTrack!!.id
        val m = e.addMedia("a.mp4", MediaKind.VIDEO, 10_000_000, 1920, 1080, "x", 1)
        // A uses source 0–4 s (6 s spare after it); B uses source 0–3 s (nothing spare before it).
        val a = e.addClip(main, 0, 4_000_000, m)
        val b = e.addClip(main, 4_000_000, 3_000_000, m)
        e.setTransition(a, Transition(TransitionKind.DISSOLVE, 1_000_000))
        val s = Transitions.spans(e.snapshot())
        val sa = s[a]!!; val sb = s[b]!!
        assertEquals(4_500_000L, sa.endUs); assertEquals(0L, sa.tailHoldUs)
        assertEquals(3_500_000L, sb.startUs); assertEquals(500_000L, sb.headHoldUs); assertEquals(0L, sb.inUs)
        assertEquals(3_500_000L to 4_500_000L, sb.enter!!.fromUs to sb.enter!!.toUs)
        assertEquals("held first frame", 0L, sb.sourceUs(3_700_000))
        assertEquals(1_000_000L, sb.sourceUs(5_000_000))
        assertEquals("A runs on into real footage", 4_300_000L, sa.sourceUs(4_300_000))
        // Dip to black needs no footage either side.
        e.setTransition(a, Transition(TransitionKind.BLACK, 1_000_000))
        val k = Transitions.spans(e.snapshot())
        assertEquals(4_000_000L, k[a]!!.endUs); assertEquals(4_000_000L, k[b]!!.startUs)
        assertEquals(3_500_000L, k[a]!!.exit!!.fromUs); assertEquals(4_500_000L, k[b]!!.enter!!.toUs)
    }

    @Test fun `transitions need touching clips, follow splits and apply to all cuts`() {
        val ws = Workspace("pc")
        val e = ws.editor(ws.createProject("T"))
        val main = e.snapshot().mainTrack!!.id
        val a = e.addClip(main, 0, 4_000_000)
        val b = e.addClip(main, 4_000_000, 4_000_000)
        val c = e.addClip(main, 9_000_000, 2_000_000) // a gap before C
        e.setTransitionForTrack(main, Transition.DEFAULT)
        var p = e.snapshot()
        assertEquals(Transition.DEFAULT, p.clip(a)!!.transition)
        assertNull("no cut after B (gap)", p.clip(b)!!.transition)
        assertNull(p.clip(c)!!.transition)
        // Splitting A: the transition moves to the right half, which now ends at the cut.
        val right = e.splitClip(a, 2_000_000)!!
        p = e.snapshot()
        assertNull(p.clip(a)!!.transition)
        assertEquals(Transition.DEFAULT, p.clip(right)!!.transition)
        // Moved apart: inactive (but kept).
        e.moveClip(b, 5_000_000)
        p = e.snapshot()
        assertNull(Transitions.active(p, p.clip(right)!!))
        assertEquals(Transition.DEFAULT.encode(), Transition.decode("DISSOLVE:500000")!!.encode())
    }
}
