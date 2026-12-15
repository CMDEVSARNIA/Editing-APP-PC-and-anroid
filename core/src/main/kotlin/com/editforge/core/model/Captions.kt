package com.editforge.core.model

/** One caption: what's said from [startUs] to [endUs] (timeline time). */
data class Cue(val startUs: Long, val endUs: Long, val text: String)

/**
 * Subtitle files: SubRip (.srt) and WebVTT (.vtt) in, SubRip out. Lenient on input (Windows line
 * ends, a BOM, missing numbers, "." or "," before the milliseconds, cue settings, simple tags).
 */
object Subtitles {
    private val TIME = Regex("""(?:(\d+):)?(\d{1,2}):(\d{2})[.,](\d{1,3})""")
    private val ARROW = Regex("""^\s*(\S+)\s*-->\s*(\S+)""")
    private val TAGS = Regex("""<[^>]+>|\{\\[^}]*}""")

    private fun time(s: String): Long? {
        val m = TIME.matchEntire(s.trim()) ?: return null
        val (h, mi, se, ms) = m.destructured
        val frac = ms.padEnd(3, '0').toLong()
        return (((h.ifEmpty { "0" }.toLong() * 60 + mi.toLong()) * 60 + se.toLong()) * 1000 + frac) * 1000
    }

    fun parse(text: String): List<Cue> {
        val lines = text.removePrefix("﻿").replace("\r\n", "\n").replace('\r', '\n').split('\n')
        val out = mutableListOf<Cue>()
        var i = 0
        while (i < lines.size) {
            val m = ARROW.find(lines[i])
            val a = m?.groupValues?.get(1)?.let(::time); val b = m?.groupValues?.get(2)?.let(::time)
            if (a == null || b == null) { i++; continue }
            i++
            val body = mutableListOf<String>()
            while (i < lines.size && lines[i].isNotBlank()) { body += lines[i].replace(TAGS, "").trim(); i++ }
            val words = body.filter { it.isNotEmpty() }.joinToString("\n")
            if (words.isNotEmpty() && b > a) out += Cue(a, b, words)
        }
        return out.sortedBy { it.startUs }
    }

    private fun stamp(us: Long): String {
        val ms = us.coerceAtLeast(0) / 1000
        return "%02d:%02d:%02d,%03d".format(ms / 3_600_000, ms / 60_000 % 60, ms / 1000 % 60, ms % 1000)
    }

    fun srt(cues: List<Cue>): String = cues.sortedBy { it.startUs }.mapIndexed { i, c ->
        "${i + 1}\n${stamp(c.startUs)} --> ${stamp(c.endUs)}\n${c.text.trim()}\n"
    }.joinToString("\n")

    /** The text clips the viewer shows, as cues: the visible text tracks, or just [trackId]. */
    fun cues(p: Project, trackId: String? = null): List<Cue> =
        p.tracks.filter { it.kind == TrackKind.TEXT && !it.hidden && (trackId == null || it.id == trackId) }
            .flatMap { t -> t.clips.mapNotNull { c -> c.text?.trim()?.takeIf { it.isNotEmpty() }?.let { Cue(c.startUs, c.endUs, it) } } }
            .sortedBy { it.startUs }

    /** How captions look unless chosen otherwise: white on a soft dark bar, a little smaller than titles. */
    val CAPTION_STYLE = TextStyle(size = 0.8, outline = 0.0, box = true, boxColor = 0x000000, boxOpacity = 0.6)
}
