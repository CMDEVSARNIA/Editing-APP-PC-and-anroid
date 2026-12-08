package com.editforge.desktop

import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.runDesktopComposeUiTest
import com.editforge.core.Workspace
import com.editforge.core.media.MediaStore
import com.editforge.core.model.MediaKind
import com.editforge.core.model.TrackKind
import com.editforge.core.sync.SyncHub
import com.editforge.desktop.media.Ffmpeg
import com.editforge.ui.EditForgeTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import javax.imageio.ImageIO

/**
 * Renders the real screens with a demo project made of real (generated) video, so the preview shows
 * actual FFmpeg frames. -Peditforge.shots=<dir> saves PNGs. Also runs the phone → PC path end to end:
 * a clip imported on a "phone" transfers to the PC and the PC's preview renders it.
 */
@OptIn(ExperimentalTestApi::class)
class DesktopUiTest {
    private val shots = System.getProperty("editforge.shots")?.let { File(it).apply { mkdirs() } }
    private val ff = Ffmpeg.locate()

    private fun video(dir: File, name: String, src: String, seconds: Int): File {
        val out = File(dir, name)
        if (ff == null) { out.writeBytes(ByteArray(1000)); return out }
        ff.run(ff.ffmpeg, listOf("-hide_banner", "-loglevel", "error", "-y", "-f", "lavfi", "-t", "$seconds", "-i", "$src=s=1280x720:r=30",
            "-f", "lavfi", "-i", "sine=frequency=330:sample_rate=48000:duration=$seconds",
            "-c:v", "mpeg4", "-q:v", "4", "-pix_fmt", "yuv420p", "-c:a", "aac", "-shortest", out.path))
        return out
    }

    private fun demo(app: DesktopApp, dir: File): String {
        val id = app.workspace.createProject("Cottage trip 2026")
        val e = app.workspace.editor(id)
        val p = e.snapshot()
        val main = p.tracks.first { it.kind == TrackKind.VIDEO }.id
        val text = p.tracks.first { it.kind == TrackKind.TEXT }.id
        var t = 0L
        t += app.import(id, main, t, video(dir, "Dock jump.mp4", "testsrc2", 5))
        t += app.import(id, main, t, video(dir, "Beach.mp4", "smptebars", 8))
        app.import(id, main, t, video(dir, "Campfire.mp4", "mandelbrot", 6))
        e.splitClip(e.snapshot().track(main)!!.clips[1].id, 9_000_000)
        e.addClip(text, 1_000_000, 4_000_000, name = "Title", text = "first swim of the summer")
        return id
    }

    private fun shot(name: String, img: java.awt.image.BufferedImage) { shots?.let { ImageIO.write(img, "png", File(it, "$name.png")) } }

    @Test fun homeAndEditorRender() = runDesktopComposeUiTest(1440, 900) {
        val dir = Files.createTempDirectory("ef-ui").toFile()
        DesktopApp(dir, listen = false).use { app ->
            demo(app, dir)
            setContent { EditForgeTheme(Outfit) { AppRoot(app, pickFiles = { emptyList() }) } }
            onNodeWithText("Cottage trip 2026").assertExists()
            onNodeWithText("Pairing code").assertExists()
            shot("desktop-home", onRoot().captureToImage().toAwtImage())
        }
        dir.deleteRecursively()
    }

    @Test fun phoneClipArrivesAndRendersOnThePc() = runDesktopComposeUiTest(1440, 900) {
        val dir = Files.createTempDirectory("ef-ui2").toFile()
        DesktopApp(dir, listen = false).use { app ->
            val id = demo(app, dir)
            val port = app.hub.listen(0)
            val phone = Workspace("phone")
            val phoneMedia = MediaStore(File(dir, "phone-media"))
            SyncHub(phone, "Pixel 9", app.pairCode, phoneMedia).use { ph ->
                ph.connect("127.0.0.1", port)
                waitUntil(timeoutMillis = 5_000) { phone.projectIds().contains(id) && app.hub.peers.value.isNotEmpty() }
                // The phone films something and drops it at the end of the main track.
                val clipFile = video(File(dir, "phone").apply { mkdirs() }, "Sunset.mp4", "life", 4)
                val sha = phoneMedia.register(clipFile)
                val pe = phone.editor(id)
                waitUntil(timeoutMillis = 5_000) { pe.snapshot().tracks.sumOf { it.clips.size } == 5 }
                val m = pe.addMedia("Sunset.mp4", MediaKind.VIDEO, 4_000_000, 1280, 720, sha, clipFile.length())
                val main = pe.snapshot().tracks.first { it.kind == TrackKind.VIDEO }
                pe.addClip(main.id, main.clips.maxOf { it.endUs }, 4_000_000, mediaId = m, name = "Sunset")
                pe.rename("Cottage trip (from phone)")

                waitUntil(timeoutMillis = 15_000) { app.media.has(sha) }
                assertTrue(app.engine == null || app.engine!!.missing(app.workspace.editor(id).snapshot()).isEmpty())
                setContent { EditForgeTheme(Outfit) { AppRoot(app, pickFiles = { emptyList() }, initialProject = id) } }
                waitForIdle()
                Thread.sleep(1500) // first frame decodes in the background
                waitForIdle()
                onNodeWithText("Cottage trip (from phone)").assertExists()
                onNodeWithText("Live with Pixel 9").assertExists()
                shot("desktop-editor", onRoot().captureToImage().toAwtImage())
                assertEquals(app.workspace.editor(id).snapshot(), phone.editor(id).snapshot())
            }
        }
        dir.deleteRecursively()
    }

    /** The phone layout (same shared composables the Android app uses), at a Pixel-sized window. */
    @Test fun phoneLayoutRenders() = runDesktopComposeUiTest(412, 892) {
        val dir = Files.createTempDirectory("ef-ui3").toFile()
        DesktopApp(dir, listen = false).use { app ->
            val id = demo(app, dir)
            setContent { EditForgeTheme(Outfit) { AppRoot(app, pickFiles = { emptyList() }, initialProject = id) } }
            waitForIdle(); Thread.sleep(1500); waitForIdle()
            onNodeWithText("Split").assertExists()
            shot("phone-editor", onRoot().captureToImage().toAwtImage())
        }
        dir.deleteRecursively()
    }
}
