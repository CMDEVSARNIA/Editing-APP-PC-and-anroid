package com.editforge.core.geometry

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

data class Pt(val x: Double, val y: Double) {
    operator fun plus(o: Pt) = Pt(x + o.x, y + o.y)
    operator fun minus(o: Pt) = Pt(x - o.x, y - o.y)
    operator fun times(k: Double) = Pt(x * k, y * k)
}

/** Corners of the unit square in TL, TR, BR, BL order (the order every quad here uses). */
val UNIT_SQUARE = listOf(Pt(0.0, 0.0), Pt(1.0, 0.0), Pt(1.0, 1.0), Pt(0.0, 1.0))

/** A 2-D projective transform (row-major 3×3, h[8] = 1 after normalisation). */
class Homography(val h: DoubleArray) {
    init { require(h.size == 9) }

    fun apply(p: Pt): Pt {
        val w = h[6] * p.x + h[7] * p.y + h[8]
        val ww = if (abs(w) < 1e-12) 1e-12 else w
        return Pt((h[0] * p.x + h[1] * p.y + h[2]) / ww, (h[3] * p.x + h[4] * p.y + h[5]) / ww)
    }

    fun apply(ps: List<Pt>) = ps.map(::apply)

    /** this ∘ other: apply [other] first. */
    operator fun times(o: Homography): Homography {
        val a = h; val b = o.h
        return Homography(DoubleArray(9) { i ->
            val r = i / 3; val c = i % 3
            a[r * 3] * b[c] + a[r * 3 + 1] * b[3 + c] + a[r * 3 + 2] * b[6 + c]
        }).normalized()
    }

    fun inverse(): Homography {
        val m = h
        val det = m[0] * (m[4] * m[8] - m[5] * m[7]) - m[1] * (m[3] * m[8] - m[5] * m[6]) + m[2] * (m[3] * m[7] - m[4] * m[6])
        val d = if (abs(det) < 1e-18) 1e-18 else det
        return Homography(doubleArrayOf(
            (m[4] * m[8] - m[5] * m[7]) / d, (m[2] * m[7] - m[1] * m[8]) / d, (m[1] * m[5] - m[2] * m[4]) / d,
            (m[5] * m[6] - m[3] * m[8]) / d, (m[0] * m[8] - m[2] * m[6]) / d, (m[2] * m[3] - m[0] * m[5]) / d,
            (m[3] * m[7] - m[4] * m[6]) / d, (m[1] * m[6] - m[0] * m[7]) / d, (m[0] * m[4] - m[1] * m[3]) / d,
        )).normalized()
    }

    fun normalized(): Homography = if (abs(h[8]) < 1e-12) this else Homography(DoubleArray(9) { h[it] / h[8] })

    companion object {
        val IDENTITY = Homography(doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0))

        /** The homography taking the four [src] points to the four [dst] points. */
        fun fromQuads(src: List<Pt>, dst: List<Pt>): Homography = fit(src, dst) ?: IDENTITY

        /**
         * Least-squares homography from ≥4 correspondences (exact for 4), with Hartley normalisation.
         * Null if the points are degenerate.
         */
        fun fit(src: List<Pt>, dst: List<Pt>): Homography? {
            if (src.size < 4 || src.size != dst.size) return null
            val (ns, ts) = normalizer(src); val (nd, td) = normalizer(dst)
            val a = ns.map { ts.apply(it) }; val b = nd.map { td.apply(it) }
            // Unknowns h0..h7 with h8 = 1: normal equations of the 2n×8 system.
            val ata = Array(8) { DoubleArray(8) }; val atb = DoubleArray(8)
            fun row(r: DoubleArray, rhs: Double) {
                for (i in 0 until 8) { atb[i] += r[i] * rhs; for (j in 0 until 8) ata[i][j] += r[i] * r[j] }
            }
            for (k in a.indices) {
                val (x, y) = a[k].x to a[k].y; val (u, v) = b[k].x to b[k].y
                row(doubleArrayOf(x, y, 1.0, 0.0, 0.0, 0.0, -u * x, -u * y), u)
                row(doubleArrayOf(0.0, 0.0, 0.0, x, y, 1.0, -v * x, -v * y), v)
            }
            val sol = solve(ata, atb) ?: return null
            val hn = Homography(DoubleArray(9) { if (it < 8) sol[it] else 1.0 })
            return (td.inverse() * hn * ts).normalized()
        }

        private fun normalizer(p: List<Pt>): Pair<List<Pt>, Homography> {
            val cx = p.sumOf { it.x } / p.size; val cy = p.sumOf { it.y } / p.size
            val d = p.sumOf { hypot(it.x - cx, it.y - cy) } / p.size
            val s = if (d < 1e-12) 1.0 else sqrt(2.0) / d
            return p to Homography(doubleArrayOf(s, 0.0, -s * cx, 0.0, s, -s * cy, 0.0, 0.0, 1.0))
        }

        /** Gaussian elimination with partial pivoting. */
        internal fun solve(m: Array<DoubleArray>, rhs: DoubleArray): DoubleArray? {
            val n = rhs.size
            val a = Array(n) { m[it].copyOf() }; val b = rhs.copyOf()
            for (c in 0 until n) {
                var p = c
                for (r in c + 1 until n) if (abs(a[r][c]) > abs(a[p][c])) p = r
                if (abs(a[p][c]) < 1e-12) return null
                val t = a[c]; a[c] = a[p]; a[p] = t
                val tb = b[c]; b[c] = b[p]; b[p] = tb
                for (r in c + 1 until n) {
                    val f = a[r][c] / a[c][c]
                    if (f == 0.0) continue
                    for (k in c until n) a[r][k] -= f * a[c][k]
                    b[r] -= f * b[c]
                }
            }
            val x = DoubleArray(n)
            for (r in n - 1 downTo 0) {
                var s = b[r]
                for (k in r + 1 until n) s -= a[r][k] * x[k]
                x[r] = s / a[r][r]
            }
            return x
        }

        /** Best rotation + uniform scale + translation taking [src] onto [dst] (least squares). */
        fun similarity(src: List<Pt>, dst: List<Pt>): Homography {
            val n = src.size.toDouble()
            val sc = Pt(src.sumOf { it.x } / n, src.sumOf { it.y } / n)
            val dc = Pt(dst.sumOf { it.x } / n, dst.sumOf { it.y } / n)
            var a = 0.0; var b = 0.0; var ss = 0.0
            for (i in src.indices) {
                val p = src[i] - sc; val q = dst[i] - dc
                a += p.x * q.x + p.y * q.y; b += p.x * q.y - p.y * q.x; ss += p.x * p.x + p.y * p.y
            }
            if (ss < 1e-12) return translation(dc - sc)
            val angle = atan2(b, a); val scale = hypot(a, b) / ss
            val c = cos(angle) * scale; val s = sin(angle) * scale
            return Homography(doubleArrayOf(c, -s, dc.x - (c * sc.x - s * sc.y), s, c, dc.y - (s * sc.x + c * sc.y), 0.0, 0.0, 1.0))
        }

        fun translation(d: Pt) = Homography(doubleArrayOf(1.0, 0.0, d.x, 0.0, 1.0, d.y, 0.0, 0.0, 1.0))
    }
}
