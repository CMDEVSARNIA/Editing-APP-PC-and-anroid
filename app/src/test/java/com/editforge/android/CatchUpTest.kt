package com.editforge.android

import android.net.Uri
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.test.core.app.ApplicationProvider
import com.editforge.core.model.Canvas
import com.editforge.core.model.ClipSpan
import com.editforge.core.model.EffectKind
import com.editforge.core.model.FilterPreset
import com.editforge.core.model.Look
import com.editforge.core.model.Transition
import com.editforge.core.model.TransitionKind
import com.editforge.core.model.Transitions
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Collections

/**
 * The phone catch-up (transitions, moving effects, the Effects track, sound ramps) as the phone builds
 * it into Media3. Robolectric fakes the GPU and decoders, so this checks the structure and that
 * nothing throws; the shaders themselves were checked in WebGL against FFmpeg's output.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CatchUpTest {
    private val app: EditForgeApp = ApplicationProvider.getApplicationContext()

    private fun resource(name: String): Uri {
        val f = File(app.cacheDir, name)
        javaClass.classLoader!!.getResourceAsStream(name)!!.use { input -> f.outputStream().use { input.copyTo(it) } }
        return Uri.fromFile(f)
    }

    private fun settle() { repeat(20) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(50) } }

    @Test fun transitionsEffectsAndFadesBuildIntoLanesAndPlay() = runBlocking {
        val crashes = Collections.synchronizedList(mutableListOf<Throwable>())
        val before = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, e -> crashes += e }
        try {
            val id = app.workspace.createProject("Catch-up", Canvas.Landscape)
            val e = app.workspace.editor(id)
            val importer = MediaImporter(app.contentResolver, app.media)
            val main = e.snapshot().mainTrack!!.id
            val video = importer.import(e, resource("clip.mp4"))!! // 2 s, with sound
            val pic = importer.import(e, resource("pic.png"))!!
            val a = e.addClip(main, 0, 2_000_000, mediaId = video.mediaId)
            val b = e.addClip(main, 2_000_000, 2_000_000, mediaId = video.mediaId)
            val c = e.addClip(main, 4_000_000, 2_000_000, mediaId = pic.mediaId)
            e.setTransition(a, Transition(TransitionKind.DISSOLVE, 1_000_000))
            e.setTransition(b, Transition(TransitionKind.SLIDE, 1_000_000))
            e.setLook(a, Look.NONE.withEffect(EffectKind.SHAKE, 0.5))
            e.setAudioFades(a, 500_000, 0)
            // An Effects-track clip over 1–4 s carrying a moving effect and a colour filter.
            val fx = e.addEffect(EffectKind.GLITCH, 1_000_000)
            e.setLook(fx, e.snapshot().clip(fx)!!.look.copy(filter = FilterPreset.VIVID))
            val p = e.snapshot()

            val engine = AndroidMediaEngine(app, app.media)
            val comp = engine.composition(p, 640, 360)!!
            val videoSeqs = comp.sequences.filter { C.TRACK_TYPE_VIDEO in it.trackTypes }
            val audioSeqs = comp.sequences.filter { C.TRACK_TYPE_AUDIO in it.trackTypes }
            // A dissolves into B and B slides into C: B plays alongside both, so the main track takes two lanes.
            val lanes = Transitions.lanes(Transitions.spans(p).let { s -> listOf(s[a]!!, s[b]!!, s[c]!!) })
            assertEquals(mapOf(a to 0, b to 1, c to 0), lanes)
            assertEquals(2, videoSeqs.size)
            // Every picture item carries the Effects track's colour (a LUT that switches itself on) — gaps included.
            val items = videoSeqs.flatMap { it.editedMediaItems }
            assertTrue(items.all { item -> item.effects.videoEffects.any { it is GatedLut } || item.mediaItem.localConfiguration!!.uri.toString().contains("clear") })
            // Real footage only for sound (held frames are silent): A then B, one after the other, one lane.
            // (Robolectric's fake decoder reports its own length for the file: with footage to spare after
            // A's end, A's sound runs on under B's and needs a second lane.)
            val spans = Transitions.spans(p)
            val aEnd = spans[a]!!.let { it.endUs - it.tailHoldUs }; val bStart = spans[b]!!.let { it.startUs + it.headHoldUs }
            assertEquals("media ${p.media.map { it.durationUs }}", if (aEnd > bStart) 2 else 1, audioSeqs.size)
            val sound = audioSeqs.flatMap { it.editedMediaItems }.filter { it.durationUs != C.TIME_UNSET && it.mediaItem.localConfiguration != null }
            assertEquals(2, sound.size)
            assertTrue("A fades in and cross-fades out, B cross-fades in and out", sound.all { s -> s.effects.audioProcessors.any { it is GainProcessor } })

            // Media3 accepts it: preview at the dissolve, play, and the viewer shows no problem.
            // Robolectric's fake GL can't run the frames (the phone does that), but Media3 must take the
            // composition as it is (no "can't show this" from setComposition) and get a player with a
            // video graph for several inputs: the default takes one and failed every multi-layer preview.
            fun rejected() = engine.problem.value?.startsWith("Preview can't show this") == true
            engine.seek(p, 1_800_000); settle()
            assertTrue(engine.problem.value.toString(), !rejected())
            engine.play(p, 1_000_000); settle(); engine.pause(); settle()
            assertTrue(engine.problem.value.toString(), !rejected())
            // The full preview must be on the multi-input graph. Once the fake GL fails it, the engine falls
            // back to the main track on the one-input graph, which logs the warning for its audio lanes: fine.
            val logs = org.robolectric.shadows.ShadowLog.getLogs()
            val firstFailure = logs.indexOfFirst { it.msg == "Preview failed" }.let { if (it < 0) logs.size else it }
            val early = logs.take(firstFailure).filter { it.msg?.contains("single input video graph") == true }
            assertTrue("full preview runs on a single-input graph", early.isEmpty())
            if (firstFailure < logs.size) {
                // Robolectric's GL fails the retry too, so it ends on "Preview stopped" with a report of
                // the main-track attempt; on a phone the retry plays.
                val tried = engine.problem.value?.startsWith("Full preview failed") == true ||
                    engine.report.value?.contains("main track only") == true
                assertTrue("a failed full preview falls back to the main track: ${engine.problem.value}", tried)
                assertTrue("and leaves a report to share", engine.report.value?.contains("graph") == true)
            }
            assertTrue("crashed: ${crashes.joinToString { it.stackTraceToString().take(1500) }}", crashes.isEmpty())
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(before)
        }
    }

    /** The sound ramp follows timeline time from where Media3 says playback starts in the item. */
    @Test fun everyEffectBuildsInTheWindowsOrder() {
        // Each effect is one or more shader steps; the second batch sits after grain, the moving ones
        // after that, bars last, as the Windows renderer chains them.
        fun steps(k: EffectKind) = lookEffects(Look().withEffect(k, k.defaultAmount)).size
        // Overlays (snow…) aren't part of a look: they're their own layer (see the overlay test). Person
        // effects run on the footage itself, before the look (see the person test).
        for (k in EffectKind.entries) assertTrue("${k.label} builds", if (k.overlay || k.person) steps(k) == 0 else steps(k) >= 1)
        val all = EffectKind.entries.fold(Look()) { acc, k -> acc.withEffect(k, k.defaultAmount) }
        val fx = lookEffects(all)
        assertEquals(EffectKind.entries.sumOf { steps(it) }, fx.size)
        // Gated (an Effects-track clip) they build the same.
        assertEquals(fx.size, lookEffects(all, 0, 0L..1_000_000L).size)
    }

    @Test fun personEffectsJoinOnceThePersonIsFound() = runBlocking {
        val id = app.workspace.createProject("People", Canvas.Landscape)
        val e = app.workspace.editor(id)
        val pic = MediaImporter(app.contentResolver, app.media).import(e, resource("pic.png"))!!
        val clip = e.addClip(e.snapshot().mainTrack!!.id, 0, 2_000_000, mediaId = pic.mediaId)
        e.setLook(clip, Look().withEffect(EffectKind.CUTOUT, 1.0))
        val engine = AndroidMediaEngine(app, app.media)
        try {
            fun personSteps() = engine.composition(e.snapshot(), 640, 360)!!.sequences
                .flatMap { it.editedMediaItems }.flatMap { it.effects.videoEffects }.count { it is PersonEffect }
            assertEquals("not found yet: drawn without", 0, personSteps())
            engine.people.await(e.snapshot())
            assertTrue("masks made from the picture", engine.people.masks(e.snapshot().media.first()) != null)
            assertEquals("found: the clip gets its person step", 1, personSteps())
        } finally {
            engine.release()
        }
    }

    @Test fun overlaysAreTheirOwnLayerAboveThePicture() = runBlocking {
        val id = app.workspace.createProject("Overlays", Canvas.Landscape)
        val e = app.workspace.editor(id)
        val pic = MediaImporter(app.contentResolver, app.media).import(e, resource("pic.png"))!!
        e.addClip(e.snapshot().mainTrack!!.id, 0, 4_000_000, mediaId = pic.mediaId)
        val engine = AndroidMediaEngine(app, app.media)
        try {
            val plain = engine.composition(e.snapshot(), 640, 360)!!.sequences.count { C.TRACK_TYPE_VIDEO in it.trackTypes }
            e.addEffect(EffectKind.SNOW, 0)
            e.addEffect(EffectKind.ECHO, 1_000_000)
            val c = engine.composition(e.snapshot(), 640, 360)!!
            val video = c.sequences.filter { C.TRACK_TYPE_VIDEO in it.trackTypes }
            assertEquals("one more layer, for the snow", plain + 1, video.size)
            // On top (first), a single transparent item the length of the project, with the snow on it.
            val top = video.first().editedMediaItems.single()
            assertEquals(e.snapshot().durationUs, top.durationUs)
            assertEquals(1, top.effects.videoEffects.count { it is ShaderEffect })
            // The echo is part of the picture's own effects.
            assertTrue(video.drop(1).flatMap { it.editedMediaItems }.any { item -> item.effects.videoEffects.any { it is EchoEffect } })
        } finally {
            engine.release()
        }
    }

    @Test fun gainProcessorRampsOnTheTimelineClock() {
        val clip = com.editforge.core.model.Clip("a", "t", null, "A", startUs = 0, inUs = 0, durationUs = 2_000_000, speed = 1.0, volume = 1.0, text = null, fadeInUs = 1_000_000)
        val g = GainProcessor(ClipSpan.plain(clip), itemStartUs = 0)
        assertTrue(g.needed)
        g.configure(AudioProcessor.AudioFormat(48_000, 1, C.ENCODING_PCM_16BIT))
        fun levelAt(offsetUs: Long): Int {
            g.flush(AudioProcessor.StreamMetadata(offsetUs))
            val inBuf = ByteBuffer.allocateDirect(2).order(ByteOrder.nativeOrder()).putShort(10_000).also { it.flip() }
            g.queueInput(inBuf)
            return g.output.order(ByteOrder.nativeOrder()).short.toInt()
        }
        assertEquals(0, levelAt(0))
        assertEquals(2_500, levelAt(250_000))
        assertEquals(10_000, levelAt(1_500_000))
        val plain = GainProcessor(ClipSpan.plain(clip.copy(fadeInUs = 0)), 0)
        assertTrue(!plain.needed)
    }
}
