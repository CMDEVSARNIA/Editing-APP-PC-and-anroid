package com.editforge.core

import com.editforge.core.model.Aspect
import com.editforge.core.model.Canvas
import com.editforge.core.model.Editor
import com.editforge.core.model.MediaKind
import com.editforge.core.model.RenderPlan
import com.editforge.core.model.TrackKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TracksTest {
    private fun project(): Pair<Editor, String> {
        val ws = Workspace("pc")
        val id = ws.createProject("Layers", Canvas.Vertical)
        return ws.editor(id) to id
    }

    @Test fun `overlapping text goes on new lanes, later text reuses free ones`() {
        val (e, _) = project()
        val first = e.laneFor(TrackKind.TEXT, 0, 3_000_000)
        e.addClip(first, 0, 3_000_000, text = "A")
        val second = e.laneFor(TrackKind.TEXT, 1_000_000, 4_000_000, preferred = first)
        assertNotEquals(first, second)
        e.addClip(second, 1_000_000, 3_000_000, text = "B")
        assertEquals("Text 2", e.snapshot().track(second)!!.name)
        // After both: the first lane is free again.
        assertEquals(first, e.laneFor(TrackKind.TEXT, 5_000_000, 6_000_000))
        assertEquals(2, e.snapshot().tracks.count { it.kind == TrackKind.TEXT })
    }

    @Test fun `imports pick layers and audio tracks without overlapping`() {
        val (e, _) = project()
        val p = e.snapshot()
        val main = p.mainTrack!!.id
        // Main takes clips as asked, even end to end.
        assertEquals(main, e.laneForImport(main, MediaKind.VIDEO, 0, 5_000_000))
        // A layer at the playhead: the first creates "Overlay", an overlapping one "Overlay 2".
        val o1 = e.laneForImport(Editor.NEW_LAYER, MediaKind.VIDEO, 1_000_000, 3_000_000)
        e.addClip(o1, 1_000_000, 2_000_000)
        val o2 = e.laneForImport(o1, MediaKind.IMAGE, 2_000_000, 4_000_000)
        assertNotEquals(o1, o2)
        assertEquals(listOf("Overlay", "Overlay 2"), listOf(o1, o2).map { e.snapshot().track(it)!!.name })
        // Audio aimed anywhere lands on audio tracks; the project's Audio track first.
        val a1 = e.laneForImport(main, MediaKind.AUDIO, 0, 10_000_000)
        assertEquals(TrackKind.AUDIO, e.snapshot().track(a1)!!.kind)
        e.addClip(a1, 0, 10_000_000)
        val a2 = e.laneForImport(a1, MediaKind.AUDIO, 2_000_000, 3_000_000)
        assertNotEquals(a1, a2)
        assertEquals(TrackKind.AUDIO, e.snapshot().track(a2)!!.kind)
    }

    @Test fun `layer order, hiding, and the timeline's order`() {
        val (e, _) = project()
        val main = e.snapshot().mainTrack!!.id
        val a = e.addTrack(TrackKind.OVERLAY)
        val b = e.addTrack(TrackKind.OVERLAY)
        e.addClip(main, 0, 1_000_000); e.addClip(a, 0, 1_000_000); e.addClip(b, 0, 1_000_000)
        fun stack() = RenderPlan.visualLayers(e.snapshot()).map { it.track.id }
        assertEquals(listOf(main, a, b), stack())
        assertFalse("main stays at the bottom", e.moveTrack(main, up = true))
        assertFalse("nothing can go under main", e.moveTrack(a, up = false))
        assertTrue(e.moveTrack(a, up = true))
        assertEquals(listOf(main, b, a), stack())
        // Timeline: text on top, then layers front to back (main last), then audio.
        val kinds = e.snapshot().displayTracks.map { it.id }
        assertEquals(listOf(a, b, main), kinds.filter { it in setOf(a, b, main) })
        assertEquals(TrackKind.TEXT, e.snapshot().displayTracks.first().kind)
        assertEquals(TrackKind.AUDIO, e.snapshot().displayTracks.last().kind)

        e.setTrackHidden(a, true)
        assertEquals(listOf(main, b), stack())
        e.undo()
        assertEquals(listOf(main, b, a), stack())
    }

    @Test fun `dropping a clip onto another bumps it to a free lane`() {
        val (e, _) = project()
        val a = e.addTrack(TrackKind.OVERLAY)
        val x = e.addClip(a, 0, 2_000_000)
        val b = e.addTrack(TrackKind.OVERLAY)
        val y = e.addClip(b, 5_000_000, 2_000_000)
        e.dropClip(y, 1_000_000, a) // onto x: goes back to b, which is free there
        assertEquals(b, e.snapshot().clip(y)!!.trackId)
        assertEquals(1_000_000, e.snapshot().clip(y)!!.startUs)
        e.dropClip(y, 3_000_000, a) // clear: lands where asked
        assertEquals(a, e.snapshot().clip(y)!!.trackId)
        assertEquals(x, e.snapshot().track(a)!!.clips.first().id)
    }

    @Test fun `ratio presets give encoder-safe sizes and sync`() {
        assertEquals(Canvas(1080, 1920, 30), Canvas.forRatio(9, 16))
        assertEquals(Canvas(1920, 1080, 30), Canvas.forRatio(16, 9))
        assertEquals(Canvas(1080, 1350, 30), Canvas.forRatio(4, 5))
        assertEquals(Canvas(1440, 1080, 30), Canvas.forRatio(4, 3))
        assertEquals(Canvas(1920, 960, 30), Canvas.forRatio(2, 1))
        assertEquals(Canvas(1920, 818, 30), Canvas.forRatio(235, 100))
        assertEquals(Canvas(864, 1920, 25), Canvas.forRatio(1080, 2400, 25)) // a tall phone recording
        for (r in Aspect.PRESETS) {
            val c = Canvas.forRatio(r.w, r.h)
            assertTrue("${r.label} $c", c.width % 2 == 0 && c.height % 2 == 0 && maxOf(c.width, c.height) <= 1920)
            assertEquals(r.label, c.aspectLabel)
        }

        val ws = Workspace("pc")
        val id = ws.createProject("Shape", Canvas.Vertical)
        val e = ws.editor(id)
        val m = e.addMedia("cam.mp4", MediaKind.VIDEO, 5_000_000, 3840, 2160)
        e.addClip(e.snapshot().mainTrack!!.id, 0, 5_000_000, mediaId = m)
        assertEquals(3840 to 2160, e.snapshot().originalAspect)
        e.setAspect(4, 5)
        assertEquals("4:5", e.snapshot().canvas.aspectLabel)
        val phone = Workspace("phone")
        phone.ingest(id, e.doc.opsSince(emptyMap()), source = null)
        assertEquals(Canvas(1080, 1350, 30), phone.editor(id).snapshot().canvas)
        e.undo()
        assertEquals(Canvas.Vertical, e.snapshot().canvas)
    }
}
