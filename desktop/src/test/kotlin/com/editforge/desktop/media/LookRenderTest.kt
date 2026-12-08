package com.editforge.desktop.media

import com.editforge.core.Workspace
import com.editforge.core.media.MediaStore
import com.editforge.core.model.Adjust
import com.editforge.core.model.Canvas
import com.editforge.core.model.ChromaKey
import com.editforge.core.model.EffectKind
import com.editforge.core.model.FilterPreset
import com.editforge.core.model.Look
import com.editforge.core.model.MediaKind
import com.editforge.core.model.Transform
import com.editforge.core.model.TrackKind
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import kotlin.math.abs
import kotlin.math.sqrt

/** Filters, adjustments and effects, checked on rendered pixels against the shared maths in [Look]. */
class LookRenderTest {
    private val ff = Ffmpeg.locate()

    @Test fun filtersAdjustmentsAndEffects() {
        assumeTrue("ffmpeg not on PATH", ff != null)
        val dir = Files.createTempDirectory("ef-look").toFile()
        val store = MediaStore(File(dir, "media"))
        val ws = Workspace("pc")
        val e = ws.editor(ws.createProject("Looks", Canvas.Landscape))
        fun file(name: String, vararg args: String) = File(dir, name).also {
            ff!!.run(ff.ffmpeg, listOf("-hide_banner", "-loglevel", "error", "-y") + args + it.path)
        }
        fun import(f: File): String { val p = ff!!.probe(f); return e.addMedia(f.name, MediaKind.VIDEO, p.durationUs, p.width, p.height, store.register(f), f.length()) }
        fun solid(name: String, color: String) = import(file(name, "-f", "lavfi", "-i", "color=c=$color:s=1280x720:r=30:d=2", "-c:v", "mpeg4", "-q:v", "1", "-pix_fmt", "yuv420p"))
        val main = e.snapshot().mainTrack!!.id
        val orange = e.addClip(main, 0, 2_000_000, mediaId = solid("orange.mp4", "0xCC8033"))
        val grey = e.addClip(main, 2_000_000, 2_000_000, mediaId = solid("grey.mp4", "0x808080"))
        val halves = e.addClip(main, 4_000_000, 2_000_000, mediaId = import(file("halves.mp4", "-f", "lavfi", "-i", "color=c=red:s=1280x720:r=30:d=2",
            "-f", "lavfi", "-i", "color=c=blue:s=640x720:r=30:d=2", "-filter_complex", "[0][1]overlay=x=640:y=0", "-c:v", "mpeg4", "-q:v", "1", "-pix_fmt", "yuv420p")))
        val engine = DesktopMediaEngine(ff!!, store, File(dir, "out"))
        try {
            var w = 0; var h = 0
            // The preview size; positions below are fractions of it, effect sizes are relative too.
            fun frame(atUs: Long): ByteArray { val (size, px) = engine.renderFrameBgra(e.snapshot(), atUs); w = size.first; h = size.second; return px }
            fun x(f: Double) = (f * w).toInt()
            fun y(f: Double) = (f * h).toInt()
            fun rgb(px: ByteArray, x: Int, y: Int): IntArray { val i = (y * w + x) * 4; return intArrayOf(px[i + 2].toInt() and 255, px[i + 1].toInt() and 255, px[i].toInt() and 255) }
            fun near(what: String, want: DoubleArray, got: IntArray, tol: Int = 12) =
                assertTrue("$what: want ${want.map { (it * 255).toInt() }} got ${got.toList()}", (0..2).all { abs(want[it] * 255 - got[it]) <= tol })
            val src = frame(1_000_000).let { rgb(it, x(0.5), y(0.5)) }.map { it / 255.0 }

            // Colour: the rendered pixel is what Look.color() says, so the .cube is read the right way round.
            for (look in listOf(Look(FilterPreset.VIVID), Look(FilterPreset.WARM), Look(FilterPreset.TEAL_ORANGE, 0.6, Adjust(exposure = -0.3, tint = 0.4)))) {
                e.setLook(orange, look)
                near("${look.filter}", look.color(src[0], src[1], src[2]), frame(1_000_000).let { rgb(it, x(0.5), y(0.5)) })
            }

            // Vignette: the centre keeps its brightness, a corner falls off as Look.vignetteFactor says.
            e.setLook(grey, Look(adjust = Adjust(vignette = 1.0)))
            frame(3_000_000).let { p ->
                val c = rgb(p, x(0.5), y(0.5)); val k = rgb(p, x(1 / 48.0), y(1 / 27.0))
                assertTrue("centre ${c.toList()}", abs(c[1] - 128) <= 6)
                val want = 128 * Look.vignetteFactor(1.0, x(1 / 48.0).toDouble(), y(1 / 27.0).toDouble(), w.toDouble(), h.toDouble())
                assertTrue("corner ${k.toList()} want $want", abs(k[1] - want) <= 10)
            }

            // Grain: a flat grey area gets noisy, and stays grey on average.
            fun spread(p: ByteArray): Pair<Double, Double> {
                val v = (0 until 60).flatMap { y -> (0 until 60).map { x -> rgb(p, x(0.47) + x, y(0.46) + y)[1].toDouble() } }
                val m = v.average(); return m to sqrt(v.sumOf { (it - m) * (it - m) } / v.size)
            }
            e.setLook(grey, Look.NONE)
            val flat = spread(frame(3_000_000))
            e.setLook(grey, Look.NONE.withEffect(EffectKind.GRAIN, 0.6))
            val grainy = spread(frame(3_000_000))
            assertTrue("grain $flat → $grainy", grainy.second > flat.second + 4 && abs(grainy.first - flat.first) < 4)

            // Mirror: the right half shows the left (red) half.
            e.setLook(halves, Look.NONE.withEffect(EffectKind.MIRROR, 1.0))
            frame(5_000_000).let { p -> val r = rgb(p, x(0.94), y(0.5)); assertTrue("mirror ${r.toList()}", r[0] > 200 && r[2] < 60) }

            // Blur softens the red/blue edge; pixelate and RGB split change it too.
            e.setLook(halves, Look.NONE)
            val sharp = frame(5_000_000).let { rgb(it, w / 2 - w / 320, y(0.5)) }
            e.setLook(halves, Look.NONE.withEffect(EffectKind.BLUR, 0.5))
            val soft = frame(5_000_000).let { rgb(it, w / 2 - w / 320, y(0.5)) }
            assertTrue("blur ${sharp.toList()} → ${soft.toList()}", sharp[2] < 20 && soft[2] > 50)

            // Everything at once on a keyed, moved overlay: the keyed-out area stays see-through
            // (every step keeps alpha), so the graded orange below still shows.
            val all = Look(FilterPreset.NOIR, 0.8, Adjust(contrast = 0.3, vignette = 0.7, sharpen = 0.6))
                .let { l -> EffectKind.entries.fold(l) { acc, k -> acc.withEffect(k, k.defaultAmount) } }
            e.setLook(orange, Look(FilterPreset.WARM))
            val below = frame(1_000_000).let { rgb(it, x(0.5), y(0.28)) }
            val overlayTrack = e.addTrack(TrackKind.OVERLAY)
            val green = e.addClip(overlayTrack, 0, 2_000_000, mediaId = solid("green.mp4", "0x00FF00"))
            e.setChroma(green, ChromaKey(0x00FF00))
            e.setPlacementAt(green, 0, Transform(scale = 0.9), 1.0)
            e.setLook(green, all)
            val through = frame(1_000_000).let { rgb(it, x(0.5), y(0.28)) }
            assertTrue("keyed overlay with a look stays clear: ${below.toList()} vs ${through.toList()}", (0..2).all { abs(below[it] - through[it]) <= 14 })
            // The same look on the main track, unkeyed, renders too (fitted path), and the whole thing exports.
            e.setLook(halves, all)
            frame(5_000_000)

            engine.startExport(e.snapshot())
            val end = System.currentTimeMillis() + 180_000
            while (engine.export.value?.running != false) { check(System.currentTimeMillis() < end) { "export timed out" }; Thread.sleep(100) }
            assertTrue("export error ${engine.export.value!!.error}", engine.export.value!!.error == null)
        } finally {
            engine.close()
            dir.deleteRecursively()
        }
    }

    @Test fun sidewaysPhoneVideoIsProbedUpright() {
        assumeTrue("ffmpeg not on PATH", ff != null)
        val dir = Files.createTempDirectory("ef-rot").toFile()
        try {
            val plain = File(dir, "plain.mp4"); val rot = File(dir, "rot.mp4")
            ff!!.run(ff.ffmpeg, listOf("-hide_banner", "-loglevel", "error", "-y", "-f", "lavfi", "-i", "color=c=gray:s=320x240:r=30:d=1", "-c:v", "mpeg4", plain.path))
            ff.run(ff.ffmpeg, listOf("-hide_banner", "-loglevel", "error", "-y", "-display_rotation", "90", "-i", plain.path, "-c", "copy", rot.path))
            val p = ff.probe(rot)
            assertTrue("${p.width}x${p.height}", p.width == 240 && p.height == 320)
            val q = ff.probe(plain)
            assertTrue("${q.width}x${q.height}", q.width == 320 && q.height == 240)
        } finally { dir.deleteRecursively() }
    }
}
