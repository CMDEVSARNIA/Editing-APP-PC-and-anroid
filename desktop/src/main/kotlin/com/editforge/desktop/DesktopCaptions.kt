package com.editforge.desktop

import com.editforge.core.model.Cue
import com.editforge.core.model.Project
import com.editforge.desktop.media.DesktopMediaEngine
import com.editforge.desktop.media.Whisper
import com.editforge.desktop.media.WhisperInstaller
import com.editforge.ui.AutoCaptions
import com.editforge.ui.CaptionJob
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.nio.file.Files

/**
 * Auto captions on Windows: the project's sound mixed to a WAV by FFmpeg, then whisper.cpp. The
 * program and model are fetched the first time (into [dir]).
 */
class DesktopCaptions(
    private val dir: File,
    private val engine: () -> DesktopMediaEngine?,
    private val locate: () -> Whisper? = { Whisper.locate(dir) },
    private val install: ((Float) -> Unit) -> Whisper = { p -> WhisperInstaller.install(dir, p) },
) : AutoCaptions {
    private val _job = MutableStateFlow<CaptionJob?>(null)
    override val job: StateFlow<CaptionJob?> = _job
    override val downloadMb: Int get() = if (locate() == null) Whisper.DOWNLOAD_MB else 0
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var running: Job? = null
    @Volatile private var whisper: Whisper? = null

    override fun start(project: Project, onCues: (List<Cue>) -> Unit) {
        if (_job.value?.running == true) return
        val e = engine() ?: run { _job.value = CaptionJob(0f, "", error = "FFmpeg is needed first.", running = false); return }
        _job.value = CaptionJob(0f, "Getting ready")
        running = scope.launch {
            val work = Files.createTempDirectory("ef-captions").toFile()
            try {
                val w = locate() ?: install { p -> _job.value = CaptionJob(p * 0.3f, "Downloading the speech model") }
                whisper = w
                _job.value = CaptionJob(0.3f, "Mixing the sound")
                val wav = File(work, "sound.wav")
                e.mixWav(project, wav)
                _job.value = CaptionJob(0.35f, "Listening")
                val cues = w.transcribe(wav, work) { p -> _job.value = CaptionJob(0.35f + p * 0.6f, "Listening") }
                    .map { it.copy(endUs = it.endUs.coerceAtMost(project.durationUs)) }.filter { it.endUs > it.startUs }
                if (cues.isNotEmpty()) onCues(cues)
                _job.value = CaptionJob(1f, "Done", running = false, added = cues.size)
            } catch (x: InterruptedException) {
                _job.value = null
            } catch (x: Exception) {
                _job.value = if (_job.value == null) null else CaptionJob(0f, "", error = x.message ?: x.javaClass.simpleName, running = false)
            } finally {
                whisper = null
                work.deleteRecursively()
            }
        }
    }

    override fun cancel() {
        _job.value = null
        whisper?.cancel()
        running?.cancel()
    }

    override fun dismiss() { _job.value = null }
}
