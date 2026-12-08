package com.editforge.desktop.media

import com.editforge.core.Workspace
import com.editforge.core.media.MediaStore
import com.editforge.core.model.Background
import com.editforge.core.model.BackgroundKind
import com.editforge.core.model.Canvas
import com.editforge.core.model.MediaKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** Landscape footage in a vertical project: black bars, then colour, blur and picture fills. */
class BackgroundTest {
    private val ff = Ffmpeg.locate()

    @Test fun barsAreFilledWithColourBlurOrAPicture() {
        assumeTrue("ffmpeg not on PATH", ff != null)
        val dir = Files.createTempDirectory("ef-bg").toFile()
        val store = MediaStore(File(dir, "media"))
        val ws = Workspace("pc")
        val e = ws.editor(ws.createProject("Bars", Canvas.Vertical))
        fun file(name: String, vararg args: String) = File(dir, name).also {
            ff!!.run(ff.ffmpeg, listOf("-hide_banner", "-loglevel", "error", "-y") + args + it.path)
        }
        fun import(f: File, kind: MediaKind): String { val p = ff!!.probe(f); return e.addMedia(f.name, kind, p.durationUs, p.width, p.height, store.register(f), f.length()) }
        // Left half red, right half blue: the blur of it is reddish on the left, bluish on the right.
        val clip = import(file("wide.mp4", "-f", "lavfi", "-i", "color=c=red:s=1280x720:r=30:d=2", "-f", "lavfi", "-i", "color=c=blue:s=640x720:r=30:d=2",
            "-filter_complex", "[0][1]overlay=x=640:y=0", "-c:v", "mpeg4", "-q:v", "2", "-pix_fmt", "yuv420p"), MediaKind.VIDEO)
        val picture = import(file("green.png", "-f", "lavfi", "-i", "color=c=0x20C040:s=300x500", "-frames:v", "1"), MediaKind.IMAGE)
        val c = e.addClip(e.snapshot().mainTrack!!.id, 0, 2_000_000, mediaId = clip)
        val engine = DesktopMediaEngine(ff!!, store, File(dir, "out"))
        try {
            fun frame(): Triple<Int, Int, ByteArray> { val (size, px) = engine.renderFrameBgra(e.snapshot(), 1_000_000); return Triple(size.first, size.second, px) }
            fun rgb(px: ByteArray, w: Int, x: Int, y: Int): Triple<Int, Int, Int> { val i = (y * w + x) * 4; return Triple(px[i + 2].toInt() and 255, px[i + 1].toInt() and 255, px[i].toInt() and 255) }
            var (w, h, px) = frame()
            val bar = h / 10 // well inside the top bar (the picture is 16:9 across a 9:16 frame)
            assertEquals(Triple(0, 0, 0), rgb(px, w, w / 2, bar).let { (r, g, b) -> Triple(r / 20, g / 20, b / 20) })

            e.setBackground(c, Background(BackgroundKind.COLOR, color = 0xFFB547))
            frame().let { (_, _, p) -> val v = rgb(p, w, w / 2, bar); assertTrue("colour bar $v", v.first > 230 && v.second in 160..200 && v.third in 50..95) }

            e.setBackground(c, Background(BackgroundKind.BLUR, blur = 0.5))
            frame().let { (_, _, p) ->
                val left = rgb(p, w, w / 8, bar); val right = rgb(p, w, w * 7 / 8, bar)
                assertTrue("blur: reddish left $left", left.first > 150 && left.third < 100)
                assertTrue("blur: bluish right $right", right.third > 150 && right.first < 100)
                // The clip itself is still sharp in the middle band.
                val mid = rgb(p, w, w / 4, h / 2)
                assertTrue("sharp clip $mid", mid.first > 200 && mid.third < 50)
            }

            e.setBackground(c, Background(BackgroundKind.IMAGE, mediaId = picture))
            frame().let { (_, _, p) -> val v = rgb(p, w, w / 2, bar); assertTrue("picture bar $v", v.second > 150 && v.first < 80) }
            assertTrue(engine.missing(e.snapshot()).isEmpty())

            // Apply to all: the project's fill, and the clip back to using it.
            e.setBackgroundForAll(Background.BLUR)
            assertEquals(null, e.snapshot().clip(c)!!.background)
            assertEquals(BackgroundKind.BLUR, e.snapshot().backgroundOf(e.snapshot().clip(c)!!).kind)

            engine.startExport(e.snapshot())
            val end = System.currentTimeMillis() + 120_000
            while (engine.export.value?.running != false) { check(System.currentTimeMillis() < end) { "export timed out" }; Thread.sleep(100) }
            assertTrue("export error ${engine.export.value!!.error}", engine.export.value!!.error == null)
        } finally {
            engine.close()
            dir.deleteRecursively()
        }
    }
}
