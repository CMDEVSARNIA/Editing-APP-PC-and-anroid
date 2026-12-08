package com.editforge.core

import com.editforge.core.geometry.Homography
import com.editforge.core.geometry.Pt
import com.editforge.core.geometry.UNIT_SQUARE
import com.editforge.core.model.AttachMode
import com.editforge.core.model.Canvas
import com.editforge.core.model.LayerGeometry
import com.editforge.core.model.MediaKind
import com.editforge.core.model.QuadSample
import com.editforge.core.model.Transform
import com.editforge.core.tracking.GrayFrame
import com.editforge.core.tracking.PlaneTracking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.random.Random

class PlaneTrackingTest {
    private val W = 320
    private val H = 180

    /** Smooth random texture (blurred noise) so features and optical flow have something to hold. */
    private fun texture(seed: Int, size: Int): FloatArray {
        val r = Random(seed)
        var t = FloatArray(size * size) { r.nextFloat() * 255 }
        repeat(2) {
            t = FloatArray(size * size) { i ->
                val x = i % size; val y = i / size
                var s = 0f; var n = 0
                for (dy in -1..1) for (dx in -1..1) { val xx = x + dx; val yy = y + dy; if (xx in 0 until size && yy in 0 until size) { s += t[yy * size + xx]; n++ } }
                s / n
            }
        }
        return t
    }

    private val plane = texture(5, 128)
    private val back = texture(9, 128)

    /** The surface's true corners in frame i: drifting, turning in perspective. */
    private fun truth(i: Int): List<Pt> {
        val x = 90.0 + i * 1.6; val y = 45.0 + 8 * sin(i / 7.0)
        val tilt = 10 * sin(i / 11.0)
        return listOf(Pt(x, y + tilt), Pt(x + 120, y - tilt), Pt(x + 118, y + 90 + tilt), Pt(x + 2, y + 90 - tilt))
    }

    private fun frame(i: Int): GrayFrame {
        val q = truth(i)
        val inv = Homography.fromQuads(UNIT_SQUARE, q).inverse()
        val px = ByteArray(W * H)
        for (y in 0 until H) for (x in 0 until W) {
            val uv = inv.apply(Pt(x + 0.5, y + 0.5))
            val v = if (uv.x in 0.0..1.0 && uv.y in 0.0..1.0) plane[(uv.y * 127).toInt() * 128 + (uv.x * 127).toInt()]
            else back[(y * 128 / H) * 128 + (x * 128 / W)] * 0.6f
            px[y * W + x] = v.toInt().coerceIn(0, 255).toByte()
        }
        return GrayFrame(W, H, px)
    }

    @Test fun `homography maps the four corners exactly`() {
        val dst = listOf(Pt(10.0, 20.0), Pt(200.0, 5.0), Pt(220.0, 160.0), Pt(-5.0, 140.0))
        val hm = Homography.fromQuads(UNIT_SQUARE, dst)
        UNIT_SQUARE.zip(dst).forEach { (s, d) -> val p = hm.apply(s); assertEquals(d.x, p.x, 1e-6); assertEquals(d.y, p.y, 1e-6) }
        val back = hm.inverse().apply(dst[2]); assertEquals(1.0, back.x, 1e-6); assertEquals(1.0, back.y, 1e-6)
    }

    @Test fun `follows a surface in perspective, forwards and backwards`() {
        val n = 40
        val frames = (0 until n).map { it * 66_667L to frame(it) }
        val anchor = 20
        val quad = truth(anchor).map { Pt(it.x / W, it.y / H) }
        val samples = PlaneTracking.track(frames, frames[anchor].first, quad)!!
        assertEquals(n, samples.size)
        var worst = 0.0
        samples.forEachIndexed { i, s ->
            val got = s.pts().map { Pt(it.x * W, it.y * H) }
            val err = got.zip(truth(i)).maxOf { (a, b) -> hypot(a.x - b.x, a.y - b.y) }
            worst = maxOf(worst, err)
        }
        assertTrue("worst corner error $worst px", worst < 2.5)
    }

    @Test fun `pinned and following layers ride the tracked surface`() {
        val ws = Workspace("pc")
        val id = ws.createProject("Parenting", Canvas(1280, 720, 30))
        val e = ws.editor(id)
        val main = e.snapshot().tracks.first().id
        val m = e.addMedia("Street.mp4", MediaKind.VIDEO, 4_000_000, 1280, 720)
        val footage = e.addClip(main, 0, 4_000_000, mediaId = m)
        // A surface that slides right by 0.2 of the frame over 4 s.
        val samples = (0..4).map { s ->
            val dx = 0.05f * s
            QuadSample(s * 1_000_000L, listOf(0.2f + dx, 0.2f, 0.5f + dx, 0.2f, 0.5f + dx, 0.6f, 0.2f + dx, 0.6f))
        }
        val tr = e.addTracker(footage, 0, samples)
        val text = e.addClip(e.snapshot().tracks.first { it.trackId() == "TEXT" }.id, 0, 4_000_000, text = "SALE")
        val over = e.addTrack(com.editforge.core.model.TrackKind.OVERLAY)
        val sticker = e.addClip(over, 0, 4_000_000, mediaId = m)

        e.attach(sticker, tr, AttachMode.PIN)
        var p = e.snapshot()
        val pinned = LayerGeometry.corners(p, p.clip(sticker)!!, 2_000_000, 1280, 720)!!
        assertEquals(Pt(384.0, 144.0), pinned[0].round())
        assertEquals(Pt(768.0, 432.0), pinned[2].round())

        e.attach(text, tr, AttachMode.FOLLOW)
        e.setTransform(text, Transform(dy = -0.1))
        p = e.snapshot()
        val at0 = LayerGeometry.corners(p, p.clip(text)!!, 0, 1280, 720)!!
        val at4 = LayerGeometry.corners(p, p.clip(text)!!, 3_999_999, 1280, 720)!!
        // Same shape, moved right with the surface (0.2 × 1280 = 256 px).
        assertEquals(256.0, at4[0].x - at0[0].x, 1.0)
        assertEquals(at0[0].y, at4[0].y, 1e-3)
        assertEquals(at0[1].x - at0[0].x, at4[1].x - at4[0].x, 1e-3)
        assertEquals(0.72 * 720 - 0.1 * 720, (at0[0].y + at0[3].y) / 2, 1.0)

        // Survives sync, and deleting the tracker detaches.
        val phone = Workspace("phone")
        phone.ingest(id, e.doc.opsSince(emptyMap()), source = null)
        assertEquals(e.snapshot(), phone.editor(id).snapshot())
        e.deleteTracker(tr)
        assertNull(e.snapshot().clip(text)!!.attach)
        assertTrue(e.snapshot().trackers.isEmpty())
    }

    private fun Pt.round() = Pt(Math.round(x * 100) / 100.0, Math.round(y * 100) / 100.0)
    private fun com.editforge.core.model.Track.trackId() = kind.name
}
