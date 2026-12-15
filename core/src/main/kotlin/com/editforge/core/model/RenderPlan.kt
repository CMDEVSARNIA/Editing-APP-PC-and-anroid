package com.editforge.core.model

/**
 * What the renderers draw and play, derived from a [Project]. Both apps' preview and export follow
 * these rules, so a project looks the same everywhere:
 * - visual layers stack bottom → top in track order (main video first, overlays above);
 * - text clips draw on top of everything;
 * - every clip on an unmuted video, overlay or audio track contributes its sound;
 * - hidden tracks draw nothing (a hidden video track still plays its sound unless it is muted).
 */
object RenderPlan {
    data class Layer(val track: Track, val clip: Clip, val media: Media?)

    fun visualLayers(p: Project): List<Layer> =
        p.tracks.filter { it.visual && !it.hidden }
            .flatMap { t -> t.clips.map { Layer(t, it, p.mediaOf(it)) } }
            .filter { it.media?.kind != MediaKind.AUDIO }

    fun textClips(p: Project): List<Clip> =
        p.tracks.filter { it.kind == TrackKind.TEXT && !it.hidden }.flatMap { it.clips }.filter { !it.text.isNullOrBlank() }

    /** Clips on visible effect tracks (adjustment layers): their look applies to every picture beneath, in track order. */
    fun effectClips(p: Project): List<Clip> =
        p.tracks.filter { it.kind == TrackKind.EFFECT && !it.hidden }.flatMap { it.clips }.filter { !it.look.isEmpty }

    fun audioLayers(p: Project): List<Layer> =
        p.tracks.filter { !it.muted && (it.kind == TrackKind.VIDEO || it.kind == TrackKind.OVERLAY || it.kind == TrackKind.AUDIO) }
            .flatMap { t -> t.clips.map { Layer(t, it, p.mediaOf(it)) } }
            .filter { it.clip.volume > 0.0 && it.media != null && it.media.kind != MediaKind.IMAGE }

    /** The top visual layer at [timeUs], or null for a gap. */
    fun topVisualAt(p: Project, timeUs: Long): Layer? = visualLayers(p).lastOrNull { timeUs in it.clip }

    /** Source-media time shown at timeline time [timeUs] (speed applied). */
    fun sourceTimeUs(c: Clip, timeUs: Long): Long = c.inUs + ((timeUs - c.startUs) * c.speed).toLong()

    /** Media the project uses, without duplicates. */
    fun usedMedia(p: Project): List<Media> =
        (p.tracks.flatMap { it.clips }.mapNotNull { p.mediaOf(it) } + backgroundMedia(p)).distinctBy { it.id }

    /** Pictures used as canvas backgrounds by visible main-track clips. */
    fun backgroundMedia(p: Project): List<Media> =
        visualLayers(p).mapNotNull { l -> p.backgroundOf(l.clip).mediaId?.let { id -> p.media.firstOrNull { it.id == id } } }

    /**
     * Where a point of the canvas (u, v: 0–1) falls in [c]'s source frame (0–1), as the renderers
     * draw it: fitted and centred, or through the camera-tracking window. Null if outside the picture.
     */
    fun canvasToSource(c: Clip, m: Media, canvas: Canvas, u: Double, v: Double, timeUs: Long): Pair<Double, Double>? {
        val cam = c.camera
        if (cam != null && m.kind == MediaKind.VIDEO && m.width > 0 && m.height > 0) {
            val r = cam.cropAt(sourceTimeUs(c, timeUs.coerceIn(c.startUs, c.endUs - 1)), m.width, m.height, canvas.width, canvas.height)
            return (r.x + u * r.w) to (r.y + v * r.h)
        }
        if (m.width <= 0 || m.height <= 0) return u to v
        val mediaAspect = m.width.toDouble() / m.height
        val canvasAspect = canvas.width.toDouble() / canvas.height
        val (x, y) = if (mediaAspect > canvasAspect) {
            val hf = canvasAspect / mediaAspect
            u to (v - (1 - hf) / 2) / hf
        } else {
            val wf = mediaAspect / canvasAspect
            (u - (1 - wf) / 2) / wf to v
        }
        return if (x in 0.0..1.0 && y in 0.0..1.0) x to y else null
    }
}
