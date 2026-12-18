package com.editforge.core

import com.editforge.core.model.EffectKind
import com.editforge.core.model.Look
import com.editforge.core.person.PersonFx
import com.editforge.core.person.PersonMasks
import com.editforge.core.person.Segmenter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.imageio.ImageIO
import kotlin.math.abs

class PersonTest {
    private fun image(name: String) = ImageIO.read(javaClass.getResource("/person/$name"))!!

    private fun rgb(name: String): ByteArray {
        val im = image(name)
        val out = ByteArray(im.width * im.height * 3)
        for (y in 0 until im.height) for (x in 0 until im.width) {
            val p = im.getRGB(x, y); val i = (y * im.width + x) * 3
            out[i] = (p shr 16).toByte(); out[i + 1] = (p shr 8).toByte(); out[i + 2] = p.toByte()
        }
        return out
    }

    @Test fun halfFloatsDecode() {
        assertEquals(1f, Segmenter.Model.half(0x3C00), 0f)
        assertEquals(-2f, Segmenter.Model.half(0xC000), 0f)
        assertEquals(0.333251953125f, Segmenter.Model.half(0x3555), 0f)
        assertEquals(5.9604645e-8f, Segmenter.Model.half(0x0001), 1e-12f)
    }

    /** The Kotlin interpreter matches the numpy reference (tools/segmodel/ref.py) on a photo of a person. */
    @Test fun findsThePersonLikeTheReference() {
        val seg = Segmenter()
        val px = rgb("astronaut-256.png")
        seg.mask(px, 256, 256) // warm up
        val t0 = System.nanoTime()
        val mask = seg.mask(px, 256, 256)
        val ms = (System.nanoTime() - t0) / 1e6
        println("person mask: $ms ms")
        val ref = image("astronaut-mask.png")
        var sum = 0.0; var worst = 0; var off = 0
        for (y in 0 until 256) for (x in 0 until 256) {
            val d = abs((mask[y * 256 + x].toInt() and 0xFF) - ref.raster.getSample(x, y, 0))
            sum += d; worst = maxOf(worst, d); if (d > 2) off++
        }
        println("person mask vs reference: mean ${sum / 65536}, worst $worst, >2: $off")
        assertTrue("mean ${sum / 65536}", sum / 65536 < 0.3)
        assertTrue("pixels off by more than 2: $off", off < 65)
        // Sanity: her face (centre top) is person, the flag (left top corner) isn't.
        assertTrue(mask[60 * 256 + 128].toInt() and 0xFF > 200)
        assertTrue(mask[20 * 256 + 10].toInt() and 0xFF < 50)
    }

    /** Masks are worked out, stored, read back, and blended between frames by source time. */
    @Test fun masksRoundTrip() {
        val dir = java.nio.file.Files.createTempDirectory("masks").toFile()
        try {
            val photo = rgb("astronaut-256.png")
            val blank = ByteArray(256 * 256 * 3) { 40 }
            val f = java.io.File(dir, "a.mask")
            assertTrue(PersonMasks.build(f, 3, { n -> if (n == 2) null else Triple(if (n == 0) photo else blank, 256, 256) }, threads = 2))
            val m = PersonMasks.open(f)!!
            assertEquals(3, m.count)
            val face = 60 * 256 + 128
            val a = m.frame(0)[face].toInt() and 255; val b = m.frame(1)[face].toInt() and 255
            assertTrue("person in frame 0, not in the blank one: $a, $b", a > 200 && b < 60)
            assertEquals("the footage ran out: the last mask repeats", (m.frame(1)[face].toInt() and 255), m.frame(2)[face].toInt() and 255)
            // Halfway between masks 0 and 1 (1/24 s): the blend.
            val mid = m.at((0.5e6 / PersonMasks.FPS).toLong())[face].toInt() and 255
            assertEquals((a + b) / 2.0, mid.toDouble(), 2.0)
            assertEquals(a, m.at(-5)[face].toInt() and 255)
            m.close()
            assertEquals(null, PersonMasks.open(java.io.File(dir, "missing.mask")))
        } finally { dir.deleteRecursively() }
    }

    /** The outline is round on the picture though the mask is stretched to a square. */
    @Test fun outlineIsRoundOnTheWidePicture() {
        val n = PersonFx.SIZE
        // A disc in a 1600×900 picture: in mask space an ellipse, narrower across.
        val pw = 1600; val ph = 900; val r = 200.0
        val mask = ByteArray(n * n) { i ->
            val x = (i % n + 0.5) * pw / n - pw / 2.0; val y = (i / n + 0.5) * ph / n - ph / 2.0
            if (kotlin.math.hypot(x, y) < r) -1 else 0
        }
        val lk = Look().withEffect(EffectKind.OUTLINE, 0.5)
        val layers = PersonFx.layers(lk, mask, pw, ph)
        fun line(i: Int) = (layers[i * 4 + 1].toInt() and 255)
        // Measure the stroke's extent along the row and the column through the centre, in picture pixels.
        val across = (0 until n).filter { line(n / 2 * n + it) > 128 }.size * pw.toDouble() / n
        val down = (0 until n).filter { line(it * n + n / 2) > 128 }.size * ph.toDouble() / n
        val want = 2 * PersonFx.outlineWidth(0.5) * ph
        assertEquals("stroke across", want, across, want * 0.35)
        assertEquals("stroke down", want, down, want * 0.35)
        // The cut-out keeps the person and the stroke; nothing far away.
        assertEquals(255, layers[(n / 2 * n + n / 2) * 4 + 2].toInt() and 255)
        assertEquals(0, layers[(5 * n + 5) * 4 + 2].toInt() and 255)
    }

    @Test fun clonesWidenTheCutOut() {
        val n = PersonFx.SIZE
        val mask = ByteArray(n * n) { i -> if (kotlin.math.abs(i % n - n / 2) < 10) -1 else 0 }
        val layers = PersonFx.layers(Look().withEffect(EffectKind.CLONES, 0.5).withEffect(EffectKind.CUTOUT, 1.0), mask, 100, 100)
        val dx = (PersonFx.cloneShift(0.5) * n).toInt()
        val row = 100 * n
        assertEquals(255, layers[(row + n / 2 + dx) * 4 + 2].toInt() and 255)
        assertEquals(255, layers[(row + n / 2 - dx) * 4 + 2].toInt() and 255)
        assertEquals(0, layers[(row + n / 2 + dx) * 4].toInt() and 255) // the matte itself stays where the person is
    }
}
