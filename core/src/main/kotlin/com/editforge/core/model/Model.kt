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
) {
    fun mediaOf(c: Clip): Media? = c.mediaId?.let { id -> media.firstOrNull { it.id == id } }
    fun tracker(id: String): PlaneTracker? = trackers.firstOrNull { it.id == id }
    val durationUs: Long get() = tracks.flatMap { it.clips }.maxOfOrNull { it.endUs } ?: 0L
    fun clip(id: String): Clip? = tracks.firstNotNullOfOrNull { t -> t.clips.firstOrNull { it.id == id } }
    fun track(id: String): Track? = tracks.firstOrNull { it.id == id }
}

data class Canvas(val width: Int, val height: Int, val fps: Int) {
    val aspectLabel: String
        get() = when (width * 100 / height.coerceAtLeast(1)) {
            56 -> "9:16"; 177 -> "16:9"; 100 -> "1:1"; 75 -> "3:4"; 133 -> "4:3"; else -> "${width}×$height"
        }

    companion object {
        val Vertical = Canvas(1080, 1920, 30)
        val Landscape = Canvas(1920, 1080, 30)
        val Square = Canvas(1080, 1080, 30)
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
)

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
) {
    /** Whether the layer is drawn through [LayerGeometry] (moved, attached) rather than simply fitted. */
    val placed: Boolean get() = camera == null && (transform != Transform.NONE || attach != null)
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
