package com.editforge.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.editforge.core.model.Media
import com.editforge.core.model.Project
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

    /** True if this engine draws text clips itself (Windows: burned in by FFmpeg). */
    val drawsText: Boolean
}
