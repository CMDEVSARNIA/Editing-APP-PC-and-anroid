package com.editforge.desktop.media

import com.editforge.core.Workspace
import com.editforge.core.media.MediaStore
import com.editforge.core.model.Canvas
import com.editforge.core.model.Editor
import com.editforge.core.model.MediaKind
import com.editforge.core.model.TrackKind
import com.editforge.core.model.Transform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** Several video, text and audio tracks, a changed ratio, and the export at that ratio. */
class TracksExportTest {
    private val ff = Ffmpeg.locate()

    @Test fun manyTracksExportAtTheChosenRatio() {
        assumeTrue("ffmpeg not on PATH", ff != null)
        val dir = Files.createTempDirectory("ef-tracks").toFile()
        val store = MediaStore(File(dir, "media"))
        val ws = Workspace("pc")
        val e = ws.editor(ws.createProject("Layers", Canvas.Landscape))
        fun file(name: String, vararg args: String) = File(dir, name).also {
            ff!!.run(ff.ffmpeg, listOf("-hide_banner", "-loglevel", "error", "-y") + args + it.path)
        }
        fun import(f: File, kind: MediaKind): String { val p = ff!!.probe(f); return e.addMedia(f.name, kind, p.durationUs, p.width, p.height, store.register(f), f.length()) }
        val video = listOf("-c:v", "mpeg4", "-q:v", "3", "-pix_fmt", "yuv420p")
        val grey = import(file("grey.mp4", "-f", "lavfi", "-i", "color=c=0x404040:s=1280x720:r=30:d=3", *video.toTypedArray()), MediaKind.VIDEO)
        val red = import(file("red.mp4", "-f", "lavfi", "-i", "color=c=red:s=400x400:r=30:d=3", *video.toTypedArray()), MediaKind.VIDEO)
        val blue = import(file("blue.mp4", "-f", "lavfi", "-i", "color=c=blue:s=400x400:r=30:d=3", *video.toTypedArray()), MediaKind.VIDEO)
        val tone = listOf("-c:a", "aac", "-b:a", "96k")
        val low = import(file("low.m4a", "-f", "lavfi", "-i", "sine=f=220:d=3", *tone.toTypedArray()), MediaKind.AUDIO)
        val high = import(file("high.m4a", "-f", "lavfi", "-i", "sine=f=880:d=3", *tone.toTypedArray()), MediaKind.AUDIO)

        val main = e.snapshot().mainTrack!!.id
        e.addClip(main, 0, 3_000_000, mediaId = grey)
        // Two layers at the same time: the second lands on a new layer, left and right of centre.
        val l1 = e.laneForImport(Editor.NEW_LAYER, MediaKind.VIDEO, 0, 3_000_000)
        val c1 = e.addClip(l1, 0, 3_000_000, mediaId = red)
        val l2 = e.laneForImport(l1, MediaKind.VIDEO, 0, 3_000_000)
        val c2 = e.addClip(l2, 0, 3_000_000, mediaId = blue)
        e.setTransform(c1, Transform(dx = -0.25, scale = 0.4)); e.setTransform(c2, Transform(dx = 0.25, scale = 0.4))
        // Two text tracks and two music tracks, all at once.
        e.addClip(e.laneFor(TrackKind.TEXT, 0, 3_000_000), 0, 3_000_000, text = "TOP")
        e.addClip(e.laneFor(TrackKind.TEXT, 0, 3_000_000), 0, 3_000_000, text = "SECOND")
        e.addClip(e.laneForImport(main, MediaKind.AUDIO, 0, 3_000_000), 0, 3_000_000, mediaId = low)
        e.addClip(e.laneForImport(main, MediaKind.AUDIO, 0, 3_000_000), 0, 3_000_000, mediaId = high)
        val p = e.snapshot()
        assertEquals(2, p.tracks.count { it.kind == TrackKind.TEXT })
        assertEquals(2, p.tracks.count { it.kind == TrackKind.AUDIO && it.clips.isNotEmpty() })
        assertEquals(3, p.tracks.count { it.visual })

        e.setAspect(4, 5)
        val engine = DesktopMediaEngine(ff!!, store, File(dir, "out"))
        try {
            fun px(bytes: ByteArray, w: Int, x: Int, y: Int): Triple<Int, Int, Int> {
                val i = (y * w + x) * 4
                return Triple(bytes[i + 2].toInt() and 255, bytes[i + 1].toInt() and 255, bytes[i].toInt() and 255)
            }
            val (size, frame) = engine.renderFrameBgra(e.snapshot(), 1_000_000)
            val (w, h) = size
            assertEquals(4.0 / 5, w.toDouble() / h, 0.01)
            val left = px(frame, w, w / 4, h / 2); val right = px(frame, w, 3 * w / 4, h / 2)
            assertTrue("red layer on the left, got $left", left.first > 200 && left.third < 60)
            assertTrue("blue layer on the right, got $right", right.third > 200 && right.first < 60)
            // Hiding a layer track removes it from the picture.
            e.setTrackHidden(l2, true)
            val (_, hidden) = engine.renderFrameBgra(e.snapshot(), 1_000_000)
            val gone = px(hidden, w, 3 * w / 4, h / 2)
            assertTrue("hidden layer not drawn, got $gone", gone.third < 120)
            e.setTrackHidden(l2, false)

            engine.startExport(e.snapshot())
            val end = System.currentTimeMillis() + 120_000
            while (engine.export.value?.running != false) { check(System.currentTimeMillis() < end) { "export timed out" }; Thread.sleep(100) }
            val st = engine.export.value!!
            assertTrue("export error ${st.error}", st.error == null)
            val out = ff.probe(File(st.outputPath!!))
            assertEquals(1080, out.width); assertEquals(1350, out.height)
            // Both tones are in the mix.
            val pcm = File(dir, "mix.raw")
            ff.run(ff.ffmpeg, listOf("-hide_banner", "-loglevel", "error", "-y", "-i", st.outputPath!!, "-ac", "1", "-ar", "8000", "-f", "s16le", pcm.path))
            val s = pcm.readBytes().let { b -> ShortArray(b.size / 2) { ((b[it * 2 + 1].toInt() shl 8) or (b[it * 2].toInt() and 255)).toShort() } }
            fun power(f: Double): Double {
                var re = 0.0; var im = 0.0
                val n = minOf(s.size, 8000)
                for (i in 4000 until 4000 + n.coerceAtMost(s.size - 4000)) { val a = 2 * Math.PI * f * i / 8000; re += s[i] * kotlin.math.cos(a); im += s[i] * kotlin.math.sin(a) }
                return kotlin.math.hypot(re, im)
            }
            val p220 = power(220.0); val p880 = power(880.0); val p500 = power(500.0)
            assertTrue("220 Hz $p220 vs noise $p500", p220 > 20 * p500)
            assertTrue("880 Hz $p880 vs noise $p500", p880 > 20 * p500)
        } finally {
            engine.close()
            dir.deleteRecursively()
        }
    }
}
