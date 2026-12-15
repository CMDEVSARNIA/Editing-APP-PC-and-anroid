package com.editforge.core

import com.editforge.core.model.Cue
import com.editforge.core.model.Subtitles
import com.editforge.core.model.TextStyle
import com.editforge.core.model.TrackKind
import org.junit.Assert.assertEquals
import org.junit.Test

class CaptionsTest {
    @Test fun `srt and vtt read leniently and srt writes back the same`() {
        val srt = "﻿1\r\n00:00:01,000 --> 00:00:02,500\r\nHello <i>there</i>\r\n\r\n2\r\n00:00:03,000 --> 00:00:04,000\r\nTwo\r\nlines\r\n"
        val cues = Subtitles.parse(srt)
        assertEquals(listOf(Cue(1_000_000, 2_500_000, "Hello there"), Cue(3_000_000, 4_000_000, "Two\nlines")), cues)
        assertEquals(cues, Subtitles.parse(Subtitles.srt(cues)))
        val vtt = "WEBVTT\n\nintro\n00:01.200 --> 00:02.000 align:start\nShort stamps\n\n01:00:00.000 --> 01:00:01.5\nAn hour in\n"
        assertEquals(listOf(Cue(1_200_000, 2_000_000, "Short stamps"), Cue(3_600_000_000, 3_601_500_000, "An hour in")), Subtitles.parse(vtt))
        assertEquals("1\n00:00:01,000 --> 00:00:02,500\nHello there\n", Subtitles.srt(cues.take(1)))
    }

    @Test fun `captions go on their own track in one step, styled together, and come back out as cues`() {
        val ws = Workspace("pc")
        val e = ws.editor(ws.createProject("C"))
        val t = e.addCaptions(listOf(Cue(0, 1_500_000, "One"), Cue(1_000_000, 2_000_000, "Two overlaps"), Cue(3_000_000, 3_010_000, "too short")))
        val p = e.snapshot()
        val track = p.track(t)!!
        assertEquals(TrackKind.TEXT, track.kind); assertEquals("Captions", track.name)
        assertEquals(listOf(0L to 1_000_000L, 1_000_000L to 2_000_000L), track.clips.sortedBy { it.startUs }.map { it.startUs to it.endUs })
        assertEquals(Subtitles.CAPTION_STYLE, track.clips.first().style)
        assertEquals(listOf("One", "Two overlaps"), Subtitles.cues(p, t).map { it.text })
        val big = TextStyle(size = 1.5)
        e.setTrackTextStyle(t, big)
        assertEquals(setOf(big), e.snapshot().track(t)!!.clips.map { it.style }.toSet())
        val second = e.addCaptions(listOf(Cue(0, 1_000_000, "x")))
        assertEquals("Captions 2", e.snapshot().track(second)!!.name)
        e.undo(); e.undo(); e.undo()
        assertEquals(null, e.snapshot().track(t))
    }

    @Test fun `undoing a new track or import leaves nothing behind`() {
        val ws = Workspace("pc")
        val e = ws.editor(ws.createProject("U"))
        val before = e.snapshot().tracks.map { it.id }
        e.addTrack(TrackKind.OVERLAY)
        val m = e.addMedia("a.mp4", com.editforge.core.model.MediaKind.VIDEO, 1_000_000, 10, 10, "x", 1)
        e.undo(); e.undo()
        val p = e.snapshot()
        assertEquals(before, p.tracks.map { it.id })
        assertEquals(emptyList<String>(), p.media.map { it.id })
        e.redo()
        assertEquals(1, e.snapshot().tracks.size - before.size)
        assertEquals(null, e.snapshot().media.firstOrNull { it.id == m })
    }
}
