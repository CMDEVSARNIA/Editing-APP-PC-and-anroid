package com.editforge.core.model

/**
 * What the renderers draw and play, derived from a [Project]. Both apps' preview and export follow
 * these rules, so a project looks the same everywhere:
 * - visual layers stack bottom → top in track order (main video first, overlays above);
 * - text clips draw on top of everything;
 * - every clip on an unmuted video, overlay or audio track contributes its sound.
 */
object RenderPlan {
    data class Layer(val track: Track, val clip: Clip, val media: Media?)

    private fun Project.mediaOf(c: Clip) = c.mediaId?.let { id -> media.firstOrNull { it.id == id } }

    fun visualLayers(p: Project): List<Layer> =
        p.tracks.filter { it.kind == TrackKind.VIDEO || it.kind == TrackKind.OVERLAY }
            .flatMap { t -> t.clips.map { Layer(t, it, p.mediaOf(it)) } }
            .filter { it.media?.kind != MediaKind.AUDIO }

    fun textClips(p: Project): List<Clip> =
        p.tracks.filter { it.kind == TrackKind.TEXT }.flatMap { it.clips }.filter { !it.text.isNullOrBlank() }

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
        p.tracks.flatMap { it.clips }.mapNotNull { p.mediaOf(it) }.distinctBy { it.id }
}
