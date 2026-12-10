package com.editforge.desktop.media

import com.editforge.core.model.Canvas
import com.editforge.core.model.TrackKind
import com.editforge.desktop.DesktopApp
import com.editforge.ui.ExportQuality
import com.editforge.ui.ExportSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** Real FFmpeg: export choices, sound fades and freeze frames. */
class FinishingRenderTest {
    private val ff = Ffmpeg.locate()

    private fun redThenBlue(dir: File): File {
        val out = File(dir, "RedBlue.mp4")
        ff!!.run(ff.ffmpeg, listOf("-hide_banner", "-loglevel", "error", "-y",
            "-f", "lavfi", "-i", "color=c=red:s=320x180:r=30:d=1", "-f", "lavfi", "-i", "color=c=blue:s=320x180:r=30:d=1",
            "-f", "lavfi", "-i", "sine=frequency=440:sample_rate=48000:duration=2",
            "-filter_complex", "[0:v][1:v]concat=n=2:v=1:a=0[v]", "-map", "[v]", "-map", "2:a",
            "-c:v", "mpeg4", "-q:v", "3", "-pix_fmt", "yuv420p", "-c:a", "aac", "-shortest", out.path))
        return out
    }

    private fun waitExport(engine: DesktopMediaEngine): File {
        val end = System.currentTimeMillis() + 120_000
        while (engine.export.value?.running != false) { check(System.currentTimeMillis() < end) { "export timed out" }; Thread.sleep(100) }
        val st = engine.export.value!!
        assertEquals(null, st.error)
        engine.dismissExport()
        return File(st.outputPath!!)
    }

    /** Peak level (0–1) of the sound between [fromS] and [toS] seconds. */
    private fun peak(file: File, fromS: Double, toS: Double): Double {
        val pcm = ff!!.run(ff.ffmpeg, listOf("-hide_banner", "-loglevel", "error", "-ss", "$fromS", "-t", "${toS - fromS}", "-i", file.path,
            "-ac", "1", "-f", "s16le", "-"))
        var m = 0
        for (i in 0 until pcm.size / 2) m = maxOf(m, kotlin.math.abs((pcm[2 * i].toInt() and 255) or (pcm[2 * i + 1].toInt() shl 8)))
        return m / 32768.0
    }

    @Test fun exportChoicesFadesAndFreezeFrame() {
        assumeTrue("ffmpeg not on PATH", ff != null)
        val dir = Files.createTempDirectory("ef-finish").toFile()
        val out = File(dir, "out")
        DesktopApp(File(dir, "app"), listen = false).use { app ->
            val id = app.workspace.createProject("Finish", Canvas.Landscape)
            val e = app.workspace.editor(id)
            val main = e.snapshot().mainTrack!!.id
            app.import(id, main, 0, redThenBlue(dir))
            val clip = e.snapshot().track(main)!!.clips.single()
            val engine = DesktopMediaEngine(ff!!, app.media, out)
            try {
                // 720p at 24 fps, smaller file.
                engine.startExport(e.snapshot(), ExportSettings(shortSide = 720, fps = 24, quality = ExportQuality.SMALL))
                val small = ff.probe(waitExport(engine))
                assertEquals(1280 to 720, small.width to small.height)

                // Sound only, with a 1 s fade in: quiet at the start, full by the middle.
                e.setAudioFades(clip.id, 1_000_000, 0)
                val m4a = waitExport(engine.also { it.startExport(e.snapshot(), ExportSettings(audioOnly = true)) })
                assertTrue(m4a.name.endsWith(".m4a"))
                val p = ff.probe(m4a)
                assertTrue("has sound", p.hasAudio); assertEquals(0, p.width)
                val start = peak(m4a, 0.0, 0.1); val mid = peak(m4a, 1.2, 1.5)
                assertTrue("faded in: start $start, middle $mid", start < mid * 0.3 && mid > 0.05)

                // Freeze at 1.5 s (blue): a 3 s still, the rest of the clip after it.
                val still = app.freezeFrame(id, clip.id, 1_500_000)!!
                val clips = e.snapshot().track(main)!!.clips.sortedBy { it.startUs }
                assertEquals(listOf(0L, 1_500_000L, 4_500_000L), clips.map { it.startUs })
                assertEquals(still, clips[1].id)
                fun rgb(us: Long) = engine.renderFrameBgra(e.snapshot(), us).let { (s, f) ->
                    val i = (s.second / 2 * s.first + s.first / 2) * 4
                    Triple(f[i + 2].toInt() and 255, f[i + 1].toInt() and 255, f[i].toInt() and 255)
                }
                val r = rgb(500_000); val held = rgb(3_000_000); val after = rgb(4_700_000)
                assertTrue("red before: $r", r.first > 200 && r.third < 60)
                assertTrue("blue held: $held", held.third > 200 && held.first < 60)
                assertTrue("blue after: $after", after.third > 200 && after.first < 60)
                assertEquals(5_000_000L, e.snapshot().durationUs)
            } finally {
                engine.close()
            }
        }
        dir.deleteRecursively()
    }
}
