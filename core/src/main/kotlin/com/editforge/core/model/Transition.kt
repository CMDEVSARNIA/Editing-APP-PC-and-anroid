package com.editforge.core.model

/** How one clip turns into the next. */
enum class TransitionKind(val label: String, val hint: String) {
    DISSOLVE("Dissolve", "The next clip fades in over this one"),
    BLACK("Dip to black", "Fades to black and back"),
    SLIDE("Slide", "The next clip slides in from the right"),
}

/**
 * A transition on the cut after a clip (into the clip that starts where it ends, on the same track).
 * It is centred on the cut, so nothing moves on the timeline.
 */
data class Transition(val kind: TransitionKind, val durationUs: Long) {
    fun encode() = "${kind.name}:$durationUs"

    companion object {
        const val DEFAULT_US = 500_000L
        const val MIN_US = 100_000L
        const val MAX_US = 3_000_000L
        val DEFAULT = Transition(TransitionKind.DISSOLVE, DEFAULT_US)
        fun decode(s: String?): Transition? {
            val (k, d) = s?.split(':')?.takeIf { it.size == 2 } ?: return null
            val kind = TransitionKind.entries.firstOrNull { it.name == k } ?: return null
            return Transition(kind, d.toLongOrNull()?.coerceIn(MIN_US, MAX_US) ?: return null)
        }
    }
}

/** A transition's window on the timeline, as one of the two clips sees it. */
data class TransitionEdge(val kind: TransitionKind, val fromUs: Long, val toUs: Long) {
    val durationUs get() = toUs - fromUs
}

/**
 * Where a clip actually plays once its transitions are applied: a dissolve or slide needs both clips
 * at once, so the outgoing clip runs on past the cut and the incoming one starts before it, by half
 * the transition each. Where the source has no footage to spare there, its first or last frame is
 * held ([headHoldUs] / [tailHoldUs]). [inUs] is the source time at [startUs] + [headHoldUs].
 */
data class ClipSpan(
    val clip: Clip,
    val startUs: Long,
    val endUs: Long,
    val inUs: Long,
    val headHoldUs: Long = 0,
    val tailHoldUs: Long = 0,
    /** The transition this clip comes in with (it's the second clip). */
    val enter: TransitionEdge? = null,
    /** The transition this clip goes out with (it's the first clip). */
    val exit: TransitionEdge? = null,
) {
    val durationUs get() = endUs - startUs
    operator fun contains(t: Long) = t in startUs until endUs
    /** Source time for timeline time [t], held at the ends. */
    fun sourceUs(t: Long): Long {
        val realStart = startUs + headHoldUs
        val realEnd = endUs - tailHoldUs
        val tt = t.coerceIn(realStart, (realEnd - 1).coerceAtLeast(realStart))
        return inUs + ((tt - realStart) * clip.speed).toLong()
    }

    companion object {
        fun plain(c: Clip) = ClipSpan(c, c.startUs, c.endUs, c.inUs)
    }
}

object Transitions {
    /** Clips this close (one frame at 30 fps) count as touching. */
    const val TOUCH_US = 34_000L

    /** The clip right after [c] on its track, if it touches [c]'s end. */
    fun next(p: Project, c: Clip): Clip? =
        p.track(c.trackId)?.clips?.firstOrNull { it.id != c.id && kotlin.math.abs(it.startUs - c.endUs) <= TOUCH_US }

    /** The transition on the cut after [c], if it's on and there is a touching next clip on a picture track. */
    fun active(p: Project, c: Clip): Pair<Transition, Clip>? {
        val t = c.transition ?: return null
        if (p.track(c.trackId)?.visual != true) return null
        return next(p, c)?.let { t to it }
    }

    /**
     * For players that play one clip at a time per lane (the phone's Media3 sequences): spreads [spans]
     * over as few lanes as needed so no two in a lane overlap. Clips that cross-fade or slide play at
     * once, so they land in different lanes. Each span goes in the lowest free lane; returns clip id → lane.
     */
    fun lanes(spans: Collection<ClipSpan>, toleranceUs: Long = 1_000): Map<String, Int> {
        val ends = mutableListOf<Long>()
        val out = HashMap<String, Int>()
        for (s in spans.sortedWith(compareBy({ it.startUs }, { it.endUs }))) {
            val lane = ends.indexOfFirst { it <= s.startUs + toleranceUs }.takeIf { it >= 0 } ?: ends.size.also { ends += 0L }
            ends[lane] = s.endUs
            out[s.clip.id] = lane
        }
        return out
    }

    /** Every clip's span (see [ClipSpan]), by clip id. Clips without transitions play as they are. */
    fun spans(p: Project): Map<String, ClipSpan> {
        val out = HashMap<String, ClipSpan>()
        for (track in p.tracks) for (c in track.clips) out[c.id] = ClipSpan.plain(c)
        for (track in p.tracks.filter { it.visual }) for (a in track.clips) {
            val (t, b) = active(p, a) ?: continue
            val d = minOf(t.durationUs, a.durationUs, b.durationUs).coerceAtLeast(2)
            val cut = b.startUs
            val half = d / 2
            val sa = out[a.id]!!; val sb = out[b.id]!!
            if (t.kind == TransitionKind.BLACK) {
                out[a.id] = sa.copy(exit = TransitionEdge(t.kind, cut - half, cut))
                out[b.id] = sb.copy(enter = TransitionEdge(t.kind, cut, cut + half))
                continue
            }
            val edge = TransitionEdge(t.kind, cut - half, cut + half)
            // A runs on past the cut: footage after its out-point, else its last frame held.
            val ma = p.mediaOf(a)
            val spareA = if (ma == null || ma.kind == MediaKind.IMAGE) Long.MAX_VALUE
                else ((ma.durationUs - (a.inUs + (a.durationUs * a.speed).toLong())) / a.speed).toLong().coerceAtLeast(0)
            out[a.id] = sa.copy(endUs = cut + half, tailHoldUs = sa.tailHoldUs + (half - spareA).coerceAtLeast(0), exit = edge)
            // B starts before the cut: footage before its in-point, else its first frame held.
            val mb = p.mediaOf(b)
            val spareB = if (mb == null || mb.kind == MediaKind.IMAGE) Long.MAX_VALUE else (b.inUs / b.speed).toLong()
            val used = minOf(half, spareB)
            out[b.id] = sb.copy(startUs = cut - half, headHoldUs = half - used,
                inUs = (b.inUs - (used * b.speed).toLong()).coerceAtLeast(0), enter = edge)
        }
        return out
    }
}
