package com.editforge.core.model

/** Read-only snapshot of a project, rebuilt from its [com.editforge.core.sync.ProjectDoc]. Times in microseconds. */
data class Project(
    val id: String,
    val name: String,
    val canvas: Canvas,
    val tracks: List<Track>,
    val media: List<Media>,
    /** Surface trackers (planar tracks) that layers can be attached to. */
    val trackers: List<PlaneTracker> = emptyList(),
    /** Canvas fill behind main-track clips that don't cover it; a clip can override it. */
    val background: Background = Background.NONE,
) {
    /**
     * The fill behind [c]: only main-track clips get one (layers float over what's below), and
     * not when camera tracking already fills the frame.
     */
    fun backgroundOf(c: Clip): Background {
        if (c.trackId != mainTrack?.id || c.camera != null) return Background.NONE
        val b = c.background ?: background
        return if (b.kind == BackgroundKind.IMAGE && media.none { it.id == b.mediaId }) Background.NONE else b
    }

    fun mediaOf(c: Clip): Media? = c.mediaId?.let { id -> media.firstOrNull { it.id == id } }
    fun tracker(id: String): PlaneTracker? = trackers.firstOrNull { it.id == id }
    val durationUs: Long get() = tracks.flatMap { it.clips }.maxOfOrNull { it.endUs } ?: 0L
    fun clip(id: String): Clip? = tracks.firstNotNullOfOrNull { t -> t.clips.firstOrNull { it.id == id } }
    fun track(id: String): Track? = tracks.firstOrNull { it.id == id }

    /** The main track: the bottom video layer, which can't be deleted (CapCut's main track). */
    val mainTrack: Track? get() = tracks.firstOrNull { it.kind == TrackKind.VIDEO }

    /**
     * Tracks as the timeline lists them, top to bottom: text (top layer first), video and overlay
     * layers (top first, main last), then audio.
     */
    val displayTracks: List<Track>
        get() = tracks.filter { it.kind == TrackKind.TEXT }.asReversed() +
            tracks.filter { it.kind == TrackKind.EFFECT }.asReversed() +
            tracks.filter { it.visual }.asReversed() +
            tracks.filter { it.kind == TrackKind.AUDIO }

    /** "Original": the ratio of the main track's first picture, if it has a size. */
    val originalAspect: Pair<Int, Int>?
        get() = mainTrack?.clips?.firstNotNullOfOrNull { c -> mediaOf(c)?.takeIf { it.width > 0 && it.height > 0 } }
            ?.let { it.width to it.height }
}

data class Canvas(val width: Int, val height: Int, val fps: Int) {
    /** "9:16", "2.35:1"… for the preset this canvas matches (within 1%), else its size. */
    val aspectLabel: String
        get() = Aspect.PRESETS.firstOrNull { it.matches(width, height) }?.label ?: "${width}×$height"

    companion object {
        val Vertical = Canvas(1080, 1920, 30)
        val Landscape = Canvas(1920, 1080, 30)
        val Square = Canvas(1080, 1080, 30)

        /**
         * The export size for a ratio: the short side 1080 px, the long side at most 1920 (so every
         * size fits H.264 level 4.2, which all hardware encoders take), both even.
         */
        fun forRatio(rw: Int, rh: Int, fps: Int = 30): Canvas {
            require(rw > 0 && rh > 0)
            val r = rw.toDouble() / rh
            var w: Double; var h: Double
            if (r >= 1) { h = 1080.0; w = h * r; if (w > 1920) { w = 1920.0; h = w / r } }
            else { w = 1080.0; h = w / r; if (h > 1920) { h = 1920.0; w = h * r } }
            fun even(v: Double) = (kotlin.math.round(v / 2) * 2).toInt().coerceAtLeast(2)
            return Canvas(even(w), even(h), fps)
        }
    }
}

/** A canvas shape, as offered in the ratio menu (CapCut's list plus 4:5 for Instagram). */
data class Aspect(val label: String, val w: Int, val h: Int, val hint: String) {
    fun matches(width: Int, height: Int) = kotlin.math.abs(width.toDouble() / height - w.toDouble() / h) < 0.01 * w / h

    companion object {
        val PRESETS = listOf(
            Aspect("9:16", 9, 16, "TikTok, Reels, Shorts"),
            Aspect("16:9", 16, 9, "YouTube"),
            Aspect("1:1", 1, 1, "Square posts"),
            Aspect("4:5", 4, 5, "Instagram feed"),
            Aspect("3:4", 3, 4, "Portrait"),
            Aspect("4:3", 4, 3, "Classic TV"),
            Aspect("2:1", 2, 1, "Wide"),
            Aspect("2.35:1", 235, 100, "Cinema"),
            Aspect("1.85:1", 185, 100, "Film"),
        )
    }
}

enum class TrackKind { VIDEO, OVERLAY, AUDIO, TEXT, EFFECT }

data class Track(
    val id: String,
    val kind: TrackKind,
    val name: String,
    val order: Double,
    val muted: Boolean,
    val locked: Boolean,
    val clips: List<Clip>,
    /** Hidden tracks are kept but not drawn (visual and text tracks). */
    val hidden: Boolean = false,
) {
    val visual: Boolean get() = kind == TrackKind.VIDEO || kind == TrackKind.OVERLAY
    fun freeBetween(startUs: Long, endUs: Long) = clips.none { it.startUs < endUs && startUs < it.endUs }
}

data class Clip(
    val id: String,
    val trackId: String,
    val mediaId: String?,
    val name: String,
    /** Where the clip starts on the timeline. */
    val startUs: Long,
    /** Where in the source media it starts. */
    val inUs: Long,
    /** Length on the timeline (after speed). */
    val durationUs: Long,
    val speed: Double,
    val volume: Double,
    val text: String?,
    /** Green/blue-screen removal, or null when off. */
    val chroma: ChromaKey? = null,
    /** Camera tracking: the frame follows a subject. Null when off. */
    val camera: CameraTrack? = null,
    /** Position, scale and rotation relative to where the layer normally sits. */
    val transform: Transform = Transform.NONE,
    /** Parent: a surface tracker this layer is pinned to or follows. */
    val attach: Attachment? = null,
    /** Canvas fill for this clip; null uses the project's. */
    val background: Background? = null,
    /** 0–1; below 1 the layers underneath show through. */
    val opacity: Double = 1.0,
    /** Animation of position, scale, rotation and opacity; null when not animated. */
    val keyframes: Keyframes? = null,
    /** Text look (text clips). */
    val style: TextStyle = TextStyle.DEFAULT,
    /** In / out / loop animations; null when none. */
    val animations: Animations? = null,
    /** Filter, colour adjustments and video effects. */
    val look: Look = Look.NONE,
    /** Transition into the clip that follows on the same track (when they touch); null: a plain cut. */
    val transition: Transition? = null,
    /** Sound fading up from silence at the start / down to silence at the end (timeline time). */
    val fadeInUs: Long = 0,
    val fadeOutUs: Long = 0,
) {
    /** Whether the layer is drawn through [LayerGeometry] (moved, attached, animated, see-through) rather than simply fitted. */
    val placed: Boolean get() = camera == null &&
        (transform != Transform.NONE || attach != null || keyframes != null || opacity < 1.0 || animations != null)

    /** Keyframed (or fixed) position/scale/rotation and opacity at [timeUs], before animations. */
    private fun keyed(timeUs: Long): Pair<Transform, Double> =
        keyframes?.at(timeUs - startUs)?.let { it.transform to it.opacity } ?: (transform to opacity)

    private fun animated(timeUs: Long): Pair<Transform, Double> {
        val (t, o) = keyed(timeUs)
        return animations?.apply(t, o, timeUs - startUs, durationUs) ?: (t to o)
    }

    /** Position, scale and rotation at timeline time [timeUs]: keyframes, then in/out/loop animations. */
    fun transformAt(timeUs: Long): Transform = animated(timeUs).first

    /** Opacity at timeline time [timeUs]. */
    fun opacityAt(timeUs: Long): Double = animated(timeUs).second

    /** Whether opacity changes over time (needs a per-frame alpha in the renderers). */
    val opacityAnimated: Boolean get() = animations?.fades == true ||
        keyframes?.frames?.map { it.opacity }?.distinct()?.let { it.size > 1 } == true
    val endUs: Long get() = startUs + durationUs
    operator fun contains(timeUs: Long) = timeUs in startUs until endUs
}

enum class MediaKind { VIDEO, AUDIO, IMAGE }

data class Media(
    val id: String,
    val name: String,
    val kind: MediaKind,
    val durationUs: Long,
    val width: Int,
    val height: Int,
    /** Content hash: how another device knows it has (or still needs) the same file. */
    val sha256: String?,
    val sizeBytes: Long,
    /** File extension, so a received file keeps a type players recognize. */
    val ext: String,
)

data class ProjectSummary(val id: String, val name: String, val canvas: Canvas, val clipCount: Int, val durationUs: Long)

/**
 * Chroma key, matching FFmpeg's `chromakey` + `despill` so both apps key identically.
 * @param color 0xRRGGBB key colour.
 * @param similarity how far from the key colour (in chroma) still counts as background, 0.01–1.
 * @param smoothness soft edge width, 0–1 (0 = hard edge).
 * @param spill how much of the key colour's tint to remove from the edges of the subject, 0–1.
 */
data class ChromaKey(val color: Int, val similarity: Double = 0.25, val smoothness: Double = 0.08, val spill: Double = 0.5) {
    val r get() = (color shr 16) and 0xFF
    val g get() = (color shr 8) and 0xFF
    val b get() = color and 0xFF
    /** Despill works on the green or the blue channel. */
    val greenScreen get() = g >= b
    companion object {
        const val GREEN = 0x00B140
        const val BLUE = 0x0047BB
    }
}
