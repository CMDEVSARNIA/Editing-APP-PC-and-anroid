package com.editforge.desktop.media

import com.editforge.core.Workspace
import com.editforge.core.media.MediaStore
import com.editforge.core.model.Canvas
import com.editforge.core.model.ChromaKey
import com.editforge.core.model.MediaKind
import com.editforge.core.model.TrackKind
import com.editforge.core.tracking.CameraTracking
import com.editforge.core.tracking.NormBox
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
}
