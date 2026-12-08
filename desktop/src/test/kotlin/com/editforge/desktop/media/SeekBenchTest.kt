package com.editforge.desktop.media

import com.editforge.core.Workspace
import com.editforge.core.media.MediaStore
import com.editforge.core.model.Canvas
import com.editforge.core.model.MediaKind
import com.editforge.core.model.Transform
import com.editforge.core.model.TrackKind
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class SeekBenchTest {
    /** CPU time used by finished child processes (ms), from /proc. */
    private fun cpu(): Double {
        val f = java.io.File("/proc/self/stat").readText().substringAfterLast(')').trim().split(" ")
        val tck = 100.0
        return (f[13].toLong() + f[14].toLong() + f[15].toLong() + f[16].toLong()) * 1000 / tck
    }

    @Test fun bench() {
        assumeTrue(System.getProperty("editforge.bench") == "true")
        val ff = Ffmpeg.locate()!!
        val dir = Files.createTempDirectory("ef-bench").toFile()
        val store = MediaStore(File(dir, "media"))
        val ws = Workspace("pc")
        val e = ws.editor(ws.createProject("B", Canvas.Landscape))
        val f = File(dir, "v.mp4")
        // Phone-like: 1080p H.264, 1 s GOP, 20 s.
        ff.run(ff.ffmpeg, listOf("-hide_banner", "-loglevel", "error", "-y", "-f", "lavfi", "-i", "testsrc2=s=1920x1080:r=30:d=20",
            "-c:v", "libx264", "-g", "30", "-pix_fmt", "yuv420p", f.path), 300)
        val pr = ff.probe(f)
        val m = e.addMedia(f.name, MediaKind.VIDEO, pr.durationUs, pr.width, pr.height, store.register(f), f.length())
        e.addClip(e.snapshot().mainTrack!!.id, 0, 20_000_000, mediaId = m)
        val engine = DesktopMediaEngine(ff, store, File(dir, "out"))
        for (th in listOf(0, 4, 2, 1)) {
            engine.stillThreads = th
            val cpu0 = cpu()
            engine.renderFrameBgra(e.snapshot(), 500_000)
            val ts = (1..8).map { i -> val t0 = System.nanoTime(); engine.renderFrameBgra(e.snapshot(), i * 2_000_000L + 433_000); (System.nanoTime() - t0) / 1e6 }
            println("BENCH threads=$th: median ${ts.sorted()[4].toInt()} ms, CPU ${((cpu() - cpu0) / 9).toInt()} ms per frame")
        }
        engine.stillThreads = 2
        run {
            val ts = (1..8).map { i -> val t0 = System.nanoTime(); engine.renderFrameBgra(e.snapshot(), i * 2_000_000L + 933_000, rough = true); (System.nanoTime() - t0) / 1e6 }
            println("BENCH rough (keyframe) frames: median ${ts.sorted()[4].toInt()} ms")
        }
        fun time(label: String) {
            engine.renderFrameBgra(e.snapshot(), 500_000)
            val ts = (1..8).map { i -> val t0 = System.nanoTime(); engine.renderFrameBgra(e.snapshot(), i * 2_000_000L + 433_000); (System.nanoTime() - t0) / 1e6 }
            println("BENCH $label: median ${ts.sorted()[4].toInt()} ms, all ${ts.map { it.toInt() }}")
        }
        time("plain clip")
        val track = e.snapshot().tracks.first { it.kind == TrackKind.TEXT }.id
        val c = e.addClip(track, 0, 20_000_000, text = "Hello")
        time("plus centred text")
        e.setTransform(c, Transform(dx = 0.1))
        time("plus moved text")
        val c2 = e.addClip(e.addTrack(TrackKind.OVERLAY), 0, 20_000_000, mediaId = m)
        e.setTransform(c2, Transform(scale = 0.4, dx = 0.2))
        time("plus moved overlay video")
        engine.close(); dir.deleteRecursively()
    }
}
