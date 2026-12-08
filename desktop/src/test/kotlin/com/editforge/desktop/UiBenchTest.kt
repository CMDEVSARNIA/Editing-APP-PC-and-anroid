package com.editforge.desktop

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.runDesktopComposeUiTest
import com.editforge.core.Workspace
import com.editforge.core.model.Canvas
import com.editforge.core.model.MediaKind
import com.editforge.core.model.TrackKind
import com.editforge.core.sync.SyncHub
import com.editforge.ui.EditForgeTheme
import com.editforge.ui.EditorScreen
import org.junit.Assume.assumeTrue
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class UiBenchTest {
    @Test fun timelineScrub() = runDesktopComposeUiTest(1440, 900) {
        assumeTrue(System.getProperty("editforge.bench") == "true")
        val ws = Workspace("pc")
        val id = ws.createProject("Bench", Canvas.Landscape)
        val e = ws.editor(id)
        val m = e.addMedia("a.mp4", MediaKind.VIDEO, 600_000_000, 1920, 1080, "0".repeat(64), 1)
        val main = e.snapshot().mainTrack!!.id
        repeat(40) { e.addClip(main, it * 3_000_000L, 3_000_000, mediaId = m) }
        val over = e.addTrack(TrackKind.OVERLAY)
        repeat(20) { e.addClip(over, it * 6_000_000L, 2_000_000, mediaId = m) }
        val text = e.snapshot().tracks.first { it.kind == TrackKind.TEXT }.id
        var sel = ""
        repeat(20) { sel = e.addClip(text, it * 5_000_000L, 2_000_000, text = "Title $it") }
        val hub = SyncHub(ws, "pc", "PC")
        setContent { EditForgeTheme(Outfit) {
            EditorScreen(ws, id, hub, logoPainter(), onBack = {}, onImport = { _, _ -> }, engine = null, initialClip = sel,
                initialTab = com.editforge.ui.InspectorTab.EDIT)
        } }
        waitForIdle()
        fun run(): Double {
            val t0 = System.nanoTime()
            onRoot().performMouseInput {
                moveTo(Offset(900f, 640f)); press()
                repeat(120) { moveBy(Offset(-4f, 0f)); }
                release()
            }
            waitForIdle()
            onRoot().captureToImage()
            return (System.nanoTime() - t0) / 1e6 / 120
        }
        run()
        val r = (1..3).map { run() }
        println("BENCH scrub: ${r.map { "%.2f".format(it) }} ms per move")
    }

    @Test fun sceneFrameTimes() {
        assumeTrue(System.getProperty("editforge.bench") == "true")
        val ws = Workspace("pc")
        val id = ws.createProject("Bench", Canvas.Landscape)
        val e = ws.editor(id)
        val m = e.addMedia("a.mp4", MediaKind.VIDEO, 600_000_000, 1920, 1080, "0".repeat(64), 1)
        val main = e.snapshot().mainTrack!!.id
        repeat(40) { e.addClip(main, it * 3_000_000L, 3_000_000, mediaId = m) }
        val over = e.addTrack(TrackKind.OVERLAY)
        repeat(20) { e.addClip(over, it * 6_000_000L, 2_000_000, mediaId = m) }
        val text = e.snapshot().tracks.first { it.kind == TrackKind.TEXT }.id
        var sel = ""
        repeat(20) { sel = e.addClip(text, it * 5_000_000L, 2_000_000, text = "Title $it") }
        val hub = SyncHub(ws, "pc", "PC")
        val scene = androidx.compose.ui.ImageComposeScene(1440, 900, content = { EditForgeTheme(Outfit) {
            EditorScreen(ws, id, hub, logoPainter(), onBack = {}, onImport = { _, _ -> }, engine = null, initialClip = sel,
                initialTab = com.editforge.ui.InspectorTab.EDIT)
        } })
        var t = 0L
        fun frame() { t += 16_000_000; scene.render(t) }
        repeat(30) { frame() }
        // Drag on the timeline's empty ruler area (scrubbing), one move per frame.
        val times = mutableListOf<Double>()
        repeat(10) { round ->
            var x = 900f
            scene.sendPointerEvent(androidx.compose.ui.input.pointer.PointerEventType.Press, Offset(x, 655f))
            frame()
            repeat(150) {
                x -= 3f
                scene.sendPointerEvent(androidx.compose.ui.input.pointer.PointerEventType.Move, Offset(x, 655f))
                val t0 = System.nanoTime(); frame(); if (round > 3) times += (System.nanoTime() - t0) / 1e6
            }
            scene.sendPointerEvent(androidx.compose.ui.input.pointer.PointerEventType.Release, Offset(x, 655f))
            frame()
        }
        times.sort()
        // Mean too: total time spent, spikes included.
        println("BENCH scene frame while scrubbing: mean %.2f ms, median %.2f ms, p90 %.2f ms".format(times.average(), times[times.size / 2], times[times.size * 9 / 10]))
        scene.close()
    }
}
