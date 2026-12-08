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
import com.editforge.core.tracking.PlaneTracking
import com.editforge.core.geometry.Pt
import com.editforge.core.model.AttachMode
import com.editforge.core.model.LayerGeometry
import com.editforge.core.model.Transform
import kotlin.math.abs
import com.editforge.core.tracking.NormBox
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What a tap or drag on the preview does. */
enum class PreviewMode { Normal, PickColor, SelectSubject, SelectSurface }

/** Editor-wide state for the chroma key picker and camera tracking (one tracking job at a time). */
class EffectsState(private val scope: CoroutineScope) {
    var mode by mutableStateOf(PreviewMode.Normal)
    /** The subject box being drawn, in canvas coordinates (0–1): left, top, right, bottom. */
    var box by mutableStateOf<List<Float>?>(null)
    /** The surface being drawn: 8 numbers, TL TR BR BL corners in canvas coordinates (0–1). */
    var quad by mutableStateOf<List<Float>?>(null)
    var progress by mutableStateOf<Float?>(null)
    /** What the running job is ("camera" or "surface"). */
    var job by mutableStateOf<String?>(null)
    var trackingClip by mutableStateOf<String?>(null)
    var message by mutableStateOf<String?>(null)
    @Volatile private var cancelled = false

    /** A layer being moved, drawn live (see [LiveMove]). */
    var live by mutableStateOf<LiveMove?>(null)
    /** The selected layer cut out of the frame, for drawing it live while it moves. */
    var split by mutableStateOf<LayerSplit?>(null)
    /** Centre guides to draw while a move snaps to them (vertical, horizontal). */
    var guides by mutableStateOf(false to false)
    private var splitJob: kotlinx.coroutines.Job? = null
    private var splitKey: Triple<Project, String, Long>? = null

    fun hasSplitFor(p: Project, clipId: String, atUs: Long) = split?.let { splitMatches(it, p, clipId, atUs) } == true

    /** Starts cutting [clipId] out of the frame at [atUs], unless that's done or under way. */
    fun requestSplit(engine: MediaEngine, p: Project, clipId: String, atUs: Long) {
        val key = Triple(p, clipId, atUs)
        if (splitKey?.let { it.first === p && it.second == clipId && it.third == atUs } == true || hasSplitFor(p, clipId, atUs)) return
        splitKey = key
        splitJob?.cancel()
        splitJob = scope.launch {
            runCatching { engine.layerSplit(p, clipId, atUs) }.getOrNull()?.let { split = it }
            if (splitKey === key) splitKey = null
        }
    }

    /** Shows [t]/[opacity] on [clipId] live (a slider being dragged). */
    fun preview(engine: MediaEngine?, p: Project, clipId: String, atUs: Long, t: Transform, opacity: Double) {
        live = LiveMove(clipId, atUs, t, opacity)
        if (engine != null && !hasSplitFor(p, clipId, atUs)) requestSplit(engine, p, clipId, atUs)
    }

    /** Saves a move at [atUs] (a keyframe there if the layer is animated); the live picture stays until the render catches up. */
    fun commit(editor: Editor, before: Project, clipId: String, atUs: Long, t: Transform, opacity: Double) {
        live = LiveMove(clipId, atUs, t, opacity, before = before, releasedAtMs = System.currentTimeMillis())
        editor.setPlacementAt(clipId, atUs, t, opacity)
    }

    fun reset() { mode = PreviewMode.Normal; box = null; quad = null }

    /** Tracks the drawn surface through [clip] and saves it as a tracker other layers can attach to. */
    fun startSurfaceTracking(project: Project, clip: Clip, media: Media, playhead: Long, engine: MediaEngine, editor: Editor) {
        val q = quad ?: return
        val t = playhead.coerceIn(clip.startUs, clip.endUs - 1)
        val src = (0 until 4).map { i ->
            val (x, y) = RenderPlan.canvasToSource(clip, media, project.canvas, q[i * 2].toDouble(), q[i * 2 + 1].toDouble(), t)
                ?: run { message = "Keep the corners inside the picture."; return }
            Pt(x, y)
        }
        reset()
        cancelled = false
        progress = 0f; trackingClip = clip.id; job = "surface"; message = null
        val anchor = RenderPlan.sourceTimeUs(clip, t)
        scope.launch {
            val result = withContext(Dispatchers.Default) {
                runCatching { PlaneTracking.run(engine.frames, clip, media, anchor, src, { progress = it }, { cancelled }) }
            }
            progress = null; trackingClip = null; job = null
            result.onSuccess { s -> if (!s.isNullOrEmpty()) editor.addTracker(clip.id, anchor, s) else if (!cancelled) message = "Couldn't read this clip." }
                .onFailure { message = "Tracking failed: ${it.message}" }
        }
    }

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
        job = "camera"
        message = null
        scope.launch {
            val result = withContext(Dispatchers.Default) {
                runCatching {
                    CameraTracking.run(engine.frames, clip, media, RenderPlan.sourceTimeUs(clip, t), subject, { progress = it }, { cancelled })
                }
            }
            progress = null
            trackingClip = null
            job = null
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
    // The selected clip's tracked surfaces, where they are right now.
    val surfaces = if (state.mode == PreviewMode.Normal && playhead in clip) project.trackers.filter { it.clipId == clip.id } else emptyList()
    if (surfaces.isNotEmpty()) Canvas(Modifier.fillMaxSize()) {
        val sx = size.width / project.canvas.width; val sy = size.height / project.canvas.height
        for (tr in surfaces) {
            val q = LayerGeometry.trackerQuad(project, tr, playhead, project.canvas.width, project.canvas.height) ?: continue
            val path = androidx.compose.ui.graphics.Path().apply {
                moveTo((q[0].x * sx).toFloat(), (q[0].y * sy).toFloat())
                for (k in 1..3) lineTo((q[k].x * sx).toFloat(), (q[k].y * sy).toFloat())
                close()
            }
            drawPath(path, Teal, style = Stroke(width = 2.dp.toPx()))
        }
    }
    when (state.mode) {
        PreviewMode.Normal -> Unit
        PreviewMode.SelectSurface -> {
            var dragging by remember { mutableStateOf(-1) }
            var start by remember { mutableStateOf(Offset.Zero) }
            Canvas(Modifier.fillMaxSize().pointerInput(clip.id) {
                detectDragGestures(
                    onDragStart = { pos ->
                        val q = state.quad
                        val w = size.width.toFloat(); val h = size.height.toFloat()
                        // Near a corner: move that corner. Elsewhere: draw a new rectangle.
                        dragging = q?.let { (0 until 4).firstOrNull { k -> abs(q[k * 2] * w - pos.x) < 28.dp.toPx() && abs(q[k * 2 + 1] * h - pos.y) < 28.dp.toPx() } } ?: -1
                        start = pos
                        if (dragging < 0) state.quad = null
                    },
                    onDrag = { change, _ ->
                        val w = size.width.toFloat(); val h = size.height.toFloat()
                        val e = change.position
                        val k = dragging
                        val q = state.quad
                        if (k >= 0 && q != null) {
                            state.quad = q.toMutableList().also { it[k * 2] = (e.x / w).coerceIn(0f, 1f); it[k * 2 + 1] = (e.y / h).coerceIn(0f, 1f) }
                        } else {
                            val l = (minOf(start.x, e.x) / w).coerceIn(0f, 1f); val r = (maxOf(start.x, e.x) / w).coerceIn(0f, 1f)
                            val t = (minOf(start.y, e.y) / h).coerceIn(0f, 1f); val b = (maxOf(start.y, e.y) / h).coerceIn(0f, 1f)
                            state.quad = listOf(l, t, r, t, r, b, l, b)
                        }
                    },
                )
            }) {
                val q = state.quad ?: return@Canvas
                val pts = (0 until 4).map { Offset(q[it * 2] * size.width, q[it * 2 + 1] * size.height) }
                drawRect(Color.Black.copy(alpha = 0.25f))
                val path = androidx.compose.ui.graphics.Path().apply { moveTo(pts[0].x, pts[0].y); pts.drop(1).forEach { lineTo(it.x, it.y) }; close() }
                drawPath(path, Teal.copy(alpha = 0.18f))
                drawPath(path, Teal, style = Stroke(width = 2.dp.toPx()))
                pts.forEach { drawCircle(Snow, 7.dp.toPx(), it); drawCircle(Teal, 5.dp.toPx(), it) }
            }
            if (state.quad == null) Hint("Drag a box over a flat surface (wall, sign, screen), then drag its corners onto the surface's corners")
        }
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

internal val chipColors @Composable get() = FilterChipDefaults.filterChipColors(selectedContainerColor = Color(0xFF2A1C14), selectedLabelColor = EmberTop)

/** Inspector sections: chroma key and camera tracking for a visual clip. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun EffectsInspector(state: EffectsState, project: Project, clip: Clip, playhead: () -> Long, engine: MediaEngine?, editor: Editor, onSeek: (Long) -> Unit) {
    state.message?.let { Text(it, color = EmberTop, fontSize = 12.sp) }
    val media = clip.mediaId?.let { id -> project.media.firstOrNull { it.id == id } }
    if (media?.kind == MediaKind.AUDIO) return
    if (media != null) {
        MediaEffects(state, project, clip, media, playhead, engine, editor, onSeek)
        SurfaceSection(state, project, clip, media, playhead, engine, editor, onSeek)
    }
    if (clip.camera == null && (media != null || !clip.text.isNullOrBlank())) PlacementSection(state, project, clip, editor, engine, playhead, onSeek)
}

/** Track a surface in this clip's footage, and list the surfaces already tracked. */
@Composable
private fun SurfaceSection(state: EffectsState, project: Project, clip: Clip, media: Media, playhead: () -> Long, engine: MediaEngine?, editor: Editor, onSeek: (Long) -> Unit) {
    if (media.kind != MediaKind.VIDEO || clip.placed) return
    SectionLabel("Surface tracking")
    val mine = project.trackers.filter { it.clipId == clip.id }
    val busy = state.trackingClip
    when {
        busy == clip.id && state.job == "surface" -> {
            val p = state.progress ?: 0f
            LinearProgressIndicator(progress = { p }, color = Teal, trackColor = NightCard,
                modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)))
            Text(if (p < 0.5f) "Reading frames… ${(p * 200).toInt()}%" else "Tracking the surface… ${((p - 0.5f) * 200).toInt()}%",
                color = Mist, fontSize = 12.sp)
            QuietButton("Cancel", { state.cancelTracking() })
        }
        state.mode == PreviewMode.SelectSurface -> {
            Text("Box a flat surface, drag the corners onto it, then track. Text and overlays can then be pinned to it.",
                color = Mist, fontSize = 12.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                EmberButton("Track", onClick = { if (engine != null) state.startSurfaceTracking(project, clip, media, playhead(), engine, editor) },
                    enabled = state.quad != null && busy == null)
                QuietButton("Cancel", { state.reset() })
            }
        }
        else -> {
            if (mine.isEmpty()) Text("Follow a wall, sign or screen through the shot so text and green-screen layers stick to it.",
                color = Mist, fontSize = 12.sp)
            QuietButton("Track a surface", {
                if (playhead() !in clip) onSeek(clip.startUs)
                state.reset(); state.mode = PreviewMode.SelectSurface
            }, enabled = engine != null && busy == null)
        }
    }
    mine.forEach { tr ->
        val users = project.tracks.flatMap { it.clips }.count { it.attach?.trackerId == tr.id }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.size(10.dp).clip(RoundedCornerShape(2.dp)).background(Teal))
            Text("${tr.name} · ${if (users == 1) "1 layer" else "$users layers"} attached", fontSize = 13.sp, modifier = Modifier.weight(1f))
            androidx.compose.material3.TextButton(onClick = { editor.deleteTracker(tr.id) }) { Text("Remove", color = Mist, fontSize = 12.sp) }
        }
    }
}

/** Position / scale / rotation, and parenting to a tracked surface. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun PlacementSection(state: EffectsState, project: Project, clip: Clip, editor: Editor, engine: MediaEngine?, playheadNow: () -> Long, onSeek: (Long) -> Unit) {
    val playhead = playheadNow()
    SectionLabel("Position")
    val inside = playhead in clip.startUs until clip.endUs
    val at = playhead.coerceIn(clip.startUs, clip.endUs - 1)
    val t = clip.transformAt(at)
    val op = clip.opacityAt(at)
    val kf = clip.keyframes
    // With keyframes, every change is made at the playhead (adding a keyframe there), like CapCut.
    val set = { nt: Transform, no: Double -> state.commit(editor, project, clip.id, at, nt, no) }
    // While a slider moves, the layer moves with it in the viewer (saved when it's let go).
    val live = { nt: Transform, no: Double -> if (inside) state.preview(engine, project, clip.id, at, nt, no) }
    if (kf != null) Text(if (inside) "Animated: changes go into the keyframe at the playhead." else "Move the playhead over the clip to change its keyframes.",
        color = Mist, fontSize = 12.sp)
    val pinned = clip.attach?.let { it.mode == AttachMode.PIN && project.tracker(it.trackerId) != null } == true
    val movable = !pinned && clip.attach == null
    fun onLive(f: (Double) -> Pair<Transform, Double>): ((Double) -> Unit)? = if (movable) { v -> f(v).let { (a, b) -> live(a, b) } } else null
    KeySlider(if (pinned) "Across the surface" else "Left / right", t.dx, -1.0..1.0, format = { "%+.0f%%".format(it * 100) },
        onLive = onLive { t.copy(dx = it) to op }) { set(t.copy(dx = it), op) }
    KeySlider(if (pinned) "Up / down the surface" else "Up / down", t.dy, -1.0..1.0, format = { "%+.0f%%".format(it * 100) },
        onLive = onLive { t.copy(dy = it) to op }) { set(t.copy(dy = it), op) }
    KeySlider("Scale", t.scale, 0.1..3.0, format = { "${(it * 100).toInt()}%" }, onLive = onLive { t.copy(scale = it) to op }) { set(t.copy(scale = it), op) }
    KeySlider("Rotation", t.rotation, -180.0..180.0, format = { "${it.toInt()}°" }, onLive = onLive { t.copy(rotation = it) to op }) { set(t.copy(rotation = it), op) }
    KeySlider("Opacity", op, 0.0..1.0, onLive = onLive { t to it }) { set(t, it) }
    if (t != Transform.NONE || op < 1.0) QuietButton("Reset position", { set(Transform.NONE, 1.0) })

    // ---- Keyframes
    SectionLabel("Keyframes")
    val here = kf?.near(at - clip.startUs)
    val visible = kf?.within(clip.durationUs).orEmpty()
    val offsets = visible.map { clip.startUs + it.offsetUs }
    val prev = offsets.lastOrNull { it < playhead - 16_000 }
    val next = offsets.firstOrNull { it > playhead + 16_000 }
    Text(when (visible.size) { 0 -> "Add a keyframe, move the playhead, change something: it animates."; 1 -> "1 keyframe"; else -> "${visible.size} keyframes" },
        color = Mist, fontSize = 12.sp)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        QuietButton("‹ Prev", { prev?.let(onSeek) }, enabled = prev != null)
        if (here == null) QuietButton("◆ Add keyframe", { editor.addKeyframe(clip.id, at) }, enabled = inside)
        else QuietButton("◇ Remove keyframe", { editor.removeKeyframe(clip.id, at) })
        QuietButton("Next ›", { next?.let(onSeek) }, enabled = next != null)
    }
    if (kf != null && visible.size > 1) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        FilterChip(kf.smooth, { editor.setKeyframesSmooth(clip.id, true) }, label = { Text("Ease in and out") }, colors = chipColors)
        FilterChip(!kf.smooth, { editor.setKeyframesSmooth(clip.id, false) }, label = { Text("Linear") }, colors = chipColors)
    }

    val options = project.trackers.filter { it.clipId != clip.id }
    if (options.isEmpty()) return
    SectionLabel("Attach to surface")
    val a = clip.attach
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        FilterChip(a == null, { editor.attach(clip.id, null) }, label = { Text("None") }, colors = chipColors)
        options.forEach { tr ->
            FilterChip(a?.trackerId == tr.id, { editor.attach(clip.id, tr.id, a?.mode ?: AttachMode.PIN) }, label = { Text(tr.name) }, colors = chipColors)
        }
    }
    if (a != null && project.tracker(a.trackerId) != null) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        FilterChip(a.mode == AttachMode.PIN, { editor.attach(clip.id, a.trackerId, AttachMode.PIN) }, label = { Text("Pin to surface") }, colors = chipColors)
        FilterChip(a.mode == AttachMode.FOLLOW, { editor.attach(clip.id, a.trackerId, AttachMode.FOLLOW) }, label = { Text("Follow motion") }, colors = chipColors)
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun MediaEffects(state: EffectsState, project: Project, clip: Clip, media: Media, playhead: () -> Long, engine: MediaEngine?, editor: Editor, onSeek: (Long) -> Unit) {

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
            if (playhead() !in clip) onSeek(clip.startUs)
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
    if (media.kind != MediaKind.VIDEO || clip.placed) return
    SectionLabel("Camera tracking")
    val cam = clip.camera
    val busy = state.trackingClip
    when {
        busy == clip.id && state.job == "camera" -> {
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
                EmberButton("Track", onClick = { if (engine != null) state.startTracking(project, clip, media, playhead(), engine, editor) },
                    enabled = state.box != null && busy == null)
                QuietButton("Cancel", { state.reset() })
            }
        }
        cam == null -> {
            Text("The frame follows a subject and keeps it centred. Also turns landscape footage into vertical video.",
                color = Mist, fontSize = 12.sp)
            QuietButton("Select subject", {
                if (playhead() !in clip) onSeek(clip.startUs)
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
internal fun KeySlider(label: String, value: Double, range: ClosedFloatingPointRange<Double>,
                      format: (Double) -> String = { "${(it * 100).toInt()}%" }, onLive: ((Double) -> Unit)? = null, onDone: (Double) -> Unit) {
    var v by remember(value) { mutableFloatStateOf(value.toFloat()) }
    Column {
        Text("$label  ${format(v.toDouble())}", fontSize = 13.sp)
        Slider(v, { v = it; onLive?.invoke(it.toDouble()) }, valueRange = range.start.toFloat()..range.endInclusive.toFloat(), onValueChangeFinished = { onDone(v.toDouble()) },
            colors = SliderDefaults.colors(thumbColor = Ember, activeTrackColor = Ember))
    }
}
