package com.editforge.core

import com.editforge.core.model.AnimIn
import com.editforge.core.model.AnimLoop
import com.editforge.core.model.AnimOut
import com.editforge.core.model.Animations
import com.editforge.core.model.Canvas
import com.editforge.core.model.LayerGeometry
import com.editforge.core.model.TextAlign
import com.editforge.core.model.TextFont
import com.editforge.core.model.TextStyle
import com.editforge.core.model.Transform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TextAndAnimationTest {
    @Test fun `styles survive encoding, presets are distinct`() {
        for ((_, p) in TextStyle.PRESETS) assertEquals(p, TextStyle.decode(p.encode()))
        assertEquals(TextStyle.PRESETS.size, TextStyle.PRESETS.map { it.second }.toSet().size)
        assertNull(TextStyle.decode("2|nope"))
        val big = TextStyle(TextFont.IMPACT, size = 2.0, align = TextAlign.RIGHT)
        assertEquals(LayerGeometry.fontPx(1080) * 2.0, LayerGeometry.fontPx(1080, big).toDouble(), 1.0)
        assertTrue(LayerGeometry.textBoxSize("A\nB", 1920, 1080, big).second > LayerGeometry.textBoxSize("A\nB", 1920, 1080).second)
    }

    @Test fun `in, out and loop animations shape the layer over time`() {
        val len = 3_000_000L
        val base = Transform()
        val fade = Animations(AnimIn.FADE, 500_000, AnimOut.FADE, 1_000_000)
        assertEquals(0.0, fade.apply(base, 1.0, 0, len).second, 1e-9)
        assertEquals(0.5, fade.apply(base, 1.0, 250_000, len).second, 1e-9)
        assertEquals(1.0, fade.apply(base, 1.0, 1_500_000, len).second, 1e-9)
        assertEquals(0.5, fade.apply(base, 1.0, 2_500_000, len).second, 1e-9)
        assertEquals(0.0, fade.apply(base, 1.0, len, len).second, 1e-9)
        // Pop overshoots, then settles at the clip's own scale.
        val pop = Animations(AnimIn.POP)
        val peak = (0..50).maxOf { pop.apply(base, 1.0, it * 10_000L, len).first.scale }
        assertTrue("overshoot $peak", peak > 1.05)
        assertEquals(1.0, pop.apply(base, 1.0, 600_000, len).first.scale, 1e-9)
        // Slide up starts below and arrives.
        val slide = Animations(AnimIn.SLIDE_UP)
        assertTrue(slide.apply(base, 1.0, 0, len).first.dy > 0.14)
        assertEquals(0.0, slide.apply(base, 1.0, 500_000, len).first.dy, 1e-9)
        // Out on top of a keyframed/positioned layer: relative to its own place.
        val out = Animations(outKind = AnimOut.SLIDE_RIGHT)
        assertEquals(0.2 + 0.3, out.apply(Transform(dx = 0.2), 1.0, len, len).first.dx, 1e-9)
        // A short clip: in and out share it instead of overlapping.
        val both = Animations(AnimIn.FADE, 2_000_000, AnimOut.FADE, 2_000_000)
        assertEquals(1.0, both.apply(base, 1.0, 500_000, 1_000_000).second, 1e-9)
        // Loops repeat; shake is deterministic.
        val pulse = Animations(loop = AnimLoop.PULSE)
        assertEquals(pulse.apply(base, 1.0, 250_000, len).first.scale, pulse.apply(base, 1.0, 1_250_000, len).first.scale, 1e-9)
        val shake = Animations(loop = AnimLoop.SHAKE)
        assertEquals(shake.apply(base, 1.0, 700_000, len), shake.apply(base, 1.0, 700_000, len))
        assertTrue(kotlin.math.abs(shake.apply(base, 1.0, 700_000, len).first.dx) <= 0.012)
        assertEquals(fade, Animations.decode(fade.encode()))
        assertNull(Animations.decode(Animations.NONE.encode()))
    }

    @Test fun `text style and animations sync, undo, and survive a split`() {
        val ws = Workspace("pc")
        val id = ws.createProject("Titles", Canvas.Vertical)
        val e = ws.editor(id)
        val textTrack = e.snapshot().tracks.first { it.kind == com.editforge.core.model.TrackKind.TEXT }.id
        val c = e.addClip(textTrack, 0, 4_000_000, text = "HELLO")
        e.setTextStyle(c, TextStyle.PRESETS.first { it.first == "Comic" }.second)
        e.setAnimations(c, Animations(AnimIn.POP, loop = AnimLoop.WIGGLE))
        val clip = e.snapshot().clip(c)!!
        assertEquals(TextFont.COMIC, clip.style.font)
        assertTrue(clip.placed)
        assertTrue("pop starts small", clip.transformAt(0).scale < 0.1)
        val right = e.splitClip(c, 2_000_000)!!
        assertEquals(clip.style, e.snapshot().clip(right)!!.style)
        e.setAnimations(c, Animations.NONE)
        assertNull(e.snapshot().clip(c)!!.animations)
        e.undo()
        assertEquals(AnimIn.POP, e.snapshot().clip(c)!!.animations!!.inKind)
        val phone = Workspace("phone")
        phone.ingest(id, e.doc.opsSince(emptyMap()), source = null)
        assertEquals(e.snapshot(), phone.editor(id).snapshot())
    }
}
