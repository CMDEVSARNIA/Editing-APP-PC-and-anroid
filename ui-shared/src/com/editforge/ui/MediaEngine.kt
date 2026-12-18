package com.editforge.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.editforge.core.model.Media
import com.editforge.core.model.Project
import com.editforge.core.tracking.FrameSource
import kotlinx.coroutines.flow.StateFlow

/** Export progress for the export sheet. */
data class ExportState(
    val progress: Float,
    val message: String,
    val outputPath: String? = null,
    val error: String? = null,
    val running: Boolean = true,
)

/** How good an export looks against how big it is: video bits per pixel per frame. */
enum class ExportQuality(val label: String, val hint: String, val bitsPerPixel: Double) {
    SMALL("Smaller file", "For sharing in chats and email", 0.08),
    RECOMMENDED("Recommended", "Looks right on phones, TVs and social media", 0.2),
    BEST("Best", "Big file, for archiving or editing further", 0.4),
}

/**
 * What an export makes. [shortSide] is the "1080p" number (the canvas's shorter side; null keeps the
 * project's), [fps] null keeps the project's, [audioOnly] makes an .m4a of the mix instead of a video.
 */
data class ExportSettings(
    val shortSide: Int? = null,
    val fps: Int? = null,
    val quality: ExportQuality = ExportQuality.RECOMMENDED,
    val audioOnly: Boolean = false,
    /** Also writes the text clips as an .srt next to the file. */
    val subtitles: Boolean = false,
) {
    /** The video's width and height (even, the canvas's shape). */
    fun size(p: Project): Pair<Int, Int> {
        val w = p.canvas.width; val h = p.canvas.height
        val s = (shortSide ?: minOf(w, h)).toDouble() / minOf(w, h)
        return (Math.round(w * s / 2) * 2).toInt() to (Math.round(h * s / 2) * 2).toInt()
    }
    fun frameRate(p: Project) = fps ?: p.canvas.fps
    /** Video bits per second. */
    fun videoBitrate(p: Project): Long = size(p).let { (w, h) -> (w.toDouble() * h * frameRate(p) * quality.bitsPerPixel).toLong() }
    /** Roughly how big the file will be. */
    fun estimateBytes(p: Project): Long =
        ((if (audioOnly) 0 else videoBitrate(p)) + AUDIO_BITRATE) * p.durationUs / 8_000_000

    companion object {
        const val AUDIO_BITRATE = 192_000L
        /** The "p" sizes offered, as most editors do. */
        val SIZES = listOf(480, 720, 1080, 1440, 2160)
        fun sizeLabel(s: Int) = when (s) { 1440 -> "2K"; 2160 -> "4K"; else -> "${s}p" }
    }
}

/**
 * What each platform provides to the shared editor: real preview frames, playback and export.
 * Windows renders with FFmpeg; Android with Media3.
 */
interface MediaEngine {
    val playing: StateFlow<Boolean>
    /** Timeline position while playing (µs). */
    val position: StateFlow<Long>
    val export: StateFlow<ExportState?>

    /** Show the frame at [timeUs] (paused). Cheap to call often: only the newest request is drawn. */
    fun seek(project: Project, timeUs: Long)

    /** [rough]: while scrubbing, a quick approximate frame (e.g. the nearest keyframe) is fine; an exact one follows. */
    fun seek(project: Project, timeUs: Long, rough: Boolean) = seek(project, timeUs)
    fun play(project: Project, fromUs: Long)
    fun pause()

    fun startExport(project: Project)

    /** True if [startExport] with [ExportSettings] honours them (else the editor exports straight away). */
    val exportOptions: Boolean get() = false
    fun startExport(project: Project, settings: ExportSettings) = startExport(project)
    fun cancelExport()
    fun dismissExport()
    /** Open the exported file's folder (or share it on Android). */
    fun reveal(path: String)

    /** Media the project uses that isn't on this device yet. */
    fun missing(project: Project): List<Media>

    /** Draws the current frame inside the canvas box (already sized to the project's aspect ratio). */
    @Composable
    fun Frame(project: Project, timeUs: Long, modifier: Modifier)

    /** Why the preview can't show the project right now (shown in the viewer), or null. */
    val problem: StateFlow<String?> get() = NoProblem

    /**
     * The project the frame on screen was rendered from (the same object passed to [seek]), or null
     * while nothing is shown. Lets a live drag picture stay up until the real frame has caught up.
     */
    val frameProject: StateFlow<Project?> get() = NoProject

    /**
     * For dragging a layer around the viewer without re-rendering: the frame at [timeUs] without
     * [clipId], and that layer alone over transparency. Null if the engine can't (it then only shows an
     * outline while dragging). Slow (a few renders): call it ahead of time.
     */
    suspend fun layerSplit(project: Project, clipId: String, timeUs: Long): LayerSplit? = null

    /** True if this engine draws text clips itself (Windows: burned in by FFmpeg). */
    val drawsText: Boolean

    /** True if preview and export play transitions between clips; without it the editor offers none. */
    val transitions: Boolean get() = false

    /** True if it draws effect tracks and moving effects (shake, flash…); without it the editor doesn't offer them. */
    val movingEffects: Boolean get() = false

    /** True if it draws person effects (remove background, outline…); without it the editor doesn't offer them. */
    val personEffects: Boolean get() = false

    /** Finding the person in footage for person effects, 0–1 by media id, while it runs. */
    val personProgress: StateFlow<Map<String, Float>> get() = NoPeople

    /** Decodes small grayscale frames for camera tracking. */
    val frames: FrameSource

    /** The colour (0xRRGGBB) at (nx, ny) (0–1) of [media] at source time [sourceUs], for the chroma key picker. Blocking. */
    fun sampleColor(media: Media, sourceUs: Long, nx: Float, ny: Float): Int?

    /** A small picture of [media] for the media bin (a frame near its start); null for sound or when it isn't here. */
    suspend fun thumbnail(media: Media): androidx.compose.ui.graphics.ImageBitmap? = null

    /** Small frames along a video (or one for a picture) for the timeline's clips; null when unavailable. */
    suspend fun filmstrip(media: Media): Filmstrip? = null

    /** How loud a sound file is along its length, for the timeline's audio clips; null when unavailable. */
    suspend fun waveform(media: Media): Waveform? = null
}

private val NoProblem: StateFlow<String?> = kotlinx.coroutines.flow.MutableStateFlow(null)
private val NoProject: StateFlow<Project?> = kotlinx.coroutines.flow.MutableStateFlow(null)
private val NoPeople: StateFlow<Map<String, Float>> = kotlinx.coroutines.flow.MutableStateFlow(emptyMap())

/**
 * [layer] is clip [clipId] alone (straight alpha) and [background] the frame without it, both as
 * [project] showed them at [timeUs]; same size.
 */
class LayerSplit(
    val project: Project,
    val clipId: String,
    val timeUs: Long,
    val background: androidx.compose.ui.graphics.ImageBitmap,
    val layer: androidx.compose.ui.graphics.ImageBitmap,
)

/** Average colour of the 5×5 pixels around (nx, ny) in a packed RGB image; 0xRRGGBB. */
fun averageRgb(rgb: ByteArray, w: Int, h: Int, nx: Float, ny: Float): Int {
    val cx = (nx * w).toInt().coerceIn(0, w - 1); val cy = (ny * h).toInt().coerceIn(0, h - 1)
    var r = 0; var g = 0; var b = 0; var n = 0
    for (y in (cy - 2).coerceAtLeast(0)..(cy + 2).coerceAtMost(h - 1)) for (x in (cx - 2).coerceAtLeast(0)..(cx + 2).coerceAtMost(w - 1)) {
        val i = (y * w + x) * 3
        r += rgb[i].toInt() and 0xFF; g += rgb[i + 1].toInt() and 0xFF; b += rgb[i + 2].toInt() and 0xFF; n++
    }
    return ((r / n) shl 16) or ((g / n) shl 8) or (b / n)
}

/** Frame i shows the source at i × [intervalUs] (a single frame: the whole file). All frames are the same size. */
class Filmstrip(val frames: List<androidx.compose.ui.graphics.ImageBitmap>, val intervalUs: Long) {
    fun at(sourceUs: Long): androidx.compose.ui.graphics.ImageBitmap =
        frames[(sourceUs / intervalUs.coerceAtLeast(1)).toInt().coerceIn(0, frames.size - 1)]
}

/** Peak level (0..1) of each [stepUs] of the sound. */
class Waveform(val peaks: FloatArray, val stepUs: Long) {
    /** The loudest peak between two source times. */
    fun peak(fromUs: Long, toUs: Long): Float {
        if (peaks.isEmpty()) return 0f
        val a = (fromUs / stepUs).toInt().coerceIn(0, peaks.size - 1)
        val b = (toUs / stepUs).toInt().coerceIn(a, peaks.size - 1)
        var m = 0f
        for (i in a..b) if (peaks[i] > m) m = peaks[i]
        return m
    }
}
