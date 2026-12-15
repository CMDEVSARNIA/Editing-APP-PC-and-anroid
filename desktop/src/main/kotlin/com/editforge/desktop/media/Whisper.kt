package com.editforge.desktop.media

import com.editforge.core.model.Cue
import com.editforge.core.model.Subtitles
import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.zip.ZipFile

/**
 * Speech to text on this PC with whisper.cpp (MIT) and OpenAI's Whisper "base" model (MIT): nothing
 * leaves the computer. Both are downloaded once, on request, into EditForge's own folder.
 */
class Whisper(val cli: File, val model: File) {
    /**
     * Captions for a 16 kHz mono WAV. [progress] gets 0–1 as whisper reports it. Language is detected
     * (or [language], e.g. "en"). Lines are kept short enough to read as captions.
     */
    fun transcribe(wav: File, work: File, language: String = "auto", progress: (Float) -> Unit = {}): List<Cue> {
        work.mkdirs()
        val base = File(work, "captions")
        File(base.path + ".srt").delete()
        val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, 8)
        val p = ProcessBuilder(listOf(cli.path, "-m", model.path, "-f", wav.path, "-l", language, "-t", "$threads",
            "-ml", "42", "-sow", "-osrt", "-of", base.path, "-pp", "-np"))
            .directory(work).redirectErrorStream(true).start()
        current = p
        val tail = ArrayDeque<String>()
        try {
            p.inputStream.bufferedReader().forEachLine { line ->
                PROGRESS.find(line)?.let { progress(it.groupValues[1].toInt() / 100f) }
                tail.addLast(line); if (tail.size > 5) tail.removeFirst()
            }
            val code = p.waitFor()
            if (cancelled) throw InterruptedException("Cancelled")
            val srt = File(base.path + ".srt")
            check(code == 0 && srt.isFile) { "Speech recognition failed: " + tail.lastOrNull { it.isNotBlank() }.orEmpty() }
            return Subtitles.parse(srt.readText())
        } finally {
            current = null
            p.destroyForcibly()
        }
    }

    @Volatile private var current: Process? = null
    @Volatile private var cancelled = false
    fun cancel() { cancelled = true; current?.destroyForcibly() }

    companion object {
        private val PROGRESS = Regex("""progress\s*=\s*(\d+)%""")
        val windows: Boolean = System.getProperty("os.name").orEmpty().startsWith("Windows", true)
        const val MODEL = "ggml-base.bin"
        /** Roughly how much the first use downloads (model plus program), for asking first. */
        const val DOWNLOAD_MB = 150

        /** whisper.cpp's program and the model in [dir], or a whisper-cli on PATH with the model in [dir]. */
        fun locate(dir: File): Whisper? {
            val model = File(dir, MODEL).takeIf { it.isFile && it.length() > 1_000_000 } ?: return null
            val names = if (windows) listOf("whisper-cli.exe", "main.exe") else listOf("whisper-cli")
            val cli = names.map { File(dir, it) }.firstOrNull { it.canExecute() }
                ?: System.getenv("PATH").orEmpty().split(File.pathSeparator).flatMap { d -> names.map { File(d, it) } }.firstOrNull { it.canExecute() }
                ?: return null
            return Whisper(cli, model)
        }
    }
}

/**
 * Gets whisper.cpp's Windows build (ggml-org/whisper.cpp releases, CPU, 64-bit) and the base model
 * (Hugging Face, ggerganov/whisper.cpp) into [into]. Windows only: elsewhere whisper-cli comes from
 * the system and only the model is fetched.
 */
object WhisperInstaller {
    private const val RELEASE = "https://github.com/ggml-org/whisper.cpp/releases/latest/download/whisper-bin-x64.zip"
    private const val MODEL_URL = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/" + Whisper.MODEL

    /** Copies the program (whisper-cli.exe, or main.exe in old builds) and its DLLs out of the zip, flat. */
    fun extract(zip: File, into: File) {
        into.mkdirs()
        var cli = false
        ZipFile(zip).use { z ->
            for (e in z.entries()) {
                if (e.isDirectory) continue
                val name = e.name.substringAfterLast('/')
                val keep = name.endsWith(".dll", true) || name.equals("whisper-cli.exe", true) || name.equals("main.exe", true) ||
                    name.startsWith("LICENSE", true)
                if (!keep) continue
                val tmp = File(into, "$name.part")
                z.getInputStream(e).use { input -> tmp.outputStream().use { input.copyTo(it) } }
                File(into, name).delete(); tmp.renameTo(File(into, name))
                if (name.endsWith(".exe", true)) cli = true
            }
        }
        check(cli) { "The download didn't contain whisper-cli.exe" }
    }

    fun install(into: File, progress: (Float) -> Unit): Whisper {
        into.mkdirs()
        val http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.ALWAYS).connectTimeout(Duration.ofSeconds(20)).build()
        fun fetch(url: String, to: File, from: Float, span: Float) {
            val r = http.send(HttpRequest.newBuilder(URI(url)).header("User-Agent", "EditForge").timeout(Duration.ofMinutes(20)).GET().build(),
                HttpResponse.BodyHandlers.ofInputStream())
            check(r.statusCode() == 200) { "Download failed (${r.statusCode()})" }
            val total = r.headers().firstValueAsLong("Content-Length").orElse(-1)
            val part = File(to.path + ".part")
            r.body().use { input ->
                part.outputStream().use { out ->
                    val buf = ByteArray(1 shl 16)
                    var done = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n); done += n
                        if (total > 0) progress(from + span * done / total)
                    }
                }
            }
            to.delete(); check(part.renameTo(to)) { "Couldn't save $to" }
        }
        if (Whisper.windows && listOf("whisper-cli.exe", "main.exe").none { File(into, it).isFile }) {
            val zip = File(into, "whisper-download.zip")
            try { fetch(RELEASE, zip, 0f, 0.1f); extract(zip, into) } finally { zip.delete() }
        }
        val model = File(into, Whisper.MODEL)
        if (!model.isFile || model.length() < 1_000_000) fetch(MODEL_URL, model, 0.1f, 0.9f)
        progress(1f)
        return Whisper.locate(into) ?: error("Speech recognition was downloaded but can't be started from $into")
    }
}
