package com.editforge.desktop.media

import com.editforge.core.Workspace
import com.editforge.core.media.MediaStore
import com.editforge.core.model.Canvas
import com.editforge.core.model.MediaKind
import com.editforge.core.model.TrackKind
import com.editforge.core.model.Transform
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** A red layer keyframed to slide right and fade, over grey, checked on rendered frames. */
class KeyframeRenderTest {
    private val ff = Ffmpeg.locate()

    @Test fun keyframedLayerMovesAndFades() {
        assumeTrue("ffmpeg not on PATH", ff != null)
        val dir = Files.createTempDirectory("ef-kf").toFile()
        val store = MediaStore(File(dir, "media"))
        val ws = Workspace("pc")
        val e = ws.editor(ws.createProject("Slide", Canvas.Landscape))
        fun file(name: String, vararg args: String) = File(dir, name).also {
            ff!!.run(ff.ffmpeg, listOf("-hide_banner", "-loglevel", "error", "-y") + args + listOf("-c:v", "mpeg4", "-q:v", "2", "-pix_fmt", "yuv420p", it.path))
        }
        fun import(f: File): String { val p = ff!!.probe(f); return e.addMedia(f.name, MediaKind.VIDEO, p.durationUs, p.width, p.height, store.register(f), f.length()) }
        val grey = import(file("grey.mp4", "-f", "lavfi", "-i", "color=c=0x404040:s=1280x720:r=30:d=3"))
        val red = import(file("red.mp4", "-f", "lavfi", "-i", "color=c=red:s=320x320:r=30:d=3"))
        e.addClip(e.snapshot().mainTrack!!.id, 0, 3_000_000, mediaId = grey)
        val over = e.addTrack(TrackKind.OVERLAY)
        val c = e.addClip(over, 0, 3_000_000, mediaId = red)
        e.setTransform(c, Transform(dx = -0.3, scale = 0.4))
        e.addKeyframe(c, 0)
        e.setPlacementAt(c, 2_000_000, Transform(dx = 0.3, scale = 0.4), 0.5)

        val engine = DesktopMediaEngine(ff!!, store, File(dir, "out"))
        try {
            fun redCentroid(t: Long): Pair<Double, Int> {
                val (size, px) = engine.renderFrameBgra(e.snapshot(), t)
                val (w, h) = size
                var sum = 0.0; var n = 0; var maxR = 0
                for (y in h / 3 until 2 * h / 3) for (x in 0 until w) {
                    val i = (y * w + x) * 4
                    val r = px[i + 2].toInt() and 255; val g = px[i + 1].toInt() and 255
                    if (r - g > 60) { sum += x.toDouble() / w; n++; maxR = maxOf(maxR, r) }
                }
                return (if (n == 0) -1.0 else sum / n) to maxR
            }
            val (x0, r0) = redCentroid(0)
            val (x1, _) = redCentroid(1_000_000)
            val (x2, r2) = redCentroid(2_500_000)
            assertTrue("starts left: $x0", kotlin.math.abs(x0 - 0.2) < 0.03)
            assertTrue("eased middle: $x1", kotlin.math.abs(x1 - 0.5) < 0.03)
            assertTrue("ends right: $x2", kotlin.math.abs(x2 - 0.8) < 0.03)
            assertTrue("opaque at first: $r0", r0 > 230)
            // Half see-through over grey 0x40: about (255 + 64) / 2.
            assertTrue("half faded at the end: $r2", r2 in 140..180)

            engine.startExport(e.snapshot())
            val end = System.currentTimeMillis() + 120_000
            while (engine.export.value?.running != false) { check(System.currentTimeMillis() < end) { "export timed out" }; Thread.sleep(100) }
            assertTrue("export error ${engine.export.value!!.error}", engine.export.value!!.error == null)
        } finally {
            engine.close()
            dir.deleteRecursively()
        }
    }
}
