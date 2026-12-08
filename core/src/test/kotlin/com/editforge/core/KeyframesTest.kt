package com.editforge.core

import com.editforge.core.model.Canvas
import com.editforge.core.model.Keyframe
import com.editforge.core.model.Keyframes
import com.editforge.core.model.LayerGeometry
import com.editforge.core.model.TrackKind
import com.editforge.core.model.Transform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyframesTest {
    private val a = Keyframe(0, Transform(dx = -0.5), 1.0)
    private val b = Keyframe(2_000_000, Transform(dx = 0.5, scale = 2.0, rotation = 90.0), 0.0)

    @Test fun `holds, interpolates linearly or eased, and survives encoding`() {
        val lin = Keyframes(listOf(a, b), smooth = false)
        assertEquals(-0.5, lin.at(-1_000_000).transform.dx, 1e-9)
        assertEquals(0.5, lin.at(5_000_000).transform.dx, 1e-9)
        assertEquals(-0.25, lin.at(500_000).transform.dx, 1e-9)
        assertEquals(1.25, lin.at(500_000).transform.scale, 1e-9)
        assertEquals(0.75, lin.at(500_000).opacity, 1e-9)
        val eased = lin.copy(smooth = true)
        assertEquals(0.0, eased.at(1_000_000).transform.dx, 1e-9) // symmetric at the middle
        assertTrue("eased starts slower", eased.at(250_000).transform.dx < lin.at(250_000).transform.dx)
        val back = Keyframes.decode(lin.encode(), smooth = false)!!
        assertEquals(lin.frames.map { it.offsetUs }, back.frames.map { it.offsetUs })
        assertEquals(90.0, back.frames[1].transform.rotation, 1e-6)
        assertNull(Keyframes.decode("junk"))
    }

    @Test fun `editing at the playhead adds keyframes, removing the last one keeps the look`() {
        val ws = Workspace("pc")
        val id = ws.createProject("Anim", Canvas.Landscape)
        val e = ws.editor(id)
        val over = e.addTrack(TrackKind.OVERLAY)
        val m = e.addMedia("sticker.mp4", com.editforge.core.model.MediaKind.VIDEO, 10_000_000, 640, 360)
        val c = e.addClip(over, 1_000_000, 4_000_000, mediaId = m)
        // No keyframes: a fixed change.
        e.setPlacementAt(c, 2_000_000, Transform(dx = 0.1), 1.0)
        assertNull(e.snapshot().clip(c)!!.keyframes)
        assertEquals(0.1, e.snapshot().clip(c)!!.transform.dx, 1e-9)
        // Keyframe at 1.5 s, then a change at 4 s adds a second one there.
        e.addKeyframe(c, 1_500_000)
        e.setPlacementAt(c, 4_000_000, Transform(dx = 0.6, rotation = 45.0), 0.5)
        val clip = e.snapshot().clip(c)!!
        assertEquals(listOf(500_000L, 3_000_000L), clip.keyframes!!.frames.map { it.offsetUs })
        assertEquals(0.1, clip.transformAt(1_000_000).dx, 1e-9)
        assertEquals(0.6, clip.transformAt(4_500_000).dx, 1e-9)
        assertEquals(0.75, clip.opacityAt(2_750_000), 1e-9)
        assertTrue(clip.placed && clip.opacityAnimated)
        // The layer's corners move with it.
        val p = e.snapshot()
        val left = LayerGeometry.corners(p, clip, 1_200_000, 1920, 1080)!!
        val right = LayerGeometry.corners(p, clip, 4_200_000, 1920, 1080)!!
        assertEquals(0.5 * 1920, (right.sumOf { it.x } - left.sumOf { it.x }) / 4, 1.0)
        // Removing both: the clip keeps what was shown at the last removal.
        e.removeKeyframe(c, 1_500_000)
        e.removeKeyframe(c, 4_000_000)
        val done = e.snapshot().clip(c)!!
        assertNull(done.keyframes)
        assertEquals(0.6, done.transform.dx, 1e-9); assertEquals(0.5, done.opacity, 1e-9)
    }

    @Test fun `split and trim keep keyframes on the same frames, and undo restores them`() {
        val ws = Workspace("pc")
        val id = ws.createProject("Anim", Canvas.Landscape)
        val e = ws.editor(id)
        val over = e.addTrack(TrackKind.OVERLAY)
        val c = e.addClip(over, 0, 4_000_000)
        e.addKeyframe(c, 0)
        e.setPlacementAt(c, 4_000_000 - 1, Transform(dx = 0.8), 0.2)
        val original = e.snapshot().clip(c)!!
        val right = e.splitClip(c, 1_000_000)!!
        val p = e.snapshot()
        for (t in listOf(0L, 500_000L, 999_999L)) assertEquals(original.transformAt(t).dx, p.clip(c)!!.transformAt(t).dx, 1e-4)
        for (t in listOf(1_000_000L, 2_500_000L, 3_999_999L)) {
            assertEquals("right half at $t", original.transformAt(t).dx, p.clip(right)!!.transformAt(t).dx, 1e-3)
            assertEquals(original.opacityAt(t), p.clip(right)!!.opacityAt(t), 1e-3)
        }
        e.undo()
        assertEquals(original.keyframes!!.frames.map { it.offsetUs }, e.snapshot().clip(c)!!.keyframes!!.frames.map { it.offsetUs })

        // Trimming 1 s off the start: same frames, same values.
        e.trimClip(c, 1_000_000, 1_000_000, 3_000_000)
        val trimmed = e.snapshot().clip(c)!!
        for (t in listOf(1_000_000L, 2_000_000L, 3_900_000L)) assertEquals(original.transformAt(t).dx, trimmed.transformAt(t).dx, 1e-3)

        val phone = Workspace("phone")
        phone.ingest(id, e.doc.opsSince(emptyMap()), source = null)
        assertEquals(e.snapshot(), phone.editor(id).snapshot())
    }
}
