package com.editforge.desktop.media

import com.editforge.core.Workspace
import com.editforge.core.media.MediaStore
import com.editforge.core.model.Canvas
import com.editforge.core.model.MediaKind
import com.editforge.core.model.Transform
import com.editforge.core.model.TrackKind
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** Rough scrub frames, the cut-out used to drag layers live, and preview errors being reported. */
class ScrubAndSplitTest {
    private val ff = Ffmpeg.locate()

    private class Px(val w: Int, val px: ByteArray) {
        fun at(x: Int, y: Int): IntArray { val i = (y * w + x) * 4; return intArrayOf(px[i + 2].toInt() and 255, px[i + 1].toInt() and 255, px[i].toInt() and 255, px[i + 3].toInt() and 255) }
    }

    @Test fun roughFramesSplitLayersAndReportFailures() {
        assumeTrue("ffmpeg not on PATH", ff != null)
        val dir = Files.createTempDirectory("ef-scrub").toFile()
        val store = MediaStore(File(dir, "media"))
        val ws = Workspace("pc")
        val e = ws.editor(ws.createProject("Scrub", Canvas.Landscape))
        fun make(name: String, vararg args: String) = File(dir, name).also { ff!!.run(ff.ffmpeg, listOf("-hide_banner", "-loglevel", "error", "-y") + args + it.path, 120) }
        fun import(f: File) = ff!!.probe(f).let { p -> e.addMedia(f.name, MediaKind.VIDEO, p.durationUs, p.width, p.height, store.register(f), f.length()) }
        // One colour per second, a keyframe at the start of each second.
        val steps = make("steps.mp4", "-f", "lavfi", "-i", "color=c=red:s=640x360:r=10:d=1", "-f", "lavfi", "-i", "color=c=lime:s=640x360:r=10:d=1",
            "-f", "lavfi", "-i", "color=c=blue:s=640x360:r=10:d=1", "-filter_complex", "[0][1][2]concat=n=3:v=1", "-g", "10", "-keyint_min", "10",
            "-c:v", "mpeg4", "-q:v", "2", "-pix_fmt", "yuv420p")
        val main = e.snapshot().mainTrack!!.id
        e.addClip(main, 0, 3_000_000, mediaId = import(steps))
        val engine = DesktopMediaEngine(ff!!, store, File(dir, "out"))
        try {
            fun centre(rough: Boolean, t: Long) = engine.renderFrameBgra(e.snapshot(), t, rough = rough).let { (s, px) -> Px(s.first, px).at(s.first / 2, s.second / 2) }
            // Exact and rough agree within a second (one keyframe per second here)...
            assertTrue("exact 1.5 s is green: ${centre(false, 1_500_000).toList()}", centre(false, 1_500_000)[1] > 200)
            assertTrue("rough 1.5 s is green: ${centre(true, 1_500_000).toList()}", centre(true, 1_500_000)[1] > 200)
            assertTrue("rough 2.9 s is blue: ${centre(true, 2_900_000).toList()}", centre(true, 2_900_000)[2] > 200)

            // The cut-out: a white square moved right over the steps video, and a text layer.
            val sq = make("square.mp4", "-f", "lavfi", "-i", "color=c=white:s=200x200:r=10:d=3", "-c:v", "mpeg4", "-q:v", "2", "-pix_fmt", "yuv420p")
            val layer = e.addClip(e.addTrack(TrackKind.OVERLAY), 0, 3_000_000, mediaId = import(sq))
            e.setTransform(layer, Transform(dx = 0.25, scale = 0.3))
            val p = e.snapshot()
            val (bg, black, white) = runBlocking { engine.splitFrames(p, layer, 1_500_000)!! }
            val (size, full) = engine.renderFrameBgra(p, 1_500_000)
            val w = size.first; val h = size.second
            val cut = Px(w, DesktopMediaEngine.matte(black, white))
            val back = Px(w, bg)
            val sx = (0.75 * w).toInt(); val sy = h / 2
            assertTrue("the background has no square: ${back.at(sx, sy).toList()}", back.at(sx, sy)[1] > 200 && back.at(sx, sy)[0] < 80)
            assertTrue("the cut-out is the white square, opaque: ${cut.at(sx, sy).toList()}", cut.at(sx, sy).let { it[3] == 255 && it[0] > 230 && it[2] > 230 })
            assertTrue("and clear elsewhere: ${cut.at(w / 4, sy).toList()}", cut.at(w / 4, sy)[3] == 0)
            assertTrue("full frame has it: ${Px(w, full).at(sx, sy).toList()}", Px(w, full).at(sx, sy)[0] > 230)
            // Text: the glyphs come out opaque-ish white, with see-through around them.
            val txt = e.addClip(e.snapshot().tracks.first { it.kind == TrackKind.TEXT }.id, 0, 3_000_000, text = "HELLO")
            val (_, tb, tw) = runBlocking { engine.splitFrames(e.snapshot(), txt, 1_500_000)!! }
            val tcut = DesktopMediaEngine.matte(tb, tw)
            val solid = (3 until tcut.size step 4).count { tcut[it].toInt() and 255 > 240 }
            val clear = (3 until tcut.size step 4).count { tcut[it].toInt() == 0 }
            assertTrue("text cut-out: $solid solid, $clear clear of ${tcut.size / 4}", solid > 250 && clear > tcut.size / 4 * 0.9)

            // A frame that fails says so in the viewer (here: the video file got damaged).
            val p2 = e.snapshot()
            store.file(p2.media.first { it.name == "square.mp4" }.sha256!!)!!.writeBytes(ByteArray(4096) { 7 })
            engine.seek(p2, 1_000_000)
            val end = System.currentTimeMillis() + 20_000
            while (engine.frameProject.value !== p2) { check(System.currentTimeMillis() < end) { "no frame reported" }; Thread.sleep(50) }
            assertEquals(true, engine.problem.value?.startsWith("Preview: "))
        } finally {
            engine.close(); dir.deleteRecursively()
        }
    }
}
