package com.editforge.core.model

import com.editforge.core.sync.Op
import com.editforge.core.sync.ProjectDoc
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import java.util.UUID

/**
 * Edits one project. Every method turns into field puts ([Op]s) that are applied locally right away
 * and streamed to the other devices by the sync engine. Undo/redo cover this device's own edits.
 *
 * @param commit applies ops locally, saves them and hands them to sync (see [com.editforge.core.Workspace]).
 */
class Editor internal constructor(
    val doc: ProjectDoc,
    private val device: String,
    private val nextStamp: () -> com.editforge.core.sync.Stamp,
    private val commit: (List<Op>) -> Unit,
) {
    internal class Change(val entity: String, val field: String, val before: JsonElement, val after: JsonElement)
    private class Step(val label: String, val changes: List<Change>)

    private val undoStack = ArrayDeque<Step>()
    private val redoStack = ArrayDeque<Step>()

    val canUndo: Boolean @Synchronized get() = undoStack.isNotEmpty()
    val canRedo: Boolean @Synchronized get() = redoStack.isNotEmpty()
    val undoLabel: String? @Synchronized get() = undoStack.lastOrNull()?.label

    inner class Tx internal constructor() {
        internal val changes = mutableListOf<Change>()
        fun put(entity: String, field: String, value: JsonElement) {
            val before = changes.lastOrNull { it.entity == entity && it.field == field }?.after
                ?: doc.field(entity, field) ?: JsonNull
            if (before != value) changes += Change(entity, field, before, value)
        }
        fun put(entity: String, field: String, value: String?) = put(entity, field, JsonPrimitive(value))
        fun put(entity: String, field: String, value: Number) = put(entity, field, JsonPrimitive(value))
        fun put(entity: String, field: String, value: Boolean) = put(entity, field, JsonPrimitive(value))
    }

    /** Groups puts into one undoable step. */
    @Synchronized
    fun <T> edit(label: String, block: Tx.() -> T): T {
        val tx = Tx()
        val result = tx.block()
        if (tx.changes.isNotEmpty()) {
            emit(tx.changes.map { it.entity to it.field to it.after })
            undoStack.addLast(Step(label, tx.changes.toList()))
            if (undoStack.size > 200) undoStack.removeFirst()
            redoStack.clear()
        }
        return result
    }

    @Synchronized
    fun undo(): Boolean {
        val step = undoStack.removeLastOrNull() ?: return false
        emit(step.changes.asReversed().map { it.entity to it.field to it.before })
        redoStack.addLast(step)
        return true
    }

    @Synchronized
    fun redo(): Boolean {
        val step = redoStack.removeLastOrNull() ?: return false
        emit(step.changes.map { it.entity to it.field to it.after })
        undoStack.addLast(step)
        return true
    }

    private fun emit(puts: List<Pair<Pair<String, String>, JsonElement>>) {
        var seq = doc.lastSeq(device)
        commit(puts.map { (key, value) -> Op(device, ++seq, nextStamp(), key.first, key.second, value) })
    }

    // ------------------------------------------------------------------ reading

    fun snapshot(): Project {
        val p = doc.entitiesOf("project")[doc.projectId].orEmpty()
        val media = doc.entitiesOf("media").filterNot { it.value.bool("deleted") || it.value.str("kind") == null }.map { (id, f) ->
            Media(id, f.str("name") ?: "Media", enumOr(f.str("kind"), MediaKind.VIDEO), f.long("dur") ?: 0,
                f.long("w")?.toInt() ?: 0, f.long("h")?.toInt() ?: 0, f.str("sha256"), f.long("size") ?: 0, f.str("ext") ?: "bin")
        }
        val clips = doc.entitiesOf("clip").filterNot { it.value.bool("deleted") || it.value.str("track") == null }.map { (id, f) ->
            Clip(id, f.str("track") ?: "", f.str("media"), f.str("name") ?: "Clip", f.long("start") ?: 0,
                f.long("in") ?: 0, f.long("dur") ?: 0, f.double("speed") ?: 1.0, f.double("volume") ?: 1.0, f.str("text"),
                chroma = f.long("keyColor")?.let { c ->
                    ChromaKey(c.toInt() and 0xFFFFFF, f.double("keySim") ?: 0.25, f.double("keySmooth") ?: 0.08, f.double("keySpill") ?: 0.5)
                },
                camera = CameraTrack.decode(f.str("camPath"))?.let { CameraTrack(it, f.double("camZoom") ?: 1.3, f.bool("camKeep")) },
                transform = Transform(f.double("tx") ?: 0.0, f.double("ty") ?: 0.0, f.double("ts") ?: 1.0, f.double("tr") ?: 0.0),
                attach = f.str("parent")?.let { Attachment(it, enumOr(f.str("attach"), AttachMode.PIN)) },
                background = Background.decode(f.str("bg")),
                opacity = (f.double("op") ?: 1.0).coerceIn(0.0, 1.0),
                keyframes = Keyframes.decode(f.str("kf"), smooth = !f.bool("kfLinear")),
                style = TextStyle.decode(f.str("style")) ?: TextStyle.DEFAULT,
                animations = Animations.decode(f.str("anim")),
                look = Look.decode(f.str("look")) ?: Look.NONE,
                transition = Transition.decode(f.str("trans")),
                fadeInUs = (f.long("afi") ?: 0).coerceAtLeast(0),
                fadeOutUs = (f.long("afo") ?: 0).coerceAtLeast(0),
            )
        }.groupBy { it.trackId }
        // (An undone creation leaves the entity with its fields cleared: those are skipped.)
        val tracks = doc.entitiesOf("track").filterNot { it.value.bool("deleted") || it.value.str("kind") == null }.map { (id, f) ->
            Track(id, enumOr(f.str("kind"), TrackKind.VIDEO), f.str("name") ?: "Track", f.double("order") ?: 0.0,
                f.bool("muted"), f.bool("locked"), clips[id].orEmpty().sortedWith(compareBy({ it.startUs }, { it.id })), f.bool("hidden"))
        }.sortedWith(compareBy({ it.order }, { it.id }))
        val trackers = doc.entitiesOf("tracker").filterNot { it.value.bool("deleted") }.mapNotNull { (id, f) ->
            val samples = PlaneTracker.decode(f.str("path")) ?: return@mapNotNull null
            PlaneTracker(id, f.str("clip") ?: return@mapNotNull null, f.str("name") ?: "Tracker", f.long("anchor") ?: samples.first().timeUs, samples)
        }.sortedBy { it.name }
        return Project(
            doc.projectId, p.str("name") ?: "Untitled",
            Canvas(p.long("w")?.toInt() ?: 1080, p.long("h")?.toInt() ?: 1920, p.long("fps")?.toInt() ?: 30),
            tracks, media, trackers, Background.decode(p.str("bg")) ?: Background.NONE,
        )
    }

    // ------------------------------------------------------------------ project & tracks

    fun rename(name: String) = edit("Rename project") { put(projectKey, "name", name.trim().ifEmpty { "Untitled" }) }

    fun setCanvas(canvas: Canvas) = edit("Change canvas") {
        put(projectKey, "w", canvas.width); put(projectKey, "h", canvas.height); put(projectKey, "fps", canvas.fps)
    }

    /** Changes the shape of the video (and of the export). Everything on the canvas keeps its relative place. */
    fun setAspect(rw: Int, rh: Int) = setCanvas(Canvas.forRatio(rw, rh, snapshot().canvas.fps))

    /** The canvas fill behind one main-track clip. */
    fun setBackground(clipId: String, bg: Background) = edit("Change background") { put("clip:$clipId", "bg", bg.encode()) }

    /** CapCut's "Apply to all": the project's fill, and every main-track clip back to using it. */
    fun setBackgroundForAll(bg: Background) = edit("Background for all clips") {
        put(projectKey, "bg", bg.encode())
        snapshot().mainTrack?.clips?.forEach { if (it.background != null) put("clip:${it.id}", "bg", JsonNull) }
    }

    fun addTrack(kind: TrackKind, name: String = nextTrackName(kind)): String = edit("Add track") {
        val id = newId()
        val order = (snapshot().tracks.maxOfOrNull { it.order } ?: 0.0) + 1.0
        put("track:$id", "kind", kind.name); put("track:$id", "name", name); put("track:$id", "order", order)
        id
    }

    /** "Overlay", then "Overlay 2", "Overlay 3"…; a second video track is "Video 2". */
    private fun nextTrackName(kind: TrackKind): String {
        val base = defaultTrackName(kind)
        val names = snapshot().tracks.map { it.name }.toSet()
        if (base !in names && !(kind == TrackKind.VIDEO && names.isNotEmpty() && snapshot().mainTrack != null)) return base
        val stem = if (kind == TrackKind.VIDEO) "Video" else base
        return (2..999).map { "$stem $it" }.first { it !in names }
    }

    fun setTrackMuted(trackId: String, muted: Boolean) = edit(if (muted) "Mute track" else "Unmute track") {
        put("track:$trackId", "muted", muted)
    }

    fun setTrackHidden(trackId: String, hidden: Boolean) = edit(if (hidden) "Hide track" else "Show track") {
        put("track:$trackId", "hidden", hidden)
    }

    /**
     * Moves a track one layer up (towards the front) or down among the tracks of its group (visual,
     * text or audio). The main track stays at the bottom. Returns false when it can't move.
     */
    fun moveTrack(trackId: String, up: Boolean): Boolean {
        val p = snapshot()
        val t = p.track(trackId) ?: return false
        if (t.id == p.mainTrack?.id) return false
        val group = p.tracks.filter { if (t.visual) it.visual else it.kind == t.kind }
        val i = group.indexOfFirst { it.id == trackId }
        val other = group.getOrNull(if (up) i + 1 else i - 1) ?: return false
        if (other.id == p.mainTrack?.id) return false
        edit(if (up) "Move track up" else "Move track down") {
            put("track:${t.id}", "order", other.order); put("track:${other.id}", "order", t.order)
        }
        return true
    }

    /**
     * Where a new clip of [kind] spanning [startUs, endUs) goes, CapCut-style: [preferred] if nothing
     * is there, else the first free track of that kind, else a new track above the others. Clips
     * never overlap on one track, so every layer stays visible on both platforms.
     */
    fun laneFor(kind: TrackKind, startUs: Long, endUs: Long, preferred: String? = null): String {
        val p = snapshot()
        val main = p.mainTrack?.id
        val fits = { t: Track -> t.id != main && !t.locked && t.freeBetween(startUs, endUs) &&
            (t.kind == kind || (kind == TrackKind.OVERLAY && t.visual)) }
        preferred?.let { p.track(it) }?.takeIf(fits)?.let { return it.id }
        return p.tracks.firstOrNull(fits)?.id ?: addTrack(kind)
    }

    /** The track an imported file of [media] kind lands on, when it was aimed at [trackId]. */
    fun laneForImport(trackId: String, media: MediaKind, startUs: Long, endUs: Long): String {
        val p = snapshot()
        val aimed = p.track(trackId)
        return when {
            media == MediaKind.AUDIO -> laneFor(TrackKind.AUDIO, startUs, endUs, trackId.takeIf { aimed?.kind == TrackKind.AUDIO })
            aimed == null -> laneFor(TrackKind.OVERLAY, startUs, endUs) // NEW_LAYER or a track deleted meanwhile
            aimed.id == p.mainTrack?.id -> aimed.id // the main track takes clips end to end
            aimed.visual -> laneFor(TrackKind.OVERLAY, startUs, endUs, aimed.id)
            else -> laneFor(TrackKind.OVERLAY, startUs, endUs)
        }
    }

    fun deleteTrack(trackId: String) = edit("Delete track") {
        put("track:$trackId", "deleted", true)
        snapshot().track(trackId)?.clips?.forEach { put("clip:${it.id}", "deleted", true) }
    }

    // ------------------------------------------------------------------ media & clips

    fun addMedia(name: String, kind: MediaKind, durationUs: Long, width: Int = 0, height: Int = 0, sha256: String? = null,
                 sizeBytes: Long = 0, ext: String = name.substringAfterLast('.', "bin").lowercase()): String =
        edit("Import media") {
            // The same file imported twice is one media entry.
            if (sha256 != null) snapshot().media.firstOrNull { it.sha256 == sha256 }?.let { return@edit it.id }
            val id = newId()
            val k = "media:$id"
            put(k, "name", name); put(k, "kind", kind.name); put(k, "dur", durationUs)
            put(k, "w", width); put(k, "h", height); put(k, "sha256", sha256)
            put(k, "size", sizeBytes); put(k, "ext", ext)
            id
        }

    /** Corrects a file's length and picture size once they are known (e.g. it was imported before the PC could read it). */
    fun setMediaInfo(mediaId: String, durationUs: Long, width: Int, height: Int) = edit("Media info") {
        val k = "media:$mediaId"
        if (durationUs > 0) put(k, "dur", durationUs)
        put(k, "w", width); put(k, "h", height)
    }

    fun addClip(trackId: String, startUs: Long, durationUs: Long, mediaId: String? = null, name: String = "Clip",
                inUs: Long = 0, text: String? = null): String = edit("Add clip") {
        require(durationUs > 0) { "durationUs must be > 0" }
        val id = newId()
        val k = "clip:$id"
        put(k, "track", trackId); put(k, "media", mediaId); put(k, "name", name)
        put(k, "start", startUs.coerceAtLeast(0)); put(k, "in", inUs); put(k, "dur", durationUs)
        put(k, "speed", 1.0); put(k, "volume", 1.0)
        if (text != null) put(k, "text", text)
        id
    }

    fun moveClip(clipId: String, startUs: Long, trackId: String? = null) = edit("Move clip") {
        put("clip:$clipId", "start", startUs.coerceAtLeast(0))
        if (trackId != null) put("clip:$clipId", "track", trackId)
    }

    /**
     * Drag-and-drop: moves the clip to [trackId] at [startUs], or, if another clip is in the way
     * there, onto the nearest free track of the same kind (a new one if needed). The main track takes it as asked.
     */
    fun dropClip(clipId: String, startUs: Long, trackId: String) {
        val p = snapshot()
        val c = p.clip(clipId) ?: return
        val t = p.track(trackId) ?: return
        val start = startUs.coerceAtLeast(0); val end = start + c.durationUs
        val clear = t.clips.none { it.id != clipId && it.startUs < end && start < it.endUs }
        val target = if (clear || t.id == p.mainTrack?.id) t.id
            else p.tracks.firstOrNull { o -> o.id != p.mainTrack?.id && !o.locked && (if (t.visual) o.visual else o.kind == t.kind) &&
                o.clips.none { it.id != clipId && it.startUs < end && start < it.endUs } }?.id
                ?: addTrack(if (t.visual) TrackKind.OVERLAY else t.kind)
        moveClip(clipId, start, target)
    }

    fun trimClip(clipId: String, startUs: Long, inUs: Long, durationUs: Long) = edit("Trim clip") {
        require(durationUs > 0) { "durationUs must be > 0" }
        // Keyframes stay on the same frames of footage when the start is trimmed (those now outside are kept, unseen).
        snapshot().clip(clipId)?.let { c ->
            c.keyframes?.let { kf -> putKeyframes(clipId, kf.shifted(c.startUs - startUs.coerceAtLeast(0))) }
        }
        put("clip:$clipId", "start", startUs.coerceAtLeast(0))
        put("clip:$clipId", "in", inUs.coerceAtLeast(0))
        put("clip:$clipId", "dur", durationUs)
    }

    /** Splits the clip at [atUs] (timeline time). Returns the id of the new right-hand clip, or null if [atUs] is not inside it. */
    fun splitClip(clipId: String, atUs: Long): String? = edit("Split") { split(clipId, atUs) }

    private fun Tx.split(clipId: String, atUs: Long): String? {
        val clip = snapshot().clip(clipId) ?: return null
        if (atUs <= clip.startUs || atUs >= clip.endUs) return null
        val leftDur = atUs - clip.startUs
        val id = newId()
        val k = "clip:$id"
        put(k, "track", clip.trackId); put(k, "media", clip.mediaId); put(k, "name", clip.name)
        put(k, "start", atUs); put(k, "in", clip.inUs + (leftDur * clip.speed).toLong())
        put(k, "dur", clip.durationUs - leftDur); put(k, "speed", clip.speed); put(k, "volume", clip.volume)
        if (clip.text != null) put(k, "text", clip.text)
        copyLook(clipId, k)
        clip.keyframes?.let { kf ->
            // Keyframes outside a half are kept (never shown): cutting an eased curve and
            // re-easing it would change the motion.
            putKeyframes(id, kf.shifted(-leftDur))
        }
        put("clip:$clipId", "dur", leftDur)
        // The transition at the clip's end now follows the right half.
        clip.transition?.let { put(k, "trans", it.encode()); put("clip:$clipId", "trans", null as String?) }
        // So does the sound's fade out; the fade in stays on the left.
        if (clip.fadeOutUs > 0) { put(k, "afo", clip.fadeOutUs); put("clip:$clipId", "afo", 0) }
        return id
    }

    /** Sound fade in and out, each at most half the clip. */
    fun setAudioFades(clipId: String, inUs: Long, outUs: Long) = edit("Fade") {
        val c = snapshot().clip(clipId) ?: return@edit
        val most = c.durationUs / 2
        put("clip:$clipId", "afi", inUs.coerceIn(0, most)); put("clip:$clipId", "afo", outUs.coerceIn(0, most))
    }

    /**
     * Freeze frame: the clip is cut at [atUs] (if inside it) and a still of that moment ([imageMediaId],
     * made by the platform) is put there for [holdUs], pushing what follows on the track right. The still
     * keeps the clip's look, place and fill but not its motion. Returns the still's clip id.
     */
    fun freezeFrame(clipId: String, atUs: Long, imageMediaId: String, holdUs: Long = 3_000_000): String? = edit("Freeze frame") {
        val c = snapshot().clip(clipId) ?: return@edit null
        if (atUs < c.startUs || atUs > c.endUs) return@edit null
        // (A snapshot inside an edit doesn't see its own changes: the new right half is moved by hand.)
        val right = split(clipId, atUs)
        snapshot().track(c.trackId)?.clips?.filter { it.startUs >= atUs }?.forEach { put("clip:${it.id}", "start", it.startUs + holdUs) }
        right?.let { put("clip:$it", "start", atUs + holdUs) }
        val id = newId()
        val k = "clip:$id"
        put(k, "track", c.trackId); put(k, "media", imageMediaId); put(k, "name", c.name + " (freeze)")
        put(k, "start", atUs); put(k, "in", 0); put(k, "dur", holdUs); put(k, "speed", 1.0); put(k, "volume", 1.0)
        copyLook(clipId, k)
        for (motion in listOf("kf", "anim", "camPath")) put(k, motion, JsonNull)
        id
    }

    /** Changes playback speed, keeping the clip's start and the same stretch of source. */
    fun setSpeed(clipId: String, speed: Double) = edit("Speed") {
        val clip = snapshot().clip(clipId) ?: return@edit
        val s = speed.coerceIn(0.1, 100.0)
        val sourceUs = clip.durationUs * clip.speed
        put("clip:$clipId", "speed", s)
        put("clip:$clipId", "dur", (sourceUs / s).toLong().coerceAtLeast(1))
    }

    fun setVolume(clipId: String, volume: Double) = edit("Volume") { put("clip:$clipId", "volume", volume.coerceIn(0.0, 10.0)) }

    fun setText(clipId: String, text: String) = edit("Edit text") { put("clip:$clipId", "text", text) }

    fun duplicateClip(clipId: String): String? = edit("Duplicate") {
        val clip = snapshot().clip(clipId) ?: return@edit null
        val id = newId()
        val k = "clip:$id"
        put(k, "track", clip.trackId); put(k, "media", clip.mediaId); put(k, "name", clip.name)
        put(k, "start", clip.endUs); put(k, "in", clip.inUs); put(k, "dur", clip.durationUs)
        put(k, "speed", clip.speed); put(k, "volume", clip.volume)
        if (clip.text != null) put(k, "text", clip.text)
        if (clip.fadeInUs > 0) put(k, "afi", clip.fadeInUs)
        if (clip.fadeOutUs > 0) put(k, "afo", clip.fadeOutUs)
        copyLook(clipId, k)
        id
    }

    /** Copies chroma key and camera tracking (stored in source time, so it stays right after a split). */
    private fun Tx.copyLook(fromClipId: String, toKey: String) {
        val f = doc.entitiesOf("clip")[fromClipId] ?: return
        for (field in LOOK_FIELDS) f[field]?.let { if (it != JsonNull) put(toKey, field, it) }
    }

    /** Chroma key on/off and settings. Null turns it off; the sliders' last values are kept for next time. */
    fun setChroma(clipId: String, key: ChromaKey?) = edit(if (key == null) "Chroma key off" else "Chroma key") {
        val k = "clip:$clipId"
        if (key == null) { put(k, "keyColor", JsonNull); return@edit }
        put(k, "keyColor", key.color.toLong() and 0xFFFFFF)
        put(k, "keySim", key.similarity.coerceIn(0.01, 1.0))
        put(k, "keySmooth", key.smoothness.coerceIn(0.0, 1.0))
        put(k, "keySpill", key.spill.coerceIn(0.0, 1.0))
    }

    /** Stores a camera track (or removes it with null). */
    fun setCamera(clipId: String, track: CameraTrack?) = edit(if (track == null) "Remove camera tracking" else "Camera tracking") {
        val k = "clip:$clipId"
        put(k, "camPath", track?.encode())
        if (track != null) { put(k, "camZoom", track.zoom.coerceIn(1.0, CameraTrack.MAX_ZOOM)); put(k, "camKeep", track.keepSize) }
    }

    /** Moves, scales or turns a layer (relative to its default spot, or within its surface when pinned). */
    fun setTextStyle(clipId: String, style: TextStyle) = edit("Text style") { put("clip:$clipId", "style", style.encode()) }

    /**
     * An effect over everything beneath it (CapCut's Effects): a clip on an effect track from [atUs]
     * for [durationUs], on the first effect track free there, or a new one. One undo step.
     */
    fun addEffect(kind: EffectKind, atUs: Long, durationUs: Long = 3_000_000): String = edit("Add ${kind.label}") {
        val p = snapshot()
        val start = atUs.coerceAtLeast(0)
        val track = p.tracks.firstOrNull { it.kind == TrackKind.EFFECT && !it.locked && it.freeBetween(start, start + durationUs) }?.id ?: run {
            val names = p.tracks.map { it.name }.toSet()
            val id = newId()
            put("track:$id", "kind", TrackKind.EFFECT.name)
            put("track:$id", "name", (listOf("Effects") + (2..999).map { "Effects $it" }).first { it !in names })
            put("track:$id", "order", (p.tracks.maxOfOrNull { it.order } ?: 0.0) + 1.0)
            id
        }
        val id = newId()
        val k = "clip:$id"
        put(k, "track", track); put(k, "media", null as String?); put(k, "name", kind.label)
        put(k, "start", start); put(k, "in", 0); put(k, "dur", durationUs); put(k, "speed", 1.0); put(k, "volume", 1.0)
        put(k, "look", Look(effects = listOf(VideoEffect(kind, kind.defaultAmount))).encode())
        id
    }

    /** Gives every clip on the text track [trackId] the same look (CapCut's "Apply to all captions"). */
    fun setTrackTextStyle(trackId: String, style: TextStyle) = edit("Style all on track") {
        snapshot().track(trackId)?.clips?.forEach { put("clip:${it.id}", "style", style.encode()) }
    }

    /**
     * Captions: a new text track ("Captions", "Captions 2"…) with a clip per cue, in one undo step.
     * Overlapping cues are cut so that each ends where the next starts. Returns the track's id.
     */
    fun addCaptions(cues: List<Cue>, style: TextStyle = Subtitles.CAPTION_STYLE, name: String = "Captions"): String = edit("Add captions") {
        val names = snapshot().tracks.map { it.name }.toSet()
        val trackName = if (name !in names) name else (2..999).map { "$name $it" }.first { it !in names }
        val track = newId()
        val order = (snapshot().tracks.maxOfOrNull { it.order } ?: 0.0) + 1.0
        put("track:$track", "kind", TrackKind.TEXT.name); put("track:$track", "name", trackName); put("track:$track", "order", order)
        val sorted = cues.filter { it.endUs > it.startUs && it.text.isNotBlank() }.sortedBy { it.startUs }
        sorted.forEachIndexed { i, c ->
            val end = minOf(c.endUs, sorted.getOrNull(i + 1)?.startUs ?: Long.MAX_VALUE)
            if (end - c.startUs < 50_000) return@forEachIndexed
            val k = "clip:${newId()}"
            put(k, "track", track); put(k, "media", null as String?); put(k, "name", c.text.lineSequence().first().take(40))
            put(k, "start", c.startUs.coerceAtLeast(0)); put(k, "in", 0); put(k, "dur", end - c.startUs)
            put(k, "speed", 1.0); put(k, "volume", 1.0); put(k, "text", c.text.trim()); put(k, "style", style.encode())
        }
        track
    }

    fun setAnimations(clipId: String, a: Animations) = edit("Animation") { put("clip:$clipId", "anim", if (a.isEmpty) null else a.encode()) }

    fun setLook(clipId: String, look: Look, label: String = "Look") =
        edit(label) { put("clip:$clipId", "look", if (look.isEmpty) null else look.encode()) }

    /** CapCut's "Apply to all": the same look on every clip of the clip's track. */
    fun applyLookToTrack(clipId: String) = edit("Apply look to all") {
        val p = snapshot()
        val c = p.clip(clipId) ?: return@edit
        val v = if (c.look.isEmpty) null else c.look.encode()
        p.track(c.trackId)?.clips?.forEach { put("clip:${it.id}", "look", v) }
    }

    fun setOpacity(clipId: String, opacity: Double) = edit("Opacity") { put("clip:$clipId", "op", opacity.coerceIn(0.0, 1.0)) }

    /**
     * The inspector's Position/Opacity controls at the playhead [atUs]: without keyframes they set
     * the clip's fixed values; once a clip is animated they set (or add) the keyframe at the playhead,
     * like CapCut.
     */
    fun setPlacementAt(clipId: String, atUs: Long, t: Transform, opacity: Double) = edit("Position") {
        val c = snapshot().clip(clipId) ?: return@edit
        val kf = c.keyframes
        if (kf == null) { writeTransform(clipId, t); put("clip:$clipId", "op", opacity.coerceIn(0.0, 1.0)) }
        else putKeyframes(clipId, kf.upsert(Keyframe((atUs - c.startUs).coerceIn(0, c.durationUs), clamp(t), opacity.coerceIn(0.0, 1.0))))
    }

    /** Adds a keyframe at [atUs] holding what is shown there now. The first one starts the animation. */
    fun addKeyframe(clipId: String, atUs: Long) = edit("Add keyframe") {
        val c = snapshot().clip(clipId) ?: return@edit
        val k = Keyframe((atUs - c.startUs).coerceIn(0, c.durationUs), c.transformAt(atUs), c.opacityAt(atUs))
        putKeyframes(clipId, (c.keyframes ?: Keyframes(emptyList())).upsert(k))
    }

    /** Removes the keyframe at [atUs]; removing the last one leaves the clip as it was there. */
    fun removeKeyframe(clipId: String, atUs: Long) = edit("Remove keyframe") {
        val c = snapshot().clip(clipId) ?: return@edit
        val kf = c.keyframes ?: return@edit
        val rest = kf.remove(atUs - c.startUs)
        if (rest.isEmpty) {
            writeTransform(clipId, c.transformAt(atUs)); put("clip:$clipId", "op", c.opacityAt(atUs))
            put("clip:$clipId", "kf", JsonNull)
        } else putKeyframes(clipId, rest)
    }

    /** Eased (default) or linear motion between keyframes. */
    fun setKeyframesSmooth(clipId: String, smooth: Boolean) = edit("Keyframe easing") { put("clip:$clipId", "kfLinear", !smooth) }

    /** Part of the caller's edit (one undo step). */
    private fun Tx.putKeyframes(clipId: String, kf: Keyframes) = put("clip:$clipId", "kf", if (kf.isEmpty) null else kf.encode())

    private fun Tx.writeTransform(clipId: String, t: Transform) {
        val k = "clip:$clipId"
        put(k, "tx", t.dx.coerceIn(-2.0, 2.0)); put(k, "ty", t.dy.coerceIn(-2.0, 2.0))
        put(k, "ts", t.scale.coerceIn(0.05, 10.0)); put(k, "tr", t.rotation.coerceIn(-360.0, 360.0))
    }

    private fun clamp(t: Transform) = Transform(t.dx.coerceIn(-2.0, 2.0), t.dy.coerceIn(-2.0, 2.0), t.scale.coerceIn(0.05, 10.0), t.rotation.coerceIn(-3600.0, 3600.0))

    fun setTransform(clipId: String, t: Transform) = edit("Transform") { writeTransform(clipId, t) }

    /** Parents a layer to a surface tracker, or detaches it (null). */
    fun attach(clipId: String, trackerId: String?, mode: AttachMode = AttachMode.PIN) = edit(if (trackerId == null) "Detach" else "Attach to tracker") {
        put("clip:$clipId", "parent", trackerId)
        if (trackerId != null) put("clip:$clipId", "attach", mode.name)
    }

    /** Saves a tracked surface on [clipId]'s footage. Returns the tracker id. */
    fun addTracker(clipId: String, anchorUs: Long, samples: List<QuadSample>, name: String? = null): String = edit("Track surface") {
        val id = newId()
        val k = "tracker:$id"
        val n = name ?: "Surface ${snapshot().trackers.size + 1}"
        put(k, "clip", clipId); put(k, "name", n); put(k, "anchor", anchorUs)
        put(k, "path", PlaneTracker(id, clipId, n, anchorUs, samples).encode())
        id
    }

    /** Deletes a tracker; layers attached to it stay where they are at that moment's default. */
    fun deleteTracker(id: String) = edit("Delete tracker") {
        put("tracker:$id", "deleted", true)
        snapshot().tracks.flatMap { it.clips }.filter { it.attach?.trackerId == id }.forEach { put("clip:${it.id}", "parent", JsonNull) }
    }

    /** Changes how tight the tracked camera frames the subject, without tracking again. */
    fun setCameraFraming(clipId: String, zoom: Double, keepSize: Boolean) = edit("Camera framing") {
        put("clip:$clipId", "camZoom", zoom.coerceIn(1.0, CameraTrack.MAX_ZOOM)); put("clip:$clipId", "camKeep", keepSize)
    }

    fun deleteClip(clipId: String) = edit("Delete clip") { put("clip:$clipId", "deleted", true) }

    /** Deletes the clip and slides everything after it on the same track left to close the gap. */
    fun rippleDelete(clipId: String) = edit("Ripple delete") {
        val p = snapshot()
        val clip = p.clip(clipId) ?: return@edit
        put("clip:$clipId", "deleted", true)
        p.track(clip.trackId)?.clips?.filter { it.startUs >= clip.endUs }?.forEach {
            put("clip:${it.id}", "start", it.startUs - clip.durationUs)
        }
    }

    /**
     * Puts a clip on [trackId] at [atUs] without covering anything: if that's inside a clip it goes
     * at that clip's end, and everything after it on the track moves right to make room (CapCut's
     * main track). One undo step. Returns the new clip's id.
     */
    fun insertClip(trackId: String, atUs: Long, durationUs: Long, mediaId: String?, name: String): String = edit("Insert clip") {
        val t = snapshot().track(trackId)
        val at = t?.clips?.firstOrNull { atUs > it.startUs && atUs < it.endUs }?.endUs ?: atUs.coerceAtLeast(0)
        t?.clips?.filter { it.startUs >= at }?.forEach { put("clip:${it.id}", "start", it.startUs + durationUs) }
        val id = newId()
        val k = "clip:$id"
        put(k, "track", trackId); put(k, "media", mediaId); put(k, "name", name)
        put(k, "start", at); put(k, "in", 0); put(k, "dur", durationUs)
        put(k, "speed", 1.0); put(k, "volume", 1.0)
        id
    }

    /**
     * CapCut's / Premiere's Q and W: removes the part of the clip before ([before] = true) or after the
     * playhead [atUs], and slides what follows on the same track left to close the gap. One undo step.
     * Returns false when [atUs] isn't inside the clip.
     */
    fun trimToPlayhead(clipId: String, atUs: Long, before: Boolean): Boolean = edit(if (before) "Trim start to playhead" else "Trim end to playhead") {
        val p = snapshot()
        val c = p.clip(clipId) ?: return@edit false
        if (atUs <= c.startUs || atUs >= c.endUs) return@edit false
        val removed = if (before) atUs - c.startUs else c.endUs - atUs
        if (before) {
            c.keyframes?.let { kf -> putKeyframes(clipId, kf.shifted(-removed)) }
            put("clip:$clipId", "in", c.inUs + (removed * c.speed).toLong())
        }
        put("clip:$clipId", "dur", c.durationUs - removed)
        p.track(c.trackId)?.clips?.filter { it.id != clipId && it.startUs >= c.endUs }?.forEach {
            put("clip:${it.id}", "start", it.startUs - removed)
        }
        true
    }

    /** Sets (or with null removes) the transition on the cut after [clipId]. */
    fun setTransition(clipId: String, t: Transition?) = edit(if (t == null) "Remove transition" else "Transition") {
        put("clip:$clipId", "trans", t?.encode())
    }

    /** Puts [t] on every cut of the clip's track (CapCut's "Apply to all"). */
    fun setTransitionForTrack(trackId: String, t: Transition?) = edit(if (t == null) "Remove transitions" else "Transition on all cuts") {
        val p = snapshot()
        p.track(trackId)?.clips?.forEach { c -> if (Transitions.next(p, c) != null) put("clip:${c.id}", "trans", t?.encode()) }
    }

    private val projectKey get() = "project:${doc.projectId}"

    companion object {
        private val LOOK_FIELDS = listOf("keyColor", "keySim", "keySmooth", "keySpill", "camPath", "camZoom", "camKeep",
            "tx", "ty", "ts", "tr", "parent", "attach", "bg", "op", "kf", "kfLinear", "style", "anim", "look")
        fun newId(): String = UUID.randomUUID().toString().replace("-", "").take(16)
        /** Aim an import at this to get the first free layer (or audio track), creating one if needed. */
        const val NEW_LAYER = "new-layer"

        private fun defaultTrackName(kind: TrackKind) = when (kind) {
            TrackKind.VIDEO -> "Main"; TrackKind.OVERLAY -> "Overlay"; TrackKind.AUDIO -> "Audio"
            TrackKind.TEXT -> "Text"; TrackKind.EFFECT -> "Effects"
        }
    }
}

private fun Map<String, JsonElement>.prim(key: String) = this[key] as? JsonPrimitive
internal fun Map<String, JsonElement>.str(key: String): String? = prim(key)?.takeIf { it.isString }?.contentOrNull
internal fun Map<String, JsonElement>.long(key: String): Long? = prim(key)?.longOrNull ?: prim(key)?.doubleOrNull?.toLong()
internal fun Map<String, JsonElement>.double(key: String): Double? = prim(key)?.doubleOrNull
internal fun Map<String, JsonElement>.bool(key: String): Boolean = prim(key)?.booleanOrNull ?: false
internal inline fun <reified E : Enum<E>> enumOr(name: String?, default: E): E =
    enumValues<E>().firstOrNull { it.name == name } ?: default
