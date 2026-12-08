package com.editforge.core.model

import com.editforge.core.geometry.Homography
import com.editforge.core.geometry.Pt
import com.editforge.core.geometry.UNIT_SQUARE
import java.util.Locale
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * A layer's own placement, relative to its default spot (media: fitted and centred; text: centred,
 * 72% down). [dx]/[dy] are fractions of the canvas, [rotation] is degrees clockwise.
 * When the layer is pinned to a surface the same values move it within that surface.
 */
data class Transform(val dx: Double = 0.0, val dy: Double = 0.0, val scale: Double = 1.0, val rotation: Double = 0.0) {
    companion object { val NONE = Transform() }
}

enum class AttachMode {
    /** Corner pin: the layer is stretched onto the tracked surface, perspective and all. */
    PIN,
    /** The layer keeps its own shape and moves, turns and scales with the surface (like AE parenting to a tracked null). */
    FOLLOW,
}

data class Attachment(val trackerId: String, val mode: AttachMode)

/** The tracked surface's four corners (TL, TR, BR, BL, relative to the source frame) at a source time. */
data class QuadSample(val timeUs: Long, val corners: List<Float>) {
    fun pts() = (0 until 4).map { Pt(corners[it * 2].toDouble(), corners[it * 2 + 1].toDouble()) }
}

/**
 * A surface tracked through a clip's footage (a planar track). [anchorUs] is the source time where
 * the surface was drawn; layers attached to it are placed relative to that moment.
 */
data class PlaneTracker(val id: String, val clipId: String, val name: String, val anchorUs: Long, val samples: List<QuadSample>) {
    /** The surface at source time [srcUs] (linear between samples, held at the ends). */
    fun quadAt(srcUs: Long): List<Pt> {
        val s = samples
        if (s.isEmpty()) return UNIT_SQUARE
        if (srcUs <= s.first().timeUs) return s.first().pts()
        if (srcUs >= s.last().timeUs) return s.last().pts()
        var lo = 0; var hi = s.size - 1
        while (hi - lo > 1) { val mid = (lo + hi) / 2; if (s[mid].timeUs <= srcUs) lo = mid else hi = mid }
        val k = (srcUs - s[lo].timeUs).toDouble() / (s[hi].timeUs - s[lo].timeUs)
        val a = s[lo].pts(); val b = s[hi].pts()
        return a.indices.map { a[it] + (b[it] - a[it]) * k }
    }

    fun encode(): String = "1;" + samples.joinToString(";") { q ->
        (listOf((q.timeUs / 1000).toString()) + q.corners.map { String.format(Locale.US, "%.5f", it) }).joinToString(",")
    }

    companion object {
        fun decode(s: String?): List<QuadSample>? {
            if (s == null || !s.startsWith("1;")) return null
            return s.substring(2).split(';').filter { it.isNotBlank() }.mapNotNull { part ->
                val v = part.split(',')
                if (v.size != 9) null else runCatching { QuadSample(v[0].toLong() * 1000, v.drop(1).map { it.toFloat() }) }.getOrNull()
            }.takeIf { it.isNotEmpty() }
        }
    }
}

/**
 * Where every placed layer's corners go on the canvas at a moment. Both renderers draw placed layers
 * by warping the layer's picture onto these four corners (FFmpeg `perspective` on Windows, a
 * perspective matrix in Media3 on Android), so moves, pins and follows match exactly.
 * Coordinates are canvas pixels for a [w]×[h] output; corners are TL, TR, BR, BL.
 */
object LayerGeometry {
    /** Text box: 90% of the canvas wide, lines × 1.5 × font size tall, centred 72% down. Font size 4.5% of the height. */
    fun fontPx(h: Int, style: TextStyle = TextStyle.DEFAULT) = (h * 0.045 * style.size).roundToInt().coerceAtLeast(10)

    /** The text layer's box: 90% of the canvas wide, tall enough for its lines (and a label's padding). */
    fun textBoxSize(text: String, w: Int, h: Int, style: TextStyle = TextStyle.DEFAULT): Pair<Int, Int> {
        val lines = text.lines().size.coerceAtLeast(1)
        val f = fontPx(h, style)
        return ((w * 0.9).roundToInt() / 2 * 2) to ((lines * f * 1.5 + f * 0.6).roundToInt() / 2 * 2)
    }

    /** The layer's rectangle before its transform: fitted media, or the text box. */
    fun baseRect(p: Project, c: Clip, w: Int, h: Int): List<Pt>? {
        val m = p.mediaOf(c)
        val (bw, bh, cy) = when {
            m != null && m.kind != MediaKind.AUDIO -> {
                val mw = m.width.takeIf { it > 0 } ?: w; val mh = m.height.takeIf { it > 0 } ?: h
                val s = minOf(w.toDouble() / mw, h.toDouble() / mh)
                Triple(mw * s, mh * s, h / 2.0)
            }
            !c.text.isNullOrBlank() -> { val (tw, th) = textBoxSize(c.text, w, h, c.style); Triple(tw.toDouble(), th.toDouble(), h * 0.72) }
            else -> return null
        }
        val cx = w / 2.0
        return listOf(Pt(cx - bw / 2, cy - bh / 2), Pt(cx + bw / 2, cy - bh / 2), Pt(cx + bw / 2, cy + bh / 2), Pt(cx - bw / 2, cy + bh / 2))
    }

    /** Applies [t] to a rectangle (move by a fraction of [w]×[h], scale and rotate about its centre). */
    fun transformed(rect: List<Pt>, t: Transform, w: Double, h: Double): List<Pt> {
        val c = Pt(rect.sumOf { it.x } / 4, rect.sumOf { it.y } / 4)
        val to = c + Pt(t.dx * w, t.dy * h)
        val a = Math.toRadians(t.rotation); val cs = cos(a); val sn = sin(a)
        return rect.map { q ->
            val d = (q - c) * t.scale
            Pt(to.x + d.x * cs - d.y * sn, to.y + d.x * sn + d.y * cs)
        }
    }

    /** Source frame (0–1) → canvas pixels for an unattached visual clip at timeline time [t]. */
    fun sourceToCanvas(p: Project, c: Clip, t: Long, w: Int, h: Int): Homography? {
        val m = p.mediaOf(c) ?: return null
        val cam = c.camera
        if (cam != null && m.kind == MediaKind.VIDEO && m.width > 0 && m.height > 0) {
            val r = cam.cropAt(RenderPlan.sourceTimeUs(c, t.coerceIn(c.startUs, c.endUs - 1)), m.width, m.height, w, h)
            val sx = w / r.w; val sy = h / r.h
            return Homography(doubleArrayOf(sx, 0.0, -r.x * sx, 0.0, sy, -r.y * sy, 0.0, 0.0, 1.0))
        }
        val rect = baseRect(p, c, w, h) ?: return null
        return Homography.fromQuads(UNIT_SQUARE, transformed(rect, c.transformAt(t), w.toDouble(), h.toDouble()))
    }

    /** A tracker's surface on the canvas at timeline time [t] (as its footage is shown then), or null. */
    fun trackerQuad(p: Project, tr: PlaneTracker, t: Long, w: Int, h: Int): List<Pt>? {
        val host = p.clip(tr.clipId) ?: return null
        val toCanvas = sourceToCanvas(p, host, t, w, h) ?: return null
        return toCanvas.apply(tr.quadAt(RenderPlan.sourceTimeUs(host, t.coerceIn(host.startUs, host.endUs - 1))))
    }

    /** Timeline time at which [tr]'s anchor frame is shown. */
    private fun anchorTimeUs(p: Project, tr: PlaneTracker): Long? {
        val host = p.clip(tr.clipId) ?: return null
        return host.startUs + ((tr.anchorUs - host.inUs) / host.speed).toLong()
    }

    /** Canvas corners (TL, TR, BR, BL) of layer [c] at timeline time [t]; null if it isn't a visual layer. */
    fun corners(p: Project, c: Clip, t: Long, w: Int, h: Int): List<Pt>? {
        val base = baseRect(p, c, w, h) ?: return null
        val own = transformed(base, c.transformAt(t), w.toDouble(), h.toDouble())
        val a = c.attach ?: return own
        val tr = p.tracker(a.trackerId) ?: return own
        if (tr.clipId == c.id) return own
        val now = trackerQuad(p, tr, t, w, h) ?: return own
        return when (a.mode) {
            AttachMode.PIN -> {
                // The layer fills the surface; its transform moves/scales/turns it within the surface.
                val inPlane = transformed(UNIT_SQUARE, c.transformAt(t), 1.0, 1.0)
                Homography.fromQuads(UNIT_SQUARE, now).apply(inPlane)
            }
            AttachMode.FOLLOW -> {
                val at = anchorTimeUs(p, tr) ?: return own
                val then = trackerQuad(p, tr, at, w, h) ?: return own
                Homography.similarity(then, now).apply(own)
            }
        }
    }
}
