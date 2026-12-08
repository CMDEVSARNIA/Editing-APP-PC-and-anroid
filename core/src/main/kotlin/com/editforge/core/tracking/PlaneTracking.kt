package com.editforge.core.tracking

import com.editforge.core.geometry.Homography
import com.editforge.core.geometry.Pt
import com.editforge.core.model.Clip
import com.editforge.core.model.Media
import com.editforge.core.model.QuadSample
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Planar ("surface") tracking, like a corner-pin track in After Effects or Mocha: follows a flat
 * surface (a wall, a screen, a sign, a table) through the shot, including perspective changes.
 *
 * Corner features inside the surface are followed with pyramidal Lucas–Kanade optical flow (checked
 * forwards and backwards), and a RANSAC homography between frames moves the surface's four
 * corners. Features are topped up when too many are lost. Pure Kotlin, same result on every device.
 */
object PlaneTracking {
    const val WIDTH = 320
    private const val MAX_FRAMES = 1800

    /**
     * Tracks the surface [quad] (TL, TR, BR, BL, relative to the source frame), drawn on the frame at
     * source time [anchorUs], through the whole clip, forwards and backwards.
     */
    fun run(
        source: FrameSource, clip: Clip, media: Media, anchorUs: Long, quad: List<Pt>,
        progress: (Float) -> Unit = {}, cancelled: () -> Boolean = { false },
    ): List<QuadSample>? {
        val fromUs = clip.inUs
        val toUs = clip.inUs + (clip.durationUs * clip.speed).toLong()
        val lenS = (toUs - fromUs) / 1_000_000.0
        val fps = if (lenS <= 0 || lenS * 15 <= MAX_FRAMES) 15 else (MAX_FRAMES / lenS).toInt().coerceAtLeast(1)
        val height = if (media.width > 0 && media.height > 0) ((WIDTH * media.height.toDouble() / media.width) / 2).roundToInt() * 2 else 180
        val frames = ArrayList<Pair<Long, GrayFrame>>()
        source.read(media, fromUs, toUs, fps, WIDTH, height.coerceIn(16, 1280)) { t, f ->
            frames += t to f
            progress(0.5f * ((t - fromUs).toFloat() / (toUs - fromUs).coerceAtLeast(1)).coerceIn(0f, 1f))
            !cancelled()
        }
        if (frames.isEmpty() || cancelled()) return null
        return track(frames, anchorUs, quad, { progress(0.5f + it / 2) }, cancelled)
    }

    /** Tracks through time-ordered [frames] from the one nearest [anchorUs]; corners relative to the frame. */
    fun track(
        frames: List<Pair<Long, GrayFrame>>, anchorUs: Long, quad: List<Pt>,
        progress: (Float) -> Unit = {}, cancelled: () -> Boolean = { false },
    ): List<QuadSample>? {
        if (frames.isEmpty()) return emptyList()
        val w = frames[0].second.width; val h = frames[0].second.height
        val anchor = frames.indices.minBy { abs(frames[it].first - anchorUs) }
        val quadPx = quad.map { Pt(it.x * w, it.y * h) }
        val out = arrayOfNulls<QuadSample>(frames.size)
        fun record(i: Int, q: List<Pt>) {
            out[i] = QuadSample(frames[i].first, q.flatMap { listOf((it.x / w).toFloat(), (it.y / h).toFloat()) })
        }
        record(anchor, quadPx)
        var done = 0
        val pyramids = HashMap<Int, List<Img>>()
        fun pyr(i: Int) = pyramids.getOrPut(i) { pyramid(Img.of(frames[i].second)) }
        // Features on the anchor frame: every later frame is re-matched against these, so per-frame
        // errors cannot pile up (chaining frame-to-frame homographies alone drifts steadily).
        val ref = features(pyr(anchor)[0], quadPx)
        for (dir in intArrayOf(1, -1)) {
            var total = Homography.IDENTITY
            var pts = ref
            var i = anchor
            while (i + dir in frames.indices) {
                if (cancelled()) return null
                val j = i + dir
                val a = pyr(i); val b = pyr(j)
                val (from, to) = flow(a, b, pts)
                val step = if (from.size >= 6) ransac(from, to) else null
                if (step != null) {
                    total = (step.first * total)
                    pts = step.second
                }
                refine(pyr(anchor), b, ref, total)?.let { total = it }
                val q = total.apply(quadPx)
                record(j, q)
                if (step == null) pts = features(b[0], q)
                else if (pts.size < 40) pts = (pts + features(b[0], q)).distinctBy { (it.x / 3).roundToInt() * 10_000 + (it.y / 3).roundToInt() }
                pyramids.remove(i - dir) // keep memory flat
                i = j
                progress((++done).toFloat() / frames.size)
            }
            pyramids.keys.retainAll(setOf(anchor))
        }
        return out.filterNotNull()
    }

    // ---- images ---------------------------------------------------------------------------------

    internal class Img(val w: Int, val h: Int, val px: FloatArray) {
        fun at(x: Int, y: Int) = px[y.coerceIn(0, h - 1) * w + x.coerceIn(0, w - 1)]
        fun sample(x: Double, y: Double): Float {
            val x0 = kotlin.math.floor(x).toInt(); val y0 = kotlin.math.floor(y).toInt()
            val fx = (x - x0).toFloat(); val fy = (y - y0).toFloat()
            val a = at(x0, y0); val b = at(x0 + 1, y0); val c = at(x0, y0 + 1); val d = at(x0 + 1, y0 + 1)
            return (a * (1 - fx) + b * fx) * (1 - fy) + (c * (1 - fx) + d * fx) * fy
        }
        fun half(): Img {
            val nw = max(1, w / 2); val nh = max(1, h / 2)
            return Img(nw, nh, FloatArray(nw * nh) { i ->
                val x = (i % nw) * 2; val y = (i / nw) * 2
                (at(x, y) + at(x + 1, y) + at(x, y + 1) + at(x + 1, y + 1)) / 4
            })
        }
        companion object {
            fun of(f: GrayFrame) = Img(f.width, f.height, FloatArray(f.width * f.height) { (f.px[it].toInt() and 0xFF).toFloat() })
        }
    }

    private const val LEVELS = 3
    private const val HALF_WIN = 5

    internal fun pyramid(base: Img): List<Img> {
        val l = mutableListOf(base)
        repeat(LEVELS - 1) { l += l.last().half() }
        return l
    }

    private fun inside(p: Pt, q: List<Pt>): Boolean {
        var sign = 0
        for (i in 0 until 4) {
            val a = q[i]; val b = q[(i + 1) % 4]
            val cross = (b.x - a.x) * (p.y - a.y) - (b.y - a.y) * (p.x - a.x)
            val s = if (cross > 0) 1 else if (cross < 0) -1 else 0
            if (s != 0) { if (sign == 0) sign = s else if (s != sign) return false }
        }
        return true
    }

    /** Shi–Tomasi corners inside quad [q], strongest first, spaced apart. */
    internal fun features(img: Img, quad: List<Pt>, maxCount: Int = 150, minDist: Int = 6): List<Pt> {
        // Stay off the surface's edges: a window straddling the border sees the background move differently.
        val c = Pt(quad.sumOf { it.x } / 4, quad.sumOf { it.y } / 4)
        val q = quad.map { c + (it - c) * 0.9 }
        val x0 = max(2, q.minOf { it.x }.toInt()); val x1 = min(img.w - 3, q.maxOf { it.x }.toInt())
        val y0 = max(2, q.minOf { it.y }.toInt()); val y1 = min(img.h - 3, q.maxOf { it.y }.toInt())
        if (x1 <= x0 || y1 <= y0) return emptyList()
        val cand = ArrayList<Triple<Int, Int, Float>>()
        for (y in y0..y1) for (x in x0..x1) {
            if (!inside(Pt(x.toDouble(), y.toDouble()), q)) continue
            var gxx = 0f; var gyy = 0f; var gxy = 0f
            for (dy in -2..2) for (dx in -2..2) {
                val ix = (img.at(x + dx + 1, y + dy) - img.at(x + dx - 1, y + dy)) / 2
                val iy = (img.at(x + dx, y + dy + 1) - img.at(x + dx, y + dy - 1)) / 2
                gxx += ix * ix; gyy += iy * iy; gxy += ix * iy
            }
            val tr = gxx + gyy; val det = gxx * gyy - gxy * gxy
            val minEig = tr / 2 - sqrt(max(0f, tr * tr / 4 - det))
            cand += Triple(x, y, minEig)
        }
        if (cand.isEmpty()) return emptyList()
        cand.sortByDescending { it.third }
        val floor = cand[0].third * 0.02f
        val picked = ArrayList<Pt>()
        for ((x, y, e) in cand) {
            if (e < floor || e < 4f || picked.size >= maxCount) break
            if (picked.none { abs(it.x - x) < minDist && abs(it.y - y) < minDist }) picked += Pt(x.toDouble(), y.toDouble())
        }
        return picked
    }

    /** Pyramidal Lucas–Kanade; returns matched (from, to) points that pass the forward–backward check. */
    internal fun flow(a: List<Img>, b: List<Img>, pts: List<Pt>): Pair<List<Pt>, List<Pt>> {
        val from = ArrayList<Pt>(); val to = ArrayList<Pt>()
        for (p in pts) {
            val f = lk(a, b, p) ?: continue
            val back = lk(b, a, f) ?: continue
            if (abs(back.x - p.x) + abs(back.y - p.y) > 1.0) continue
            from += p; to += f
        }
        return from to to
    }

    /**
     * Re-matches the anchor frame's [ref] features straight into frame [b], starting from where the
     * current estimate [total] puts them, and solves anchor → now in one go. Null when too few agree
     * (a large change of viewpoint, or the surface is covered): the chained estimate then stands.
     */
    private fun refine(anchor: List<Img>, b: List<Img>, ref: List<Pt>, total: Homography): Homography? {
        if (ref.size < 8) return null
        val from = ArrayList<Pt>(); val to = ArrayList<Pt>()
        for (p in ref) {
            val guess = total.apply(p)
            val f = lk(anchor, b, p, guess) ?: continue
            if (abs(f.x - guess.x) + abs(f.y - guess.y) > 6) continue // matched something else
            val back = lk(b, anchor, f, p) ?: continue
            if (abs(back.x - p.x) + abs(back.y - p.y) > 1.0) continue
            from += p; to += f
        }
        if (from.size < max(8, ref.size / 4)) return null
        val (hm, inliers) = ransac(from, to, threshold = 1.0) ?: return null
        return if (inliers.size >= max(8, ref.size / 4)) hm else null
    }

    private fun lk(a: List<Img>, b: List<Img>, p: Pt, guess: Pt = p): Pt? {
        val top = 1.0 / (1 shl (LEVELS - 1))
        var gx = (guess.x - p.x) * top; var gy = (guess.y - p.y) * top
        for (level in LEVELS - 1 downTo 0) {
            val s = 1.0 / (1 shl level)
            val I = a[level]; val J = b[level]
            val px = p.x * s; val py = p.y * s
            val n = (2 * HALF_WIN + 1) * (2 * HALF_WIN + 1)
            val ix = FloatArray(n); val iy = FloatArray(n); val iv = FloatArray(n)
            var gxx = 0.0; var gyy = 0.0; var gxy = 0.0
            var k = 0
            for (dy in -HALF_WIN..HALF_WIN) for (dx in -HALF_WIN..HALF_WIN) {
                val x = px + dx; val y = py + dy
                val vx = (I.sample(x + 1, y) - I.sample(x - 1, y)) / 2
                val vy = (I.sample(x, y + 1) - I.sample(x, y - 1)) / 2
                ix[k] = vx; iy[k] = vy; iv[k] = I.sample(x, y)
                gxx += vx * vx; gyy += vy * vy; gxy += vx * vy
                k++
            }
            val det = gxx * gyy - gxy * gxy
            val tr = gxx + gyy
            val minEig = (tr / 2 - sqrt(max(0.0, tr * tr / 4 - det))) / n
            if (minEig < 1e-3 || abs(det) < 1e-9) return null
            var vx = 0.0; var vy = 0.0
            for (iter in 0 until 12) {
                var bx = 0.0; var by = 0.0
                k = 0
                for (dy in -HALF_WIN..HALF_WIN) for (dx in -HALF_WIN..HALF_WIN) {
                    val diff = iv[k] - J.sample(px + gx + vx + dx, py + gy + vy + dy)
                    bx += diff * ix[k]; by += diff * iy[k]
                    k++
                }
                val ddx = (gyy * bx - gxy * by) / det
                val ddy = (gxx * by - gxy * bx) / det
                vx += ddx; vy += ddy
                if (ddx * ddx + ddy * ddy < 1e-4) break
            }
            if (level > 0) { gx = (gx + vx) * 2; gy = (gy + vy) * 2 } else { gx += vx; gy += vy }
        }
        val out = Pt(p.x + gx, p.y + gy)
        val base = a[0]
        return if (out.x < 0 || out.y < 0 || out.x > base.w - 1 || out.y > base.h - 1) null else out
    }

    /** Robust homography (from → to) and the inlier destinations. */
    internal fun ransac(from: List<Pt>, to: List<Pt>, threshold: Double = 1.5): Pair<Homography, List<Pt>>? {
        val rnd = Random(from.size * 31 + 7)
        var bestInliers = IntArray(0)
        repeat(250) {
            val idx = IntArray(4) { rnd.nextInt(from.size) }
            if (idx.toSet().size < 4) return@repeat
            val hm = Homography.fit(idx.map { from[it] }, idx.map { to[it] }) ?: return@repeat
            val inl = from.indices.filter { i -> val q = hm.apply(from[i]); abs(q.x - to[i].x) + abs(q.y - to[i].y) < threshold * 1.5 }
            if (inl.size > bestInliers.size) bestInliers = inl.toIntArray()
        }
        if (bestInliers.size < 6) return null
        val hm = Homography.fit(bestInliers.map { from[it] }, bestInliers.map { to[it] }) ?: return null
        return hm to bestInliers.map { to[it] }
    }
}
