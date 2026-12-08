package com.editforge.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.editforge.core.model.ChromaKey
import com.editforge.core.model.Clip
import com.editforge.core.model.Editor
import com.editforge.core.model.Media
import com.editforge.core.model.MediaKind
import com.editforge.core.model.Project
import com.editforge.core.model.RenderPlan
import com.editforge.core.tracking.CameraTracking
import com.editforge.core.tracking.NormBox
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What a tap or drag on the preview does. */
enum class PreviewMode { Normal, PickColor, SelectSubject }

/** Editor-wide state for the chroma key picker and camera tracking (one tracking job at a time). */
class EffectsState(private val scope: CoroutineScope) {
    var mode by mutableStateOf(PreviewMode.Normal)
    /** The subject box being drawn, in canvas coordinates (0–1): left, top, right, bottom. */
    var box by mutableStateOf<List<Float>?>(null)
    var progress by mutableStateOf<Float?>(null)
    var trackingClip by mutableStateOf<String?>(null)
    var message by mutableStateOf<String?>(null)
    @Volatile private var cancelled = false

    fun reset() { mode = PreviewMode.Normal; box = null }

    fun pickAt(u: Float, v: Float, project: Project, clip: Clip, media: Media, playhead: Long, engine: MediaEngine, editor: Editor) {
        val t = playhead.coerceIn(clip.startUs, clip.endUs - 1)
        val (x, y) = RenderPlan.canvasToSource(clip, media, project.canvas, u.toDouble(), v.toDouble(), t) ?: return
        mode = PreviewMode.Normal
        scope.launch {
            val color = withContext(Dispatchers.Default) {
                engine.sampleColor(media, if (media.kind == MediaKind.IMAGE) 0 else RenderPlan.sourceTimeUs(clip, t), x.toFloat(), y.toFloat())
            }
            if (color == null) { message = "Couldn't read that frame."; return@launch }
            editor.setChroma(clip.id, (clip.chroma ?: ChromaKey(color)).copy(color = color))
        }
    }

    fun startTracking(project: Project, clip: Clip, media: Media, playhead: Long, engine: MediaEngine, editor: Editor) {
        val b = box ?: return
        val t = playhead.coerceIn(clip.startUs, clip.endUs - 1)
        val a = RenderPlan.canvasToSource(clip, media, project.canvas, b[0].toDouble(), b[1].toDouble(), t)
        val z = RenderPlan.canvasToSource(clip, media, project.canvas, b[2].toDouble(), b[3].toDouble(), t)
        if (a == null || z == null) { message = "Draw the box inside the picture."; return }
        val subject = NormBox(a.first.toFloat(), a.second.toFloat(), (z.first - a.first).toFloat(), (z.second - a.second).toFloat())
        if (subject.w < 0.01f || subject.h < 0.01f) { message = "Draw a bigger box around the subject."; return }
        reset()
        cancelled = false
        progress = 0f
        trackingClip = clip.id
        message = null
        scope.launch {
            val result = withContext(Dispatchers.Default) {
                runCatching {
                    CameraTracking.run(engine.frames, clip, media, RenderPlan.sourceTimeUs(clip, t), subject, { progress = it }, { cancelled })
                }
            }
            progress = null
            trackingClip = null
            result.onSuccess { track -> if (track != null && track.samples.isNotEmpty()) editor.setCamera(clip.id, track) else if (!cancelled) message = "Couldn't read this clip." }
                .onFailure { message = "Tracking failed: ${it.message}" }
        }
    }

    fun cancelTracking() { cancelled = true }
}

/** The preview's tap/drag layer for picking the key colour and boxing the subject. */
@Composable
fun BoxScope.EffectsOverlay(state: EffectsState, project: Project, clip: Clip?, playhead: Long, engine: MediaEngine?, editor: Editor) {
    val media = clip?.mediaId?.let { id -> project.media.firstOrNull { it.id == id } }
    if (engine == null || clip == null || media == null) return
    when (state.mode) {
        PreviewMode.Normal -> Unit
        PreviewMode.PickColor -> {
            Box(Modifier.fillMaxSize().pointerInput(clip.id) {
                detectTapGestures { p -> state.pickAt(p.x / size.width, p.y / size.height, project, clip, media, playhead, engine, editor) }
            })
            Hint("Tap the background colour to remove")
        }
        PreviewMode.SelectSubject -> {
            var start by remember { mutableStateOf(Offset.Zero) }
            Canvas(Modifier.fillMaxSize().pointerInput(clip.id) {
                detectDragGestures(
                    onDragStart = { start = it; state.box = null },
                    onDrag = { change, _ ->
                        val e = change.position
                        val w = size.width.toFloat(); val h = size.height.toFloat()
                        state.box = listOf(minOf(start.x, e.x) / w, minOf(start.y, e.y) / h, maxOf(start.x, e.x) / w, maxOf(start.y, e.y) / h)
                            .map { it.coerceIn(0f, 1f) }
                    },
                )
            }) {
                val b = state.box ?: return@Canvas
                val tl = Offset(b[0] * size.width, b[1] * size.height)
                val sz = Size((b[2] - b[0]) * size.width, (b[3] - b[1]) * size.height)
                drawRect(Color.Black.copy(alpha = 0.35f))
                drawRect(Color.Transparent, tl, sz)
                drawRect(Ember, tl, sz, style = Stroke(width = 3.dp.toPx()))
            }
            if (state.box == null) Hint("Drag a box around the subject to follow")
        }
    }
}

@Composable
private fun BoxScope.Hint(text: String) {
    Text(text, color = Snow, fontSize = 12.sp, textAlign = TextAlign.Center,
        modifier = Modifier.align(Alignment.BottomCenter).padding(10.dp).clip(RoundedCornerShape(8.dp))
            .background(Night.copy(alpha = 0.85f)).padding(horizontal = 10.dp, vertical = 6.dp))
}

private val chipColors @Composable get() = FilterChipDefaults.filterChipColors(selectedContainerColor = Color(0xFF2A1C14), selectedLabelColor = EmberTop)

/** Inspector sections: chroma key and camera tracking for a visual clip. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun EffectsInspector(state: EffectsState, project: Project, clip: Clip, playhead: Long, engine: MediaEngine?, editor: Editor, onSeek: (Long) -> Unit) {
    val media = clip.mediaId?.let { id -> project.media.firstOrNull { it.id == id } } ?: return
    if (media.kind == MediaKind.AUDIO) return
    state.message?.let { Text(it, color = EmberTop, fontSize = 12.sp) }

    // ---- Chroma key
    SectionLabel("Chroma key")
    val key = clip.chroma
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        FilterChip(key == null, { editor.setChroma(clip.id, null) }, label = { Text("Off") }, colors = chipColors)
        FilterChip(key?.color == ChromaKey.GREEN, { editor.setChroma(clip.id, (key ?: ChromaKey(ChromaKey.GREEN)).copy(color = ChromaKey.GREEN)) },
            label = { Text("Green") }, colors = chipColors)
        FilterChip(key?.color == ChromaKey.BLUE, { editor.setChroma(clip.id, (key ?: ChromaKey(ChromaKey.BLUE)).copy(color = ChromaKey.BLUE)) },
            label = { Text("Blue") }, colors = chipColors)
        if (engine != null) FilterChip(state.mode == PreviewMode.PickColor, {
            state.mode = if (state.mode == PreviewMode.PickColor) PreviewMode.Normal else PreviewMode.PickColor
            if (playhead !in clip) onSeek(clip.startUs)
        }, label = { Text("Pick colour") }, colors = chipColors)
    }
    if (key != null) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.size(18.dp).clip(RoundedCornerShape(4.dp)).background(Color(0xFF000000 or key.color.toLong())).border(1.dp, Line, RoundedCornerShape(4.dp)))
            Text("#%06X".format(key.color and 0xFFFFFF), color = Mist, fontSize = 12.sp)
        }
        KeySlider("Strength", key.similarity, 0.01..0.6) { editor.setChroma(clip.id, key.copy(similarity = it)) }
        KeySlider("Edge softness", key.smoothness, 0.0..0.3) { editor.setChroma(clip.id, key.copy(smoothness = it)) }
        KeySlider("Remove colour spill", key.spill, 0.0..1.0) { editor.setChroma(clip.id, key.copy(spill = it)) }
    }

    // ---- Camera tracking
    if (media.kind != MediaKind.VIDEO) return
    SectionLabel("Camera tracking")
    val cam = clip.camera
    val busy = state.trackingClip
    when {
        busy == clip.id -> {
            val p = state.progress ?: 0f
            LinearProgressIndicator(progress = { p }, color = Ember, trackColor = NightCard,
                modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)))
            Text(if (p < 0.5f) "Reading frames… ${(p * 200).toInt()}%" else "Following the subject… ${((p - 0.5f) * 200).toInt()}%",
                color = Mist, fontSize = 12.sp)
            QuietButton("Cancel", { state.cancelTracking() })
        }
        cam == null && state.mode == PreviewMode.SelectSubject -> {
            Text("Drag a box around the person or thing to follow, then track.", color = Mist, fontSize = 12.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                EmberButton("Track", onClick = { if (engine != null) state.startTracking(project, clip, media, playhead, engine, editor) },
                    enabled = state.box != null && busy == null)
                QuietButton("Cancel", { state.reset() })
            }
        }
        cam == null -> {
            Text("The frame follows a subject and keeps it centred. Also turns landscape footage into vertical video.",
                color = Mist, fontSize = 12.sp)
            QuietButton("Select subject", {
                if (playhead !in clip) onSeek(clip.startUs)
                state.box = null; state.mode = PreviewMode.SelectSubject
            }, enabled = engine != null && busy == null)
            if (busy != null) Text("Another clip is being tracked.", color = Mist, fontSize = 12.sp)
        }
        else -> {
            KeySlider("Zoom", cam.zoom, 1.0..3.0, format = { "%.1f×".format(it) }) { editor.setCameraFraming(clip.id, it, cam.keepSize) }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(cam.keepSize, { editor.setCameraFraming(clip.id, cam.zoom, !cam.keepSize) }, label = { Text("Keep subject size") }, colors = chipColors)
            }
            QuietButton("Remove tracking", { editor.setCamera(clip.id, null) })
        }
    }
}

@Composable
private fun KeySlider(label: String, value: Double, range: ClosedFloatingPointRange<Double>,
                      format: (Double) -> String = { "${(it * 100).toInt()}%" }, onDone: (Double) -> Unit) {
    var v by remember(value) { mutableFloatStateOf(value.toFloat()) }
    Column {
        Text("$label  ${format(v.toDouble())}", fontSize = 13.sp)
        Slider(v, { v = it }, valueRange = range.start.toFloat()..range.endInclusive.toFloat(), onValueChangeFinished = { onDone(v.toDouble()) },
            colors = SliderDefaults.colors(thumbColor = Ember, activeTrackColor = Ember))
    }
}
