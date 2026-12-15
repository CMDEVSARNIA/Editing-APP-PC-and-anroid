package com.editforge.desktop

import com.editforge.core.model.Canvas
import com.editforge.core.model.TrackKind
import com.editforge.desktop.media.DesktopMediaEngine
import com.editforge.desktop.media.Ffmpeg
import com.editforge.desktop.media.Whisper
import com.editforge.desktop.media.WhisperInstaller
import com.editforge.ui.ExportSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Auto captions end to end with a stand-in for whisper-cli (a script that checks what it's given and
 * answers like whisper.cpp), plus the installer's unpacking and the .srt saved with an export.
 */
class CaptionsPipelineTest {
    private val ff = Ffmpeg.locate()

    /** A whisper-cli lookalike: keeps a copy of the WAV and its arguments, reports progress, writes an .srt. */
    internal fun fakeWhisper(dir: File): Whisper {
        val cli = File(dir, "whisper-cli")
        cli.writeText("""
            |#!/bin/sh
            |echo "${'$'}@" > "${dir.path}/args.txt"
            |while [ ${'$'}# -gt 0 ]; do case "${'$'}1" in -f) wav="${'$'}2"; shift;; -of) of="${'$'}2"; shift;; esac; shift; done
            |cp "${'$'}wav" "${dir.path}/heard.wav"
            |echo "whisper_print_progress_callback: progress =  50%"
            |printf '1\n00:00:00,500 --> 00:00:01,800\nHello from the lake\n\n2\n00:00:02,000 --> 00:00:03,400\nSecond line\n' > "${'$'}of.srt"
            |""".trimMargin())
        cli.setExecutable(true)
        val model = File(dir, Whisper.MODEL).apply { writeBytes(ByteArray(2_000_000)) }
        return Whisper(cli, model)
    }

    private fun video(dir: File): File {
        val out = File(dir, "Talk.mp4")
        ff!!.run(ff.ffmpeg, listOf("-hide_banner", "-loglevel", "error", "-y", "-f", "lavfi", "-i", "testsrc2=s=320x180:r=30:d=4",
            "-f", "lavfi", "-i", "sine=frequency=300:sample_rate=48000:duration=4",
            "-c:v", "mpeg4", "-pix_fmt", "yuv420p", "-c:a", "aac", "-shortest", out.path))
        return out
    }

    @Test fun speechBecomesACaptionsTrackAndExportsAsSrt() {
        assumeTrue("ffmpeg not on PATH", ff != null)
        assumeTrue("needs a POSIX shell", !Whisper.windows)
        val dir = Files.createTempDirectory("ef-capt").toFile()
        val out = File(dir, "out")
        DesktopApp(File(dir, "app"), listen = false).use { app ->
            val id = app.workspace.createProject("Talk", Canvas.Landscape)
            val e = app.workspace.editor(id)
            app.import(id, e.snapshot().mainTrack!!.id, 0, video(dir))
            val engine = DesktopMediaEngine(ff!!, app.media, out)
            val fake = fakeWhisper(File(dir, "whisper").apply { mkdirs() })
            val tool = DesktopCaptions(File(dir, "whisper"), { engine }, locate = { fake })
            assertEquals(0, tool.downloadMb)
            var got: List<com.editforge.core.model.Cue>? = null
            tool.start(e.snapshot()) { got = it; e.addCaptions(it) }
            val end = System.currentTimeMillis() + 60_000
            while (tool.job.value?.running != false) { check(System.currentTimeMillis() < end) { "timed out" }; Thread.sleep(50) }
            assertEquals(null, tool.job.value!!.error)
            assertEquals(2, tool.job.value!!.added)
            assertEquals(listOf("Hello from the lake", "Second line"), got!!.map { it.text })
            // whisper got a 16 kHz mono WAV of the project's sound, about as long as the project.
            val heard = ff.probe(File(fake.cli.parentFile, "heard.wav"))
            assertTrue(heard.hasAudio); assertTrue("length ${heard.durationUs}", heard.durationUs in 3_800_000..4_300_000)
            val header = File(fake.cli.parentFile, "heard.wav").readBytes()
            val channels = (header[22].toInt() and 255); val rate = (header[24].toInt() and 255) or ((header[25].toInt() and 255) shl 8)
            assertEquals(1 to 16_000, channels to rate)
            assertTrue(File(fake.cli.parentFile, "args.txt").readText().contains("-osrt"))
            val captions = e.snapshot().tracks.single { it.kind == TrackKind.TEXT && it.name == "Captions" }
            assertEquals(listOf(500_000L, 2_000_000L), captions.clips.map { it.startUs })

            // Exported with "also save the captions": an .srt next to the video, same timings.
            engine.startExport(e.snapshot(), ExportSettings(shortSide = 180, subtitles = true))
            val until = System.currentTimeMillis() + 120_000
            while (engine.export.value?.running != false) { check(System.currentTimeMillis() < until) { "export timed out" }; Thread.sleep(100) }
            val video = File(engine.export.value!!.outputPath!!)
            val srt = File(video.parentFile, video.nameWithoutExtension + ".srt")
            assertTrue(srt.readText(), srt.readText().startsWith("1\n00:00:00,500 --> 00:00:01,800\nHello from the lake"))
            engine.close()
        }
        dir.deleteRecursively()
    }

    @Test fun theInstallerKeepsTheProgramAndItsLibraries() {
        val dir = Files.createTempDirectory("ef-wzip").toFile()
        val zip = File(dir, "w.zip")
        ZipOutputStream(zip.outputStream()).use { z ->
            for (n in listOf("Release/whisper-cli.exe", "Release/whisper.dll", "Release/ggml-cpu.dll", "Release/whisper-bench.exe", "README.md")) {
                z.putNextEntry(ZipEntry(n)); z.write(n.toByteArray()); z.closeEntry()
            }
        }
        val into = File(dir, "whisper")
        WhisperInstaller.extract(zip, into)
        assertEquals(listOf("ggml-cpu.dll", "whisper-cli.exe", "whisper.dll"), into.list()!!.sorted())
        dir.deleteRecursively()
    }
}
