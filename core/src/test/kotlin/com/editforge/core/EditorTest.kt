package com.editforge.core

import com.editforge.core.model.TrackKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EditorTest {
    private fun newProject(): Pair<Workspace, String> {
        val ws = Workspace("pc")
        return ws to ws.createProject("Trip")
    }

    @Test fun `new project has main, text and audio tracks`() {
        val (ws, id) = newProject()
        val p = ws.editor(id).snapshot()
        assertEquals("Trip", p.name)
        assertEquals(listOf(TrackKind.VIDEO, TrackKind.TEXT, TrackKind.AUDIO), p.tracks.map { it.kind })
        assertEquals(1, ws.projects().size)
    }

    @Test fun `split keeps the source continuous`() {
        val (ws, id) = newProject()
        val e = ws.editor(id)
        val main = e.snapshot().tracks.first().id
        val clip = e.addClip(main, startUs = 1_000_000, durationUs = 10_000_000, inUs = 2_000_000)
        e.setSpeed(clip, 2.0) // 10 s of timeline at 1x → 5 s at 2x
        val right = e.splitClip(clip, atUs = 3_000_000)!!
        val p = e.snapshot()
        val l = p.clip(clip)!!
        val r = p.clip(right)!!
        assertEquals(2_000_000, l.durationUs)
        assertEquals(3_000_000, r.startUs)
        assertEquals(3_000_000, r.durationUs)
        assertEquals(2_000_000 + 4_000_000, r.inUs) // 2 s of timeline at 2x = 4 s of source
        assertNull(e.splitClip(clip, atUs = 999))
    }

    @Test fun `Q and W trim to the playhead and close the gap`() {
        val (ws, id) = newProject()
        val e = ws.editor(id)
        val main = e.snapshot().tracks.first().id
        val a = e.addClip(main, 0, 4_000_000, inUs = 1_000_000)
        val b = e.addClip(main, 4_000_000, 3_000_000)
        val other = e.addClip(e.snapshot().tracks.first { it.kind == TrackKind.TEXT }.id, 5_000_000, 1_000_000, text = "stays")
        // Q at 1 s: the first second goes, the clip shows source from 2 s, B slides left by 1 s.
        assertTrue(e.trimToPlayhead(a, 1_000_000, before = true))
        var p = e.snapshot()
        assertEquals(0L, p.clip(a)!!.startUs); assertEquals(3_000_000, p.clip(a)!!.durationUs); assertEquals(2_000_000, p.clip(a)!!.inUs)
        assertEquals(3_000_000, p.clip(b)!!.startUs)
        assertEquals("other tracks don't move", 5_000_000, p.clip(other)!!.startUs)
        // W at 2 s: the last second of A goes, B slides left again.
        assertTrue(e.trimToPlayhead(a, 2_000_000, before = false))
        p = e.snapshot()
        assertEquals(2_000_000, p.clip(a)!!.durationUs); assertEquals(2_000_000, p.clip(a)!!.inUs)
        assertEquals(2_000_000, p.clip(b)!!.startUs)
        assertEquals(false, e.trimToPlayhead(a, 2_500_000, before = true))
        // Each is one undo step.
        e.undo(); assertEquals(3_000_000, e.snapshot().clip(b)!!.startUs)
        e.undo(); assertEquals(4_000_000, e.snapshot().clip(b)!!.startUs); assertEquals(4_000_000, e.snapshot().clip(a)!!.durationUs)
    }

    @Test fun `insert on the main track makes room`() {
        val (ws, id) = newProject()
        val e = ws.editor(id)
        val main = e.snapshot().tracks.first().id
        val a = e.addClip(main, 0, 4_000_000)
        val b = e.addClip(main, 4_000_000, 3_000_000)
        val c = e.insertClip(main, 1_000_000, 2_000_000, null, "In") // inside A: goes after A
        val p = e.snapshot()
        assertEquals(4_000_000, p.clip(c)!!.startUs)
        assertEquals(6_000_000, p.clip(b)!!.startUs)
        assertEquals(0L, p.clip(a)!!.startUs)
        e.undo()
        assertEquals(4_000_000, e.snapshot().clip(b)!!.startUs); assertNull(e.snapshot().clip(c))
    }

    @Test fun `undo and redo restore exactly`() {
        val (ws, id) = newProject()
        val e = ws.editor(id)
        val main = e.snapshot().tracks.first().id
        val clip = e.addClip(main, 0, 4_000_000)
        val before = e.snapshot()
        e.splitClip(clip, 1_000_000)
        e.rippleDelete(clip)
        assertEquals(1, e.snapshot().track(main)!!.clips.size)
        assertEquals(0, e.snapshot().track(main)!!.clips.single().startUs)
        e.undo(); e.undo()
        assertEquals(before, e.snapshot())
        e.redo()
        assertEquals(2, e.snapshot().track(main)!!.clips.size)
        assertTrue(e.canRedo)
    }

    @Test fun `ops survive a restart`() {
        val dir = kotlin.io.path.createTempDirectory("ef").toFile()
        val ws = Workspace("pc", FileOpStore(dir))
        val id = ws.createProject("Saved")
        val e = ws.editor(id)
        e.addClip(e.snapshot().tracks.first().id, 0, 5_000_000, name = "Intro")
        val reloaded = Workspace("pc", FileOpStore(dir))
        assertEquals(e.snapshot(), reloaded.editor(id).snapshot())
        // Keeps numbering where it left off.
        reloaded.editor(id).rename("Saved 2")
        assertEquals(ws.doc(id).lastSeq("pc") + 1, reloaded.doc(id).lastSeq("pc"))
        dir.deleteRecursively()
    }
}
