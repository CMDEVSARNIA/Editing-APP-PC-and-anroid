package com.editforge.desktop

import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.runDesktopComposeUiTest
import com.editforge.core.Workspace
import com.editforge.core.model.TrackKind
import com.editforge.ui.EditForgeTheme
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.nio.file.Files
import javax.imageio.ImageIO

/**
 * Renders the real screens with a demo project. -Peditforge.shots=<dir> saves PNGs of them.
 * Also checks that an edit made by a "phone" over the sync hub shows up in the PC's editor.
 */
@OptIn(ExperimentalTestApi::class)
class DesktopUiTest {
    private val shots = System.getProperty("editforge.shots")?.let { File(it).apply { mkdirs() } }

    private fun demo(app: DesktopApp): String {
        val id = app.workspace.createProject("Cottage trip 2026")
        val e = app.workspace.editor(id)
        val p = e.snapshot()
        val main = p.tracks.first { it.kind == TrackKind.VIDEO }.id
        val text = p.tracks.first { it.kind == TrackKind.TEXT }.id
        val audio = p.tracks.first { it.kind == TrackKind.AUDIO }.id
        val overlay = e.addTrack(TrackKind.OVERLAY)
        var t = 0L
        listOf("Dock jump" to 5_000_000L, "Beach" to 12_000_000L, "Campfire" to 9_000_000L).forEach { (n, d) ->
            e.addClip(main, t, d, name = n); t += d
        }
        e.splitClip(e.snapshot().tracks.first { it.id == main }.clips[1].id, 11_000_000)
        e.addClip(text, 3_000_000, 6_000_000, name = "Title", text = "first swim of the summer")
        e.addClip(overlay, 14_000_000, 4_000_000, name = "Sticker · sun")
        e.addClip(audio, 0, 25_000_000, name = "Lake song")
        return id
    }

    private fun shot(name: String, img: java.awt.image.BufferedImage) { shots?.let { ImageIO.write(img, "png", File(it, "$name.png")) } }

    @Test fun homeAndEditorRender() = runDesktopComposeUiTest(1440, 900) {
        val dir = Files.createTempDirectory("ef-ui").toFile()
        DesktopApp(dir, listen = false).use { app ->
            val id = demo(app)
            setContent { EditForgeTheme(Outfit) { AppRoot(app, pickFiles = { emptyList() }) } }
            onNodeWithText("Cottage trip 2026").assertExists()
            onNodeWithText("Pairing code").assertExists()
            shot("desktop-home", onRoot().captureToImage().toAwtImage())
        }
        dir.deleteRecursively()
    }

    @Test fun editorShowsPhoneEditsLive() = runDesktopComposeUiTest(1440, 900) {
        val dir = Files.createTempDirectory("ef-ui2").toFile()
        DesktopApp(dir, listen = false).use { app ->
            val id = demo(app)
            val port = app.hub.listen(0)
            val phone = Workspace("phone")
            com.editforge.core.sync.SyncHub(phone, "Pixel 9", app.pairCode).use { ph ->
                ph.connect("127.0.0.1", port)
                waitUntil(timeoutMillis = 5_000) { phone.projectIds().contains(id) && app.hub.peers.value.isNotEmpty() }
                setContent { EditForgeTheme(Outfit) { AppRoot(app, pickFiles = { emptyList() }, initialProject = id) } }
                waitUntil(timeoutMillis = 5_000) { phone.editor(id).snapshot().tracks.sumOf { it.clips.size } == 7 }
                phone.editor(id).rename("Cottage trip (from phone)")
                waitUntil(timeoutMillis = 5_000) { app.workspace.editor(id).snapshot().name == "Cottage trip (from phone)" }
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
            val id = demo(app)
            setContent { EditForgeTheme(Outfit) { AppRoot(app, pickFiles = { emptyList() }, initialProject = id) } }
            onNodeWithText("Split").assertExists()
            shot("phone-editor", onRoot().captureToImage().toAwtImage())
        }
        dir.deleteRecursively()
    }
}
