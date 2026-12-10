package com.editforge.android

import android.net.Uri
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.editforge.core.model.Canvas
import com.editforge.core.model.MediaKind
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.Collections

/**
 * The phone's import → timeline → preview path, run for real on the JVM: picking a file must never
 * crash the app, whatever the preview pipeline thinks of it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ImportPreviewTest {
    private val app: EditForgeApp = ApplicationProvider.getApplicationContext()

    private fun resource(name: String): Uri {
        val f = File(app.cacheDir, name)
        javaClass.classLoader!!.getResourceAsStream(name)!!.use { input -> f.outputStream().use { input.copyTo(it) } }
        return Uri.fromFile(f)
    }

    private fun settle() {
        repeat(20) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(50) }
    }

    /** 0.9.6 crashed on a Samsung when the editor closed: the preview let go of its view the wrong way. */
    @Test fun closingThePreviewLetsGoOfItsViewWithoutCrashing() {
        val engine = AndroidMediaEngine(app, app.media)
        val first = android.view.SurfaceView(app); val second = android.view.SurfaceView(app)
        engine.attach(first)
        engine.detach(first)
        // A rebuilt screen attaches its new view before the old one is disposed.
        engine.attach(first); engine.attach(second)
        engine.detach(first)
        engine.detach(second)
        engine.detach(second) // twice is harmless
        settle()
    }

    @Test fun importingVideoPicturesAndSilentClipsThenPreviewingDoesNotCrash() = runBlocking {
        val crashes = Collections.synchronizedList(mutableListOf<Throwable>())
        val before = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, e -> crashes += e }
        try {
            val id = app.workspace.createProject("Phone", Canvas.Vertical)
            val e = app.workspace.editor(id)
            val importer = MediaImporter(app.contentResolver, app.media)
            val main = e.snapshot().mainTrack!!.id
            // Robolectric's clock never moves, so Media3 can't finish releasing a player it replaces:
            // each step gets a fresh engine, as a phone would after its own (real-time) release.
            fun engine() = AndroidMediaEngine(app, app.media)
            var at = 0L
            for (name in listOf("clip.mp4", "pic.png", "silent.mp4")) {
                val got = importer.import(e, resource(name))!!
                e.addClip(e.laneForImport(main, got.kind, at, at + got.durationUs), at, got.durationUs, mediaId = got.mediaId, name = got.name)
                at += got.durationUs
                // What the editor does after every import: show the frame at the playhead.
                engine().seek(e.snapshot(), 0)
                settle()
            }
            assertEquals(listOf(MediaKind.VIDEO, MediaKind.IMAGE, MediaKind.VIDEO), e.snapshot().media.map { it.kind })
            val pic = e.snapshot().media.first { it.kind == MediaKind.IMAGE }
            assertEquals(200 to 100, pic.width to pic.height)
            // An overlay at 1 s (its sound starts after a gap), and audio-only, then play and seek around.
            val overlay = importer.import(e, resource("clip.mp4"))!!
            e.addClip(e.laneForImport(com.editforge.core.model.Editor.NEW_LAYER, overlay.kind, 1_000_000, 3_000_000), 1_000_000, 2_000_000, mediaId = overlay.mediaId)
            engine().seek(e.snapshot(), 1_500_000); settle()
            engine().apply { play(e.snapshot(), 0); settle(); pause() }; settle()
            // Filters, effects and text on top, as the editor would preview them.
            val first = e.snapshot().mainTrack!!.clips.first().id
            e.setLook(first, com.editforge.core.model.Look(com.editforge.core.model.FilterPreset.VIVID, adjust = com.editforge.core.model.Adjust(vignette = 0.5))
                .withEffect(com.editforge.core.model.EffectKind.BLUR, 0.3))
            e.addClip(e.laneFor(com.editforge.core.model.TrackKind.TEXT, 0, 2_000_000), 0, 2_000_000, text = "Hello")
            engine().seek(e.snapshot(), 500_000); settle()
            assertTrue("crashed: ${crashes.joinToString { it.stackTraceToString().take(1500) }}", crashes.isEmpty())
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(before)
        }
    }
}
