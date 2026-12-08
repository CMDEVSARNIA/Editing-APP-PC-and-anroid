package com.editforge.core.tracking

import com.editforge.core.model.CameraTrack
import com.editforge.core.model.Clip
import com.editforge.core.model.Media
import com.editforge.core.model.TrackSample
import kotlin.math.roundToInt

/** Decodes small grayscale frames of a media file (FFmpeg on Windows, MediaMetadataRetriever on Android). */
fun interface FrameSource {
    /**
     * Calls [onFrame] with (source time µs, frame) for frames between [fromUs] and [toUs] (source time),
     * about [fps] per second, [width] pixels wide. Stops early when [onFrame] returns false.
     */
    fun read(media: Media, fromUs: Long, toUs: Long, fps: Int, width: Int, height: Int, onFrame: (Long, GrayFrame) -> Boolean)
}

/** Runs camera tracking for one clip: decode, track forwards and backwards from the picked frame, done. */
object CameraTracking {
    const val WIDTH = 256
    private const val MAX_FRAMES = 1500

    /**
     * @param anchorUs source time of the frame the subject was picked on.
     * @param box the subject on that frame, relative to the source frame.
     * @param progress 0..1 as frames are decoded (first half) and tracked (second half).
     * @return the track, or null if cancelled or nothing could be decoded.
     */
    fun run(
        source: FrameSource, clip: Clip, media: Media, anchorUs: Long, box: NormBox,
        progress: (Float) -> Unit = {}, cancelled: () -> Boolean = { false },
    ): CameraTrack? {
        val fromUs = clip.inUs
        val toUs = clip.inUs + (clip.durationUs * clip.speed).toLong()
        val lenS = (toUs - fromUs) / 1_000_000.0
        val fps = when {
            lenS <= 0 -> 10
            lenS * 10 <= MAX_FRAMES -> 10
            else -> (MAX_FRAMES / lenS).toInt().coerceAtLeast(1)
        }
        val height = if (media.width > 0 && media.height > 0) ((WIDTH * media.height.toDouble() / media.width) / 2).roundToInt() * 2 else 144
        val frames = ArrayList<Pair<Long, GrayFrame>>()
        source.read(media, fromUs, toUs, fps, WIDTH, height.coerceIn(16, 1024)) { t, f ->
            frames += t to f
            progress(0.5f * ((t - fromUs).toFloat() / (toUs - fromUs).coerceAtLeast(1)).coerceIn(0f, 1f))
            !cancelled()
        }
        if (frames.isEmpty() || cancelled()) return null
        val samples = track(frames, anchorUs, box, { progress(0.5f + it / 2) }, cancelled) ?: return null
        progress(1f)
        return CameraTrack(samples)
    }

    /** Tracks through [frames] (time-ordered) starting at the one nearest [anchorUs]. */
    fun track(
        frames: List<Pair<Long, GrayFrame>>, anchorUs: Long, box: NormBox,
        progress: (Float) -> Unit = {}, cancelled: () -> Boolean = { false },
    ): List<TrackSample>? {
        if (frames.isEmpty()) return emptyList()
        val anchor = frames.indices.minBy { kotlin.math.abs(frames[it].first - anchorUs) }
        val out = arrayOfNulls<TrackSample>(frames.size)
        fun record(i: Int, t: SubjectTracker) {
            val (time, f) = frames[i]
            val b = t.boxIn(f)
            out[i] = TrackSample(time, b.cx, b.cy, b.h)
        }
        var done = 0
        for (dir in intArrayOf(1, -1)) {
            val tracker = SubjectTracker(frames[anchor].second, box)
            record(anchor, tracker)
            var i = anchor + dir
            while (i in frames.indices) {
                if (cancelled()) return null
                tracker.update(frames[i].second)
                record(i, tracker)
                progress((++done).toFloat() / frames.size)
                i += dir
            }
        }
        return out.filterNotNull()
    }
}
