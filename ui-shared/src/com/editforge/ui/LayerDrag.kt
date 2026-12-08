package com.editforge.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.editforge.core.geometry.Homography
import com.editforge.core.geometry.Pt
import com.editforge.core.model.Clip
import com.editforge.core.model.Editor
import com.editforge.core.model.LayerGeometry
import com.editforge.core.model.Project
import com.editforge.core.model.RenderPlan
import com.editforge.core.model.TrackKind
import com.editforge.core.model.Transform
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * A layer being moved (in the viewer or with the Position sliders), drawn live before the renderer
 * has caught up. After release ([before] set) it stays up until the engine shows a frame rendered
 * after the change.
 */
data class LiveMove(
    val clipId: String,
    val atUs: Long,
    val transform: Transform,
    val opacity: Double,
    /** The project as it was when the change was saved; null while still dragging. */
    val before: Project? = null,
    val releasedAtMs: Long = 0,
)

/** Whether [c] can be moved, scaled and turned in the viewer. Layers stuck to a tracked surface move with it instead. */
fun movableInViewer(p: Project, c: Clip): Boolean {
    val track = p.track(c.trackId) ?: return false
    return !track.hidden && (track.visual || track.kind == TrackKind.TEXT) && c.camera == null && c.attach == null &&
        LayerGeometry.baseRect(p, c, 100, 100) != null
}

/** [c] as it looks with the live [m] applied (keyframes give way to the value being set). */
fun liveClip(c: Clip, m: LiveMove?): Clip =
    if (m == null || m.clipId != c.id) c else c.copy(transform = m.transform, opacity = m.opacity, keyframes = null)

/** Whether [s] still shows [p]'s layer [clipId] at [atUs] (only that layer's placement may differ). */
fun splitMatches(s: LayerSplit, p: Project, clipId: String, atUs: Long): Boolean {
    if (s.clipId != clipId || s.timeUs != atUs) return false
    if (s.project === p) return true
    fun norm(x: Project) = x.copy(tracks = x.tracks.map { t ->
        t.copy(clips = t.clips.map { if (it.id == clipId) it.copy(transform = Transform.NONE, keyframes = null, opacity = 1.0) else it })
    })
    return norm(s.project) == norm(p)
}

/** Visual and text layers under the playhead, bottom to top (the order they're drawn). */
private fun layersAt(p: Project, t: Long): List<Clip> =
    (RenderPlan.visualLayers(p).map { it.clip } + RenderPlan.textClips(p)).filter { t in it }

private fun insideQuad(q: List<Offset>, x: Float, y: Float): Boolean {
    var sign = 0
    for (i in 0 until 4) {
        val a = q[i]; val b = q[(i + 1) % 4]
        val cross = (b.x - a.x) * (y - a.y) - (b.y - a.y) * (x - a.x)
        val s = if (cross > 0) 1 else if (cross < 0) -1 else 0
        if (s != 0) { if (sign == 0) sign = s else if (s != sign) return false }
    }
    return true
}

private enum class Grab { MOVE, SCALE, ROTATE }

/**
 * Direct manipulation in the viewer (CapCut-style): click a layer to select it, drag it to move,
 * drag a corner to scale, drag the round handle to turn. The layer follows the mouse at full speed
 * (cut out from the frame when the engine can, see [MediaEngine.layerSplit]); the change is saved
 * when the button is released, at the playhead (a keyframe if the layer is animated).
 */
@Composable
fun BoxScope.LayerHandles(
    state: EffectsState, project: Project, clip: Clip?, playhead: Long, engine: MediaEngine, editor: Editor,
    onSelect: (String?) -> Unit,
) {
    val p by rememberUpdatedState(project)
    val sel by rememberUpdatedState(clip)
    val ph by rememberUpdatedState(playhead)
    val shown by engine.frameProject.collectAsState()
    val live = state.live

    // A released move stays drawn until the engine shows a frame made after it (or gives up waiting).
    LaunchedEffect(live, shown, project) {
        val l = live ?: return@LaunchedEffect
        val before = l.before ?: return@LaunchedEffect
        if (shown != null && shown !== before && shown === project) { state.live = null; return@LaunchedEffect }
        delay(if (engine.frameProject.value == null) 900 else 8000)
        if (state.live === l) state.live = null
    }
    // Get the cut-out ready for the selected layer once the playhead rests on it.
    LaunchedEffect(project, clip?.id, playhead) {
        val c = clip ?: return@LaunchedEffect
        if (!movableInViewer(project, c) || playhead !in c || state.live != null) return@LaunchedEffect
        delay(350)
        state.requestSplit(engine, project, c.id, playhead)
    }

    val split = state.split
    val c = clip?.takeIf { movableInViewer(project, it) && playhead in it }
    val usable = remember(split, project, c?.id, playhead) { split != null && c != null && splitMatches(split, project, c.id, playhead) }

    Canvas(Modifier.fillMaxSize().testTag("viewer-layers").pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown()
            val proj = p; val t = ph
            val w = proj.canvas.width; val h = proj.canvas.height
            val sx = size.width.toFloat() / w; val sy = size.height.toFloat() / h
            fun corners(x: Clip) = LayerGeometry.corners(proj, liveClip(x, state.live), t, w, h)?.map { Offset((it.x * sx).toFloat(), (it.y * sy).toFloat()) }
            val reach = 14.dp.toPx()
            var target: Clip? = null
            var grab = Grab.MOVE
            sel?.takeIf { movableInViewer(proj, it) && t in it }?.let { s ->
                val q = corners(s) ?: return@let
                val centre = (q[0] + q[1] + q[2] + q[3]) / 4f
                val handle = rotateHandle(q, centre, 26.dp.toPx())
                when {
                    (handle - down.position).getDistance() < reach -> { target = s; grab = Grab.ROTATE }
                    q.any { (it - down.position).getDistance() < reach } -> { target = s; grab = Grab.SCALE }
                    insideQuad(q, down.position.x, down.position.y) -> { target = s; grab = Grab.MOVE }
                }
            }
            if (target == null) {
                val hit = layersAt(proj, t).filter { movableInViewer(proj, it) }
                    .lastOrNull { x -> corners(x)?.let { insideQuad(it, down.position.x, down.position.y) } == true }
                onSelect(hit?.id)
                target = hit
                grab = Grab.MOVE
            }
            val x = target ?: return@awaitEachGesture
            val at = t.coerceIn(x.startUs, x.endUs - 1)
            val t0 = x.transformAt(at); val op0 = x.opacityAt(at)
            val q0 = corners(x) ?: return@awaitEachGesture
            val centre = (q0[0] + q0[1] + q0[2] + q0[3]) / 4f
            // Where the layer's centre sits with no move, for snapping to the middle of the frame.
            val base = LayerGeometry.baseRect(proj, x, w, h)!!.let { r -> Offset((r.sumOf { it.x } / 4).toFloat(), (r.sumOf { it.y } / 4).toFloat()) }
            val slop = viewConfiguration.touchSlop
            var moved = false
            var now = t0
            while (true) {
                val ev = awaitPointerEvent()
                val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                if (!ch.pressed) break
                val pos = ch.position
                if (!moved && (pos - down.position).getDistance() < slop) continue
                moved = true
                if (ch.positionChange() != Offset.Zero) ch.consume()
                var guideX = false; var guideY = false
                now = when (grab) {
                    Grab.MOVE -> {
                        var dx = t0.dx + (pos.x - down.position.x) / size.width
                        var dy = t0.dy + (pos.y - down.position.y) / size.height
                        // Snap the layer's centre onto the frame's centre lines (8 px).
                        val snapX = 8.dp.toPx() / sx; val snapY = 8.dp.toPx() / sy
                        if (abs(base.x + dx * w - w / 2f) < snapX) { dx = (w / 2.0 - base.x) / w; guideX = true }
                        if (abs(base.y + dy * h - h / 2f) < snapY) { dy = (h / 2.0 - base.y) / h; guideY = true }
                        t0.copy(dx = dx.coerceIn(-2.0, 2.0), dy = dy.coerceIn(-2.0, 2.0))
                    }
                    Grab.SCALE -> {
                        val k = (pos - centre).getDistance() / (down.position - centre).getDistance().coerceAtLeast(1f)
                        t0.copy(scale = (t0.scale * k).coerceIn(0.05, 10.0))
                    }
                    Grab.ROTATE -> {
                        val a = Math.toDegrees(atan2((pos - centre).y, (pos - centre).x).toDouble() - atan2((down.position - centre).y, (down.position - centre).x).toDouble())
                        var r = t0.rotation + a
                        r = ((r + 540) % 360) - 180
                        // Snap to upright and quarter turns (4°).
                        val q = (r / 90).roundToInt() * 90.0
                        if (abs(r - q) < 4) { r = q; guideX = true }
                        t0.copy(rotation = r)
                    }
                }
                state.guides = guideX to guideY
                state.live = LiveMove(x.id, at, now, op0)
                if (!state.hasSplitFor(proj, x.id, at)) state.requestSplit(engine, proj, x.id, at)
            }
            state.guides = false to false
            if (moved) state.commit(editor, proj, x.id, at, now, op0)
        }
    }) {
        val lv = state.live
        val drawn = c?.let { liveClip(it, lv) }
        // The layer, live: the frame without it, then the cut-out warped from where it was to where it's going.
        if (lv != null && c != null && lv.clipId == c.id && usable && split != null) {
            val iw = split.background.width; val ih = split.background.height
            drawImage(split.background, dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()))
            val from = LayerGeometry.corners(split.project, split.project.clip(c.id) ?: c, split.timeUs, iw, ih)
            val to = LayerGeometry.corners(project, drawn!!, split.timeUs, iw, ih)
            if (from != null && to != null) {
                val hm = Homography(doubleArrayOf(size.width.toDouble() / iw, 0.0, 0.0, 0.0, size.height.toDouble() / ih, 0.0, 0.0, 0.0, 1.0)) *
                    Homography.fromQuads(from, to)
                val was = (split.project.clip(c.id) ?: c).opacityAt(split.timeUs)
                withTransform({ transform(hm.toCompose()) }) {
                    drawImage(split.layer, alpha = if (was > 0.01) (lv.opacity / was).toFloat().coerceIn(0f, 1f) else 1f)
                }
            }
        }
        if (drawn != null) handles(project, drawn, playhead, outlineOnly = lv != null && !usable)
        val (gx, gy) = state.guides
        val guide = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx()))
        if (gx) drawLine(Spark, Offset(size.width / 2, 0f), Offset(size.width / 2, size.height), 1.dp.toPx(), pathEffect = guide)
        if (gy) drawLine(Spark, Offset(0f, size.height / 2), Offset(size.width, size.height / 2), 1.dp.toPx(), pathEffect = guide)
    }
}

private fun rotateHandle(q: List<Offset>, centre: Offset, gap: Float): Offset {
    val top = (q[0] + q[1]) / 2f
    val d = top - centre
    val len = d.getDistance().coerceAtLeast(1f)
    return top + d / len * gap
}

/** The selection frame: outline, corner handles (scale) and the turn handle above the top edge. */
private fun DrawScope.handles(p: Project, c: Clip, t: Long, outlineOnly: Boolean) {
    val w = p.canvas.width; val h = p.canvas.height
    val sx = size.width / w; val sy = size.height / h
    val q = LayerGeometry.corners(p, c, t, w, h)?.map { Offset((it.x * sx).toFloat(), (it.y * sy).toFloat()) } ?: return
    val path = Path().apply { moveTo(q[0].x, q[0].y); for (k in 1..3) lineTo(q[k].x, q[k].y); close() }
    // While the cut-out isn't ready, the outline alone shows where the layer is going.
    if (outlineOnly) drawPath(path, Snow.copy(alpha = 0.18f))
    drawPath(path, Snow, style = Stroke(1.5.dp.toPx()))
    val centre = (q[0] + q[1] + q[2] + q[3]) / 4f
    val handle = rotateHandle(q, centre, 26.dp.toPx())
    drawLine(Snow, (q[0] + q[1]) / 2f, handle, 1.5.dp.toPx())
    drawCircle(Snow, 7.dp.toPx(), handle); drawCircle(Ember, 5.dp.toPx(), handle)
    q.forEach { drawCircle(Snow, 6.dp.toPx(), it); drawCircle(Night, 4.dp.toPx(), it) }
}

/** A 3×3 homography as Compose's 4×4 matrix (column-major), perspective included. */
private fun Homography.toCompose(): Matrix {
    val m = Matrix()
    val v = m.values
    v[0] = h[0].toFloat(); v[4] = h[1].toFloat(); v[12] = h[2].toFloat()
    v[1] = h[3].toFloat(); v[5] = h[4].toFloat(); v[13] = h[5].toFloat()
    v[3] = h[6].toFloat(); v[7] = h[7].toFloat(); v[15] = h[8].toFloat()
    return m
}
