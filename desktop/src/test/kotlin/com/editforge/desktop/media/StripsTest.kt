package com.editforge.desktop.media

import com.editforge.core.Workspace
import com.editforge.core.media.MediaStore
import com.editforge.core.model.Canvas
import com.editforge.core.model.MediaKind
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** The timeline's filmstrips (pictures along a video) and waveforms (loudness along a sound). */
class StripsTest {
    private val ff = Ffmpeg.locate()

    @Test fun filmstripsFollowTheVideoAndWaveformsTheSound() {
        assumeTrue("ffmpeg not on PATH", ff != null)
        val dir = Files.createTempDirectory("ef-strips").toFile()
        val store = MediaStore(File(dir, "media"))
        val ws = Workspace("pc")
        val e = ws.editor(ws.createProject("Strips", Canvas.Landscape))
        fun make(name: String, vararg args: String) = File(dir, name).also { ff!!.run(ff.ffmpeg, listOf("-hide_banner", "-loglevel", "error", "-y") + args + it.path, 120) }
        // Red for 2 s then blue for 2 s.
        val video = make("rb.mp4", "-f", "lavfi", "-i", "color=c=red:s=640x360:r=25:d=2", "-f", "lavfi", "-i", "color=c=blue:s=640x360:r=25:d=2",
            "-filter_complex", "[0][1]concat=n=2:v=1", "-c:v", "mpeg4", "-q:v", "2", "-pix_fmt", "yuv420p")
        // A tone for 1 s, then 1 s of silence, then the tone again.
        val sound = make("beep.wav", "-f", "lavfi", "-i", "sine=f=440:d=1", "-f", "lavfi", "-i", "anullsrc=r=44100:cl=mono:d=1",
            "-f", "lavfi", "-i", "sine=f=440:d=1", "-filter_complex", "[0][1][2]concat=n=3:v=0:a=1")
        val vp = ff!!.probe(video)
        val vm = e.addMedia("rb.mp4", MediaKind.VIDEO, vp.durationUs, vp.width, vp.height, store.register(video), video.length())
        val am = e.addMedia("beep.wav", MediaKind.AUDIO, 3_000_000, 0, 0, store.register(sound), sound.length())
        val engine = DesktopMediaEngine(ff, store, File(dir, "out"))
        try {
            val p = e.snapshot()
            val strip = runBlocking { engine.filmstrip(p.media.first { it.id == vm }) }!!
            assertEquals("one frame a second", 4.0, strip.frames.size.toDouble(), 1.0)
            assertEquals(72, strip.frames[0].height)
            assertEquals(128, strip.frames[0].width)
            fun redAt(us: Long): Int { val px = IntArray(1); strip.at(us).readPixels(px, 60, 36, 1, 1); return (px[0] shr 16) and 255 }
            assertTrue("red at 0.5 s", redAt(500_000) > 200)
            assertTrue("blue at 3.5 s", redAt(3_500_000) < 60)
            val wave = runBlocking { engine.waveform(p.media.first { it.id == am }) }!!
            assertTrue("loud in the tone: ${wave.peak(200_000, 800_000)}", wave.peak(200_000, 800_000) > 0.1f) // FFmpeg's sine is 1/8 of full scale
            assertTrue("quiet in the gap: ${wave.peak(1_200_000, 1_800_000)}", wave.peak(1_200_000, 1_800_000) < 0.02f)
            assertTrue("loud again", wave.peak(2_200_000, 2_800_000) > 0.1f)
            assertTrue("cached", runBlocking { engine.waveform(p.media.first { it.id == am }) } === wave)
        } finally {
            engine.close(); dir.deleteRecursively()
        }
    }
}
