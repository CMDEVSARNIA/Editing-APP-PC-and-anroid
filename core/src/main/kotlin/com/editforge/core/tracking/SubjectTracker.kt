package com.editforge.core.tracking

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** An 8-bit grayscale frame for analysis (small: ~256 px wide). */
class GrayFrame(val width: Int, val height: Int, val px: ByteArray) {
    init { require(px.size >= width * height) }
    operator fun get(x: Int, y: Int): Int = px[y * width + x].toInt() and 0xFF

    /** Summed-area table, (width+1)×(height+1), for O(1) box averages. */
    internal val integral: LongArray by lazy {
        val w1 = width + 1
        val t = LongArray(w1 * (height + 1))
        for (y in 0 until height) {
            var row = 0L
            for (x in 0 until width) {
                row += get(x, y)
                t[(y + 1) * w1 + x + 1] = t[y * w1 + x + 1] + row
            }
        }
        t
    }

    /** Average brightness of the box [x0,x1)×[y0,y1) (pixels, clamped to the frame). */
    internal fun boxMean(x0: Double, y0: Double, x1: Double, y1: Double): Float {
        val a = x0.roundToInt().coerceIn(0, width - 1); val b = max(a + 1, x1.roundToInt().coerceIn(1, width))
        val c = y0.roundToInt().coerceIn(0, height - 1); val d = max(c + 1, y1.roundToInt().coerceIn(1, height))
        val w1 = width + 1
        val sum = integral[d * w1 + b] - integral[c * w1 + b] - integral[d * w1 + a] + integral[c * w1 + a]
        return sum.toFloat() / ((b - a) * (d - c))
    }
}

/** A box relative to the frame (0–1), top-left origin. */
data class NormBox(val x: Float, val y: Float, val w: Float, val h: Float) {
    val cx get() = x + w / 2
    val cy get() = y + h / 2
}

/**
 * Follows one subject from frame to frame by normalized cross-correlation template matching, at a
 * coarse resolution (template ≤ 32 cells), over three scales so the box grows and shrinks with it.
 * The template slowly adapts to the subject's changing look, anchored to the first appearance so
 * it doesn't drift onto the background. Pure Kotlin: the same results on Windows and Android.
 */
class SubjectTracker(first: GrayFrame, box: NormBox) {
    private var cx = box.cx.toDouble() * first.width
    private var cy = box.cy.toDouble() * first.height
    private var bw = max(4.0, box.w.toDouble() * first.width)
    private var bh = max(4.0, box.h.toDouble() * first.height)
    private val tw: Int
    private val th: Int
    private var template: FloatArray
    private val original: FloatArray
    private var radiusBoost = 1.0

    /** How sure the last update was (NCC score, −1..1). */
    var confidence = 1f
        private set

    init {
        val cells = ceil(max(bw, bh) / MAX_CELLS).coerceAtLeast(1.0)
        tw = max(6, (bw / cells).roundToInt())
        th = max(6, (bh / cells).roundToInt())
        template = normalize(sample(first, cx, cy, bw / tw, bh / th, tw, th))
        original = template.copyOf()
    }

    fun boxIn(frame: GrayFrame) = NormBox(
        ((cx - bw / 2) / frame.width).toFloat(), ((cy - bh / 2) / frame.height).toFloat(),
        (bw / frame.width).toFloat(), (bh / frame.height).toFloat(),
    )

    /** Finds the subject in [frame]; returns the confidence. A lost subject keeps its last place. */
    fun update(frame: GrayFrame): Float {
        val r = (max(4.0, max(tw, th) * 0.6) * radiusBoost).roundToInt().coerceAtMost(max(tw, th) * 3)
        var best = -2f; var bestS = 1.0; var bestDx = 0.0; var bestDy = 0.0
        var bestPatch: FloatArray? = null
        for (s in SCALES) {
            val cw = bw * s / tw; val ch = bh * s / th
            val sw = tw + 2 * r; val sh = th + 2 * r
            val region = sample(frame, cx, cy, cw, ch, sw, sh)
            val scores = ncc(region, sw, sh)
            var bi = 0
            for (i in scores.indices) if (scores[i] > scores[bi]) bi = i
            val score = scores[bi] - (if (s == 1.0) 0f else SCALE_PENALTY)
            if (score > best) {
                val px = bi % (2 * r + 1); val py = bi / (2 * r + 1)
                val n = 2 * r + 1
                fun sc(x: Int, y: Int) = scores[y.coerceIn(0, n - 1) * n + x.coerceIn(0, n - 1)]
                val subX = if (px in 1 until n - 1) parabola(sc(px - 1, py), sc(px, py), sc(px + 1, py)) else 0.0
                val subY = if (py in 1 until n - 1) parabola(sc(px, py - 1), sc(px, py), sc(px, py + 1)) else 0.0
                best = score; bestS = s
                bestDx = (px - r + subX) * cw; bestDy = (py - r + subY) * ch
                bestPatch = FloatArray(tw * th) { i -> region[(py + i / tw) * sw + px + i % tw] }
            }
        }
        confidence = best
        if (best < LOST) {
            radiusBoost = min(4.0, radiusBoost * 1.5)
            return best
        }
        radiusBoost = 1.0
        cx = (cx + bestDx).coerceIn(0.0, frame.width.toDouble())
        cy = (cy + bestDy).coerceIn(0.0, frame.height.toDouble())
        bw = (bw * bestS).coerceIn(4.0, frame.width.toDouble())
        bh = (bh * bestS).coerceIn(4.0, frame.height.toDouble())
        if (best > ADAPT) {
            val p = normalize(bestPatch!!)
            template = normalize(FloatArray(template.size) { i -> 0.82f * template[i] + 0.12f * p[i] + 0.06f * original[i] })
        }
        return best
    }

    /** NCC of the template at every offset of [region] (sw×sh); result is (sw−tw+1)×(sh−th+1). */
    private fun ncc(region: FloatArray, sw: Int, sh: Int): FloatArray {
        val nx = sw - tw + 1; val ny = sh - th + 1
        val s1 = DoubleArray((sw + 1) * (sh + 1)); val s2 = DoubleArray((sw + 1) * (sh + 1))
        for (y in 0 until sh) {
            var r1 = 0.0; var r2 = 0.0
            for (x in 0 until sw) {
                val v = region[y * sw + x].toDouble(); r1 += v; r2 += v * v
                s1[(y + 1) * (sw + 1) + x + 1] = s1[y * (sw + 1) + x + 1] + r1
                s2[(y + 1) * (sw + 1) + x + 1] = s2[y * (sw + 1) + x + 1] + r2
            }
        }
        val n = (tw * th).toDouble()
        val out = FloatArray(nx * ny)
        for (oy in 0 until ny) for (ox in 0 until nx) {
            var dot = 0.0
            for (ty in 0 until th) {
                val ro = (oy + ty) * sw + ox; val to = ty * tw
                for (tx in 0 until tw) dot += region[ro + tx] * template[to + tx]
            }
            fun rect(t: DoubleArray) = t[(oy + th) * (sw + 1) + ox + tw] - t[oy * (sw + 1) + ox + tw] -
                t[(oy + th) * (sw + 1) + ox] + t[oy * (sw + 1) + ox]
            val sum = rect(s1); val sq = rect(s2)
            val variance = sq - sum * sum / n
            out[oy * nx + ox] = if (variance < 1e-3) 0f else (dot / sqrt(variance)).toFloat()
        }
        return out
    }

    companion object {
        private const val MAX_CELLS = 32.0
        private val SCALES = doubleArrayOf(1.0, 0.95, 1.05)
        private const val SCALE_PENALTY = 0.01f
        private const val LOST = 0.35f
        private const val ADAPT = 0.6f

        /** A w×h grid of box averages centred on (cx, cy) with cells cw×ch pixels. */
        private fun sample(f: GrayFrame, cx: Double, cy: Double, cw: Double, ch: Double, w: Int, h: Int): FloatArray {
            val x0 = cx - cw * w / 2; val y0 = cy - ch * h / 2
            return FloatArray(w * h) { i ->
                val x = x0 + (i % w) * cw; val y = y0 + (i / w) * ch
                f.boxMean(x, y, x + cw, y + ch)
            }
        }

        /** Zero mean, unit length (so a dot product with a patch is its correlation). */
        private fun normalize(a: FloatArray): FloatArray {
            val mean = a.average().toFloat()
            var len = 0.0
            for (v in a) len += (v - mean).toDouble() * (v - mean)
            val k = if (len < 1e-6) 0f else (1 / sqrt(len)).toFloat()
            return FloatArray(a.size) { (a[it] - mean) * k }
        }

        private fun parabola(l: Float, c: Float, r: Float): Double {
            val d = l - 2 * c + r
            return if (abs(d) < 1e-6) 0.0 else (0.5 * (l - r) / d).coerceIn(-0.5, 0.5)
        }
    }
}
