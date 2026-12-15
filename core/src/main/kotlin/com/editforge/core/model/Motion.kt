package com.editforge.core.model

import kotlin.math.cos
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * The moving effects' numbers, frame by frame, as the Windows renderer's FFmpeg filters produce them
 * (see `RenderGraph.moving`). The phone's shaders are driven by these, so both apps move alike.
 * Times are seconds on the effect's own clock (0 = the clip's start); sizes are fractions of the frame.
 */
object Motion {
    /** A window of the frame (left, top, width, height; y downwards) that is scaled up to fill it. */
    data class Window(val x: Double, val y: Double, val w: Double, val h: Double) {
        companion object { val FULL = Window(0.0, 0.0, 1.0, 1.0) }
    }

    /** FFmpeg `hue` brightness: one step of b lifts luma 25.5 levels, in RGB 25.5/219 of full scale. */
    const val BRIGHTNESS_STEP = 25.5 / 219.0

    /** FFmpeg `noise` strength s: uniform ±s/2 luma levels, as a ± fraction of full-scale RGB. */
    fun noiseAmplitude(strength: Int) = strength / 2.0 / 219.0

    /** Shake: a window 12%·amount smaller, wandering on two pairs of sines (FFmpeg `crop` + `scale`). */
    fun shake(amount: Double, t: Double): Window {
        val m = 1 - 0.12 * amount
        return Window((1 - m) / 2 * (1 + sin(t * 31) * sin(t * 7.3)), (1 - m) / 2 * (1 + cos(t * 27) * sin(t * 5.1)), m, m)
    }

    /** Zoom pulse: a punch-in every 0.75 s that eases back out over 0.45 s (FFmpeg `zoompan`). */
    fun zoom(amount: Double, t: Double): Double = 1 + 0.3 * amount * max(0.0, 1 - mod(t, 0.75) / 0.45).pow(2)

    fun zoomWindow(amount: Double, t: Double): Window {
        val s = 1 / zoom(amount, t)
        return Window((1 - s) / 2, (1 - s) / 2, s, s)
    }

    /** Flash: a brightness lift every second, fading over 0.3 s, as an RGB offset. */
    fun flash(amount: Double, t: Double): Double = 9 * amount * max(0.0, 1 - mod(t, 1.0) / 0.3).pow(2) * BRIGHTNESS_STEP

    /** Glitch bursts: the first 0.14 s of every 0.9 s. */
    fun glitchBurst(t: Double) = mod(t, 0.9) < 0.14

    /** Glitch window: always 94% wide; during a burst it jumps sideways by [random] (0..1). */
    fun glitchWindow(t: Double, random: Double): Window =
        Window(0.03 + if (glitchBurst(t)) (random - 0.5) * 0.06 else 0.0, 0.0, 0.94, 1.0)

    /** Glitch colour tearing during a burst: red left, blue right, by this fraction of the width. */
    fun glitchShift(amount: Double, width: Int) = (width * 0.03 * amount).roundToInt().coerceAtLeast(1).toDouble() / width
    const val GLITCH_SATURATION = 2.2

    /** VHS colour bleed (fraction of the width), saturation, softness (σ in pixels), noise, scanlines. */
    fun vhsShift(amount: Double, width: Int) = ((width * 0.006 * amount).roundToInt() + 1).toDouble() / width
    fun vhsSaturation(amount: Double) = 1 - 0.35 * amount
    fun vhsSigma(amount: Double, height: Int) = 0.3 + 0.0015 * height * amount
    fun vhsNoise(amount: Double) = (18 * amount).roundToInt().coerceAtLeast(1)
    /** A dark line every this many rows. */
    fun vhsLinePeriod(height: Int) = (height / 180).coerceAtLeast(2)
    fun vhsLineDarkness(amount: Double) = 0.3 * amount

    /** Old film: the sepia matrix mixed in by the amount (rows: r, g, b), a flicker, heavy grain. */
    fun sepia(amount: Double): DoubleArray {
        val sepia = doubleArrayOf(.393, .769, .189, .349, .686, .168, .272, .534, .131)
        return DoubleArray(9) { i -> val id = if (i % 4 == 0) 1.0 else 0.0; id + (sepia[i] - id) * amount }
    }
    fun filmFlicker(amount: Double, t: Double) = 1.2 * amount * sin(t * 43) * sin(t * 17) * BRIGHTNESS_STEP
    fun filmNoise(amount: Double) = (30 * amount).roundToInt().coerceAtLeast(1)

    /** 0 → 1 across a transition at timeline time [tUs]. */
    fun progress(e: TransitionEdge, tUs: Long): Double =
        ((tUs - e.fromUs).toDouble() / e.durationUs.coerceAtLeast(1)).coerceIn(0.0, 1.0)

    /**
     * A clip's sound level at timeline time [tUs] on top of its volume: cross-fades of its transitions
     * and its own fade in / out (the Windows renderer's volume ramps).
     */
    fun gain(span: ClipSpan, tUs: Long): Double {
        val c = span.clip
        var g = 1.0
        span.enter?.let { g *= progress(it, tUs) }
        span.exit?.let { g *= 1 - progress(it, tUs) }
        if (c.fadeInUs > 0) g *= ((tUs - c.startUs).toDouble() / c.fadeInUs).coerceIn(0.0, 1.0)
        if (c.fadeOutUs > 0) g *= ((c.endUs - tUs).toDouble() / c.fadeOutUs).coerceIn(0.0, 1.0)
        return g
    }

    private fun mod(a: Double, b: Double) = a - b * kotlin.math.floor(a / b)
}
