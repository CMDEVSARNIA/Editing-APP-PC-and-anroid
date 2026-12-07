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
