package com.editforge.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.editforge.core.model.Clip
import com.editforge.core.model.Project
import com.editforge.core.model.Track
import com.editforge.core.model.TrackKind
import kotlin.math.roundToLong

private const val RULER_DP = 24
private const val TRACK_DP = 46
private const val GAP_DP = 6
private const val HEADER_DP = 78
private const val ADD_ROW_DP = 34

/** What the track headers can do. */
class TrackActions(
    val add: (TrackKind) -> Unit,
    val setMuted: (Track, Boolean) -> Unit,
    val setHidden: (Track, Boolean) -> Unit,
    val move: (Track, up: Boolean) -> Unit,
    val delete: (Track) -> Unit,
)

/**
 * The multitrack timeline, CapCut-style: the playhead stays in the middle and you drag the
 * timeline under it. Tap a clip to select it; drag a selected clip to move it (snaps to the
 * playhead and to other clips' edges).
 */
@Composable
fun Timeline(
    project: Project,
    /** Read when drawing, so moving the playhead only redraws the timeline. */
    playhead: () -> Long,
    onPlayhead: (Long) -> Unit,
    selectedClipId: String?,
    onSelect: (String?) -> Unit,
    onMoveClip: (clipId: String, startUs: Long, trackId: String) -> Unit,
    pxPerSecond: Float,
    modifier: Modifier = Modifier,
    trackActions: TrackActions? = null,
    /** True while the timeline is being dragged under the playhead (the viewer can show rough frames). */
    onScrub: (Boolean) -> Unit = {},
) {
    // Room for every label on screen (ruler, clips, track names): a small cache re-lays them out every frame.
    val measurer = rememberTextMeasurer(cacheSize = 256)
    var preview by remember { mutableStateOf<Triple<String, Long, String>?>(null) } // clipId, startUs, trackId
    val shown = preview?.let { (id, start, track) ->
        val c = project.clip(id)
        if (c == null) project else project.copy(tracks = project.tracks.map { t ->
            val others = t.clips.filter { it.id != id }
            t.copy(clips = if (t.id == track) others + c.copy(startUs = start, trackId = track) else others)
        })
    } ?: project
    val p by rememberUpdatedState(project)
    val phNow by rememberUpdatedState(playhead)
    val sel by rememberUpdatedState(selectedClipId)
    val zoom by rememberUpdatedState(pxPerSecond)
    val heightDp = RULER_DP + (project.tracks.size.coerceAtLeast(1)) * (TRACK_DP + GAP_DP) + 8 +
        (if (trackActions != null) ADD_ROW_DP else 0)

    Row(modifier.fillMaxWidth().height(heightDp.dp)) {
    if (trackActions != null) TrackHeaders(project, trackActions)
    Canvas(
        Modifier
            .weight(1f)
            .fillMaxHeight()
            .pointerInput(Unit) {
                detectTapGestures { pos ->
                    val ph = phNow()
                    val hit = hitTest(p, ph, zoom, pos, size.width.toFloat(), density)
                    onSelect(hit?.id)
                    if (hit == null && pos.y < RULER_DP * density) onPlayhead(xToUs(pos.x, ph, zoom, size.width.toFloat()))
                }
            }
            .pointerInput(Unit) {
                var dragging: Clip? = null
                var dragStartUs = 0L
                var accumulated = 0f
                var targetTrack = ""
                detectDragGestures(
                    onDragStart = { pos ->
                        val hit = hitTest(p, phNow(), zoom, pos, size.width.toFloat(), density)
                        dragging = hit?.takeIf { it.id == sel }
                        dragStartUs = dragging?.startUs ?: 0
                        targetTrack = dragging?.trackId ?: ""
                        accumulated = 0f
                        if (dragging == null) onScrub(true)
                    },
                    onDragEnd = {
                        preview?.let { (id, start, track) -> onMoveClip(id, start, track) }
                        preview = null
                        dragging = null
                        onScrub(false)
                    },
                    onDragCancel = { preview = null; dragging = null; onScrub(false) },
                ) { change, drag ->
                    change.consume()
                    val c = dragging
                    if (c == null) {
                        onPlayhead((phNow() - (drag.x / zoom * 1_000_000).roundToLong()).coerceIn(0, p.durationUs))
                    } else {
                        accumulated += drag.x
                        trackAt(p, change.position.y, density)?.takeIf { compatible(it.kind, p.track(c.trackId)?.kind) }
                            ?.let { targetTrack = it.id }
                        val raw = dragStartUs + (accumulated / zoom * 1_000_000).roundToLong()
                        preview = Triple(c.id, snap(p, c, raw, phNow(), zoom), targetTrack)
                    }
                }
            },
    ) {
        val w = size.width
        val d = density
        val ph = playhead()
        val centerX = w / 2f
        fun x(us: Long) = centerX + (us - ph) / 1_000_000f * zoom

        // Ruler: a tick every second, labels every 5 s (or 1 s when zoomed in).
        val labelEvery = if (zoom > 160) 1 else if (zoom > 40) 5 else 15
        val firstSec = ((ph / 1_000_000f) - centerX / zoom).toInt().coerceAtLeast(0)
        val lastSec = ((ph / 1_000_000f) + centerX / zoom).toInt() + 1
        for (s in firstSec..lastSec) {
            val tx = x(s * 1_000_000L)
            val major = s % labelEvery == 0
            drawLine(Mist.copy(alpha = if (major) 0.6f else 0.25f), Offset(tx, RULER_DP * d - (if (major) 8 else 4) * d),
                Offset(tx, RULER_DP * d - 1), strokeWidth = 1f)
            if (major) drawText(measurer, formatTime(s * 1_000_000L), Offset(tx + 3 * d, 2 * d),
                TextStyle(color = Mist, fontSize = 10.sp))
        }

        shown.displayTracks.forEachIndexed { i, track ->
            val top = (RULER_DP + i * (TRACK_DP + GAP_DP)) * d
            val h = TRACK_DP * d
            drawRect(NightLow, Offset(0f, top), Size(w, h))
            track.clips.forEach { clip ->
                val left = x(clip.startUs)
                val right = x(clip.endUs)
                if (right < 0 || left > w) return@forEach
                val selected = clip.id == sel
                val brush: Brush = when (track.kind) {
                    TrackKind.VIDEO -> HotBrush
                    TrackKind.OVERLAY -> EmberBrush
                    TrackKind.TEXT -> Brush.linearGradient(listOf(Spark, Spark))
                    TrackKind.AUDIO -> Brush.linearGradient(listOf(Teal, Teal.copy(alpha = 0.8f)))
                    TrackKind.EFFECT -> Brush.linearGradient(listOf(Coral, Coral))
                }
                val r = CornerRadius(6 * d)
                val inset = 2 * d
                drawRoundRect(brush, Offset(left + inset, top + inset), Size((right - left - 2 * inset).coerceAtLeast(2f), h - 2 * inset), r,
                    alpha = if (track.hidden || (track.muted && track.kind == TrackKind.AUDIO)) 0.35f else 1f)
                if (selected) drawRoundRect(Snow, Offset(left + inset, top + inset), Size((right - left - 2 * inset).coerceAtLeast(2f), h - 2 * inset), r,
                    style = Stroke(2.5f * d))
                // Keyframes: small diamonds along the bottom of the clip.
                clip.keyframes?.frames?.forEach { k ->
                    val kx = x(clip.startUs + k.offsetUs)
                    if (kx < left - 1 || kx > right + 1) return@forEach
                    val cy = top + h - 9 * d; val r2 = 4.5f * d
                    drawPath(Path().apply { moveTo(kx, cy - r2); lineTo(kx + r2, cy); lineTo(kx, cy + r2); lineTo(kx - r2, cy); close() },
                        if (selected) Snow else Ink.copy(alpha = 0.75f))
                }
                val label = clip.text ?: clip.name
                val textW = (right - left - 14 * d).toInt()
                if (textW > 12) clipRect(left, top, right, top + h) {
                    drawText(measurer, label, Offset(left + 8 * d, top + 6 * d), TextStyle(color = Ink, fontSize = 11.sp),
                        overflow = TextOverflow.Ellipsis, maxLines = 1, size = Size(textW.toFloat(), 18 * d))
                    if (clip.speed != 1.0) drawText(measurer, "${trimNum(clip.speed)}×", Offset(left + 8 * d, top + h - 20 * d),
                        TextStyle(color = Ink.copy(alpha = 0.7f), fontSize = 10.sp))
                }
            }
            // Track name chip, pinned to the left edge (when there are no headers).
            if (trackActions == null) drawRoundRect(Night.copy(alpha = 0.85f), Offset(4 * d, top + h - 18 * d), Size(64 * d, 15 * d), CornerRadius(4 * d))
            if (trackActions == null) drawText(measurer, track.name + if (track.muted) " (muted)" else "", Offset(8 * d, top + h - 18 * d),
                TextStyle(color = Mist, fontSize = 9.sp), maxLines = 1, overflow = TextOverflow.Ellipsis,
                size = Size(60 * d, 15 * d))
        }

        // Playhead (coral, like the logo).
        val bottom = (RULER_DP + p.tracks.size * (TRACK_DP + GAP_DP)) * d
        drawLine(Coral, Offset(centerX, 4 * d), Offset(centerX, bottom), strokeWidth = 2 * d)
        val head = Path().apply {
            moveTo(centerX - 6 * d, 2 * d); lineTo(centerX + 6 * d, 2 * d); lineTo(centerX + 6 * d, 9 * d)
            lineTo(centerX, 14 * d); lineTo(centerX - 6 * d, 9 * d); close()
        }
        drawPath(head, Coral)
    }
    }
}

/** Track headers on the left, in the timeline's order, each with its menu; "+ Track" below them. */
@Composable
private fun TrackHeaders(project: Project, a: TrackActions) {
    Column(Modifier.width(HEADER_DP.dp).fillMaxHeight().padding(top = RULER_DP.dp, end = 6.dp)) {
        project.displayTracks.forEach { t ->
            TrackHeader(project, t, a)
            Spacer(Modifier.height(GAP_DP.dp))
        }
        var open by remember { mutableStateOf(false) }
        androidx.compose.foundation.layout.Box {
            Text("+ Track", color = EmberTop, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clip(RoundedCornerShape(6.dp)).clickable { open = true }.padding(horizontal = 6.dp, vertical = 6.dp))
            DropdownMenu(open, { open = false }) {
                listOf(TrackKind.OVERLAY to "Video layer", TrackKind.TEXT to "Text track", TrackKind.AUDIO to "Audio track").forEach { (k, label) ->
                    DropdownMenuItem(text = { Text(label) }, onClick = { open = false; a.add(k) })
                }
            }
        }
    }
}

@Composable
private fun TrackHeader(p: Project, t: Track, a: TrackActions) {
    var open by remember { mutableStateOf(false) }
    val main = t.id == p.mainTrack?.id
    val state = listOfNotNull(
        when { main -> "Main"; t.visual -> "Layer"; t.kind == TrackKind.TEXT -> "Text"; t.kind == TrackKind.AUDIO -> "Audio"; else -> null },
        "hidden".takeIf { t.hidden }, "muted".takeIf { t.muted && t.kind != TrackKind.TEXT },
    ).joinToString(" · ")
    androidx.compose.foundation.layout.Box {
        Column(
            Modifier.fillMaxWidth().height(TRACK_DP.dp).clip(RoundedCornerShape(6.dp)).background(NightCard)
                .clickable { open = true }.padding(horizontal = 7.dp, vertical = 5.dp),
        ) {
            Text(t.name, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = if (t.hidden) Mist else Snow)
            Text(state, fontSize = 9.sp, color = if (t.hidden || t.muted) EmberTop else Mist, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        DropdownMenu(open, { open = false }) {
            fun item(label: String, enabled: Boolean = true, f: () -> Unit) =
                @Composable { DropdownMenuItem(text = { Text(label) }, enabled = enabled, onClick = { open = false; f() }) }
            if (t.kind != TrackKind.TEXT) item(if (t.muted) "Unmute" else "Mute") { a.setMuted(t, !t.muted) }()
            if (t.kind != TrackKind.AUDIO) item(if (t.hidden) "Show" else "Hide") { a.setHidden(t, !t.hidden) }()
            if (!main) {
                item(if (t.kind == TrackKind.AUDIO) "Move up" else "Bring forward") { a.move(t, t.kind != TrackKind.AUDIO) }()
                item(if (t.kind == TrackKind.AUDIO) "Move down" else "Send backward") { a.move(t, t.kind == TrackKind.AUDIO) }()
                item("Delete track") { a.delete(t) }()
            }
        }
    }
}

private fun trimNum(v: Double) = if (v % 1.0 == 0.0) v.toInt().toString() else "%.1f".format(v)

private fun xToUs(x: Float, playheadUs: Long, zoom: Float, width: Float) =
    (playheadUs + ((x - width / 2f) / zoom * 1_000_000).roundToLong()).coerceAtLeast(0)

private fun trackAt(p: Project, y: Float, density: Float) =
    p.displayTracks.getOrNull(((y / density - RULER_DP) / (TRACK_DP + GAP_DP)).toInt().takeIf { y / density >= RULER_DP } ?: -1)

private fun hitTest(p: Project, playheadUs: Long, zoom: Float, pos: Offset, width: Float, density: Float): Clip? {
    val track = trackAt(p, pos.y, density) ?: return null
    val us = xToUs(pos.x, playheadUs, zoom, width)
    return track.clips.lastOrNull { us in it }
}

private fun compatible(a: TrackKind, b: TrackKind?) = when (a) {
    TrackKind.VIDEO, TrackKind.OVERLAY -> b == TrackKind.VIDEO || b == TrackKind.OVERLAY
    else -> a == b
}

/** Snaps the clip's start or end to the playhead or a neighbouring clip edge within 10 px. */
private fun snap(p: Project, clip: Clip, startUs: Long, playheadUs: Long, zoom: Float): Long {
    val threshold = (10 / zoom * 1_000_000).roundToLong()
    val edges = buildList {
        add(0L); add(playheadUs)
        p.tracks.flatMap { it.clips }.filter { it.id != clip.id }.forEach { add(it.startUs); add(it.endUs) }
    }
    var best = startUs.coerceAtLeast(0)
    var bestDist = threshold + 1
    for (e in edges) {
        for (candidate in listOf(e, e - clip.durationUs)) {
            val dist = kotlin.math.abs(candidate - startUs)
            if (dist < bestDist && candidate >= 0) { best = candidate; bestDist = dist }
        }
    }
    return best
}
