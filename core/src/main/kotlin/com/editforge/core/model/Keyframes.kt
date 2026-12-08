package com.editforge.core.model

import java.util.Locale

/**
 * A keyframe: the clip's position, scale, rotation and opacity at [offsetUs] after the clip starts
 * on the timeline. Keyframes stay with the clip when it moves; splitting and trimming shift them so
 * they stay on the same frames of footage (ones that end up outside the clip are kept, unseen, so the
 * motion inside stays exactly the same).
 */
data class Keyframe(val offsetUs: Long, val transform: Transform, val opacity: Double = 1.0)

/** A clip's keyframes, sorted, and how to move between them. */
data class Keyframes(val frames: List<Keyframe>, val smooth: Boolean = true) {
    val isEmpty: Boolean get() = frames.isEmpty()

    /**
     * The values at [offsetUs]: held before the first and after the last keyframe, interpolated
     * between (eased in and out when [smooth], like CapCut's and After Effects' easy ease; else linear).
     */
    fun at(offsetUs: Long): Keyframe {
        val f = frames
        if (offsetUs <= f.first().offsetUs) return f.first().copy(offsetUs = offsetUs)
        if (offsetUs >= f.last().offsetUs) return f.last().copy(offsetUs = offsetUs)
        val i = f.indexOfLast { it.offsetUs <= offsetUs }
        val a = f[i]; val b = f[i + 1]
        var u = (offsetUs - a.offsetUs).toDouble() / (b.offsetUs - a.offsetUs).coerceAtLeast(1)
        if (smooth) u = u * u * (3 - 2 * u)
        fun mix(x: Double, y: Double) = x + (y - x) * u
        return Keyframe(offsetUs, Transform(
            mix(a.transform.dx, b.transform.dx), mix(a.transform.dy, b.transform.dy),
            mix(a.transform.scale, b.transform.scale), mix(a.transform.rotation, b.transform.rotation),
        ), mix(a.opacity, b.opacity))
    }

    /** The keyframe within half a frame of [offsetUs], if any. */
    fun near(offsetUs: Long, toleranceUs: Long = 16_000): Keyframe? = frames.firstOrNull { kotlin.math.abs(it.offsetUs - offsetUs) <= toleranceUs }

    fun upsert(k: Keyframe, toleranceUs: Long = 16_000) =
        copy(frames = (frames.filter { kotlin.math.abs(it.offsetUs - k.offsetUs) > toleranceUs } + k).sortedBy { it.offsetUs })

    fun remove(offsetUs: Long, toleranceUs: Long = 16_000) =
        copy(frames = frames.filter { kotlin.math.abs(it.offsetUs - offsetUs) > toleranceUs })

    /** Moves every keyframe by [deltaUs] (a left trim or a split shifts the clip's start). */
    fun shifted(deltaUs: Long) = copy(frames = frames.map { it.copy(offsetUs = it.offsetUs + deltaUs) })

    /** The keyframes a clip [lengthUs] long shows (others may sit outside after a split or trim). */
    fun within(lengthUs: Long) = frames.filter { it.offsetUs in 0..lengthUs }

    fun encode(): String = "1;" + frames.joinToString(";") { k ->
        val t = k.transform
        String.format(Locale.US, "%d,%.5f,%.5f,%.5f,%.3f,%.4f", k.offsetUs, t.dx, t.dy, t.scale, t.rotation, k.opacity)
    }

    companion object {
        fun decode(s: String?, smooth: Boolean = true): Keyframes? {
            if (s.isNullOrBlank() || !s.startsWith("1;")) return null
            val frames = s.removePrefix("1;").split(';').filter { it.isNotBlank() }.mapNotNull { part ->
                val v = part.split(',')
                if (v.size < 6) return@mapNotNull null
                val n = v.drop(1).map { it.toDoubleOrNull() ?: return@mapNotNull null }
                Keyframe(v[0].toLongOrNull() ?: return@mapNotNull null, Transform(n[0], n[1], n[2], n[3]), n[4].coerceIn(0.0, 1.0))
            }.sortedBy { it.offsetUs }
            return if (frames.isEmpty()) null else Keyframes(frames, smooth)
        }
    }
}
