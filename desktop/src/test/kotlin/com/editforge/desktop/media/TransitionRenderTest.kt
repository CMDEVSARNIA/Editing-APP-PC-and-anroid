package com.editforge.desktop.media

import com.editforge.core.Workspace
import com.editforge.core.media.MediaStore
import com.editforge.core.model.Canvas
import com.editforge.core.model.MediaKind
import com.editforge.core.model.TrackKind
import com.editforge.core.model.Transition
import com.editforge.core.model.TransitionKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** Real FFmpeg: a red clip then a blue one, with each kind of transition between them. */
class TransitionRenderTest {
    private val ff = Ffmpeg.locate()
    private val dir = Files.createTempDirectory("ef-trans").toFile()

    private fun clip(name: String, color: String, seconds: Int): File {
        val out = File(dir, name)
        ff!!.run(ff.ffmpeg, listOf("-hide_banner", "-loglevel", "error", "-y", "-f", "lavfi", "-i", "color=c=$color:s=640x360:r=30:d=$seconds",
            "-f", "lavfi", "-i", "sine=frequency=440:sample_rate=48000:duration=$seconds",
            "-c:v", "mpeg4", "-q:v", "3", "-pix_fmt", "yuv420p", "-c:a", "aac", "-shortest", out.path))
        return out
    }

    private fun rgb(bytes: ByteArray, w: Int, h: Int, fx: Double, fy: Double): Triple<Int, Int, Int> {
        var r = 0; var g = 0; var b = 0; var n = 0
        val cx = (w * fx).toInt(); val cy = (h * fy).toInt()
        for (y in cy - 2..cy + 2) for (x in cx - 2..cx + 2) {
            val i = (y * w + x) * 4
            b += bytes[i].toInt() and 255; g += bytes[i + 1].toInt() and 255; r += bytes[i + 2].toInt() and 255; n++
        }
        return Triple(r / n, g / n, b / n)
    }

    @Test fun dissolveDipAndSlideRenderAcrossTheCut() {
        assumeTrue("ffmpeg not on PATH", ff != null)
        val store = MediaStore(File(dir, "media"))
        val ws = Workspace("pc")
        val id = ws.createProject("Transitions", Canvas.Landscape)
        val e = ws.editor(id)
        val main = e.snapshot().tracks.first { it.kind == TrackKind.VIDEO }.id
        fun import(f: File): String {
            val pr = ff!!.probe(f)
            return e.addMedia(f.name, MediaKind.VIDEO, pr.durationUs, pr.width, pr.height, store.register(f), f.length())
        }
        // Red has a second of spare footage after its end; blue has none before its start (its first frame is held).
        val red = import(clip("red.mp4", "red", 3))
        val blue = import(clip("blue.mp4", "blue", 2))
        val a = e.addClip(main, 0, 2_000_000, mediaId = red, name = "Red")
        e.addClip(main, 2_000_000, 2_000_000, mediaId = blue, name = "Blue")

        val engine = DesktopMediaEngine(ff!!, store, File(dir, "out"))
        try {
            fun at(us: Long, fx: Double = 0.5) = engine.renderFrameBgra(e.snapshot(), us).let { (s, f) -> rgb(f, s.first, s.second, fx, 0.5) }

            e.setTransition(a, Transition(TransitionKind.DISSOLVE, 1_000_000))
            val early = at(1_600_000); val mid = at(2_000_000); val late = at(2_400_000)
            assertTrue("mostly red early in the dissolve: $early", early.first > 170 && early.third < 90)
            assertTrue("half and half at the cut: $mid", mid.first in 80..180 && mid.third in 80..180)
            assertTrue("mostly blue late in the dissolve: $late", late.third > 170 && late.first < 90)

            e.setTransition(a, Transition(TransitionKind.BLACK, 1_000_000))
            val dark = at(2_000_000); val dim = at(1_750_000)
            assertTrue("black at the cut: $dark", dark.first < 40 && dark.third < 40)
            assertTrue("dimmed red on the way down: $dim", dim.first in 60..200 && dim.third < 50)

            e.setTransition(a, Transition(TransitionKind.SLIDE, 1_000_000))
            val left = at(2_000_000, 0.25); val right = at(2_000_000, 0.75)
            assertTrue("red sliding out on the left: $left", left.first > 200 && left.third < 60)
            assertTrue("blue sliding in on the right: $right", right.third > 200 && right.first < 60)

            // A clip that has no footage past the cut holds its last frame: a frame rendered on its own there still shows it.
            val short = import(clip("green.mp4", "lime", 2))
            val g = e.addClip(main, 4_000_000, 2_000_000, mediaId = short, name = "Green")
            val r2 = e.addClip(main, 6_000_000, 2_000_000, mediaId = red, name = "Red again")
            e.setTransition(g, Transition(TransitionKind.DISSOLVE, 1_000_000))
            val held = at(6_100_000) // 60% red, 40% held green
            assertTrue("held green mixed with red: $held", held.second > 50 && held.first > 50)
            e.deleteClip(g); e.deleteClip(r2)

            // The export keeps the timeline's length: the transition overlaps the clips, it doesn't add time.
            e.setTransition(a, Transition(TransitionKind.DISSOLVE, 1_000_000))
            engine.startExport(e.snapshot())
            val end = System.currentTimeMillis() + 120_000
            while (engine.export.value?.running != false) { check(System.currentTimeMillis() < end) { "export timed out" }; Thread.sleep(100) }
            val st = engine.export.value!!
            assertEquals(null, st.error)
            val probe = ff.probe(File(st.outputPath!!))
            assertTrue("duration ${probe.durationUs}", probe.durationUs in 3_800_000..4_300_000)
            assertTrue(probe.hasAudio)
        } finally {
            engine.close()
            dir.deleteRecursively()
        }
    }
}
