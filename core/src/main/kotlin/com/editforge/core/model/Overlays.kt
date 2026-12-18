package com.editforge.core.model

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Overlay effects: things drawn over the picture rather than changes to it (snow, sparkles, hearts,
 * fireworks, lightning). They live on the Effects track. Where every particle is at a moment, and
 * what one looks like, is decided here; Windows draws [draw]'s frames and streams them to FFmpeg, the
 * phone's shader draws the same shapes from [sparks] and [bolt]. Times are seconds on the effect's
 * own clock, positions are pixels with y downwards.
 */
object Overlays {
    /** At most this many particles (the phone shader's array size). */
    const val MAX = 32

    const val DOT = 0
    const val STAR = 1
    const val HEART = 2

    /** One particle: centre, radius, opacity (0..1), colour (0..1 each), shape. */
    data class Spark(val x: Double, val y: Double, val r: Double, val a: Double, val red: Double, val green: Double, val blue: Double, val shape: Int)

    /** A lightning bolt: [points] (x, y pairs) joined by straight lines, at [alpha], with a faint sky [flash]. */
    class Bolt(val points: DoubleArray, val alpha: Double, val flash: Double) {
        val segments get() = points.size / 2 - 1
    }

    const val BOLT_POINTS = 13
    const val BOLT_EVERY = 1.5
    const val BOLT_LASTS = 0.3
    val BOLT_RGB = doubleArrayOf(0.85, 0.9, 1.0)

    fun count(amount: Double) = (8 + 24 * amount).roundToInt().coerceIn(1, MAX)

    /** A repeatable 0..1 number for particle [i], property [k]. */
    fun rnd(i: Int, k: Int): Double {
        var x = i.toLong() * 0x9E3779B97F4A7C15uL.toLong() + k.toLong() * 0x632BE59BD9B4E019L
        x = x xor (x ushr 31); x *= -0x40a7b892e31b1a47L; x = x xor (x ushr 29); x *= -0x6b2fb644ecceee15L; x = x xor (x ushr 32)
        return (x ushr 11).toDouble() / (1L shl 53).toDouble()
    }

    private fun mod(a: Double, b: Double) = a - b * floor(a / b)

    /** The particles of [kind] at [t] on a [w]×[h] frame (empty for kinds that have none). */
    fun sparks(kind: EffectKind, amount: Double, t: Double, w: Int, h: Int): List<Spark> {
        val n = count(amount)
        return when (kind) {
            EffectKind.SNOW -> List(n) { i ->
                val speed = (0.06 + 0.1 * rnd(i, 1)) * h
                val y = mod(rnd(i, 3) * 1.1 * h + speed * t, 1.1 * h) - 0.05 * h
                val x = rnd(i, 4) * w + 0.02 * w * sin(1.3 * t + 2 * PI * rnd(i, 5))
                Spark(x, y, (0.004 + 0.006 * rnd(i, 2)) * h, 0.9, 1.0, 1.0, 1.0, DOT)
            }
            EffectKind.SPARKLE -> List(n) { i ->
                val tw = sin(2 * PI * (t * (0.6 + 0.8 * rnd(i, 4)) + rnd(i, 5)))
                Spark(rnd(i, 1) * w, rnd(i, 2) * h, (0.015 + 0.025 * rnd(i, 3)) * h, max(0.0, tw).pow(2), 1.0, 0.95, 0.8, STAR)
            }
            EffectKind.HEARTS -> List(n) { i ->
                val speed = (0.08 + 0.08 * rnd(i, 1)) * h
                val y = 1.07 * h - mod(rnd(i, 3) * 1.15 * h + speed * t, 1.15 * h)
                val x = rnd(i, 4) * w + 0.03 * w * sin(1.1 * t + 2 * PI * rnd(i, 5))
                val pink = rnd(i, 6)
                Spark(x, y, (0.02 + 0.025 * rnd(i, 2)) * h, 0.85, 1.0, 0.25 + 0.2 * pink, 0.4 + 0.2 * pink, HEART)
            }
            EffectKind.FIREWORKS -> {
                // A burst every second somewhere in the upper part, sparks flying out and falling, fading.
                val b = floor(t).toInt(); val age = t - b
                val cx = (0.2 + 0.6 * rnd(b, 7)) * w; val cy = (0.2 + 0.35 * rnd(b, 8)) * h
                val c = PALETTE[(rnd(b, 9) * PALETTE.size).toInt().coerceAtMost(PALETTE.size - 1)]
                val fade = max(0.0, 1 - age / 0.9)
                List(n) { i ->
                    val j = i + b * 37
                    val ang = 2 * PI * (i + 0.3 * rnd(j, 1)) / n
                    val reach = (0.25 + 0.15 * rnd(j, 2)) * h * age * (1 - 0.35 * age)
                    Spark(cx + cos(ang) * reach, cy + sin(ang) * reach + 0.12 * h * age * age, (0.005 + 0.003 * rnd(j, 3)) * h, fade, c[0], c[1], c[2], DOT)
                }
            }
            else -> emptyList()
        }
    }

    private val PALETTE = listOf(doubleArrayOf(1.0, 0.85, 0.3), doubleArrayOf(1.0, 0.35, 0.35), doubleArrayOf(0.4, 0.8, 1.0), doubleArrayOf(0.7, 1.0, 0.5))

    /** The lightning at [t]: a strike every [BOLT_EVERY] s, flickering out over [BOLT_LASTS] s; null between. */
    fun bolt(amount: Double, t: Double, w: Int, h: Int): Bolt? {
        val s = floor(t / BOLT_EVERY).toInt(); val age = t - s * BOLT_EVERY
        if (age >= BOLT_LASTS || amount <= 0) return null
        val pts = DoubleArray(BOLT_POINTS * 2)
        var x = (0.2 + 0.6 * rnd(s, 11)) * w
        for (k in 0 until BOLT_POINTS) {
            if (k > 0) x += (rnd(s * 31 + k, 12) - 0.5) * 0.12 * w
            pts[2 * k] = x; pts[2 * k + 1] = h * 0.85 * k / (BOLT_POINTS - 1)
        }
        val flicker = (1 - age / BOLT_LASTS) * (0.65 + 0.35 * cos(age * 60))
        return Bolt(pts, min(1.0, (0.5 + amount) * flicker), 0.25 * amount * flicker)
    }

    /** A particle's coverage (0..1) at offset [dx], [dy] pixels from its centre. */
    fun shape(shape: Int, dx: Double, dy: Double, r: Double): Double {
        val qx = dx / r; val qy = dy / r
        return when (shape) {
            STAR -> {
                val core = (1 - hypot(qx, qy) / 0.35).coerceIn(0.0, 1.0)
                val armH = (1 - abs(qy) / 0.1).coerceIn(0.0, 1.0) * (1 - abs(qx)).coerceIn(0.0, 1.0)
                val armV = (1 - abs(qx) / 0.1).coerceIn(0.0, 1.0) * (1 - abs(qy)).coerceIn(0.0, 1.0)
                max(core, max(armH, armV))
            }
            HEART -> {
                val x = qx * 1.2; val y = -qy * 1.2 + 0.25
                val q = x * x + y * y - 1
                (0.5 - (q * q * q - x * x * y * y * y) * 8).coerceIn(0.0, 1.0)
            }
            else -> (1.5 * (1 - hypot(qx, qy))).coerceIn(0.0, 1.0)
        }
    }

    /** How far from its centre a shape can reach, in radii. */
    fun reach(shape: Int) = if (shape == HEART) 1.4 else 1.0

    /** The bolt's coverage at distance [d] pixels from its line on a frame [h] high. */
    fun boltShape(d: Double, h: Int) = min(1.0, (1 - d / (0.0025 * h + 1)).coerceIn(0.0, 1.0) + 0.45 * exp(-d / (0.015 * h)))

    private fun segDist(px: Double, py: Double, ax: Double, ay: Double, bx: Double, by: Double): Double {
        val vx = bx - ax; val vy = by - ay
        val k = (((px - ax) * vx + (py - ay) * vy) / (vx * vx + vy * vy).coerceAtLeast(1e-9)).coerceIn(0.0, 1.0)
        return hypot(px - ax - k * vx, py - ay - k * vy)
    }

    fun boltDistance(b: Bolt, px: Double, py: Double): Double {
        var d = Double.MAX_VALUE
        for (k in 0 until b.segments) d = min(d, segDist(px, py, b.points[2 * k], b.points[2 * k + 1], b.points[2 * k + 2], b.points[2 * k + 3]))
        return d
    }

    /** One-off [Painter.frame]. */
    fun draw(kind: EffectKind, amount: Double, t: Double, w: Int, h: Int): ByteArray = Painter(w, h).frame(kind, amount, t)

    /**
     * Draws overlay frames of one size, reusing its buffers: [frame] is [w]×[h] RGBA, straight alpha,
     * row 0 at the top. Each pixel is evaluated at its centre; particles are laid one over another
     * in order, the bolt last.
     */
    class Painter(private val w: Int, private val h: Int) {
        private val col = FloatArray(w * h * 4) // r, g, b, a in 0..1, straight
        private val out = ByteArray(w * h * 4)

    fun frame(kind: EffectKind, amount: Double, t: Double): ByteArray {
        out.fill(0); col.fill(0f)
        fun over(i: Int, r: Double, g: Double, b: Double, a: Double) {
            if (a <= 0) return
            val k = i * 4
            val da = col[k + 3].toDouble()
            val na = a + da * (1 - a)
            col[k] = ((r * a + col[k] * da * (1 - a)) / na).toFloat()
            col[k + 1] = ((g * a + col[k + 1] * da * (1 - a)) / na).toFloat()
            col[k + 2] = ((b * a + col[k + 2] * da * (1 - a)) / na).toFloat()
            col[k + 3] = na.toFloat()
        }
        for (s in sparks(kind, amount, t, w, h)) {
            if (s.a <= 0) continue
            val e = s.r * reach(s.shape) + 1
            for (y in max(0, floor(s.y - e).toInt())..min(h - 1, (s.y + e).toInt())) {
                for (x in max(0, floor(s.x - e).toInt())..min(w - 1, (s.x + e).toInt())) {
                    over(y * w + x, s.red, s.green, s.blue, s.a * shape(s.shape, x + 0.5 - s.x, y + 0.5 - s.y, s.r))
                }
            }
        }
        if (kind == EffectKind.LIGHTNING) bolt(amount, t, w, h)?.let { b ->
            for (y in 0 until h) for (x in 0 until w) {
                val d = boltDistance(b, x + 0.5, y + 0.5)
                over(y * w + x, BOLT_RGB[0], BOLT_RGB[1], BOLT_RGB[2], max(b.flash, b.alpha * boltShape(d, h)))
            }
        }
        for (i in 0 until w * h) {
            val k = i * 4
            if (col[k + 3] <= 0f) continue
            for (c in 0..3) out[k + c] = (col[k + c] * 255 + 0.5f).toInt().coerceIn(0, 255).toByte()
        }
        return out
    }
    }
}
