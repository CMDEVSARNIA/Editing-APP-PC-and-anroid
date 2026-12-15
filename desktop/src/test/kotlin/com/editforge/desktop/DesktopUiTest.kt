package com.editforge.desktop

import com.editforge.core.model.Transition
import com.editforge.core.model.TransitionKind
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.performClick
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.click
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithText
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
                onAllNodesWithText("Cottage trip (from phone)")[0].assertExists()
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

    /** The window with any open menus (popups are separate roots), layered in order. */
    private fun androidx.compose.ui.test.ComposeUiTest.screen(): java.awt.image.BufferedImage {
        val roots = onAllNodes(androidx.compose.ui.test.isRoot()).fetchSemanticsNodes().indices
            .map { onAllNodes(androidx.compose.ui.test.isRoot())[it].captureToImage().toAwtImage() }
        val out = java.awt.image.BufferedImage(roots[0].width, roots[0].height, java.awt.image.BufferedImage.TYPE_INT_ARGB)
        val g = out.createGraphics(); roots.forEach { g.drawImage(it, 0, 0, null) }; g.dispose()
        return out
    }

    private fun layeredProject(app: DesktopApp, dir: File): String {
        val id = app.workspace.createProject("Layers", com.editforge.core.model.Canvas.Landscape)
        val e = app.workspace.editor(id)
        fun make(name: String, vararg args: String) = File(dir, name).also {
            ff!!.run(ff.ffmpeg, listOf("-hide_banner", "-loglevel", "error", "-y") + args + it.path)
        }
        val v = arrayOf("-c:v", "mpeg4", "-q:v", "3", "-pix_fmt", "yuv420p")
        val main = e.snapshot().mainTrack!!.id
        app.import(id, main, 0, make("Beach.mp4", "-f", "lavfi", "-i", "smptehdbars=s=1280x720:r=30:d=6", *v))
        app.import(id, com.editforge.core.model.Editor.NEW_LAYER, 500_000, make("Reaction.mp4", "-f", "lavfi", "-i", "testsrc=s=640x640:r=30:d=4", *v))
        app.import(id, com.editforge.core.model.Editor.NEW_LAYER, 1_000_000, make("Logo.mp4", "-f", "lavfi", "-i", "mandelbrot=s=480x480:r=30", "-t", "3", *v))
        app.import(id, main, 0, make("Music.m4a", "-f", "lavfi", "-i", "sine=f=220:d=6", "-c:a", "aac"))
        app.import(id, main, 2_000_000, make("Whoosh.m4a", "-f", "lavfi", "-i", "sine=f=880:d=2", "-c:a", "aac"))
        val p = e.snapshot()
        val layers = p.tracks.filter { it.visual && it.id != main }
        e.setTransform(layers[0].clips.first().id, com.editforge.core.model.Transform(dx = -0.22, dy = -0.12, scale = 0.45))
        e.setTransform(layers[1].clips.first().id, com.editforge.core.model.Transform(dx = 0.24, dy = 0.14, scale = 0.35))
        e.addClip(e.laneFor(TrackKind.TEXT, 0, 4_000_000), 0, 4_000_000, text = "SUMMER RECAP")
        val sub = e.addClip(e.laneFor(TrackKind.TEXT, 1_500_000, 4_500_000), 1_500_000, 3_000_000, text = "day one")
        e.setTransform(sub, com.editforge.core.model.Transform(dy = -0.55))
        e.setAspect(4, 5)
        return id
    }

    /** Several layers, text and audio tracks, and the ratio menu, on Windows. */
    @Test fun multipleTracksAndRatioMenu() = runDesktopComposeUiTest(1440, 900) {
        assumeTrue("ffmpeg not on PATH", ff != null)
        val dir = Files.createTempDirectory("ef-ui7").toFile()
        DesktopApp(dir, listen = false).use { app ->
            val id = layeredProject(app, dir)
            val p = app.workspace.editor(id).snapshot()
            assertTrue(p.tracks.count { it.kind == TrackKind.TEXT } == 2 && p.tracks.count { it.visual } == 3 &&
                p.tracks.count { it.kind == TrackKind.AUDIO } == 2)
            val logo = p.tracks.flatMap { it.clips }.first { it.name == "Logo" }.id
            setContent { EditForgeTheme(Outfit) { AppRoot(app, pickFiles = { emptyList() }, initialProject = id, initialClip = logo) } }
            waitForIdle(); Thread.sleep(2500); waitForIdle()
            onNodeWithText("Overlay 2").assertExists()
            onNodeWithText("Audio 2").assertExists()
            onNodeWithText("+ Track").assertExists()
            onNodeWithText("4:5 ▾").performClick()
            waitForIdle()
            onNodeWithText("Instagram feed").assertExists()
            shot("desktop-tracks", screen())
            onNodeWithText("2.35:1").performClick()
            waitForIdle()
            assertTrue(app.workspace.editor(id).snapshot().canvas.aspectLabel == "2.35:1")
        }
        dir.deleteRecursively()
    }

    @Test fun multipleTracksOnThePhoneLayout() = runDesktopComposeUiTest(412, 892) {
        assumeTrue("ffmpeg not on PATH", ff != null)
        val dir = Files.createTempDirectory("ef-ui8").toFile()
        DesktopApp(dir, listen = false).use { app ->
            val id = layeredProject(app, dir)
            app.workspace.editor(id).setAspect(9, 16)
            val reaction = app.workspace.editor(id).snapshot().tracks.flatMap { it.clips }.first { it.name == "Reaction" }.id
            setContent { EditForgeTheme(Outfit) { AppRoot(app, pickFiles = { emptyList() }, initialProject = id, initialClip = reaction) } }
            waitForIdle(); Thread.sleep(2500); waitForIdle()
            onNodeWithText("Overlay 2").performClick()
            waitForIdle()
            onNodeWithText("Bring forward").assertExists()
            shot("phone-tracks", screen())
        }
        dir.deleteRecursively()
    }

    /** A landscape clip in a vertical project with the blurred-background fill, on the phone layout. */
    @Test fun blurredBackgroundOnThePhone() = runDesktopComposeUiTest(412, 892) {
        assumeTrue("ffmpeg not on PATH", ff != null)
        val dir = Files.createTempDirectory("ef-ui9").toFile()
        DesktopApp(dir, listen = false).use { app ->
            val id = app.workspace.createProject("Trip", com.editforge.core.model.Canvas.Vertical)
            val e = app.workspace.editor(id)
            val f = File(dir, "Drone.mp4")
            ff!!.run(ff.ffmpeg, listOf("-hide_banner", "-loglevel", "error", "-y", "-f", "lavfi", "-i", "mandelbrot=s=1280x720:r=30", "-t", "4",
                "-c:v", "mpeg4", "-q:v", "3", "-pix_fmt", "yuv420p", f.path))
            app.import(id, e.snapshot().mainTrack!!.id, 0, f)
            val clip = e.snapshot().mainTrack!!.clips.first().id
            e.setBackground(clip, com.editforge.core.model.Background(com.editforge.core.model.BackgroundKind.BLUR, blur = 0.6))
            setContent { EditForgeTheme(Outfit) { AppRoot(app, pickFiles = { emptyList() }, initialProject = id, initialClip = clip) } }
            waitForIdle(); Thread.sleep(2500); waitForIdle()
            onNodeWithText("Background", ignoreCase = true).assertExists()
            onNodeWithText("Apply to all clips").performScrollTo()
            waitForIdle()
            shot("phone-background", screen())
        }
        dir.deleteRecursively()
    }

    /** A keyframed layer: diamonds on the timeline, keyframe controls in the inspector. */
    @Test fun keyframedLayer() = runDesktopComposeUiTest(1440, 900) {
        assumeTrue("ffmpeg not on PATH", ff != null)
        val dir = Files.createTempDirectory("ef-ui10").toFile()
        DesktopApp(dir, listen = false).use { app ->
            val id = app.workspace.createProject("Intro", com.editforge.core.model.Canvas.Landscape)
            val e = app.workspace.editor(id)
            fun make(name: String, vararg args: String) = File(dir, name).also {
                ff!!.run(ff.ffmpeg, listOf("-hide_banner", "-loglevel", "error", "-y") + args + listOf("-c:v", "mpeg4", "-q:v", "3", "-pix_fmt", "yuv420p", it.path))
            }
            app.import(id, e.snapshot().mainTrack!!.id, 0, make("City.mp4", "-f", "lavfi", "-i", "smptehdbars=s=1280x720:r=30:d=6"))
            app.import(id, com.editforge.core.model.Editor.NEW_LAYER, 0, make("Logo.mp4", "-f", "lavfi", "-i", "mandelbrot=s=480x480:r=30", "-t", "5"))
            val logo = e.snapshot().tracks.first { it.visual && it.id != e.snapshot().mainTrack!!.id }.clips.first().id
            e.setTransform(logo, com.editforge.core.model.Transform(dx = -0.35, dy = -0.2, scale = 0.25, rotation = -20.0))
            e.addKeyframe(logo, 0)
            e.setPlacementAt(logo, 1_500_000, com.editforge.core.model.Transform(dx = 0.0, dy = 0.0, scale = 0.5, rotation = 0.0), 1.0)
            e.setPlacementAt(logo, 4_000_000, com.editforge.core.model.Transform(dx = 0.3, dy = 0.15, scale = 0.35, rotation = 15.0), 0.4)
            setContent { EditForgeTheme(Outfit) { AppRoot(app, pickFiles = { emptyList() }, initialProject = id, initialClip = logo) } }
            waitForIdle(); Thread.sleep(2500); waitForIdle()
            onNodeWithText("3 keyframes").assertExists()
            onNodeWithText("Ease in and out").performScrollTo()
            waitForIdle()
            shot("desktop-keyframes", screen())
        }
        dir.deleteRecursively()
    }

    /** Styled text with an animation: the text panel with font previews, on Windows. */
    @Test fun textStylesPanel() = runDesktopComposeUiTest(1440, 900) {
        assumeTrue("ffmpeg not on PATH", ff != null)
        val dir = Files.createTempDirectory("ef-ui11").toFile()
        DesktopApp(dir, listen = false).use { app ->
            val id = app.workspace.createProject("Titles", com.editforge.core.model.Canvas.Landscape)
            val e = app.workspace.editor(id)
            val f = File(dir, "Sunset.mp4")
            ff!!.run(ff.ffmpeg, listOf("-hide_banner", "-loglevel", "error", "-y", "-f", "lavfi", "-i", "gradients=s=1280x720:r=30:speed=0.01", "-t", "5",
                "-c:v", "mpeg4", "-q:v", "3", "-pix_fmt", "yuv420p", f.path))
            app.import(id, e.snapshot().mainTrack!!.id, 0, f)
            val track = e.snapshot().tracks.first { it.kind == TrackKind.TEXT }.id
            val title = e.addClip(track, 0, 5_000_000, text = "SUMMER\nVIBES")
            e.setTextStyle(title, com.editforge.core.model.TextStyle.PRESETS.first { it.first == "Comic" }.second)
            e.setTransform(title, com.editforge.core.model.Transform(dy = -0.45))
            e.setAnimations(title, com.editforge.core.model.Animations(com.editforge.core.model.AnimIn.POP, loop = com.editforge.core.model.AnimLoop.WIGGLE))
            val sub = e.addClip(e.laneFor(TrackKind.TEXT, 0, 5_000_000), 0, 5_000_000, text = "a weekend by the sea")
            e.setTextStyle(sub, com.editforge.core.model.TextStyle.PRESETS.first { it.first == "Script" }.second)
            val tag = e.addClip(e.laneFor(TrackKind.TEXT, 0, 5_000_000), 0, 5_000_000, text = "EPISODE 3")
            e.setTextStyle(tag, com.editforge.core.model.TextStyle.PRESETS.first { it.first == "Ember" }.second.copy(size = 0.9))
            e.setTransform(tag, com.editforge.core.model.Transform(dy = 0.17))
            setContent { EditForgeTheme(Outfit) { AppRoot(app, pickFiles = { emptyList() }, initialProject = id, initialClip = title) } }
            waitForIdle(); Thread.sleep(2500); waitForIdle()
            onNodeWithText("Styles", ignoreCase = true).assertExists()
            assertTrue(onAllNodesWithText("Marker").fetchSemanticsNodes().size == 2) // a style and a font
            shot("desktop-text", screen())
        }
        dir.deleteRecursively()
    }

    /** A small landscape picture (sky, sun, hills) so filters have something to show on. */
    private fun scenery(dir: File, name: String): File = File(dir, name).also { f ->
        ff!!.run(ff.ffmpeg, listOf("-hide_banner", "-loglevel", "error", "-y", "-f", "lavfi", "-i", "nullsrc=s=1280x720:r=30:d=5,format=gbrp," +
            "geq=r='if(lt(Y,H*0.62+40*sin(X/170)),if(lt(hypot(X-930,Y-210),70),255,70+150*Y/H),40+40*sin(X/23)*sin(Y/31)+60*(Y/H))':" +
            "g='if(lt(Y,H*0.62+40*sin(X/170)),if(lt(hypot(X-930,Y-210),70),215,120+100*Y/H),110+50*sin(X/23)*sin(Y/31))':" +
            "b='if(lt(Y,H*0.62+40*sin(X/170)),if(lt(hypot(X-930,Y-210),70),120,200+40*Y/H),40+20*sin(X/23))'",
            "-c:v", "mpeg4", "-q:v", "2", "-pix_fmt", "yuv420p", f.path))
    }

    private fun gradedProject(app: DesktopApp, dir: File, canvas: com.editforge.core.model.Canvas): Pair<String, String> {
        val id = app.workspace.createProject("Lake weekend", canvas)
        val e = app.workspace.editor(id)
        app.import(id, e.snapshot().mainTrack!!.id, 0, scenery(dir, "Lake.mp4"))
        val clip = e.snapshot().mainTrack!!.clips.first().id
        e.setLook(clip, com.editforge.core.model.Look(com.editforge.core.model.FilterPreset.TEAL_ORANGE, 0.9,
            com.editforge.core.model.Adjust(contrast = 0.15, vignette = 0.6)).withEffect(com.editforge.core.model.EffectKind.GRAIN, 0.25))
        return id to clip
    }

    @Test fun filtersAdjustAndEffectsTabs() = runDesktopComposeUiTest(1440, 900) {
        assumeTrue("ffmpeg not on PATH", ff != null)
        val dir = Files.createTempDirectory("ef-ui12").toFile()
        DesktopApp(dir, listen = false).use { app ->
            val (id, clip) = gradedProject(app, dir, com.editforge.core.model.Canvas.Landscape)
            setContent { EditForgeTheme(Outfit) { AppRoot(app, pickFiles = { emptyList() }, initialProject = id, initialClip = clip,
                initialTab = com.editforge.ui.InspectorTab.FILTERS) } }
            waitForIdle(); Thread.sleep(2500); waitForIdle()
            onNodeWithText("Cinematic").assertExists()
            onNodeWithText("Apply look to all clips on this track").assertExists()
            shot("desktop-filters", screen())
            onNodeWithText("Adjust").performClick(); waitForIdle()
            onNodeWithText("Vignette", substring = true).assertExists()
            onAllNodesWithText("Effects")[1].performClick(); waitForIdle() // [0] is the media bin's Effects tab
            onNodeWithText("RGB split").assertExists()
            onNodeWithText("Grain  25%").assertExists() // its amount slider, since grain is on
            // The Edit tab still holds the clip's chroma key, camera and position tools.
            onNodeWithText("Edit").performClick(); waitForIdle()
            onNodeWithText("Chroma key", ignoreCase = true).assertExists()
        }
        dir.deleteRecursively()
    }

    @Test fun filtersOnThePhone() = runDesktopComposeUiTest(412, 892) {
        assumeTrue("ffmpeg not on PATH", ff != null)
        val dir = Files.createTempDirectory("ef-ui13").toFile()
        DesktopApp(dir, listen = false).use { app ->
            val (id, clip) = gradedProject(app, dir, com.editforge.core.model.Canvas.Vertical)
            app.workspace.editor(id).setBackground(clip, com.editforge.core.model.Background.BLUR)
            setContent { EditForgeTheme(Outfit) { AppRoot(app, pickFiles = { emptyList() }, initialProject = id, initialClip = clip,
                initialTab = com.editforge.ui.InspectorTab.FILTERS) } }
            waitForIdle(); Thread.sleep(2500); waitForIdle()
            onNodeWithText("Cinematic").performScrollTo(); waitForIdle()
            shot("phone-filters", screen())
        }
        dir.deleteRecursively()
    }

    @Test fun withoutFfmpegTheViewerSaysHowToGetIt() = runDesktopComposeUiTest(1440, 900) {
        val dir = Files.createTempDirectory("ef-ui14").toFile()
        DesktopApp(dir, listen = false).use { app ->
            val id = app.workspace.createProject("New edit", com.editforge.core.model.Canvas.Landscape)
            setContent { EditForgeTheme(Outfit) {
                com.editforge.ui.EditorScreen(app.workspace, id, app.hub, logoPainter(), onBack = {}, onImport = { _, _ -> },
                    engine = null, noEngine = { FfmpegNotice(app) })
            } }
            waitForIdle()
            onNodeWithText("Preview and export need FFmpeg").assertExists()
            shot("desktop-no-ffmpeg", screen())
        }
        dir.deleteRecursively()
    }

    @Test fun spaceBarPlaysAndPauses() = runDesktopComposeUiTest(1440, 900) {
        assumeTrue("ffmpeg not on PATH", ff != null)
        val dir = Files.createTempDirectory("ef-ui15").toFile()
        DesktopApp(dir, listen = false).use { app ->
            val (id, _) = gradedProject(app, dir, com.editforge.core.model.Canvas.Landscape)
            setContent { EditForgeTheme(Outfit) { AppRoot(app, pickFiles = { emptyList() }, initialProject = id) } }
            waitForIdle()
            fun space() = shortcut(true, androidx.compose.ui.input.key.Key.Spacebar)
            assertTrue("key up and other keys are ignored", !shortcut(false, androidx.compose.ui.input.key.Key.Spacebar) && !shortcut(true, androidx.compose.ui.input.key.Key.A))
            assertTrue("space is handled", space())
            waitForIdle()
            assertTrue("playing", app.engine!!.playing.value)
            space(); waitForIdle()
            assertTrue("paused", !app.engine!!.playing.value)
            // While typing, Space is a space.
            com.editforge.ui.EditorKeys.typing = true
            assertTrue(!space())
            com.editforge.ui.EditorKeys.typing = false
        }
        dir.deleteRecursively()
    }

    @Test fun moveScaleAndTurnTextWithTheMouse() = runDesktopComposeUiTest(1440, 900) {
        assumeTrue("ffmpeg not on PATH", ff != null)
        val dir = Files.createTempDirectory("ef-ui16").toFile()
        DesktopApp(dir, listen = false).use { app ->
            val id = app.workspace.createProject("Titles", com.editforge.core.model.Canvas.Landscape)
            val e = app.workspace.editor(id)
            app.import(id, e.snapshot().mainTrack!!.id, 0, video(dir, "Lake.mp4", "testsrc2", 4))
            val text = e.addClip(e.snapshot().tracks.first { it.kind == TrackKind.TEXT }.id, 0, 4_000_000, text = "MOVE ME")
            setContent { EditForgeTheme(Outfit) { AppRoot(app, pickFiles = { emptyList() }, initialProject = id) } }
            waitForIdle()
            val viewer = onNodeWithTag("viewer-layers")
            val box = viewer.fetchSemanticsNode().size
            val w = box.width.toFloat(); val h = box.height.toFloat()
            fun dx() = e.snapshot().clip(text)!!.transform
            // Click the caption (centred, 72% down): it gets selected.
            viewer.performMouseInput { click(Offset(w * 0.5f, h * 0.72f)) }
            waitForIdle()
            onNodeWithText("MOVE ME").assertExists() // the text field in the inspector
            // Drag it right by 120 px: saved on release as a move of 120 / width of the canvas.
            viewer.performMouseInput {
                moveTo(Offset(w * 0.5f, h * 0.72f)); press()
                repeat(12) { moveBy(Offset(10f, 0f)) }
            }
            waitForIdle()
            assertEquals("not saved while dragging", 0.0, dx().dx, 1e-9)
            shot("desktop-move-handles", screen())
            viewer.performMouseInput { release() }
            waitForIdle()
            assertEquals(120.0 / w, dx().dx, 0.004)
            // Drag the top-left corner outwards (the right ones are off the frame now): bigger.
            val boxH = (com.editforge.core.model.LayerGeometry.textBoxSize("MOVE ME", 1920, 1080).second / 1080.0 * h).toFloat()
            val corner = Offset(w * (0.05f + dx().dx.toFloat()), h * 0.72f - boxH / 2)
            viewer.performMouseInput { moveTo(corner); press(); repeat(10) { moveBy(Offset(-6f, -3f)) }; release() }
            waitForIdle()
            assertTrue("scaled up: ${dx()}", dx().scale > 1.03)
            // Drag the round handle above the box sideways: turned clockwise.
            val t = dx()
            val cx = w * (0.5f + t.dx.toFloat()); val top = h * 0.72f - boxH / 2 * t.scale.toFloat()
            val handle = Offset(cx, top - 26 * density.density)
            viewer.performMouseInput { moveTo(handle); press(); repeat(10) { moveBy(Offset(12f, 0f)) }; release() }
            waitForIdle()
            assertTrue("turned: ${dx().rotation}", dx().rotation > 10)
            // Undo takes it back one step at a time.
            e.undo(); waitForIdle()
            assertEquals(0.0, dx().rotation, 1e-9)
        }
        dir.deleteRecursively()
    }

    @Test fun effectsTabPutsMovingEffectsOnAnEffectsTrack() = runDesktopComposeUiTest(1440, 900) {
        assumeTrue("ffmpeg not on PATH", ff != null)
        val dir = Files.createTempDirectory("ef-ui21").toFile()
        DesktopApp(dir, listen = false).use { app ->
            val id = app.workspace.createProject("Effects", com.editforge.core.model.Canvas.Landscape)
            val e = app.workspace.editor(id)
            val main = e.snapshot().mainTrack!!.id
            app.import(id, main, 0, video(dir, "Lake.mp4", "testsrc2", 6))
            setContent { EditForgeTheme(Outfit) { AppRoot(app, pickFiles = { emptyList() }, initialProject = id) } }
            waitForIdle()
            val d = density.density
            onNodeWithTag("timeline").performMouseInput { click(Offset(1 * 60f, 10 * d)) }
            onNodeWithTag("bin-tab-Effects").performClick(); waitForIdle()
            onNodeWithTag("fx-GLITCH").performClick(); waitForIdle()
            val fxTrack = e.snapshot().tracks.single { it.kind == TrackKind.EFFECT }
            val fx = fxTrack.clips.single()
            assertEquals(1_000_000L to 4_000_000L, fx.startUs to fx.endUs)
            assertEquals(com.editforge.core.model.EffectKind.GLITCH, fx.look.effects.single().kind)
            // Its panel: the effect's amount, and other effects can join it.
            // (Each name is in the Effects tab too: the inspector's chip is the second.)
            onAllNodesWithText("Glitch")[1].assertExists()
            onAllNodesWithText("Shake")[1].performClick(); waitForIdle()
            assertEquals(listOf("SHAKE", "GLITCH"), e.snapshot().clip(fx.id)!!.look.effects.map { it.kind.name })
            // A second one at the same time goes on a second Effects track.
            onNodeWithTag("fx-FLASH").performClick(); waitForIdle()
            assertEquals(2, e.snapshot().tracks.count { it.kind == TrackKind.EFFECT })
            e.undo(); waitForIdle()
            onNodeWithTag("timeline").performMouseInput { click(Offset(1.05f * 60f, 10 * d)) }
            waitForIdle(); Thread.sleep(2_000); waitForIdle()
            shot("desktop-effects", screen())
        }
    }

    @Test fun autoCaptionsAndSubtitleImport() = runDesktopComposeUiTest(1440, 900) {
        assumeTrue("ffmpeg not on PATH", ff != null)
        assumeTrue("needs a POSIX shell for the stand-in whisper", !com.editforge.desktop.media.Whisper.windows)
        val dir = Files.createTempDirectory("ef-ui20").toFile()
        val srt = File(dir, "extra.srt").apply { writeText("1\n00:00:04,000 --> 00:00:05,000\nFrom a file\n") }
        DesktopApp(dir, listen = false).use { app ->
            val id = app.workspace.createProject("Talk", com.editforge.core.model.Canvas.Landscape)
            val e = app.workspace.editor(id)
            app.import(id, e.snapshot().mainTrack!!.id, 0, video(dir, "Lake.mp4", "testsrc2", 6))
            val fake = CaptionsPipelineTest().fakeWhisper(File(dir, "whisper").apply { mkdirs() })
            app.captions = DesktopCaptions(File(dir, "whisper"), { app.engine }, locate = { fake })
            setContent { EditForgeTheme(Outfit) { AppRoot(app, pickFiles = { listOf(srt) }, initialProject = id) } }
            waitForIdle()
            onNodeWithText("Captions ▾").performClick(); waitForIdle()
            onNodeWithText("Auto captions").performClick(); waitForIdle()
            onNodeWithTag("captions-start").performClick()
            waitUntil(timeoutMillis = 60_000) { runCatching { onNodeWithTag("captions-close").assertExists() }.isSuccess }
            onNodeWithText("2 captions", substring = true).assertExists()
            onNodeWithTag("captions-close").performClick(); waitForIdle()
            val captions = e.snapshot().tracks.single { it.name == "Captions" }
            assertEquals(listOf("Hello from the lake", "Second line"), captions.clips.map { it.text })
            // A subtitle file goes on a track of its own.
            onNodeWithText("Captions ▾").performClick(); waitForIdle()
            onNodeWithText("Import subtitles").performClick(); waitForIdle()
            assertEquals(listOf("From a file"), e.snapshot().tracks.single { it.name == "Captions 2" }.clips.map { it.text })
            // Restyle one caption, then give the whole track its look.
            val first = captions.clips.first()
            e.setTextStyle(first.id, com.editforge.core.model.TextStyle.PRESETS.first { it.first == "Caption" }.second)
            onNodeWithTag("timeline").performMouseInput {
                click(Offset(1.0f * 60f, (24 + e.snapshot().displayTracks.indexOfFirst { it.id == captions.id } * 52 + 23) * density))
            }
            waitForIdle()
            onNodeWithText("Use this style for the whole track").performClick(); waitForIdle()
            assertEquals(1, e.snapshot().track(captions.id)!!.clips.map { it.style }.toSet().size)
            onNodeWithTag("timeline").performMouseInput { click(Offset(1.0f * 60f, 10 * density)) }
            waitForIdle(); Thread.sleep(2_000); waitForIdle()
            shot("desktop-captions", screen())
        }
    }

    @Test fun exportChoicesFreezeAndFades() = runDesktopComposeUiTest(1440, 900) {
        assumeTrue("ffmpeg not on PATH", ff != null)
        val dir = Files.createTempDirectory("ef-ui19").toFile()
        DesktopApp(dir, listen = false).use { app ->
            val id = app.workspace.createProject("Finish", com.editforge.core.model.Canvas.Landscape)
            val e = app.workspace.editor(id)
            val main = e.snapshot().mainTrack!!.id
            app.import(id, main, 0, video(dir, "Lake.mp4", "testsrc2", 6))
            val lake = e.snapshot().track(main)!!.clips.single()
            setContent { EditForgeTheme(Outfit) { AppRoot(app, pickFiles = { emptyList() }, initialProject = id) } }
            waitForIdle()
            // The playhead at 2 s, then Freeze: a 3 s still there, the rest after it.
            val d = density.density
            onNodeWithTag("timeline").performMouseInput { click(Offset(2 * 60f, 10 * d)) }
            waitForIdle()
            onNodeWithText("Freeze").performClick(); waitForIdle()
            val clips = e.snapshot().track(main)!!.clips.sortedBy { it.startUs }
            assertEquals(listOf(0L, 2_000_000L, 5_000_000L), clips.map { it.startUs })
            assertEquals("Lake (freeze)", clips[1].name)
            // Fades show on the clip as wedges.
            e.setAudioFades(lake.id, 1_000_000, 1_000_000)
            // Export opens the choices; 720p changes the size and the estimate.
            onAllNodesWithText("Export")[0].performClick(); waitForIdle()
            onNodeWithTag("export-size-720").performClick(); waitForIdle()
            onNodeWithText("1280×720", substring = true).assertExists()
            shot("desktop-export", screen())
            onNodeWithTag("export-audio").performClick(); waitForIdle()
            onNodeWithTag("export-size-720").assertDoesNotExist()
            onNodeWithText("Cancel").performClick(); waitForIdle()
            onNodeWithTag("export-go").assertDoesNotExist()
        }
    }

    @Test fun transitionsOnCutsWithKeysMarkersAndTheBin() = runDesktopComposeUiTest(1440, 900) {
        assumeTrue("ffmpeg not on PATH", ff != null)
        val dir = Files.createTempDirectory("ef-ui18").toFile()
        DesktopApp(dir, listen = false).use { app ->
            val id = app.workspace.createProject("Blend", com.editforge.core.model.Canvas.Landscape)
            val e = app.workspace.editor(id)
            val main = e.snapshot().mainTrack!!.id
            app.import(id, main, 0, video(dir, "Lake.mp4", "testsrc2", 4))
            app.import(id, main, 4_000_000, video(dir, "Hills.mp4", "smptebars", 3))
            setContent { EditForgeTheme(Outfit) { AppRoot(app, pickFiles = { emptyList() }, initialProject = id) } }
            waitForIdle()
            val tl = onNodeWithTag("timeline")
            val d = density.density
            fun x(us: Long) = us / 1_000_000f * 60f
            val rowY = (24 + e.snapshot().displayTracks.indexOfFirst { it.id == main } * 52 + 23) * d
            fun key(k: androidx.compose.ui.input.key.Key, ctrl: Boolean = false) = runOnIdle { shortcut(true, k, ctrl) }.also { waitForIdle() }
            fun lake() = e.snapshot().track(main)!!.clips.minBy { it.startUs }

            // Ctrl+T: a dissolve on the cut nearest the playhead (the only one, at 4 s), and its panel opens.
            assertTrue(key(androidx.compose.ui.input.key.Key.T, ctrl = true))
            assertEquals(Transition(TransitionKind.DISSOLVE, Transition.DEFAULT_US), lake().transition)
            onNodeWithText("Lake → Hills", substring = true).assertExists()
            // Another kind from the panel.
            onNodeWithTag("cut-BLACK").performClick(); waitForIdle()
            assertEquals(TransitionKind.BLACK, lake().transition?.kind)
            // Esc deselects; a click on the cut's marker selects it again.
            key(androidx.compose.ui.input.key.Key.Escape)
            onNodeWithText("Lake → Hills", substring = true).assertDoesNotExist()
            tl.performMouseInput { click(Offset(x(4_000_000), rowY)) }
            waitForIdle()
            onNodeWithText("Lake → Hills", substring = true).assertExists()
            // The Transitions tab of the left panel puts a slide on it.
            onNodeWithTag("bin-tab-Transitions").performClick(); waitForIdle()
            onNodeWithTag("trans-SLIDE").performClick(); waitForIdle()
            assertEquals(TransitionKind.SLIDE, lake().transition?.kind)
            // Del with the cut selected: back to a plain cut. Undo brings the slide back.
            key(androidx.compose.ui.input.key.Key.Delete)
            assertEquals(null, lake().transition)
            key(androidx.compose.ui.input.key.Key.Z, ctrl = true)
            assertEquals(TransitionKind.SLIDE, lake().transition?.kind)
            // A long dissolve, seen in the viewer halfway through.
            e.setTransition(lake().id, Transition(TransitionKind.DISSOLVE, 1_500_000))
            tl.performMouseInput { click(Offset(x(4_000_000) + 20, 10 * d)) }
            tl.performMouseInput { click(Offset(x(4_000_000), rowY)) }
            waitForIdle()
            waitUntil(timeoutMillis = 20_000) { app.engine!!.problem.value == null && runCatching { onNodeWithText("Duration 1.5 s").assertExists() }.isSuccess }
            Thread.sleep(2_500); waitForIdle()
            shot("desktop-transition", screen())
        }
    }

    @Test fun timelineAndMediaBinWithMouseAndKeys() = runDesktopComposeUiTest(1440, 900) {
        assumeTrue("ffmpeg not on PATH", ff != null)
        val dir = Files.createTempDirectory("ef-ui17").toFile()
        DesktopApp(dir, listen = false).use { app ->
            val id = app.workspace.createProject("Cuts", com.editforge.core.model.Canvas.Landscape)
            val e = app.workspace.editor(id)
            val main = e.snapshot().mainTrack!!.id
            app.import(id, main, 0, video(dir, "Lake.mp4", "testsrc2", 4))
            app.import(id, main, 4_000_000, video(dir, "Hills.mp4", "smptebars", 3))
            app.importMedia(id, video(dir, "Extra.mp4", "rgbtestsrc", 2)) // in the bin only
            setContent { EditForgeTheme(Outfit) { AppRoot(app, pickFiles = { emptyList() }, initialProject = id) } }
            waitForIdle()
            val tl = onNodeWithTag("timeline")
            val d = density.density
            val pxPerS = 60f // the timeline's starting zoom, from the left edge
            fun x(us: Long) = us / 1_000_000f * pxPerS
            fun rowY(trackId: String) = (24 + e.snapshot().displayTracks.indexOfFirst { it.id == trackId } * 52 + 23) * d
            fun key(k: androidx.compose.ui.input.key.Key, ctrl: Boolean = false, shift: Boolean = false) =
                runOnIdle { shortcut(true, k, ctrl, shift) }.also { waitForIdle() }
            fun mainClips() = e.snapshot().track(main)!!.clips.sortedBy { it.startUs }

            // Click the ruler at 2.5 s: the playhead goes there. S splits the clip under it.
            tl.performMouseInput { click(Offset(x(2_500_000), 10 * d)) }
            waitForIdle()
            assertTrue("S splits at the playhead", key(androidx.compose.ui.input.key.Key.S))
            assertEquals(listOf(0L, 2_500_000L, 4_000_000L), mainClips().map { it.startUs })
            // 15 frames on with the arrow key (3.0 s), then Q cuts what's before the playhead and closes the gap.
            repeat(15) { key(androidx.compose.ui.input.key.Key.DirectionRight) }
            assertTrue(key(androidx.compose.ui.input.key.Key.Q))
            assertEquals(listOf(0L, 2_500_000L, 3_500_000L), mainClips().map { it.startUs })
            assertEquals(1_000_000L, mainClips()[1].durationUs)
            // Down jumps to the next cut.
            key(androidx.compose.ui.input.key.Key.DirectionDown)
            // Drag the end of Hills (3.5 s + 3 s) left by one second: trimmed.
            val hills = mainClips()[2]
            tl.performMouseInput { moveTo(Offset(x(hills.endUs) - 3, rowY(main))); press(); repeat(6) { moveBy(Offset(-pxPerS / 6, 0f)) }; release() }
            waitForIdle()
            assertEquals(2_000_000.0, e.snapshot().clip(hills.id)!!.durationUs.toDouble(), 40_000.0)
            // Right-click a clip: its menu duplicates it.
            tl.performMouseInput { rightClick(Offset(x(1_000_000), rowY(main))) }
            waitForIdle()
            onNodeWithText("Duplicate").performClick()
            waitForIdle()
            assertEquals(4, mainClips().size)
            // Undo, then drag Extra from the bin onto the text track at about 1 s: it becomes a new layer there.
            key(androidx.compose.ui.input.key.Key.Z, ctrl = true)
            assertEquals(3, mainClips().size)
            val tile = onNodeWithTag("bin-Extra.mp4").fetchSemanticsNode().boundsInRoot
            val tlBox = tl.fetchSemanticsNode().boundsInRoot
            val text = e.snapshot().tracks.first { it.kind == TrackKind.TEXT }.id
            val target = Offset(tlBox.left + x(1_000_000), tlBox.top + rowY(text))
            // Coordinates relative to the timeline (a tooltip popup is a second root).
            tl.performMouseInput {
                val o = tlBox.topLeft
                val from = Offset(tile.center.x, tile.top + 20) - o
                moveTo(from); press()
                val steps = 20
                repeat(steps) { k -> moveTo(from + (target - o - from) * ((k + 1f) / steps)) }
            }
            waitForIdle()
            shot("desktop-bin-drag", screen())
            tl.performMouseInput { release() }
            waitForIdle()
            val extra = e.snapshot().tracks.filter { it.kind == TrackKind.OVERLAY }.flatMap { it.clips }.single { it.name == "Extra" }
            assertEquals(1_000_000.0, extra.startUs.toDouble(), 100_000.0)
            // Ctrl+= zooms in, Shift+Z fits the whole project.
            assertTrue(key(androidx.compose.ui.input.key.Key.Equals, ctrl = true))
            assertTrue(key(androidx.compose.ui.input.key.Key.Z, shift = true))
            key(androidx.compose.ui.input.key.Key.Escape)
            shot("desktop-editor-bin", screen())
        }
        dir.deleteRecursively()
    }
}
