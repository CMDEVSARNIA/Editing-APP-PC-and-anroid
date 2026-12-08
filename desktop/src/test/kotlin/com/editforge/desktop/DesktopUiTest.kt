package com.editforge.desktop

import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollTo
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
import org.junit.Assume.assumeTrue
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

    /**
     * Green screen + camera tracking in the real editor: a landscape clip reframed to vertical by
     * tracking, a keyed presenter on an overlay track, and the inspector for each.
     */
    @Test fun greenScreenAndCameraTracking() = runDesktopComposeUiTest(1440, 900) {
        assumeTrue("ffmpeg not on PATH", ff != null)
        val dir = Files.createTempDirectory("ef-ui4").toFile()
        DesktopApp(dir, listen = false).use { app ->
            val id = app.workspace.createProject("Studio short", com.editforge.core.model.Canvas.Vertical)
            val e = app.workspace.editor(id)
            val main = e.snapshot().tracks.first { it.kind == TrackKind.VIDEO }.id
            fun make(name: String, vararg args: String) = File(dir, name).also {
                ff!!.run(ff.ffmpeg, listOf("-hide_banner", "-loglevel", "error", "-y") + args + listOf("-c:v", "mpeg4", "-q:v", "3", "-pix_fmt", "yuv420p", it.path))
            }
            // A subject crossing a wide shot, and a presenter in front of a green screen.
            val walk = make("Skater.mp4", "-f", "lavfi", "-i", "mandelbrot=s=1280x720:r=30", "-f", "lavfi", "-i", "testsrc=s=200x200:r=30",
                "-filter_complex", "[0][1]overlay=x='80+t*180':y=300", "-t", "5")
            val screen = make("Presenter.mp4", "-f", "lavfi", "-i",
                "color=c=0x00B140:s=1280x720:r=30:d=5,drawbox=x=880:y=330:w=300:h=390:color=0xF2501D:t=fill,drawbox=x=955:y=200:w=150:h=140:color=0xFFD9A0:t=fill")
            val skater = e.snapshot().let { app.import(id, main, 0, walk); e.snapshot().track(main)!!.clips.first() }
            val over = e.addTrack(TrackKind.OVERLAY)
            app.import(id, over, 0, screen)
            val presenter = e.snapshot().track(over)!!.clips.first()
            e.trimClip(presenter.id, 1_000_000, 0, 4_000_000)

            val engine = app.engine!!
            val p = e.snapshot()
            val track = com.editforge.core.tracking.CameraTracking.run(engine.frames, skater, p.media.first { it.id == skater.mediaId }, 0,
                com.editforge.core.tracking.NormBox(80f / 1280, 300f / 720, 200f / 1280, 200f / 720))!!
            e.setCamera(skater.id, track)
            e.setChroma(presenter.id, com.editforge.core.model.ChromaKey(com.editforge.core.model.ChromaKey.GREEN, similarity = 0.2))
            e.addClip(e.snapshot().tracks.first { it.kind == TrackKind.TEXT }.id, 1_000_000, 3_000_000, name = "Title", text = "kickflip practice")

            setContent { EditForgeTheme(Outfit) { AppRoot(app, pickFiles = { emptyList() }, initialProject = id, initialClip = presenter.id) } }
            waitForIdle(); Thread.sleep(2500); waitForIdle()
            onNodeWithText("Chroma key", ignoreCase = true).assertExists()
            onNodeWithText("Pick colour").assertExists()
            shot("desktop-chroma", onRoot().captureToImage().toAwtImage())
        }
        dir.deleteRecursively()
    }

    @Test fun trackingInspectorOnThePhoneLayout() = runDesktopComposeUiTest(412, 892) {
        assumeTrue("ffmpeg not on PATH", ff != null)
        val dir = Files.createTempDirectory("ef-ui5").toFile()
        DesktopApp(dir, listen = false).use { app ->
            val id = app.workspace.createProject("Reframe", com.editforge.core.model.Canvas.Vertical)
            val e = app.workspace.editor(id)
            val main = e.snapshot().tracks.first { it.kind == TrackKind.VIDEO }.id
            app.import(id, main, 0, video(dir, "Wide shot.mp4", "testsrc2", 4))
            val clip = e.snapshot().track(main)!!.clips.first()
            e.setCamera(clip.id, com.editforge.core.model.CameraTrack(listOf(
                com.editforge.core.model.TrackSample(0, 0.3f, 0.5f, 0.3f), com.editforge.core.model.TrackSample(4_000_000, 0.7f, 0.5f, 0.3f))))
            setContent { EditForgeTheme(Outfit) { AppRoot(app, pickFiles = { emptyList() }, initialProject = id, initialClip = clip.id) } }
            waitForIdle(); Thread.sleep(1500); waitForIdle()
            onNodeWithText("Camera tracking", ignoreCase = true).assertExists()
            onNodeWithText("Remove tracking").performScrollTo()
            waitForIdle()
            shot("phone-tracking", onRoot().captureToImage().toAwtImage())
        }
        dir.deleteRecursively()
    }

    /** Surface tracking: a screen replacement pinned to a moving poster, and a label following it. */
    @Test fun surfaceTrackingWithAttachedLayers() = runDesktopComposeUiTest(1440, 900) {
        assumeTrue("ffmpeg not on PATH", ff != null)
        val dir = Files.createTempDirectory("ef-ui6").toFile()
        DesktopApp(dir, listen = false).use { app ->
            val id = app.workspace.createProject("Billboard", com.editforge.core.model.Canvas.Landscape)
            val e = app.workspace.editor(id)
            val p0 = e.snapshot()
            val main = p0.tracks.first { it.kind == TrackKind.VIDEO }.id
            val textTrack = p0.tracks.first { it.kind == TrackKind.TEXT }.id
            fun make(name: String, vararg args: String) = File(dir, name).also {
                ff!!.run(ff.ffmpeg, listOf("-hide_banner", "-loglevel", "error", "-y") + args + listOf("-c:v", "mpeg4", "-q:v", "3", "-pix_fmt", "yuv420p", it.path))
            }
            val street = make("Street.mp4", "-f", "lavfi", "-i", "smptehdbars=s=1280x720:r=30:d=4", "-f", "lavfi", "-i", "testsrc=s=360x220:r=30:d=4",
                "-filter_complex", "[0][1]overlay=x='120+t*110':y=230")
            val screen = make("Screen content.mp4", "-f", "lavfi", "-i", "mandelbrot=s=640x400:r=30", "-t", "4")
            app.import(id, main, 0, street)
            val footage = e.snapshot().track(main)!!.clips.first()
            val over = e.addTrack(TrackKind.OVERLAY)
            app.import(id, over, 0, screen)
            val replacement = e.snapshot().track(over)!!.clips.first()
            val label = e.addClip(textTrack, 0, 4_000_000, name = "Label", text = "NOW SHOWING")

            val p = e.snapshot()
            val quad = listOf(120.0 to 230.0, 480.0 to 230.0, 480.0 to 450.0, 120.0 to 450.0).map { com.editforge.core.geometry.Pt(it.first / 1280, it.second / 720) }
            val samples = com.editforge.core.tracking.PlaneTracking.run(app.engine!!.frames, footage, p.media.first { it.id == footage.mediaId }, 0, quad)!!
            val tracker = e.addTracker(footage.id, 0, samples, "Poster")
            e.attach(replacement.id, tracker, com.editforge.core.model.AttachMode.PIN)
            e.setTransform(replacement.id, com.editforge.core.model.Transform(scale = 0.9))
            e.attach(label, tracker, com.editforge.core.model.AttachMode.FOLLOW)
            e.setTransform(label, com.editforge.core.model.Transform(dy = -0.4))

            setContent { EditForgeTheme(Outfit) { AppRoot(app, pickFiles = { emptyList() }, initialProject = id, initialClip = replacement.id) } }
            waitForIdle(); Thread.sleep(2500); waitForIdle()
            onNodeWithText("Attach to surface", ignoreCase = true).assertExists()
            onNodeWithText("Pin to surface").assertExists()
            shot("desktop-surface", onRoot().captureToImage().toAwtImage())
        }
        dir.deleteRecursively()
    }
}
