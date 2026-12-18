package com.editforge.desktop.media

import com.editforge.core.Workspace
import com.editforge.core.media.MediaStore
import com.editforge.core.model.Canvas
import com.editforge.core.model.EffectKind
import com.editforge.core.model.MediaKind
import com.editforge.core.model.Overlays
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import kotlin.math.abs

/**
 * Real FFmpeg: overlay effects (snow, sparkles, hearts, fireworks, lightning) on the Effects track come
 * out as [Overlays.Painter] draws them, laid over the picture, only in their clip's time.
 */
class OverlayRenderTest {
    private val ff = Ffmpeg.locate()

    @Test fun overlaysAreDrawnOverThePicture() {
        assumeTrue("ffmpeg not on PATH", ff != null)
        val dir = Files.createTempDirectory("ef-ov").toFile()
        val store = MediaStore(File(dir, "media"))
        val ws = Workspace("pc")
        val e = ws.editor(ws.createProject("Overlays", Canvas.Landscape))
        val src = File(dir, "blue.mp4")
        ff!!.run(ff.ffmpeg, listOf("-hide_banner", "-loglevel", "error", "-y", "-f", "lavfi", "-i", "color=c=0x2040C0:s=640x360:r=30:d=6",
            "-c:v", "mpeg4", "-q:v", "2", "-pix_fmt", "yuv420p", src.path))
        val media = ff.probe(src).let { pr -> e.addMedia(src.name, MediaKind.VIDEO, pr.durationUs, pr.width, pr.height, store.register(src), src.length()) }
        e.addClip(e.snapshot().mainTrack!!.id, 0, 6_000_000, mediaId = media)
        val engine = DesktopMediaEngine(ff, store, File(dir, "out"))
        try {
            val plain = engine.renderFrameBgra(e.snapshot(), 2_000_000).second
            val cases = listOf(EffectKind.SNOW to 0.6, EffectKind.SPARKLE to 1.4, EffectKind.HEARTS to 2.5, EffectKind.FIREWORKS to 3.3, EffectKind.LIGHTNING to 4.105)
            for ((i, c) in cases.withIndex()) e.addEffect(c.first, i * 1_000_000L, 1_000_000)
            for ((i, c) in cases.withIndex()) {
                val (kind, at) = c
                val (size, got) = engine.renderFrameBgra(e.snapshot(), (at * 1_000_000).toLong())
                val (w, h) = size
                val ov = Overlays.Painter(w, h).frame(kind, kind.defaultAmount, at - i)
                // Where the overlay is mostly opaque, the frame is the overlay laid over the plain picture.
                var n = 0; var off = 0.0; var moved = 0.0
                for (p in 0 until w * h) {
                    val a = (ov[p * 4 + 3].toInt() and 255) / 255.0
                    if (a < 0.6) continue
                    n++
                    for (k in 0..2) {
                        val under = plain[p * 4 + 2 - k].toInt() and 255 // BGRA
                        val want = (ov[p * 4 + k].toInt() and 255) * a + under * (1 - a)
                        val have = got[p * 4 + 2 - k].toInt() and 255
                        off += abs(have - want); moved += abs(have - under)
                    }
                }
                assertTrue("${kind.label} draws ($n px)", n > 20)
                assertTrue("${kind.label} is drawn as Overlays draws it: ${off / n / 3} off, ${moved / n / 3} from plain", off / n / 3 < 14 && moved / n / 3 > 40)
            }
            // Outside the overlay's time, nothing: 5.5 s has no effect.
            val after = engine.renderFrameBgra(e.snapshot(), 5_500_000).second
            assertEquals(0.0, (0 until after.size step 37).map { abs((after[it].toInt() and 255) - (plain[it].toInt() and 255)) }.average(), 2.0)

            engine.startExport(e.snapshot())
            val end = System.currentTimeMillis() + 180_000
            while (engine.export.value?.running != false) { check(System.currentTimeMillis() < end) { "export timed out" }; Thread.sleep(100) }
            assertEquals(null, engine.export.value!!.error)
            assertTrue(ff.probe(File(engine.export.value!!.outputPath!!)).durationUs in 5_800_000..6_300_000)
        } finally {
            engine.close()
            dir.deleteRecursively()
        }
    }
}
