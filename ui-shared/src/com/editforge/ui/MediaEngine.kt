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
    fun play(project: Project, fromUs: Long)
    fun pause()

    fun startExport(project: Project)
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

    /** True if this engine draws text clips itself (Windows: burned in by FFmpeg). */
    val drawsText: Boolean

    /** Decodes small grayscale frames for camera tracking. */
    val frames: FrameSource

    /** The colour (0xRRGGBB) at (nx, ny) (0–1) of [media] at source time [sourceUs], for the chroma key picker. Blocking. */
    fun sampleColor(media: Media, sourceUs: Long, nx: Float, ny: Float): Int?
}

private val NoProblem: StateFlow<String?> = kotlinx.coroutines.flow.MutableStateFlow(null)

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
