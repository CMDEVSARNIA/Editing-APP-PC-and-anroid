package com.editforge.core.model

import java.util.Locale
import kotlin.math.PI
import kotlin.math.sin

enum class AnimIn(val label: String) { NONE("None"), FADE("Fade in"), POP("Pop"), SLIDE_UP("Slide up"), SLIDE_LEFT("Slide in"), ZOOM_OUT("Zoom out"), SPIN("Spin in") }
enum class AnimOut(val label: String) { NONE("None"), FADE("Fade out"), SHRINK("Shrink"), SLIDE_DOWN("Slide down"), SLIDE_RIGHT("Slide out"), ZOOM_IN("Zoom in") }
enum class AnimLoop(val label: String) { NONE("None"), PULSE("Pulse"), WIGGLE("Wiggle"), FLOAT("Float"), SHAKE("Shake") }

/**
 * CapCut-style In / Out / Loop animations for a layer (text, sticker, overlay). They are applied on
 * top of the clip's own position and keyframes, as pure functions of time, so every renderer that
 * draws [Clip.transformAt] and [Clip.opacityAt] gets them for free.
 */
data class Animations(
    val inKind: AnimIn = AnimIn.NONE,
    val inUs: Long = 500_000,
    val outKind: AnimOut = AnimOut.NONE,
    val outUs: Long = 500_000,
    val loop: AnimLoop = AnimLoop.NONE,
    val loopSpeed: Double = 1.0,
) {
    val isEmpty: Boolean get() = inKind == AnimIn.NONE && outKind == AnimOut.NONE && loop == AnimLoop.NONE

    /** Whether opacity changes (the renderers then scale alpha per frame). */
    val fades: Boolean get() = inKind != AnimIn.NONE && inKind != AnimIn.SPIN || outKind != AnimOut.NONE

    /** [base] and [opacity] at [offsetUs] into a clip [lengthUs] long. */
    fun apply(base: Transform, opacity: Double, offsetUs: Long, lengthUs: Long): Pair<Transform, Double> {
        var dx = base.dx; var dy = base.dy; var s = base.scale; var r = base.rotation; var a = opacity
        // In and out never overlap: on a short clip each gets at most half of it.
        val inLen = minOf(inUs, lengthUs / 2).coerceAtLeast(1); val outLen = minOf(outUs, lengthUs / 2).coerceAtLeast(1)
        if (inKind != AnimIn.NONE && offsetUs < inLen) {
            val p = (offsetUs.toDouble() / inLen).coerceIn(0.0, 1.0); val e = easeOut(p); val rest = 1 - e
            when (inKind) {
                AnimIn.FADE -> a *= p
                AnimIn.POP -> { s *= backOut(p); a *= (p * 3).coerceAtMost(1.0) }
                AnimIn.SLIDE_UP -> { dy += rest * 0.15; a *= p }
                AnimIn.SLIDE_LEFT -> { dx += rest * 0.3; a *= p }
                AnimIn.ZOOM_OUT -> { s *= 1 + rest * 0.8; a *= p }
                AnimIn.SPIN -> { r -= rest * 180; s *= e.coerceAtLeast(0.01) }
                AnimIn.NONE -> {}
            }
        }
        val left = lengthUs - offsetUs
        if (outKind != AnimOut.NONE && left < outLen) {
            val q = (left.toDouble() / outLen).coerceIn(0.0, 1.0); val gone = 1 - easeOut(q)
            when (outKind) {
                AnimOut.FADE -> a *= q
                AnimOut.SHRINK -> { s *= (1 - gone).coerceAtLeast(0.01); a *= (q * 3).coerceAtMost(1.0) }
                AnimOut.SLIDE_DOWN -> { dy += gone * 0.15; a *= q }
                AnimOut.SLIDE_RIGHT -> { dx += gone * 0.3; a *= q }
                AnimOut.ZOOM_IN -> { s *= 1 + gone * 0.8; a *= q }
                AnimOut.NONE -> {}
            }
        }
        val phase = offsetUs / 1_000_000.0 * loopSpeed
        when (loop) {
            AnimLoop.PULSE -> s *= 1 + 0.06 * sin(2 * PI * phase)
            AnimLoop.WIGGLE -> r += 6 * sin(2 * PI * phase * 1.5)
            AnimLoop.FLOAT -> dy += 0.015 * sin(2 * PI * phase * 0.5)
            AnimLoop.SHAKE -> {
                // Deterministic jitter, changing 15 times a second: the same on every device and every render.
                val k = (phase * 15).toLong()
                dx += 0.012 * noise(k * 2); dy += 0.012 * noise(k * 2 + 1)
            }
            AnimLoop.NONE -> {}
        }
        return Transform(dx, dy, s, r) to a.coerceIn(0.0, 1.0)
    }

    fun encode(): String = String.format(Locale.US, "1|%s|%d|%s|%d|%s|%.3f", inKind.name, inUs, outKind.name, outUs, loop.name, loopSpeed)

    companion object {
        val NONE = Animations()

        fun decode(s: String?): Animations? {
            val p = s?.split('|') ?: return null
            if (p.size < 7 || p[0] != "1") return null
            return runCatching {
                Animations(AnimIn.valueOf(p[1]), p[2].toLong().coerceIn(100_000, 10_000_000), AnimOut.valueOf(p[3]),
                    p[4].toLong().coerceIn(100_000, 10_000_000), AnimLoop.valueOf(p[5]), p[6].toDouble().coerceIn(0.1, 5.0))
            }.getOrNull()?.takeUnless { it.isEmpty }
        }

        private fun easeOut(p: Double) = 1 - (1 - p) * (1 - p) * (1 - p)
        /** Overshoots a little and settles (the "pop"). */
        private fun backOut(p: Double): Double { val c = 1.70158; val x = p - 1; return 1 + (c + 1) * x * x * x + c * x * x }
        /** −1..1 from an integer, stable everywhere. */
        private fun noise(k: Long): Double {
            var x = k * 0x9E3779B97F4A7C15uL.toLong()
            x = (x xor (x ushr 30)) * -0x40a7b892e31b1a47L
            x = (x xor (x ushr 27)) * -0x6b2fb644ecceee15L
            x = x xor (x ushr 31)
            return ((x ushr 11).toDouble() / (1L shl 53).toDouble()) * 2 - 1
        }
    }
}
