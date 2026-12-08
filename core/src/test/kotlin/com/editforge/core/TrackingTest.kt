package com.editforge.core

import com.editforge.core.model.CameraTrack
import com.editforge.core.model.ChromaKey
import com.editforge.core.model.TrackSample
import com.editforge.core.tracking.CameraTracking
import com.editforge.core.tracking.GrayFrame
import com.editforge.core.tracking.NormBox
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

class TrackingTest {
    private val W = 256
    private val H = 144

    /** Noisy background with a textured subject of [size] px centred at (cx, cy). */
    private fun frame(cx: Double, cy: Double, size: Double, seed: Int = 1): GrayFrame {
        val bg = Random(seed)
        val px = ByteArray(W * H) { (60 + bg.nextInt(60)).toByte() }
        val tex = Random(99)
        val pattern = IntArray(16 * 16) { 120 + tex.nextInt(135) }
        for (y in 0 until H) for (x in 0 until W) {
            val u = (x - cx) / size + 0.5; val v = (y - cy) / size + 0.5
            if (u in 0.0..<1.0 && v in 0.0..<1.0) px[y * W + x] = pattern[(v * 16).toInt() * 16 + (u * 16).toInt()].toByte()
        }
        return GrayFrame(W, H, px)
    }

    private fun path(i: Int) = Triple(60.0 + i * 2.5 + 10 * sin(i / 6.0), 70.0 + 25 * cos(i / 9.0), 30.0 * (1 + i * 0.006))

    private fun movie(n: Int) = (0 until n).map { i -> val (x, y, s) = path(i); i * 100_000L to frame(x, y, s, seed = i) }

    private fun boxAt(i: Int): NormBox { val (x, y, s) = path(i); return NormBox(((x - s / 2) / W).toFloat(), ((y - s / 2) / H).toFloat(), (s / W).toFloat(), (s / H).toFloat()) }

    @Test fun `follows a moving, growing subject`() {
        val frames = movie(60)
        val samples = CameraTracking.track(frames, 0L, boxAt(0))!!
        assertEquals(60, samples.size)
        samples.forEachIndexed { i, s ->
            val (x, y, size) = path(i)
            assertTrue("frame $i x ${s.cx * W} vs $x", abs(s.cx * W - x) < 3.0)
            assertTrue("frame $i y ${s.cy * H} vs $y", abs(s.cy * H - y) < 3.0)
            assertTrue("frame $i size ${s.size * H} vs $size", abs(s.size * H - size) / size < 0.15)
        }
    }

    @Test fun `tracks backwards from a frame picked mid-clip`() {
        val frames = movie(40)
        val samples = CameraTracking.track(frames, 2_000_000L, boxAt(20))!!
        assertEquals(40, samples.size)
        assertEquals(0L, samples.first().timeUs)
        val (x0, y0, _) = path(0)
        assertTrue(abs(samples.first().cx * W - x0) < 3.0 && abs(samples.first().cy * H - y0) < 3.0)
    }

    @Test fun `cancelling stops tracking`() {
        assertNull(CameraTracking.track(movie(10), 0L, boxAt(0), cancelled = { true }))
    }

    @Test fun `camera fills a vertical canvas from landscape and stays inside the frame`() {
        val track = CameraTrack(listOf(TrackSample(0, 0.95f, 0.5f, 0.2f), TrackSample(10_000_000, 0.5f, 0.5f, 0.2f)), zoom = 1.0)
        // 16:9 source → 9:16 output: the window is the full height and 0.316 of the width.
        val c = track.cropAt(0, 1920, 1080, 1080, 1920)
        assertEquals(1.0, c.h, 1e-9)
        assertEquals((9.0 / 16) / (16.0 / 9), c.w, 1e-9)
        assertEquals(1 - c.w, c.x, 1e-9) // subject at the right edge: the window stops at the edge
        val mid = track.cropAt(10_000_000, 1920, 1080, 1080, 1920)
        assertEquals(0.5, mid.x + mid.w / 2, 1e-6)
        // Zoom 2: half the size, still centred on the subject.
        val z = track.copy(zoom = 2.0).cropAt(10_000_000, 1920, 1080, 1080, 1920)
        assertEquals(c.w / 2, z.w, 1e-9); assertEquals(0.5, z.y + z.h / 2, 1e-6)
    }

    @Test fun `keep size zooms in when the subject shrinks`() {
        val s = (0..40).map { TrackSample(it * 250_000L, 0.5f, 0.5f, if (it < 20) 0.4f else 0.2f) }
        val track = CameraTrack(s, zoom = 1.0, keepSize = true)
        assertEquals(1.0, track.zoomAt(0), 0.05)
        assertEquals(2.0, track.zoomAt(10_000_000), 0.05)
        assertEquals(1.0, track.copy(keepSize = false).zoomAt(10_000_000), 1e-9)
    }

    @Test fun `smoothing removes jitter`() {
        val r = Random(3)
        val s = (0..100).map { TrackSample(it * 100_000L, 0.5f + (r.nextFloat() - 0.5f) * 0.04f, 0.5f, 0.3f) }
        val track = CameraTrack(s)
        val maxJump = (1..99).maxOf { abs(track.subjectAt(it * 100_000L).cx - track.subjectAt((it - 1) * 100_000L).cx) }
        assertTrue("jump $maxJump", maxJump < 0.004f)
    }

    @Test fun `path survives encoding`() {
        val t = CameraTrack(listOf(TrackSample(1_000, 0.25f, 0.75f, 0.1f), TrackSample(101_000, 0.5f, 0.5f, 0.2f)))
        val back = CameraTrack.decode(t.encode())!!
        assertEquals(2, back.size)
        assertEquals(101_000L, back[1].timeUs)
        assertEquals(0.25f, back[0].cx, 1e-4f)
        assertNull(CameraTrack.decode("garbage"))
    }

    @Test fun `chroma key and camera sync, undo, and survive a split`() {
        val ws = Workspace("pc")
        val id = ws.createProject("Green screen")
        val e = ws.editor(id)
        val main = e.snapshot().tracks.first().id
        val clip = e.addClip(main, 0, 10_000_000)
        e.setChroma(clip, ChromaKey(ChromaKey.GREEN, similarity = 0.3))
        val track = CameraTrack(listOf(TrackSample(0, 0.3f, 0.4f, 0.2f), TrackSample(9_000_000, 0.6f, 0.4f, 0.2f)), zoom = 1.5)
        e.setCamera(clip, track)
        var c = e.snapshot().clip(clip)!!
        assertEquals(ChromaKey.GREEN, c.chroma!!.color)
        assertEquals(0.3, c.chroma!!.similarity, 1e-9)
        assertEquals(1.5, c.camera!!.zoom, 1e-9)
        assertEquals(2, c.camera!!.samples.size)

        val right = e.splitClip(clip, 4_000_000)!!
        val r = e.snapshot().clip(right)!!
        assertEquals(ChromaKey.GREEN, r.chroma?.color)
        assertEquals(c.camera!!.samples, r.camera!!.samples)

        e.setCameraFraming(clip, 2.0, keepSize = true)
        c = e.snapshot().clip(clip)!!
        assertEquals(2.0, c.camera!!.zoom, 1e-9); assertTrue(c.camera!!.keepSize)

        e.setChroma(clip, null)
        assertNull(e.snapshot().clip(clip)!!.chroma)
        e.undo()
        assertNotNull(e.snapshot().clip(clip)!!.chroma)

        // A second device sees the same thing.
        val phone = Workspace("phone")
        phone.ingest(id, ws.editor(id).doc.opsSince(emptyMap()), source = null)
        assertEquals(e.snapshot(), phone.editor(id).snapshot())
    }
}
