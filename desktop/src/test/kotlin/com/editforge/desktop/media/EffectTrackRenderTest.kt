package com.editforge.desktop.media

import com.editforge.core.Workspace
import com.editforge.core.media.MediaStore
import com.editforge.core.model.Canvas
import com.editforge.core.model.EffectKind
import com.editforge.core.model.Look
import com.editforge.core.model.MediaKind
import com.editforge.core.model.TrackKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** Real FFmpeg: effect tracks over everything beneath, and each moving effect doing what it says when it says. */
class EffectTrackRenderTest {
    private val ff = Ffmpeg.locate()

    private fun diff(a: ByteArray, b: ByteArray): Double {
        var s = 0L; var n = 0
        var i = 0
        while (i + 2 < minOf(a.size, b.size)) { for (k in 0..2) s += kotlin.math.abs((a[i + k].toInt() and 255) - (b[i + k].toInt() and 255)); n += 3; i += 4 * 7 }
        return s.toDouble() / n
    }
    private fun mean(a: ByteArray, ch: Int): Double { var s = 0L; var n = 0; var i = ch; while (i < a.size) { s += a[i].toInt() and 255; n++; i += 4 * 5 }; return s.toDouble() / n }

    @Test fun movingEffectsOnAnEffectTrackAndOnAClip() {
        assumeTrue("ffmpeg not on PATH", ff != null)
        val dir = Files.createTempDirectory("ef-fx").toFile()
        val store = MediaStore(File(dir, "media"))
        val ws = Workspace("pc")
        val e = ws.editor(ws.createProject("FX", Canvas.Landscape))
        val main = e.snapshot().mainTrack!!.id
        val src = File(dir, "src.mp4")
        ff!!.run(ff.ffmpeg, listOf("-hide_banner", "-loglevel", "error", "-y", "-f", "lavfi", "-i", "testsrc2=s=640x360:r=30:d=12",
            "-c:v", "mpeg4", "-q:v", "2", "-pix_fmt", "yuv420p", src.path))
        val blue = File(dir, "blue.mp4")
        ff.run(ff.ffmpeg, listOf("-hide_banner", "-loglevel", "error", "-y", "-f", "lavfi", "-i", "color=c=0x2040C0:s=640x360:r=30:d=12",
            "-c:v", "mpeg4", "-q:v", "2", "-pix_fmt", "yuv420p", blue.path))
        fun import(f: File) = ff.probe(f).let { pr -> e.addMedia(f.name, MediaKind.VIDEO, pr.durationUs, pr.width, pr.height, store.register(f), f.length()) }
        val clip = e.addClip(main, 0, 12_000_000, mediaId = import(src))
        val engine = DesktopMediaEngine(ff, store, File(dir, "out"))
        try {
            fun frame(us: Long) = engine.renderFrameBgra(e.snapshot(), us).second
            val plain = (0..11).associateWith { s -> frame(s * 1_000_000L + 50_000) }
            val plainAt = listOf(2_650_000L, 4_100_000L, 4_300_000L, 5_650_000L).associateWith { frame(it) }

            // Flash at 2 s: bright just after it starts, back to normal 0.6 s in, nothing outside its time.
            val flash = e.addEffect(EffectKind.FLASH, 2_000_000, 1_000_000)
            assertEquals(TrackKind.EFFECT, e.snapshot().track(e.snapshot().clip(flash)!!.trackId)!!.kind)
            val lit = frame(2_050_000)
            assertTrue("flash brightens: ${mean(lit, 1)} vs ${mean(plain[2]!!, 1)}", mean(lit, 1) > mean(plain[2]!!, 1) + 40)
            assertTrue("calm 0.65 s in", diff(frame(2_650_000), plainAt[2_650_000L]!!) < 2)
            assertTrue("untouched before it", diff(frame(1_050_000), plain[1]!!) < 2)

            // Each moving effect changes the picture where it is (frame 0.05 s into its 1 s).
            for ((k, at) in listOf(EffectKind.SHAKE to 4, EffectKind.ZOOM_PULSE to 5, EffectKind.GLITCH to 6, EffectKind.VHS to 7, EffectKind.OLD_FILM to 8)) {
                e.addEffect(k, at * 1_000_000L, 1_000_000)
                val d = diff(frame(at * 1_000_000L + 50_000), plain[at]!!)
                assertTrue("${k.label} changes the picture ($d)", d > 4)
            }
            // The second batch: each starts 0.05 s before a whole second, so 0.1 s in (a strobe's dark half,
            // the leak's light coming in) lands on a footage frame we have.
            for ((k, at) in listOf(EffectKind.STROBE to 1, EffectKind.SWING to 3, EffectKind.LIGHT_LEAK to 0, EffectKind.RAINBOW to 11)) {
                e.addEffect(k, maxOf(0L, at * 1_000_000L - 50_000), 1_000_000)
                val d = diff(frame(at * 1_000_000L + 50_000), plain[at]!!)
                assertTrue("${k.label} changes the picture ($d)", d > 4)
            }
            // Echo needs the frames before: a still 0.3 s into one mixes in the moving footage's past.
            e.addEffect(EffectKind.ECHO, 10_000_000L - 300_000, 1_000_000).also { id -> e.setLook(id, Look().withEffect(EffectKind.ECHO, 1.0)) }
            val echoed = frame(10_050_000)
            assertTrue("echo trails (${diff(echoed, plain[10]!!)})", diff(echoed, plain[10]!!) > 2)
            // Strobe blinks dark.
            assertTrue("strobe darkens", mean(frame(1_050_000), 1) < mean(plain[1]!!, 1) - 20)

            // Zoom pulse and glitch come and go: 0.6 s in there's neither.
            assertTrue("zoom settles 0.65 s in", diff(frame(5_650_000), plainAt[5_650_000L]!!) < 3)
            // Shake moves: two moments of it are each off from the footage at that moment.
            assertTrue("shake at 4.1 s", diff(frame(4_100_000), plainAt[4_100_000L]!!) > 4)
            assertTrue("shake at 4.3 s", diff(frame(4_300_000), plainAt[4_300_000L]!!) > 4)

            // Old film over a blue clip turns it warm (sepia): red above blue.
            e.addClip(e.laneFor(TrackKind.OVERLAY, 9_000_000, 10_000_000), 9_000_000, 1_000_000, mediaId = import(blue))
            e.addEffect(EffectKind.OLD_FILM, 9_000_000, 1_000_000).also { id -> e.setLook(id, Look().withEffect(EffectKind.OLD_FILM, 1.0)) }
            val sepia = frame(9_500_000)
            assertTrue("sepia: r ${mean(sepia, 2)} b ${mean(sepia, 0)}", mean(sepia, 2) > mean(sepia, 0) + 10)

            // On a clip: the shake follows the clip's own clock, so a scrubbed still shows it moving.
            e.setLook(clip, Look().withEffect(EffectKind.SHAKE, 1.0))
            val c1 = frame(10_100_000); val c2 = frame(10_300_000)
            assertTrue("clip shake", diff(c1, plain[10]!!) > 4 && diff(c1, c2) > 4)

            // And it all exports.
            engine.startExport(e.snapshot())
            val end = System.currentTimeMillis() + 180_000
            while (engine.export.value?.running != false) { check(System.currentTimeMillis() < end) { "export timed out" }; Thread.sleep(100) }
            assertEquals(null, engine.export.value!!.error)
            assertTrue(ff.probe(File(engine.export.value!!.outputPath!!)).durationUs in 11_800_000..12_300_000)
        } finally {
            engine.close()
            dir.deleteRecursively()
        }
    }
}
