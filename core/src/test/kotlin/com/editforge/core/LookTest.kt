package com.editforge.core

import com.editforge.core.model.Adjust
import com.editforge.core.model.Canvas
import com.editforge.core.model.EffectKind
import com.editforge.core.model.FilterPreset
import com.editforge.core.model.Look
import com.editforge.core.model.MediaKind
import com.editforge.core.model.TrackKind
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LookTest {
    @Test fun `an empty look and a zero-strength filter leave colours alone`() {
        assertTrue(Look.NONE.isEmpty)
        val n = 9
        val id = Look.NONE.cube(n)
        var k = 0
        for (r in 0 until n) for (g in 0 until n) for (b in 0 until n) {
            assertEquals(r / 8.0, id[k++].toDouble(), 1e-6); assertEquals(g / 8.0, id[k++].toDouble(), 1e-6); assertEquals(b / 8.0, id[k++].toDouble(), 1e-6)
        }
        assertArrayEquals(id, Look(FilterPreset.NOIR, strength = 0.0).cube(n), 1e-6f)
        assertTrue(!Look(FilterPreset.NOIR, strength = 0.0).hasColor)
    }

    @Test fun `filters and adjustments do what they say`() {
        val grey = Look(FilterPreset.BW).color(0.9, 0.2, 0.1)
        assertEquals(grey[0], grey[1], 1e-9); assertEquals(grey[1], grey[2], 1e-9)
        val warm = Look(FilterPreset.WARM).color(0.5, 0.5, 0.5)
        assertTrue("warm: red over blue", warm[0] > warm[2] + 0.1)
        val cool = Look(FilterPreset.COOL).color(0.5, 0.5, 0.5)
        assertTrue(cool[2] > cool[0] + 0.1)
        // Half strength lands between the original and the full filter.
        val half = Look(FilterPreset.WARM, strength = 0.5).color(0.5, 0.5, 0.5)
        assertEquals((0.5 + warm[0]) / 2, half[0], 1e-9)
        // Brightness keeps black and white; contrast spreads around the middle; fade lifts black.
        val bright = Look(adjust = Adjust(brightness = 0.6))
        assertEquals(0.0, bright.color(0.0, 0.0, 0.0)[0], 1e-9); assertEquals(1.0, bright.color(1.0, 1.0, 1.0)[0], 1e-9)
        assertTrue(bright.color(0.4, 0.4, 0.4)[0] > 0.5)
        val contrast = Look(adjust = Adjust(contrast = 0.5)).color(0.7, 0.3, 0.5)
        assertTrue(contrast[0] > 0.7 && contrast[1] < 0.3); assertEquals(0.5, contrast[2], 1e-9)
        assertTrue(Look(adjust = Adjust(fade = 1.0)).color(0.0, 0.0, 0.0)[0] > 0.1)
        assertTrue(Look(adjust = Adjust(saturation = -1.0)).color(1.0, 0.0, 0.0).let { it[0] == it[1] })
        // Filter, then adjustments on top.
        assertTrue(Look(FilterPreset.BW, adjust = Adjust(temperature = 1.0)).color(0.5, 0.5, 0.5).let { it[0] > it[2] })
        // Every preset changes something and stays in range.
        for (f in FilterPreset.entries) {
            val cube = Look(f).cube(5)
            assertTrue(f.name, cube.all { it in 0f..1f })
            assertTrue(f.name, !cube.contentEquals(Look.NONE.cube(5)))
        }
    }

    @Test fun `effect sizes are relative to the frame and shared by both renderers`() {
        assertEquals(Look.blurSigma(0.5, 1080) * 2, Look.blurSigma(0.5, 2160), 1e-9)
        assertTrue(Look.pixelBlock(1.0, 1080) > Look.pixelBlock(0.1, 1080))
        assertEquals(64, Look.sharpenKernel(0.7).sum())
        assertEquals(1.0, Look.vignetteFactor(1.0, 50.0, 25.0, 100.0, 50.0), 1e-12)
        assertTrue(Look.vignetteFactor(1.0, 0.0, 0.0, 100.0, 50.0) < 0.2)
        assertEquals(1.0, Look.vignetteFactor(0.0, 0.0, 0.0, 100.0, 50.0), 1e-12)
    }

    @Test fun `looks encode, sync, apply to the whole track, undo and survive a split`() {
        val look = Look(FilterPreset.TEAL_ORANGE, 0.7, Adjust(contrast = 0.2, vignette = 0.5, sharpen = 0.3))
            .withEffect(EffectKind.GRAIN, 0.3).withEffect(EffectKind.MIRROR, 1.0).withEffect(EffectKind.GRAIN, 0.6)
        assertEquals(listOf(EffectKind.MIRROR, EffectKind.GRAIN), look.effects.map { it.kind })
        assertEquals(0.6, look.effect(EffectKind.GRAIN)!!.amount, 1e-9)
        assertEquals(look, Look.decode(look.encode()))
        assertNull(Look.decode("9|x"))

        val ws = Workspace("pc")
        val id = ws.createProject("Graded", Canvas.Vertical)
        val e = ws.editor(id)
        val main = e.snapshot().tracks.first { it.kind == TrackKind.VIDEO }.id
        val m = e.addMedia("a.mp4", MediaKind.VIDEO, 6_000_000, 1920, 1080)
        val a = e.addClip(main, 0, 3_000_000, mediaId = m)
        val b = e.addClip(main, 3_000_000, 3_000_000, mediaId = m)
        e.setLook(a, look)
        assertEquals(look, e.snapshot().clip(a)!!.look)
        assertTrue(e.snapshot().clip(b)!!.look.isEmpty)
        e.applyLookToTrack(a)
        assertEquals(look, e.snapshot().clip(b)!!.look)
        e.undo()
        assertTrue(e.snapshot().clip(b)!!.look.isEmpty)
        val right = e.splitClip(a, 1_000_000)!!
        assertEquals(look, e.snapshot().clip(right)!!.look)
        e.setLook(a, Look.NONE)
        assertTrue(e.snapshot().clip(a)!!.look.isEmpty)
        val phone = Workspace("phone")
        phone.ingest(id, e.doc.opsSince(emptyMap()), source = null)
        assertEquals(e.snapshot(), phone.editor(id).snapshot())
    }
}
