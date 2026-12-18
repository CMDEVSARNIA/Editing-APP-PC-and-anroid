package com.editforge.desktop.media

import com.editforge.core.Workspace
import com.editforge.core.media.MediaStore
import com.editforge.core.model.Canvas
import com.editforge.core.model.EffectKind
import com.editforge.core.model.Look
import com.editforge.core.model.MediaKind
import com.editforge.core.model.Transform
import com.editforge.core.person.PersonFx
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlin.math.abs

/**
 * Real FFmpeg: person effects on a clip of a person (a NASA portrait, public domain, drifting across a
 * green backdrop). The person is found by the Kotlin segmenter; FFmpeg scales the layers up and composites.
 */
class PersonRenderTest {
    private val ff = Ffmpeg.locate()
    private val shots = System.getProperty("editforge.shots")?.let { File(it).apply { mkdirs() } }

    private fun shot(name: String, bgra: ByteArray, w: Int, h: Int) {
        val dir = shots ?: return
        val img = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
        for (i in 0 until w * h) img.setRGB(i % w, i / w, ((bgra[i * 4 + 2].toInt() and 255) shl 16) or ((bgra[i * 4 + 1].toInt() and 255) shl 8) or (bgra[i * 4].toInt() and 255))
        ImageIO.write(img, "png", File(dir, "person-$name.png"))
    }

    private fun px(b: ByteArray, w: Int, x: Int, y: Int) = (y * w + x) * 4
    private fun rgb(b: ByteArray, i: Int) = Triple(b[i + 2].toInt() and 255, b[i + 1].toInt() and 255, b[i].toInt() and 255)

    @Test fun personEffects() {
        assumeTrue("ffmpeg not on PATH", ff != null)
        val photo = File("../core/src/test/resources/person/astronaut-256.png").takeIf { it.isFile } ?: return
        val dir = Files.createTempDirectory("ef-person").toFile()
        val store = MediaStore(File(dir, "media"))
        val ws = Workspace("pc")
        val e = ws.editor(ws.createProject("People", Canvas.Landscape))
        val src = File(dir, "person.mp4")
        // 640×360: the portrait at 360×360 on green, drifting right 20 px a second.
        ff!!.run(ff.ffmpeg, listOf("-hide_banner", "-loglevel", "error", "-y", "-f", "lavfi", "-i", "color=c=0x30A040:s=640x360:r=30:d=3",
            "-loop", "1", "-i", photo.path, "-filter_complex", "[1:v]scale=360:360[p];[0:v][p]overlay=x='120+20*t':y=0:shortest=1,format=yuv420p",
            "-c:v", "mpeg4", "-q:v", "2", "-t", "3", src.path))
        val media = ff.probe(src).let { pr -> e.addMedia(src.name, MediaKind.VIDEO, pr.durationUs, pr.width, pr.height, store.register(src), src.length()) }
        val clip = e.addClip(e.snapshot().mainTrack!!.id, 0, 3_000_000, mediaId = media)
        val engine = DesktopMediaEngine(ff, store, File(dir, "out"), File(dir, "people"))
        try {
            val t = 1_000_000L
            val (size, plain) = engine.renderFrameBgra(e.snapshot(), t)
            val (w, h) = size
            shot("plain", plain, w, h)
            // Preview size is the canvas fitted in 960×540; the source fills it, so source px = preview px × w/640.
            val s = w / 640.0
            fun at(x: Int, y: Int) = px(plain, w, (x * s).toInt(), (y * s).toInt())
            val face = at(120 + 20 + 180, 80); val side = at(40, 200); val farSide = at(515, 280)

            e.setLook(clip, Look().withEffect(EffectKind.CUTOUT, 1.0))
            runBlocking { engine.people.await(e.snapshot()) }
            assertTrue("masks found", engine.people.masks(e.snapshot().media.first()) != null)
            val cut = engine.renderFrameBgra(e.snapshot(), t).second
            shot("cutout", cut, w, h)
            val f0 = rgb(plain, face); val f1 = rgb(cut, face)
            assertTrue("face kept $f0 → $f1", abs(f0.first - f1.first) + abs(f0.second - f1.second) + abs(f0.third - f1.third) < 30)
            val g = rgb(cut, side)
            assertTrue("backdrop removed (black canvas shows): $g", g.first + g.second + g.third < 30)

            e.setLook(clip, Look().withEffect(EffectKind.OUTLINE, 0.5))
            val line = engine.renderFrameBgra(e.snapshot(), t).second
            shot("outline", line, w, h)
            var white = 0
            for (i in 0 until w * h) {
                val a = rgb(line, i * 4); val b = rgb(plain, i * 4)
                if (a.first > 235 && a.second > 235 && a.third > 235 && b.second - b.first > 60) white++ // was green backdrop
            }
            assertTrue("a white stroke on the backdrop next to the person ($white px)", white > 200)

            e.setLook(clip, Look().withEffect(EffectKind.CLONES, 0.5))
            val clones = engine.renderFrameBgra(e.snapshot(), t).second
            shot("clones", clones, w, h)
            // The clone on the right covers green backdrop at the far side.
            val c = rgb(clones, farSide); val c0 = rgb(plain, farSide)
            assertTrue("clone on the right: $c0 → $c", abs(c.second - c0.second) + abs(c.first - c0.first) > 60)
            assertTrue("clone shift is the shared number", PersonFx.cloneShift(0.5) in 0.2..0.3)

            e.setLook(clip, Look().withEffect(EffectKind.BLUR_BG, 0.6))
            val blur = engine.renderFrameBgra(e.snapshot(), t).second
            shot("blur", blur, w, h)
            val b0 = rgb(plain, face); val b1 = rgb(blur, face)
            assertTrue("face sharp", abs(b0.first - b1.first) < 25)

            // A moved layer (its own FFmpeg) cut out over the main picture: the cut-out works there too.
            val over = e.addTrack(com.editforge.core.model.TrackKind.OVERLAY)
            val oc = e.addClip(over, 0, 3_000_000, mediaId = media)
            e.setLook(oc, Look().withEffect(EffectKind.CUTOUT, 1.0))
            e.setTransform(oc, Transform(dx = 0.25, dy = 0.0, scale = 0.5))
            e.setLook(clip, Look())
            val moved = engine.renderFrameBgra(e.snapshot(), t).second
            shot("moved", moved, w, h)

            engine.startExport(e.snapshot())
            val end = System.currentTimeMillis() + 180_000
            while (engine.export.value?.running != false) { check(System.currentTimeMillis() < end) { "export timed out" }; Thread.sleep(100) }
            assertEquals(null, engine.export.value!!.error)
        } finally {
            engine.close()
            dir.deleteRecursively()
        }
    }
}
