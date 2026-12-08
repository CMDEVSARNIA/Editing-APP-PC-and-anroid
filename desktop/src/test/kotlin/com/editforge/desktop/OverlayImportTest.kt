package com.editforge.desktop

import com.editforge.core.model.Editor
import com.editforge.desktop.media.Ffmpeg
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** Overlays added the way the editor adds them (real files, phone-like formats) show above the main video. */
class OverlayImportTest {
    private val ff = Ffmpeg.locate()

    @Test fun unmovedOverlaysShowAboveTheMainVideo() {
        assumeTrue("ffmpeg not on PATH", ff != null)
        val dir = Files.createTempDirectory("ef-ovl").toFile()
        DesktopApp(File(dir, "app"), listen = false).use { app ->
            fun make(name: String, vararg args: String) = File(dir, name).also {
                ff!!.run(ff.ffmpeg, listOf("-hide_banner", "-loglevel", "error", "-y") + args + it.path, 120)
            }
            val enc = ff!!.h264Encoder
            val h264 = arrayOf("-c:v", enc, "-pix_fmt", "yuv420p", "-c:a", "aac", "-shortest")
            val main = make("main.mp4", "-f", "lavfi", "-i", "color=c=red:s=1920x1080:r=30:d=6", "-f", "lavfi", "-i", "sine=f=300:d=6", *h264)
            val cases = listOf(
                "portrait phone video" to make("portrait.mp4", "-f", "lavfi", "-i", "color=c=blue:s=1080x1920:r=30:d=3", "-f", "lavfi", "-i", "sine=f=500:d=3", *h264),
                "same-shape video" to make("wide.mp4", "-f", "lavfi", "-i", "color=c=blue:s=1280x720:r=24:d=3", "-f", "lavfi", "-i", "sine=f=500:d=3", *h264),
                "silent video" to make("silent.mp4", "-f", "lavfi", "-i", "color=c=blue:s=640x480:r=25:d=3", "-c:v", enc, "-pix_fmt", "yuv420p"),
                "picture" to make("pic.png", "-f", "lavfi", "-i", "color=c=blue:s=800x600", "-frames:v", "1"),
            ) + listOf("sideways phone video" to File(dir, "rot.mp4").also { rot ->
                val src = make("rotsrc.mp4", "-f", "lavfi", "-i", "color=c=blue:s=1920x1080:r=30:d=3", "-f", "lavfi", "-i", "sine=f=500:d=3", *h264)
                ff!!.run(ff.ffmpeg, listOf("-hide_banner", "-loglevel", "error", "-y", "-display_rotation", "90", "-i", src.path, "-c", "copy", rot.path))
            })
            for ((what, file) in cases) {
                val id = app.workspace.createProject(what, com.editforge.core.model.Canvas.Landscape)
                val e = app.workspace.editor(id)
                app.import(id, e.snapshot().mainTrack!!.id, 0, main)
                // "+ Overlay" at the playhead (1 s): a new layer.
                app.import(id, Editor.NEW_LAYER, 1_000_000, file)
                val (size, px) = app.engine!!.renderFrameBgra(e.snapshot(), 2_000_000)
                val (w, h) = size
                val i = (h / 2 * w + w / 2) * 4
                val r = px[i + 2].toInt() and 255; val b = px[i].toInt() and 255
                assertTrue("$what: centre should be the blue overlay, got r=$r b=$b", b > 180 && r < 80)
            }
        }
        dir.deleteRecursively()
    }
}
