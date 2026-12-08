package com.editforge.desktop.media

import com.editforge.core.Workspace
import com.editforge.core.media.MediaStore
import com.editforge.core.model.Canvas
import com.editforge.core.model.MediaKind
import com.editforge.core.model.TrackKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** Real FFmpeg: builds a project from solid-colour clips and checks pixels and the exported file. */
class RenderTest {
    private val ff = Ffmpeg.locate()
    private val dir = Files.createTempDirectory("ef-render").toFile()

    private fun clip(name: String, color: String, seconds: Int, audio: Boolean): File {
        val out = File(dir, name)
        val args = mutableListOf("-hide_banner", "-loglevel", "error", "-y", "-f", "lavfi", "-i", "color=c=$color:s=640x360:r=30:d=$seconds")
        if (audio) args += listOf("-f", "lavfi", "-i", "sine=frequency=440:sample_rate=48000:duration=$seconds")
        args += listOf("-c:v", "mpeg4", "-q:v", "3", "-pix_fmt", "yuv420p")
        if (audio) args += listOf("-c:a", "aac", "-shortest")
        ff!!.run(ff.ffmpeg, args + out.path)
        return out
    }

    /** Average BGRA colour of a small patch around (fx, fy) (fractions of the frame). */
    private fun patch(bytes: ByteArray, w: Int, h: Int, fx: Double, fy: Double): Triple<Int, Int, Int> {
        var r = 0; var g = 0; var b = 0; var n = 0
        val cx = (w * fx).toInt(); val cy = (h * fy).toInt()
        for (y in cy - 2..cy + 2) for (x in cx - 2..cx + 2) {
            val i = (y * w + x) * 4
            b += bytes[i].toInt() and 255; g += bytes[i + 1].toInt() and 255; r += bytes[i + 2].toInt() and 255; n++
        }
        return Triple(r / n, g / n, b / n)
    }

    @Test fun previewFramesAndExportMatchTheTimeline() {
        assumeTrue("ffmpeg not on PATH", ff != null)
        val store = MediaStore(File(dir, "media"))
        val ws = Workspace("pc")
        val id = ws.createProject("Render test", Canvas.Landscape)
        val e = ws.editor(id)
        val p0 = e.snapshot()
        val main = p0.tracks.first { it.kind == TrackKind.VIDEO }.id
        val text = p0.tracks.first { it.kind == TrackKind.TEXT }.id
        fun import(f: File): String {
            val pr = ff!!.probe(f)
            return e.addMedia(f.name, MediaKind.VIDEO, pr.durationUs, pr.width, pr.height, store.register(f), f.length())
        }
        val red = import(clip("red.mp4", "red", 3, audio = true))
        val blue = import(clip("blue.mp4", "blue", 3, audio = false))
        e.addClip(main, 0, 2_000_000, mediaId = red, name = "Red")
        val b = e.addClip(main, 2_000_000, 3_000_000, mediaId = blue, name = "Blue")
        e.setSpeed(b, 2.0) // 3 s of blue at 2x = 1.5 s on the timeline
        e.addClip(text, 500_000, 1_000_000, name = "Title", text = "HELLO")
        val p = e.snapshot()
        assertEquals(3_500_000, p.durationUs)

        val engine = DesktopMediaEngine(ff!!, store, File(dir, "out"))
        try {
            val (s1, f1) = engine.renderFrameBgra(p, 1_000_000)
            val (w, h) = s1
            val c1 = patch(f1, w, h, 0.5, 0.3)
            assertTrue("red at 1s, got $c1", c1.first > 200 && c1.third < 60)
            // The title is drawn around 72% down: some near-white pixels there at 1 s.
            val row = (h * 0.72).toInt()
            val whiteish = (0 until w).count { x -> val i = (row * w + x) * 4; (f1[i].toInt() and 255) > 200 && (f1[i + 1].toInt() and 255) > 200 }
            assertTrue("title drawn ($whiteish px)", whiteish > 5)

            val (_, f2) = engine.renderFrameBgra(p, 3_000_000)
            val c2 = patch(f2, w, h, 0.5, 0.3)
            assertTrue("blue at 3s, got $c2", c2.third > 200 && c2.first < 60)

            engine.startExport(p)
            val end = System.currentTimeMillis() + 120_000
            while (engine.export.value?.running != false) { check(System.currentTimeMillis() < end) { "export timed out" }; Thread.sleep(100) }
            val st = engine.export.value!!
            assertEquals(null, st.error)
            val out = File(st.outputPath!!)
            val probe = ff.probe(out)
            assertTrue("duration ${probe.durationUs}", probe.durationUs in 3_300_000..3_800_000)
            assertEquals(1920, probe.width)
            assertTrue(probe.hasAudio)
            println("Exported with ${ff.h264Encoder}: ${out.length()} bytes")
        } finally {
            engine.close()
            dir.deleteRecursively()
        }
    }

    @Test fun missingMediaIsReported() {
        assumeTrue("ffmpeg not on PATH", ff != null)
        val ws = Workspace("pc")
        val id = ws.createProject("Missing")
        val e = ws.editor(id)
        val m = e.addMedia("Phone clip.mp4", MediaKind.VIDEO, 2_000_000, sha256 = "b".repeat(64), sizeBytes = 10)
        e.addClip(e.snapshot().tracks.first().id, 0, 2_000_000, mediaId = m)
        val engine = DesktopMediaEngine(ff!!, MediaStore(File(dir, "m2")), dir)
        assertEquals(1, engine.missing(e.snapshot()).size)
        engine.startExport(e.snapshot())
        assertTrue(engine.export.value!!.error!!.contains("Waiting"))
        engine.close()
    }
}
