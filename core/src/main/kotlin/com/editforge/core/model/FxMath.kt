package com.editforge.core.model

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * The numbers of the second batch of effects (glow, fisheye, split screen, negative, strobe, swing,
 * rainbow, light leak, cinematic bars). The Windows renderer builds FFmpeg filters from them and the
 * phone's shaders are driven by them, so both draw the same picture. Times are seconds on the
 * effect's own clock; [amount] is the effect's 0..1 slider.
 */
object FxMath {
    // ---- Glow: the bright parts, blurred, screened back over the picture ----------------------

    /** Levels (0..255) below this don't glow; above it the glow source rises twice as fast. */
    const val GLOW_THRESHOLD = 128

    /** How much of the frame's height the glow spreads (Gaussian σ). */
    fun glowSigma(height: Int) = 0.02 * height

    /** The glow source of one channel level (0..1). */
    fun glowSource(v: Double) = ((v * 255 - GLOW_THRESHOLD) * 2 / 255).coerceIn(0.0, 1.0)

    // ---- Fisheye: FFmpeg lenscorrection's radial model --------------------------------------

    /**
     * lenscorrection's k1: each output pixel reads from the centre + its offset × (1 + k1·r²), r²
     * being 1 in the corners. Negative pulls the edges in: a bulge.
     */
    fun fisheyeK1(amount: Double) = -0.5 * amount

    // ---- Edge glow: each channel's edges (FFmpeg sobel), as neon, screened over the picture ------

    /** sobel's scale: how bright an edge gets. */
    fun edgeScale(amount: Double) = 0.5 + 2.5 * amount

    /** The neon's colour; the edge strength is BT.601 luma of the three channels' edges. */
    val EDGE_TINT = doubleArrayOf(0.35, 0.85, 1.0)

    /** colorchannelmixer rows that turn per-channel edges into tinted neon. */
    fun edgeMixer(): DoubleArray = DoubleArray(9) { i -> EDGE_TINT[i / 3] * doubleArrayOf(0.299, 0.587, 0.114)[i % 3] }

    // ---- Split screen -------------------------------------------------------------------------

    /** Tiles across and down: 2 (amount under ⅓), 3, or 4 (over ⅔). */
    fun splitCount(amount: Double) = (2 + floor(amount * 3).toInt()).coerceIn(2, 4)

    // ---- Strobe: the picture blinks dark six times a second ---------------------------------

    const val STROBE_HZ = 6.0

    /** Whether the frame at [t] is in the dark half of a blink. */
    fun strobeDark(t: Double) = mod(t, 1 / STROBE_HZ) >= 0.5 / STROBE_HZ

    /** How much darker the dark half is (0..1). */
    fun strobeDarkness(amount: Double) = 0.9 * amount

    // ---- Swing: the camera rocks side to side ------------------------------------------------

    const val SWING_PERIOD = 1.2

    /** Rotation in radians (clockwise, as FFmpeg's rotate). */
    fun swingAngle(amount: Double, t: Double) = swingMaxAngle(amount) * sin(2 * PI * t / SWING_PERIOD)
    fun swingMaxAngle(amount: Double) = 0.14 * amount

    /** The zoom that keeps the corners filled at the largest angle on a [w]×[h] frame. */
    fun swingZoom(amount: Double, w: Int, h: Int): Double {
        val a = swingMaxAngle(amount)
        return cos(a) + sin(abs(a)) * max(w, h).toDouble() / min(w, h)
    }

    // ---- Light leak and rainbow: a scrolling strip of light blended over the picture -------------

    /** The light leak's strip is this many frame widths wide; it passes once every [LEAK_PERIOD] s. */
    const val LEAK_STRIP = 3
    const val LEAK_PERIOD = 2.5

    /** Where the frame's left edge is on the strip, in frame widths; at 0 the light is coming in on the right. */
    fun leakScroll(t: Double) = 2 * mod(t / LEAK_PERIOD + 0.25, 1.0)

    /**
     * The leak's light (r, g, b, 0..1) at strip position [u] (frame widths) and [v] (0 top, 1 bottom):
     * a tall warm glow and a smaller pink one beside it.
     */
    fun leak(u: Double, v: Double): DoubleArray {
        val a = exp(-((u - 1.5) / 0.22).pow(2) - ((v - 0.4) / 0.7).pow(2))
        val b = exp(-((u - 1.7) / 0.12).pow(2) - ((v - 0.75) / 0.3).pow(2))
        return doubleArrayOf(min(1.0, a + 0.7 * b), min(1.0, 0.5 * a + 0.21 * b), min(1.0, 0.15 * a + 0.28 * b))
    }

    const val RAINBOW_STRIP = 2
    const val RAINBOW_PERIOD = 2.0
    fun rainbowScroll(t: Double) = mod(t / RAINBOW_PERIOD, 1.0)

    /** The rainbow is screened at this share of its amount (it is bright everywhere, unlike the leak). */
    const val RAINBOW_OPACITY = 0.6

    /** One spectrum per frame width. */
    fun rainbow(u: Double): DoubleArray = DoubleArray(3) { i -> 0.5 + 0.5 * cos(2 * PI * (u - i / 3.0)) }

    /** The strip's scroll in whole pixels (FFmpeg's crop moves by whole pixels). */
    fun scrollPixels(scroll: Double, width: Int) = floor(scroll * width).toInt()

    /** FFmpeg blend's screen of one 0..1 level of the picture [a] with the light [b]. */
    fun screen(a: Double, b: Double) = 1 - (1 - a) * (1 - b)

    // ---- Echo: each frame mixed with the five before it, older ones fainter (FFmpeg tmix) -------

    const val ECHO_FRAMES = 6

    /** tmix's weights, oldest frame first, the current frame last (it starts by repeating its first frame). */
    fun echoWeights(amount: Double): DoubleArray {
        val k = 0.55 + 0.35 * amount
        return DoubleArray(ECHO_FRAMES) { j -> k.pow(ECHO_FRAMES - 1 - j) }
    }

    // ---- Cinematic bars -------------------------------------------------------------------

    /** Height of each bar in pixels: up to 13% of the frame top and bottom (about 2.39:1 on 16:9). */
    fun barHeight(amount: Double, height: Int) = (height * 0.13 * amount).roundToInt()

    private fun mod(a: Double, b: Double) = a - b * floor(a / b)
}
