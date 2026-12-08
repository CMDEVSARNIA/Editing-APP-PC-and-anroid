package com.editforge.desktop.media

import com.editforge.core.Workspace
import com.editforge.core.media.MediaStore
import com.editforge.core.model.AnimIn
import com.editforge.core.model.Animations
import com.editforge.core.model.Canvas
import com.editforge.core.model.MediaKind
import com.editforge.core.model.TextAlign
import com.editforge.core.model.TextFont
import com.editforge.core.model.TextStyle
import com.editforge.core.model.TrackKind
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** Text styles and animations through FFmpeg, checked on rendered pixels. */
class TextRenderTest {
    private val ff = Ffmpeg.locate()

    @Test fun stylesFontsAlignmentAndFadeIn() {
        assumeTrue("ffmpeg not on PATH", ff != null)
        val dir = Files.createTempDirectory("ef-text").toFile()
        val store = MediaStore(File(dir, "media"))
        val ws = Workspace("pc")
        val e = ws.editor(ws.createProject("Titles", Canvas.Landscape))
        val f = File(dir, "grey.mp4")
        ff!!.run(ff.ffmpeg, listOf("-hide_banner", "-loglevel", "error", "-y", "-f", "lavfi", "-i", "color=c=0x808080:s=1280x720:r=30:d=3",
            "-c:v", "mpeg4", "-q:v", "2", "-pix_fmt", "yuv420p", f.path))
        val pr = ff.probe(f)
        val m = e.addMedia(f.name, MediaKind.VIDEO, pr.durationUs, pr.width, pr.height, store.register(f), f.length())
        e.addClip(e.snapshot().mainTrack!!.id, 0, 3_000_000, mediaId = m)
        val track = e.snapshot().tracks.first { it.kind == TrackKind.TEXT }.id
        val c = e.addClip(track, 0, 3_000_000, text = "WWWWWW")
        val engine = DesktopMediaEngine(ff, store, File(dir, "out"))
        try {
            data class Stats(val n: Int, val minX: Int, val maxX: Int, val cx: Double, val mean: Triple<Double, Double, Double>)
            /** Pixels in the caption band that differ clearly from the grey background. */
            fun stats(t: Long, test: (Int, Int, Int) -> Boolean): Stats {
                val (size, px) = engine.renderFrameBgra(e.snapshot(), t)
                val (w, h) = size
                var n = 0; var minX = w; var maxX = 0; var sx = 0.0; var r = 0.0; var g = 0.0; var b = 0.0
                for (y in (h * 0.55).toInt() until (h * 0.9).toInt()) for (x in 0 until w) {
                    val i = (y * w + x) * 4
                    val R = px[i + 2].toInt() and 255; val G = px[i + 1].toInt() and 255; val B = px[i].toInt() and 255
                    if (test(R, G, B)) { n++; minX = minOf(minX, x); maxX = maxOf(maxX, x); sx += x; r += R; g += G; b += B }
                }
                return Stats(n, minX, maxX, if (n == 0) -1.0 else sx / n / w, Triple(r / n.coerceAtLeast(1), g / n.coerceAtLeast(1), b / n.coerceAtLeast(1)))
            }
            val white = { r: Int, g: Int, b: Int -> r > 235 && g > 235 && b > 235 }
            val clean = stats(1_000_000, white)
            assertTrue("default text drawn: ${clean.n}", clean.n > 500 && kotlin.math.abs(clean.cx - 0.5) < 0.03)

            // A condensed font draws the same word narrower.
            e.setTextStyle(c, TextStyle(TextFont.IMPACT))
            val impact = stats(1_000_000, white)
            assertTrue("Impact narrower: ${impact.maxX - impact.minX} vs ${clean.maxX - clean.minX}", (impact.maxX - impact.minX) < 0.85 * (clean.maxX - clean.minX))

            // Caption yellow.
            e.setTextStyle(c, TextStyle.PRESETS.first { it.first == "Caption" }.second)
            val yellow = stats(1_000_000) { r, g, b -> r > 220 && g > 190 && b < 120 }
            assertTrue("yellow text: ${yellow.n}", yellow.n > 500)

            // Label: a dark box around the text, wider than the letters.
            e.setTextStyle(c, TextStyle.PRESETS.first { it.first == "Label" }.second)
            val box = stats(1_000_000) { r, g, b -> r < 60 && g < 60 && b < 60 }
            val letters = stats(1_000_000, white)
            assertTrue("box ${box.minX}..${box.maxX} around letters ${letters.minX}..${letters.maxX}", box.n > 2000 && box.minX < letters.minX && box.maxX > letters.maxX)

            // Left aligned.
            e.setTextStyle(c, TextStyle(align = TextAlign.LEFT))
            assertTrue("left: ${stats(1_000_000, white).cx}", stats(1_000_000, white).cx < 0.35)

            // Fade in over 1 s: dim at first, full later (alpha set per frame).
            e.setTextStyle(c, TextStyle(outline = 0.0))
            e.setAnimations(c, Animations(AnimIn.FADE, 1_000_000))
            // At 0.25 s the text is a quarter opaque over grey: no fully white pixels yet.
            val early = stats(250_000, white).n
            val late = stats(2_000_000, white).n
            assertTrue("fading in: $early white pixels, then $late", early < 20 && late > 500)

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
