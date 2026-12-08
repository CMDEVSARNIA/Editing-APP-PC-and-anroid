package com.editforge.desktop.media

import com.editforge.core.Workspace
import com.editforge.core.media.MediaStore
import com.editforge.core.model.Canvas
import com.editforge.core.model.ChromaKey
import com.editforge.core.model.MediaKind
import com.editforge.core.model.TrackKind
import com.editforge.core.tracking.CameraTracking
import com.editforge.core.tracking.NormBox
import com.editforge.core.tracking.PlaneTracking
import com.editforge.core.geometry.Pt
import com.editforge.core.model.AttachMode
import com.editforge.core.model.Transform
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import kotlin.math.abs

/** Chroma key and camera tracking through real FFmpeg, checked on rendered pixels. */
class EffectsTest {
    private val ff = Ffmpeg.locate()
    private val dir = Files.createTempDirectory("ef-fx").toFile()

    private fun make(name: String, vararg args: String): File {
        val out = File(dir, name)
        ff!!.run(ff.ffmpeg, listOf("-hide_banner", "-loglevel", "error", "-y") + args +
            listOf("-c:v", "mpeg4", "-q:v", "2", "-pix_fmt", "yuv420p", out.path))
        return out
    }

    private fun rgb(bytes: ByteArray, w: Int, x: Int, y: Int): Triple<Int, Int, Int> {
        val i = (y * w + x) * 4
        return Triple(bytes[i + 2].toInt() and 255, bytes[i + 1].toInt() and 255, bytes[i].toInt() and 255)
    }

    @Test fun greenScreenShowsTheClipUnderneath() {
        assumeTrue("ffmpeg not on PATH", ff != null)
        val store = MediaStore(File(dir, "media"))
        val ws = Workspace("pc")
        val id = ws.createProject("Green screen", Canvas.Landscape)
        val e = ws.editor(id)
        val main = e.snapshot().tracks.first { it.kind == TrackKind.VIDEO }.id
        val over = e.addTrack(TrackKind.OVERLAY)
        fun import(f: File): String { val p = ff!!.probe(f); return e.addMedia(f.name, MediaKind.VIDEO, p.durationUs, p.width, p.height, store.register(f), f.length()) }
        val red = import(make("red.mp4", "-f", "lavfi", "-i", "color=c=red:s=640x360:r=30:d=2"))
        val screen = import(make("screen.mp4", "-f", "lavfi", "-i",
            "color=c=0x00B140:s=640x360:r=30:d=2,drawbox=x=270:y=130:w=100:h=100:color=blue:t=fill"))
        e.addClip(main, 0, 2_000_000, mediaId = red)
        val fg = e.addClip(over, 0, 2_000_000, mediaId = screen)

        val engine = DesktopMediaEngine(ff!!, store, File(dir, "out"))
        try {
            val p0 = e.snapshot()
            val picked = engine.sampleColor(p0.media.first { it.id == screen }, 500_000, 0.1f, 0.1f)
            assertNotNull(picked)
            val (pr, pg, pb) = Triple(picked!! shr 16, (picked shr 8) and 255, picked and 255)
            assertTrue("picked ${Integer.toHexString(picked)}", pr < 40 && pg in 150..200 && pb in 40..100)

            // Without the key the green screen covers everything.
            val (size, before) = engine.renderFrameBgra(p0, 1_000_000)
            val (w, h) = size
            assertTrue(rgb(before, w, w / 5, h / 2).second > 140)

            e.setChroma(fg, ChromaKey(picked, similarity = 0.2, smoothness = 0.05, spill = 0.5))
            val (_, after) = engine.renderFrameBgra(e.snapshot(), 1_000_000)
            val bg = rgb(after, w, w / 5, h / 2)
            assertTrue("red shows through, got $bg", bg.first > 200 && bg.second < 60)
            val subject = rgb(after, w, w / 2, h / 2)
            assertTrue("blue subject kept, got $subject", subject.third > 200 && subject.first < 60)
        } finally {
            engine.close()
        }
    }

    @Test fun cameraTrackingKeepsTheSubjectCentred() {
        assumeTrue("ffmpeg not on PATH", ff != null)
        val store = MediaStore(File(dir, "media2"))
        val ws = Workspace("pc")
        val id = ws.createProject("Reframe", Canvas.Vertical)
        val e = ws.editor(id)
        val main = e.snapshot().tracks.first { it.kind == TrackKind.VIDEO }.id
        // A test pattern travelling left to right across a dark 16:9 frame: centre x = 180 + 300·t px.
        val f = make("walk.mp4", "-f", "lavfi", "-i", "color=c=0x202020:s=1280x720:r=30:d=3",
            "-f", "lavfi", "-i", "testsrc=s=160x160:r=30:d=3", "-filter_complex", "[0][1]overlay=x='100+t*300':y=280")
        val pr = ff!!.probe(f)
        val m = e.addMedia(f.name, MediaKind.VIDEO, pr.durationUs, pr.width, pr.height, store.register(f), f.length())
        val clip = e.addClip(main, 0, 3_000_000, mediaId = m)

        val engine = DesktopMediaEngine(ff, store, File(dir, "out2"))
        try {
            val p = e.snapshot()
            val track = CameraTracking.run(engine.frames, p.clip(clip)!!, p.media.first(), 0,
                NormBox(100f / 1280, 280f / 720, 160f / 1280, 160f / 720))
            assertNotNull(track)
            assertTrue("${track!!.samples.size} samples", track.samples.size >= 25)
            val at2 = track.subjectAt(2_000_000)
            assertTrue("tracked x at 2 s: ${at2.cx * 1280}", abs(at2.cx * 1280 - 780) < 25)
            e.setCamera(clip, track.copy(zoom = 1.0))

            for (t in listOf(500_000L, 1_500_000L, 2_500_000L)) {
                val (size, px) = engine.renderFrameBgra(e.snapshot(), t)
                val (w, h) = size
                var sum = 0.0; var n = 0
                for (y in 0 until h) for (x in 0 until w) {
                    val (r, g, b) = rgb(px, w, x, y)
                    if (r + g + b > 300) { sum += x; n++ }
                }
                assertTrue("subject visible at $t", n > 200)
                val cx = sum / n / w
                assertTrue("subject centred at $t: $cx", abs(cx - 0.5) < 0.08)
            }
            // The whole clip exports with the moving camera (all keyframes in one graph).
            engine.startExport(e.snapshot())
            val end = System.currentTimeMillis() + 120_000
            while (engine.export.value?.running != false) { check(System.currentTimeMillis() < end) { "export timed out" }; Thread.sleep(100) }
            val st = engine.export.value!!
            assertTrue("export error ${st.error}", st.error == null)
            val out = ff.probe(File(st.outputPath!!))
            assertTrue("${out.width}x${out.height}", out.width == 1080 && out.height == 1920)
        } finally {
            engine.close()
            dir.deleteRecursively()
        }
    }

    @Test fun layersPinnedToATrackedSurfaceMoveWithIt() {
        assumeTrue("ffmpeg not on PATH", ff != null)
        val store = MediaStore(File(dir, "media3"))
        val ws = Workspace("pc")
        val id = ws.createProject("Pinned", Canvas.Landscape)
        val e = ws.editor(id)
        val p0 = e.snapshot()
        val main = p0.tracks.first { it.kind == TrackKind.VIDEO }.id
        val textTrack = p0.tracks.first { it.kind == TrackKind.TEXT }.id
        fun import(f: File): String { val p = ff!!.probe(f); return e.addMedia(f.name, MediaKind.VIDEO, p.durationUs, p.width, p.height, store.register(f), f.length()) }
        // A poster (test pattern) sliding right across a dark wall: x = 100 + 120·t, y = 200, 320×200.
        val street = import(make("street.mp4", "-f", "lavfi", "-i", "color=c=0x303030:s=1280x720:r=30:d=3",
            "-f", "lavfi", "-i", "testsrc=s=320x200:r=30:d=3", "-filter_complex", "[0][1]overlay=x='100+t*120':y=200"))
        val magenta = import(make("magenta.mp4", "-f", "lavfi", "-i", "color=c=magenta:s=640x360:r=30:d=3"))
        val footage = e.addClip(main, 0, 3_000_000, mediaId = street)
        val over = e.addTrack(TrackKind.OVERLAY)
        val sticker = e.addClip(over, 0, 3_000_000, mediaId = magenta)
        val label = e.addClip(textTrack, 0, 3_000_000, text = "SALE")

        val engine = DesktopMediaEngine(ff!!, store, File(dir, "out3"))
        try {
            val p = e.snapshot()
            val quad = listOf(Pt(100.0, 200.0), Pt(420.0, 200.0), Pt(420.0, 400.0), Pt(100.0, 400.0)).map { Pt(it.x / 1280, it.y / 720) }
            val samples = PlaneTracking.run(engine.frames, p.clip(footage)!!, p.media.first { it.id == street }, 0, quad)!!
            val last = samples.last().pts()
            assertTrue("tracked to ${last[0].x * 1280}", abs(last[0].x * 1280 - (100 + 120 * 2.93)) < 8)
            val tracker = e.addTracker(footage, 0, samples)
            e.attach(sticker, tracker, AttachMode.PIN)
            e.setTransform(sticker, Transform(scale = 0.5)) // half the poster, centred on it
            e.attach(label, tracker, AttachMode.FOLLOW)

            val (size, px) = engine.renderFrameBgra(e.snapshot(), 2_000_000)
            val (w, h) = size // 960×540: the poster's centre at t=2 s is (100+240+160)·0.75 = 375, 300·0.75 = 225
            val here = rgb(px, w, 375, 225)
            assertTrue("magenta pinned on the poster, got $here", here.first > 200 && here.third > 200 && here.second < 80)
            val before = rgb(px, w, 195, 225)
            assertTrue("not left behind, got $before", !(before.first > 200 && before.third > 200 && before.second < 80))
            // The label followed: white text pixels moved right by ~240·0.75 px vs the start.
            fun whiteCentroid(img: ByteArray): Double {
                var sum = 0.0; var n = 0
                for (y in (h * 0.6).toInt() until (h * 0.85).toInt()) for (x in 0 until w) {
                    val (r, g, b) = rgb(img, w, x, y); if (r > 230 && g > 230 && b > 230) { sum += x; n++ }
                }
                return if (n == 0) -1.0 else sum / n
            }
            val (_, start) = engine.renderFrameBgra(e.snapshot(), 0)
            val moved = whiteCentroid(px) - whiteCentroid(start)
            assertTrue("label moved $moved px", abs(moved - 180) < 15)

            engine.startExport(e.snapshot())
            val end = System.currentTimeMillis() + 120_000
            while (engine.export.value?.running != false) { check(System.currentTimeMillis() < end) { "export timed out" }; Thread.sleep(100) }
            assertTrue("export error ${engine.export.value!!.error}", engine.export.value!!.error == null)
        } finally {
            engine.close()
        }
    }

    /** A poster sliding over busy, static colour bars: the bars at its edges must not drag the track. */
    @Test fun surfaceTrackIgnoresTheBackgroundAtItsEdges() {
        assumeTrue("ffmpeg not on PATH", ff != null)
        val store = MediaStore(File(dir, "media4"))
        val ws = Workspace("pc")
        val e = ws.editor(ws.createProject("Bars", Canvas.Landscape))
        val main = e.snapshot().tracks.first { it.kind == TrackKind.VIDEO }.id
        val f = make("bars.mp4", "-f", "lavfi", "-i", "smptehdbars=s=1280x720:r=30:d=4",
            "-f", "lavfi", "-i", "testsrc=s=360x220:r=30:d=4", "-filter_complex", "[0][1]overlay=x='120+t*110':y=230")
        val pr = ff!!.probe(f)
        val m = e.addMedia(f.name, MediaKind.VIDEO, pr.durationUs, pr.width, pr.height, store.register(f), f.length())
        val clip = e.addClip(main, 0, 4_000_000, mediaId = m)
        val engine = DesktopMediaEngine(ff, store, File(dir, "out4"))
        try {
            val p = e.snapshot()
            val quad = listOf(Pt(120.0, 230.0), Pt(480.0, 230.0), Pt(480.0, 450.0), Pt(120.0, 450.0)).map { Pt(it.x / 1280, it.y / 720) }
            val samples = PlaneTracking.run(engine.frames, p.clip(clip)!!, p.media.first(), 0, quad)!!
            var worst = 0.0; var sum = 0.0; var n = 0
            for (s in samples) {
                val dx = 110.0 * s.timeUs / 1e6
                s.pts().zip(quad).forEach { (got, want) ->
                    val err = kotlin.math.hypot(got.x * 1280 - (want.x * 1280 + dx), got.y * 720 - want.y * 720)
                    worst = maxOf(worst, err); sum += err; n++
                }
            }
            // Corners are 1280-px; the tracker works at 320 px, so 12 px here is 3 px there. No drift:
            // before re-matching against the anchor frame this reached 195 px by the end of the clip.
            println("surface track corner error: worst $worst px, mean ${sum / n} px over ${samples.size} samples")
            assertTrue("worst corner error $worst px", worst < 12)
            assertTrue("mean corner error ${sum / n} px", sum / n < 4)
        } finally {
            engine.close()
        }
    }
}
