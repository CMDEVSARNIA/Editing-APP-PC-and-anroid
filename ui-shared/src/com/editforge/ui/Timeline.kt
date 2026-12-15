package com.editforge.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.Stable
import com.editforge.core.model.Transitions
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isAltPressed
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.testTag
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
import androidx.compose.ui.draw.clipToBounds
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
import androidx.compose.ui.graphics.drawscope.clipPath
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
private const val CUT_DP = 16

/** What the track headers can do. */
class TrackActions(
    val add: (TrackKind) -> Unit,
    val setMuted: (Track, Boolean) -> Unit,
    val setHidden: (Track, Boolean) -> Unit,
    val move: (Track, up: Boolean) -> Unit,
    val delete: (Track) -> Unit,
)

/**
 * Where the timeline looks: zoom, scroll and its place on screen. Shared with the toolbar (zoom
 * buttons), the keyboard (zoom, fit, follow the playhead) and the media bin (drops).
 *
 * [centered] is CapCut's phone timeline: the playhead stays in the middle and the timeline moves
 * under it. Otherwise (Windows) it's a desktop editor's: time runs from the left edge and the
 * playhead moves; the view scrolls with the wheel and follows the playhead while playing.
 */
@Stable
class TimelineView(centered: Boolean = false) {
    var centered by mutableStateOf(centered)
    var pxPerSecond by mutableFloatStateOf(60f)
        private set
    /** Time at the left edge (when not [centered]). */
    var scrollUs by mutableLongStateOf(0L)
        private set
    internal var widthPx by mutableFloatStateOf(0f)
    internal var heightPx = 0f
    internal var originInRoot = Offset.Zero
    internal var density = 1f
    /** Media being dragged in from the bin, drawn as a ghost where it would land. */
    var incoming by mutableStateOf<Incoming?>(null)

    class Incoming(val mediaId: String, val kind: com.editforge.core.model.MediaKind, val durationUs: Long, val name: String) {
        var root by mutableStateOf(Offset.Zero)
    }

    fun originUs(playheadUs: Long): Long =
        if (centered) playheadUs - (widthPx / 2f / pxPerSecond * 1_000_000).roundToLong() else scrollUs
    fun x(us: Long, playheadUs: Long): Float = (us - originUs(playheadUs)) / 1_000_000f * pxPerSecond
    fun us(x: Float, playheadUs: Long): Long = (originUs(playheadUs) + (x / pxPerSecond * 1_000_000).roundToLong()).coerceAtLeast(0)

    /** Zooms by [factor], keeping the time at [anchorX] (pixels from the left) where it is. */
    fun zoomBy(factor: Float, anchorX: Float, playheadUs: Long) {
        val at = us(anchorX, playheadUs)
        pxPerSecond = (pxPerSecond * factor).coerceIn(MIN_ZOOM, MAX_ZOOM)
        if (!centered) scrollUs = (at - (anchorX / pxPerSecond * 1_000_000).roundToLong()).coerceAtLeast(0)
    }
    /** Zoom buttons and keys: around the playhead when it's on screen, else around the left edge. */
    fun zoomAroundPlayhead(factor: Float, playheadUs: Long) =
        zoomBy(factor, x(playheadUs, playheadUs).takeIf { it in 0f..widthPx } ?: 0f, playheadUs)
    /** The whole project fits the width. */
    fun fit(durationUs: Long) {
        if (widthPx <= 0f || durationUs <= 0) return
        pxPerSecond = (widthPx * 0.94f / (durationUs / 1_000_000f)).coerceIn(MIN_ZOOM, MAX_ZOOM)
        scrollUs = 0
    }
    fun panBy(px: Float, durationUs: Long) {
        if (centered) return
        scrollUs = (scrollUs + (px / pxPerSecond * 1_000_000).roundToLong()).coerceIn(0, durationUs.coerceAtLeast(0))
    }
    /** Scrolls so [us] is on screen (keys, playback): a page at a time, like a desktop editor. */
    fun reveal(us: Long) {
        if (centered || widthPx <= 0f) return
        val px = x(us, us)
        if (px < 0f || px > widthPx * 0.95f) scrollUs = (us - (widthPx * 0.1f / pxPerSecond * 1_000_000).roundToLong()).coerceAtLeast(0)
    }

    /** Where media dropped at [root] (window coordinates) would go: the track under it (null: none) and the time. */
    fun dropAt(p: Project, root: Offset, playheadUs: Long, durationUs: Long): Pair<Track?, Long>? {
        val local = root - originInRoot
        if (local.x < 0 || local.x > widthPx || local.y < 0 || local.y > heightPx) return null
        val raw = us(local.x, playheadUs)
        val ghost = Clip("", "", null, "", raw, 0, durationUs, 1.0, 1.0, null)
        return trackAt(p, local.y, density) to snap(p, ghost, raw, playheadUs, pxPerSecond)
    }

    companion object { const val MIN_ZOOM = 0.5f; const val MAX_ZOOM = 600f }
}

/** Right-click menu actions on a timeline clip. */
class ClipMenu(
    val split: (String) -> Unit,
    val duplicate: (String) -> Unit,
    val delete: (String) -> Unit,
    val rippleDelete: (String) -> Unit,
)

private enum class TimelineGrab { MOVE, TRIM_START, TRIM_END, SCRUB }

/**
 * The multitrack timeline. Click a clip to select it and drag it to move it (snaps to the playhead
 * and other clips' edges, can change track); drag a clip's end to trim it; click or drag elsewhere
 * to move the playhead. Ctrl + wheel zooms; the wheel scrolls (see [TimelineView]). Right-click a
 * clip for its menu.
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
    view: TimelineView,
    modifier: Modifier = Modifier,
    trackActions: TrackActions? = null,
    /** True while the playhead is being dragged (the viewer can show rough frames). */
    onScrub: (Boolean) -> Unit = {},
    /** Trims a clip: new start, source in-point and length. Null: no trim handles. */
    onTrim: ((clipId: String, startUs: Long, inUs: Long, durationUs: Long) -> Unit)? = null,
    menu: ClipMenu? = null,
    /** True when the tracks don't fit and the plain wheel should scroll them up and down instead of along time. */
    tracksOverflow: () -> Boolean = { false },
    /** Pictures along video clips and loudness along audio clips, by media id (filled in as they're made). */
    strips: Map<String, Filmstrip> = emptyMap(),
    waves: Map<String, Waveform> = emptyMap(),
    /** The selected cut between two clips, named by the clip before it; a click on a cut's marker selects it. */
    selectedCut: String? = null,
    onSelectCut: ((String) -> Unit)? = null,
) {
    // Room for every label on screen (ruler, clips, track names): a small cache re-lays them out every frame.
    val measurer = rememberTextMeasurer(cacheSize = 256)
    var preview by remember { mutableStateOf<Clip?>(null) } // a clip being moved or trimmed, where it would end up
    val shown = preview?.let { c ->
        project.copy(tracks = project.tracks.map { t ->
            val others = t.clips.filter { it.id != c.id }
            t.copy(clips = if (t.id == c.trackId) others + c else others)
        })
    } ?: project
    var menuAt by remember { mutableStateOf<Pair<Offset, String>?>(null) }
    val p by rememberUpdatedState(project)
    val phNow by rememberUpdatedState(playhead)
    val sel by rememberUpdatedState(selectedClipId)
    val trim by rememberUpdatedState(onTrim)
    val overflow by rememberUpdatedState(tracksOverflow)
    val cutSelect by rememberUpdatedState(onSelectCut)
    val heightDp = RULER_DP + (project.tracks.size.coerceAtLeast(1)) * (TRACK_DP + GAP_DP) + 8 +
        (if (trackActions != null) ADD_ROW_DP else 0)

    Row(modifier.fillMaxWidth().height(heightDp.dp)) {
    if (trackActions != null) TrackHeaders(project, trackActions)
    androidx.compose.foundation.layout.Box(Modifier.weight(1f).fillMaxHeight()) {
    Canvas(
        Modifier
            .fillMaxSize()
            .clipToBounds() // scrolled-away clips must not draw over the track headers or past the edge
            .testTag("timeline")
            .onGloballyPositioned { view.originInRoot = it.positionInRoot(); view.widthPx = it.size.width.toFloat(); view.heightPx = it.size.height.toFloat() }
            .pointerInput(view) {
                view.density = density
                awaitPointerEventScope {
                    while (true) {
                        val e = awaitPointerEvent()
                        if (e.type != PointerEventType.Scroll) continue
                        val ch = e.changes.firstOrNull() ?: continue
                        val d = ch.scrollDelta
                        when {
                            e.keyboardModifiers.isCtrlPressed -> {
                                view.zoomBy(if (d.y + d.x < 0) 1.2f else 1 / 1.2f, ch.position.x, phNow()); ch.consume()
                            }
                            view.centered -> {}
                            d.x != 0f || e.keyboardModifiers.isShiftPressed || e.keyboardModifiers.isAltPressed || !overflow() -> {
                                view.panBy((if (d.x != 0f) d.x else d.y) * 60f * density, p.durationUs); ch.consume()
                            }
                        }
                    }
                }
            }
            .pointerInput(view) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val ph0 = phNow()
                    // A cut's marker (the middle of the joint between two clips) selects the cut, not a clip.
                    if (cutSelect != null && !currentEvent.buttons.isSecondaryPressed) cutAt(p, view, ph0, down.position, density)?.let { a ->
                        cutSelect?.invoke(a.id); down.consume()
                        return@awaitEachGesture
                    }
                    val hit = hitTest(p, view, ph0, down.position, density)
                    if (currentEvent.buttons.isSecondaryPressed) {
                        if (hit != null && menu != null) { onSelect(hit.id); menuAt = down.position to hit.id }
                        return@awaitEachGesture
                    }
                    // Trim: the outer 8 px of a clip (only the selected one on a phone).
                    val edge = hit?.takeIf { trim != null && (!view.centered || it.id == sel) }?.let { c ->
                        val l = view.x(c.startUs, ph0); val r = view.x(c.endUs, ph0)
                        val zone = minOf(8 * density, (r - l) / 4)
                        when { down.position.x - l < zone -> TimelineGrab.TRIM_START; r - down.position.x < zone -> TimelineGrab.TRIM_END; else -> null }
                    }
                    val grab = when {
                        edge != null -> edge
                        // On a phone a drag scrolls the timeline unless the clip is already selected.
                        hit != null && (!view.centered || hit.id == sel) -> TimelineGrab.MOVE
                        else -> TimelineGrab.SCRUB
                    }
                    if (hit != null) onSelect(hit.id)
                    else {
                        onSelect(null)
                        // A desktop click on empty space or the ruler puts the playhead there; a phone's only on the ruler.
                        if (!view.centered || down.position.y < RULER_DP * density) onPlayhead(view.us(down.position.x, ph0).coerceAtMost(p.durationUs))
                    }
                    val c = if (grab == TimelineGrab.SCRUB) null else hit
                    var moved = false
                    var targetTrack = c?.trackId ?: ""
                    var scrubbing = false
                    while (true) {
                        val ev = awaitPointerEvent()
                        val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                        if (!ch.pressed) break
                        val dx = ch.position.x - down.position.x
                        if (!moved && (ch.position - down.position).getDistance() < viewConfiguration.touchSlop && grab != TimelineGrab.SCRUB) continue
                        if (!moved && grab == TimelineGrab.SCRUB && view.centered && (ch.position - down.position).getDistance() < viewConfiguration.touchSlop) continue
                        moved = true
                        ch.consume()
                        val zoom = view.pxPerSecond
                        val du = (dx / zoom * 1_000_000).roundToLong()
                        when (grab) {
                            TimelineGrab.SCRUB -> {
                                if (!scrubbing) { scrubbing = true; onScrub(true) }
                                val t = if (view.centered) phNow() - ((ch.position.x - ch.previousPosition.x) / zoom * 1_000_000).roundToLong()
                                    else view.us(ch.position.x, phNow())
                                onPlayhead(t.coerceIn(0, p.durationUs))
                            }
                            TimelineGrab.MOVE -> {
                                c!!
                                trackAt(p, ch.position.y, density)?.takeIf { compatible(it.kind, p.track(c.trackId)?.kind) }?.let { targetTrack = it.id }
                                preview = c.copy(startUs = snap(p, c, c.startUs + du, phNow(), zoom), trackId = targetTrack)
                            }
                            TimelineGrab.TRIM_START, TimelineGrab.TRIM_END -> preview = trimmed(p, c!!, grab == TimelineGrab.TRIM_START, du, phNow(), zoom)
                        }
                    }
                    if (scrubbing) onScrub(false)
                    val done = preview
                    preview = null
                    if (done != null && moved) when (grab) {
                        TimelineGrab.MOVE -> onMoveClip(done.id, done.startUs, done.trackId)
                        TimelineGrab.TRIM_START, TimelineGrab.TRIM_END -> trim?.invoke(done.id, done.startUs, done.inUs, done.durationUs)
                        TimelineGrab.SCRUB -> {}
                    }
                }
            },
    ) {
        val w = size.width
        val d = density
        val ph = playhead()
        val zoom = view.pxPerSecond
        val origin = view.originUs(ph)
        fun x(us: Long) = (us - origin) / 1_000_000f * zoom

        // Ruler: ticks a sensible distance apart, labels on the major ones.
        val stepS = listOf(1, 2, 5, 10, 15, 30, 60, 120, 300, 600).firstOrNull { it * zoom >= 14 * d } ?: 600
        val labelEvery = listOf(1, 2, 5, 10, 15, 30, 60, 120, 300, 600, 1800).first { it % stepS == 0 && it * zoom >= 64 * d }
        val firstSec = (origin / 1_000_000).toInt().coerceAtLeast(0) / stepS * stepS
        val lastSec = ((origin + (w / zoom * 1_000_000).toLong()) / 1_000_000).toInt() + 1
        for (s in firstSec..lastSec step stepS) {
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
                val cw = (right - left - 2 * inset).coerceAtLeast(2f)
                val dim = track.hidden || (track.muted && track.kind == TrackKind.AUDIO)
                drawRoundRect(brush, Offset(left + inset, top + inset), Size(cw, h - 2 * inset), r, alpha = if (dim) 0.35f else 1f)
                // What's in the clip: its frames along a video or picture, its loudness along a sound.
                val strip = clip.mediaId?.let { strips[it] }?.takeIf { track.visual }
                val wave = clip.mediaId?.let { waves[it] }?.takeIf { track.kind == TrackKind.AUDIO }
                val usPerPx = 1_000_000f / zoom
                if (strip != null) {
                    val th = h - 2 * inset
                    val first = strip.frames[0]
                    val tw = th * first.width / first.height
                    val clipPath = Path().apply { addRoundRect(androidx.compose.ui.geometry.RoundRect(left + inset, top + inset, left + inset + cw, top + h - inset, r)) }
                    clipPath(clipPath) {
                        var k = maxOf(0, ((-left) / tw).toInt())
                        while (true) {
                            val tx = left + inset + k * tw
                            if (tx > minOf(right, w)) break
                            val src = clip.inUs + ((tx + tw / 2 - left) * usPerPx * clip.speed).toLong()
                            val img = strip.at(src)
                            drawImage(img, dstOffset = androidx.compose.ui.unit.IntOffset(tx.toInt(), (top + inset).toInt()),
                                dstSize = androidx.compose.ui.unit.IntSize(tw.toInt() + 1, th.toInt()), alpha = if (dim) 0.35f else 1f)
                            k++
                        }
                        drawRect(Night.copy(alpha = 0.6f), Offset(left + inset, top + inset), Size(cw, 19 * d))
                    }
                }
                if (wave != null) {
                    val mid = top + h * 0.58f
                    val amp = h * 0.36f
                    val gain = clip.volume.toFloat().coerceIn(0f, 1.5f)
                    var px = maxOf(left + inset, 0f)
                    val end = minOf(right - inset, w)
                    while (px < end) {
                        val from = clip.inUs + ((px - left) * usPerPx * clip.speed).toLong()
                        val v = (Math.pow(wave.peak(from, from + (2 * usPerPx * clip.speed).toLong()).toDouble(), 0.7).toFloat() * gain).coerceAtMost(1f)
                        val bh = (v * amp).coerceAtLeast(0.5f * d)
                        drawLine(Night.copy(alpha = 0.55f), Offset(px, mid - bh), Offset(px, mid + bh), strokeWidth = 1.4f * d)
                        px += 2 * d
                    }
                }
                // Sound fades: a shaded wedge at each end, the slope showing the volume.
                if (clip.fadeInUs > 0 || clip.fadeOutUs > 0) clipRect(left + inset, top + inset, right - inset, top + h - inset) {
                    val fi = clip.fadeInUs / 1_000_000f * zoom; val fo = clip.fadeOutUs / 1_000_000f * zoom
                    val y0 = top + inset; val y1 = top + h - inset
                    if (fi > 0) {
                        drawPath(Path().apply { moveTo(left, y0); lineTo(left + fi, y0); lineTo(left, y1); close() }, Night.copy(alpha = 0.45f))
                        drawLine(Snow.copy(alpha = 0.8f), Offset(left, y1), Offset(left + fi, y0), strokeWidth = 1.2f * d)
                    }
                    if (fo > 0) {
                        drawPath(Path().apply { moveTo(right, y0); lineTo(right - fo, y0); lineTo(right, y1); close() }, Night.copy(alpha = 0.45f))
                        drawLine(Snow.copy(alpha = 0.8f), Offset(right - fo, y0), Offset(right, y1), strokeWidth = 1.2f * d)
                    }
                }
                if (selected) {
                    drawRoundRect(Snow, Offset(left + inset, top + inset), Size(cw, h - 2 * inset), r, style = Stroke(2.5f * d))
                    // Trim handles.
                    if (onTrim != null && cw > 16 * d) {
                        drawRoundRect(Snow, Offset(left + inset, top + inset), Size(5 * d, h - 2 * inset), CornerRadius(3 * d))
                        drawRoundRect(Snow, Offset(right - inset - 5 * d, top + inset), Size(5 * d, h - 2 * inset), CornerRadius(3 * d))
                    }
                }
                // Keyframes: small diamonds along the bottom of the clip.
                clip.keyframes?.frames?.forEach { k ->
                    val kx = x(clip.startUs + k.offsetUs)
                    if (kx < left - 1 || kx > right + 1) return@forEach
                    val cy = top + h - 9 * d; val r2 = 4.5f * d
                    drawPath(Path().apply { moveTo(kx, cy - r2); lineTo(kx + r2, cy); lineTo(kx, cy + r2); lineTo(kx - r2, cy); close() },
                        if (selected) Snow else Ink.copy(alpha = 0.75f))
                }
                val label = clip.text ?: clip.name
                val textW = (right - left - 20 * d).toInt()
                if (textW > 12) clipRect(left, top, right, top + h) {
                    // The colour goes in at draw time: the measurer caches layouts with the colour they were first made with.
                    val layout = measurer.measure(label, TextStyle(fontSize = 11.sp), overflow = TextOverflow.Ellipsis, maxLines = 1,
                        constraints = Constraints(maxWidth = textW, maxHeight = (18 * d).toInt()))
                    drawText(layout, color = if (strip != null) Snow else Ink, topLeft = Offset(maxOf(left, 0f) + 10 * d, top + 4 * d))
                    if (clip.speed != 1.0) drawText(measurer, "${trimNum(clip.speed)}×", Offset(maxOf(left, 0f) + 10 * d, top + h - 20 * d),
                        TextStyle(color = Ink.copy(alpha = 0.7f), fontSize = 10.sp))
                }
            }
            // Cuts between touching clips on picture tracks: a marker to click, and the transition's span when there is one.
            if (track.visual && onSelectCut != null) track.clips.forEach { a ->
                val b = Transitions.next(shown, a) ?: return@forEach
                val cx = x(b.startUs)
                if (cx < -40 * d || cx > w + 40 * d) return@forEach
                val mid = top + h / 2
                val on = a.id == selectedCut
                a.transition?.let { t ->
                    val half = minOf(t.durationUs, a.durationUs, b.durationUs) / 2
                    val l = x(b.startUs - half); val r = x(b.startUs + half)
                    drawRoundRect(Snow.copy(alpha = if (on) 0.4f else 0.22f), Offset(l, top + 3 * d), Size(r - l, h - 6 * d), CornerRadius(4 * d))
                    if (on) drawRoundRect(Snow, Offset(l, top + 3 * d), Size(r - l, h - 6 * d), CornerRadius(4 * d), style = Stroke(2 * d))
                }
                val m = CUT_DP * d / 2
                drawRoundRect(if (on) Snow else if (a.transition != null) EmberTop else Night.copy(alpha = 0.85f),
                    Offset(cx - m, mid - m), Size(2 * m, 2 * m), CornerRadius(4 * d))
                drawRoundRect(Snow.copy(alpha = 0.8f), Offset(cx - m, mid - m), Size(2 * m, 2 * m), CornerRadius(4 * d), style = Stroke(1 * d))
                // A bow tie: two triangles meeting at the cut.
                val k = m * 0.55f
                val ink = if (on || a.transition != null) Night else Snow
                drawPath(Path().apply { moveTo(cx - k, mid - k); lineTo(cx, mid); lineTo(cx - k, mid + k); close()
                    moveTo(cx + k, mid - k); lineTo(cx, mid); lineTo(cx + k, mid + k); close() }, ink)
            }
            // Track name chip, pinned to the left edge (when there are no headers).
            if (trackActions == null) drawRoundRect(Night.copy(alpha = 0.85f), Offset(4 * d, top + h - 18 * d), Size(64 * d, 15 * d), CornerRadius(4 * d))
            if (trackActions == null) drawText(measurer, track.name + if (track.muted) " (muted)" else "", Offset(8 * d, top + h - 18 * d),
                TextStyle(color = Mist, fontSize = 9.sp), maxLines = 1, overflow = TextOverflow.Ellipsis,
                size = Size(60 * d, 15 * d))
        }

        // Media dragged in from the bin: where it would land.
        view.incoming?.let { inc ->
            view.dropAt(p, inc.root, ph, inc.durationUs)?.let { (track, start) ->
                val i = track?.let { t -> shown.displayTracks.indexOfFirst { it.id == t.id } } ?: -1
                val top = if (i >= 0) (RULER_DP + i * (TRACK_DP + GAP_DP)) * d else (RULER_DP + shown.displayTracks.size * (TRACK_DP + GAP_DP)) * d
                val left = x(start); val right = x(start + inc.durationUs)
                drawRoundRect(Snow.copy(alpha = 0.25f), Offset(left, top), Size((right - left).coerceAtLeast(4 * d), TRACK_DP * d), CornerRadius(6 * d))
                drawRoundRect(Snow, Offset(left, top), Size((right - left).coerceAtLeast(4 * d), TRACK_DP * d), CornerRadius(6 * d), style = Stroke(1.5f * d))
                drawLine(Snow, Offset(left, RULER_DP * d), Offset(left, size.height), strokeWidth = 1f * d)
            }
        }

        // Playhead (coral, like the logo).
        val px = x(ph)
        val bottom = (RULER_DP + p.tracks.size * (TRACK_DP + GAP_DP)) * d
        if (px >= -8 * d && px <= w + 8 * d) {
            drawLine(Coral, Offset(px, 4 * d), Offset(px, bottom), strokeWidth = 2 * d)
            val head = Path().apply {
                moveTo(px - 6 * d, 2 * d); lineTo(px + 6 * d, 2 * d); lineTo(px + 6 * d, 9 * d)
                lineTo(px, 14 * d); lineTo(px - 6 * d, 9 * d); close()
            }
            drawPath(head, Coral)
        }
    }
    menuAt?.let { (at, id) ->
        androidx.compose.foundation.layout.Box(Modifier.offset { androidx.compose.ui.unit.IntOffset(at.x.toInt(), at.y.toInt()) }) {
            DropdownMenu(true, { menuAt = null }) {
                val m = menu ?: return@DropdownMenu
                val c = project.clip(id)
                val ph = playhead()
                @Composable fun item(label: String, keys: String, enabled: Boolean = true, f: (String) -> Unit) =
                    DropdownMenuItem(text = { Row { Text(label); Spacer(Modifier.width(24.dp)); Grow(); Text(keys, color = Mist, fontSize = 12.sp) } },
                        enabled = enabled, onClick = { menuAt = null; f(id) })
                item("Split at playhead", "Ctrl+B", c != null && ph > c.startUs && ph < c.endUs, m.split)
                item("Duplicate", "Ctrl+D", f = m.duplicate)
                item("Delete", "Del", f = m.delete)
                item("Ripple delete", "Shift+Del", f = m.rippleDelete)
            }
        }
    }
    }
    }
}

/** The clip with its start ([start] = true) or end moved by [deltaUs], kept to its media and snapped. */
private fun trimmed(p: Project, c: Clip, start: Boolean, deltaUs: Long, playheadUs: Long, zoom: Float): Clip {
    val minDur = 100_000L
    val m = p.mediaOf(c)
    val bounded = m != null && m.kind != com.editforge.core.model.MediaKind.IMAGE && m.durationUs > 0
    val threshold = (10 / zoom * 1_000_000).roundToLong()
    val edges = buildList { add(0L); add(playheadUs); p.tracks.flatMap { it.clips }.filter { it.id != c.id }.forEach { add(it.startUs); add(it.endUs) } }
    fun snapTo(t: Long) = edges.minByOrNull { kotlin.math.abs(it - t) }?.takeIf { kotlin.math.abs(it - t) <= threshold } ?: t
    return if (start) {
        var s = snapTo(c.startUs + deltaUs)
        s = s.coerceIn(0, c.endUs - minDur)
        if (bounded) s = s.coerceAtLeast(c.startUs - (c.inUs / c.speed).toLong())
        val d = s - c.startUs
        c.copy(startUs = s, inUs = (c.inUs + d * c.speed).toLong().coerceAtLeast(0), durationUs = c.durationUs - d)
    } else {
        var e = snapTo(c.endUs + deltaUs).coerceAtLeast(c.startUs + minDur)
        if (bounded) e = e.coerceAtMost(c.startUs + ((m!!.durationUs - c.inUs) / c.speed).toLong())
        c.copy(durationUs = (e - c.startUs).coerceAtLeast(minDur))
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
        when { main -> "Main"; t.visual -> "Layer"; t.kind == TrackKind.TEXT -> "Text"; t.kind == TrackKind.AUDIO -> "Audio"; t.kind == TrackKind.EFFECT -> "Effects"; else -> null },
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

private fun trackAt(p: Project, y: Float, density: Float) =
    p.displayTracks.getOrNull(((y / density - RULER_DP) / (TRACK_DP + GAP_DP)).toInt().takeIf { y / density >= RULER_DP } ?: -1)

/** The clip before the cut whose marker (or transition span, around its middle) is at [pos]. */
private fun cutAt(p: Project, view: TimelineView, playheadUs: Long, pos: Offset, density: Float): Clip? {
    val track = trackAt(p, pos.y, density)?.takeIf { it.visual } ?: return null
    val i = p.displayTracks.indexOf(track)
    val mid = (RULER_DP + i * (TRACK_DP + GAP_DP) + TRACK_DP / 2f) * density
    if (kotlin.math.abs(pos.y - mid) > CUT_DP * density / 2 + 2 * density) return null
    return track.clips.firstOrNull { a ->
        val b = Transitions.next(p, a) ?: return@firstOrNull false
        val cx = view.x(b.startUs, playheadUs)
        val reach = maxOf(CUT_DP * density / 2 + 2 * density,
            a.transition?.let { t -> view.pxPerSecond * (minOf(t.durationUs, a.durationUs, b.durationUs) / 2) / 1_000_000f } ?: 0f)
        kotlin.math.abs(pos.x - cx) <= reach
    }
}

private fun hitTest(p: Project, view: TimelineView, playheadUs: Long, pos: Offset, density: Float): Clip? {
    val track = trackAt(p, pos.y, density) ?: return null
    val us = view.us(pos.x, playheadUs)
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
