package com.editforge.core

import com.editforge.core.model.MediaKind
import com.editforge.core.model.Transform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FinishingTest {
    @Test fun `audio fades are capped, follow splits and copy with duplicates`() {
        val ws = Workspace("pc")
        val e = ws.editor(ws.createProject("F"))
        val main = e.snapshot().mainTrack!!.id
        val m = e.addMedia("a.mp4", MediaKind.VIDEO, 10_000_000, 1920, 1080, "x", 1)
        val a = e.addClip(main, 0, 4_000_000, m)
        e.setAudioFades(a, 500_000, 9_000_000)
        assertEquals(500_000L to 2_000_000L, e.snapshot().clip(a)!!.let { it.fadeInUs to it.fadeOutUs })
        val r = e.splitClip(a, 3_000_000)!!
        val p = e.snapshot()
        assertEquals(500_000L to 0L, p.clip(a)!!.let { it.fadeInUs to it.fadeOutUs })
        assertEquals(0L to 2_000_000L, p.clip(r)!!.let { it.fadeInUs to it.fadeOutUs })
        val d = e.duplicateClip(r)!!
        assertEquals(2_000_000L, e.snapshot().clip(d)!!.fadeOutUs)
    }

    @Test fun `freeze frame cuts the clip, holds a still and pushes the rest right`() {
        val ws = Workspace("pc")
        val e = ws.editor(ws.createProject("F"))
        val main = e.snapshot().mainTrack!!.id
        val m = e.addMedia("a.mp4", MediaKind.VIDEO, 10_000_000, 1920, 1080, "x", 1)
        val a = e.addClip(main, 0, 4_000_000, m, name = "A")
        val b = e.addClip(main, 4_000_000, 2_000_000, m, name = "B")
        e.setTransform(a, Transform(0.1, 0.0, 0.8, 0.0))
        val still = e.addMedia("still.png", MediaKind.IMAGE, 3_000_000, 1920, 1080, "y", 1)
        val f = e.freezeFrame(a, 1_000_000, still, 2_000_000)!!
        val clips = e.snapshot().track(main)!!.clips.sortedBy { it.startUs }
        assertEquals(listOf(0L, 1_000_000L, 3_000_000L, 6_000_000L), clips.map { it.startUs })
        assertEquals(listOf(1_000_000L, 2_000_000L, 3_000_000L, 2_000_000L), clips.map { it.durationUs })
        assertEquals(f, clips[1].id); assertEquals(still, clips[1].mediaId); assertEquals("A (freeze)", clips[1].name)
        assertEquals(0.8, clips[1].transform.scale, 1e-9)
        assertNull(clips[1].keyframes)
        assertEquals(b, clips[3].id)
        // One step to undo.
        e.undo()
        assertEquals(listOf(0L, 4_000_000L), e.snapshot().track(main)!!.clips.sortedBy { it.startUs }.map { it.startUs })
    }
}
