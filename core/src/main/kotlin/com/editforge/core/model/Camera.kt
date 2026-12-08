package com.editforge.core.model

import java.util.Locale
import kotlin.math.exp

/** Where the tracked subject was at one moment: source time, box centre and box height, all relative to the source frame (0–1). */
data class TrackSample(val timeUs: Long, val cx: Float, val cy: Float, val size: Float)

/** A crop window inside the source frame, relative (0–1), top-left origin. */
data class CropRect(val x: Double, val y: Double, val w: Double, val h: Double)

/**
 * Camera tracking: the clip fills the canvas and a virtual camera follows the subject, like a camera
 * operator keeping someone in frame. Also reframes landscape footage for vertical video.
 *
 * The tracked path is stored raw. Smoothing and framing happen here, so Windows and Android frame
 * every moment identically and zoom can be changed without tracking again.
 *
 * @param zoom how much tighter than "just fill the canvas" (1 = no zoom).
 * @param keepSize zoom in and out so the subject stays the same size on screen.
 */
data class CameraTrack(val samples: List<TrackSample>, val zoom: Double = 1.3, val keepSize: Boolean = false) {
    private val smoothed: List<TrackSample> by lazy { smooth(samples.sortedBy { it.timeUs }) }

    /** The subject's smoothed centre and size at source time [srcUs]. */
    fun subjectAt(srcUs: Long): TrackSample {
        val s = smoothed
        if (s.isEmpty()) return TrackSample(srcUs, 0.5f, 0.5f, 0.5f)
        if (srcUs <= s.first().timeUs) return s.first()
        if (srcUs >= s.last().timeUs) return s.last()
        var lo = 0; var hi = s.size - 1
        while (hi - lo > 1) { val mid = (lo + hi) / 2; if (s[mid].timeUs <= srcUs) lo = mid else hi = mid }
        val a = s[lo]; val b = s[hi]
        val k = ((srcUs - a.timeUs).toDouble() / (b.timeUs - a.timeUs)).toFloat()
        return TrackSample(srcUs, a.cx + (b.cx - a.cx) * k, a.cy + (b.cy - a.cy) * k, a.size + (b.size - a.size) * k)
    }

    /** Zoom actually used at [srcUs] (≥ 1). */
    fun zoomAt(srcUs: Long): Double {
        if (!keepSize || smoothed.isEmpty()) return zoom.coerceIn(1.0, MAX_ZOOM)
        val ref = smoothed.first().size.toDouble().coerceAtLeast(0.02)
        return (zoom * ref / subjectAt(srcUs).size.coerceAtLeast(0.02f)).coerceIn(1.0, MAX_ZOOM)
    }

    /**
     * The part of the source frame to show at [srcUs] for an output of [outW]×[outH]: the output's
     * aspect ratio, filling it (no black bars), centred on the subject but never leaving the frame.
     */
    fun cropAt(srcUs: Long, srcW: Int, srcH: Int, outW: Int, outH: Int): CropRect {
        val srcAspect = srcW.toDouble().coerceAtLeast(1.0) / srcH.coerceAtLeast(1)
        val outAspect = outW.toDouble().coerceAtLeast(1.0) / outH.coerceAtLeast(1)
        var w = 1.0; var h = 1.0
        if (srcAspect > outAspect) w = outAspect / srcAspect else h = srcAspect / outAspect
        val z = zoomAt(srcUs)
        w /= z; h /= z
        val c = subjectAt(srcUs)
        return CropRect((c.cx - w / 2).coerceIn(0.0, 1 - w), (c.cy - h / 2).coerceIn(0.0, 1 - h), w, h)
    }

    fun encode(): String = "1;" + samples.joinToString(";") {
        String.format(Locale.US, "%d,%.4f,%.4f,%.4f", it.timeUs / 1000, it.cx, it.cy, it.size)
    }

    companion object {
        const val MAX_ZOOM = 4.0
        /** Smoothing window: like a steady operator, not a jittery tracker. */
        private const val SIGMA_US = 350_000.0
        private const val SIZE_SIGMA_US = 700_000.0

        fun decode(s: String?): List<TrackSample>? {
            if (s == null || !s.startsWith("1;")) return null
            return s.substring(2).split(';').filter { it.isNotBlank() }.mapNotNull { part ->
                val v = part.split(',')
                if (v.size != 4) null
                else runCatching { TrackSample(v[0].toLong() * 1000, v[1].toFloat(), v[2].toFloat(), v[3].toFloat()) }.getOrNull()
            }.takeIf { it.isNotEmpty() }
        }

        private fun smooth(s: List<TrackSample>): List<TrackSample> = s.indices.map { i ->
            var wx = 0.0; var x = 0.0; var y = 0.0; var ws = 0.0; var size = 0.0
            var j = i
            while (j > 0 && s[i].timeUs - s[j - 1].timeUs < 3 * SIZE_SIGMA_US) j--
            while (j < s.size && s[j].timeUs - s[i].timeUs < 3 * SIZE_SIGMA_US) {
                val d = (s[j].timeUs - s[i].timeUs).toDouble()
                val wp = exp(-d * d / (2 * SIGMA_US * SIGMA_US))
                val wz = exp(-d * d / (2 * SIZE_SIGMA_US * SIZE_SIGMA_US))
                x += s[j].cx * wp; y += s[j].cy * wp; wx += wp
                size += s[j].size * wz; ws += wz
                j++
            }
            TrackSample(s[i].timeUs, (x / wx).toFloat(), (y / wx).toFloat(), (size / ws).toFloat())
        }
    }
}
