package com.editforge.desktop.media

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.layout.ContentScale
import com.editforge.core.media.MediaStore
import com.editforge.core.model.Media
import com.editforge.core.model.MediaKind
import kotlin.math.roundToInt
import com.editforge.core.model.EffectKind
import com.editforge.core.model.FxMath
import com.editforge.core.model.Project
import com.editforge.core.tracking.FrameSource
import com.editforge.core.tracking.GrayFrame
import com.editforge.ui.averageRgb
import com.editforge.ui.ExportState
import com.editforge.ui.ExportSettings
import com.editforge.ui.MediaEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import com.editforge.ui.LayerSplit
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import com.editforge.core.person.PersonCache
import com.editforge.core.person.PersonFrames
import com.editforge.core.person.PersonMasks
import com.editforge.core.person.Segmenter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.nio.file.Files
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.SourceDataLine

/**
 * Windows preview and export, all through [RenderGraph]: a paused seek renders one frame of the
 * real composite; playback streams the composite at preview size with its audio mix, video
 * following the audio clock; export renders the same graph at full size to MP4.
 */
class DesktopMediaEngine(
    private val ff: Ffmpeg,
    private val media: MediaStore,
    private val exportDir: File,
    /** Where found-person masks are kept between runs (null: a temporary folder). */
    peopleDir: File? = null,
) : MediaEngine {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val work: File = Files.createTempDirectory("editforge-render").toFile().apply { deleteOnExit() }
    /** Person masks for person effects, found with FFmpeg-decoded frames. */
    internal val people = PersonCache(peopleDir ?: File(work, "people"), scope) { m -> personFrames(m) }
    override val personProgress: StateFlow<Map<String, Float>> get() = people.progress
    override val personEffects = true
    /** Every text font next to the graphs (drawtext names them relatively); the default one is [font]. */
    private val font: File = run {
        for (f in com.editforge.core.model.TextFont.entries) File(work, f.file).outputStream().use { o ->
            DesktopMediaEngine::class.java.classLoader.getResourceAsStream("fonts/${f.file}")!!.use { it.copyTo(o) }
        }
        File(work, com.editforge.core.model.TextFont.CLEAN.file)
    }

    private val frame = MutableStateFlow<ImageBitmap?>(null)
    private val _playing = MutableStateFlow(false)
    override val playing: StateFlow<Boolean> = _playing.asStateFlow()
    private val _position = MutableStateFlow(0L)
    override val position: StateFlow<Long> = _position.asStateFlow()
    private val _export = MutableStateFlow<ExportState?>(null)
    override val export: StateFlow<ExportState?> = _export.asStateFlow()
    override val drawsText = true
    override val transitions = true
    override val movingEffects = true
    private val _problem = MutableStateFlow<String?>(null)
    override val problem: StateFlow<String?> = _problem.asStateFlow()
    private val _frameProject = MutableStateFlow<Project?>(null)
    override val frameProject: StateFlow<Project?> = _frameProject.asStateFlow()

    private class Seek(val project: Project, val timeUs: Long, val rough: Boolean)
    private val seeks = Channel<Seek>(Channel.CONFLATED)
    @Volatile private var lastSeek: Seek? = null
    private var playJob: Job? = null
    private var exportProcess: Process? = null

    init {
        // Masks just found: draw the paused frame again, now with its person effects.
        scope.launch { people.version.collect { v -> if (v > 0 && !_playing.value) lastSeek?.let { seeks.trySend(Seek(it.project, it.timeUs, false)) } } }
        scope.launch {
            for (s in seeks) {
                val p = s.project
                // A frame that can't be rendered says why, instead of leaving the old picture up as if it were current.
                runCatching { renderFrame(p, s.timeUs, s.rough) }
                    .onSuccess { frame.value = it; _frameProject.value = p; if (_problem.value?.startsWith(PREVIEW) == true) _problem.value = null }
                    .onFailure { _frameProject.value = p; _problem.value = PREVIEW + (it.message ?: it::class.simpleName) }
            }
        }
    }

    private fun fileOf(m: Media): File? = m.sha256?.let { media.file(it) }

    /** [m]'s frames at [PersonMasks.FPS] a second, [Segmenter.SIZE]² RGB, read from an FFmpeg pipe. */
    private fun personFrames(m: Media): PersonFrames? {
        val file = fileOf(m) ?: return null
        val n = Segmenter.SIZE
        val still = m.kind == MediaKind.IMAGE
        val p = ff.start(listOf("-i", file.path) + (if (still) listOf("-frames:v", "1") else emptyList()) +
            listOf("-vf", (if (still) "" else "fps=${PersonMasks.FPS},") + "scale=$n:$n:flags=bilinear", "-f", "rawvideo", "-pix_fmt", "rgb24", "-"), work)
        val input = DataInputStream(p.inputStream.buffered(1 shl 18))
        return object : PersonFrames {
            override fun frame(n0: Int): Triple<ByteArray, Int, Int>? {
                val buf = ByteArray(n * n * 3)
                return try { input.readFully(buf); Triple(buf, n, n) } catch (_: EOFException) { null }
            }
            override fun close() { p.destroyForcibly() }
        }
    }

    /** Decoder threads per input for still previews (0 = FFmpeg's choice; fewer measured no faster). */
    internal var stillThreads = 0

    private fun graph(p: Project, from: Long, to: Long, w: Int, h: Int, dir: File = work, feeds: LayerFeeds? = null, base: String = "black",
                      threads: Int = 0, keyframesOnly: Boolean = false) =
        RenderGraph(p, ff::filterScript, ::fileOf, ff::hasAudio, from, to, w, h, p.canvas.fps, dir, font,
            feed = { f -> (feeds ?: error("no layer feeds for this render")).open(f) },
            generate = { gw, gh, n, draw -> (feeds ?: error("no layer feeds for this render")).generate(gw, gh, n, draw) }, base = base, threads = threads, keyframesOnly = keyframesOnly,
            masks = { m -> people.masks(m) })

    private fun previewSize(p: Project) = RenderGraph.fit(p.canvas.width, p.canvas.height, 960, 540)

    /** One composited frame at [t], at preview size, as BGRA. Exposed for tests. */
    /** The project's sound mix as a mono WAV at [rate] Hz (for speech recognition). Blocking. */
    fun mixWav(p: Project, out: File, rate: Int = 16_000) {
        val job = Files.createTempDirectory(work.toPath(), "mix").toFile()
        try {
            val g = graph(p, 0, p.durationUs, 64, 64, job)
            val log = File(job, "ffmpeg.log")
            val proc = ff.start(g.build(video = false) + listOf("-map", "[aout]", "-ac", "1", "-ar", "$rate", "-c:a", "pcm_s16le",
                "-t", Ffmpeg.secs(g.durationUs), "-y", out.path), job, log)
            check(proc.waitFor() == 0 && out.isFile) { "Couldn't mix the sound: " + log.readText().lines().lastOrNull { it.isNotBlank() }.orEmpty() }
        } finally {
            job.deleteRecursively()
        }
    }

    /**
     * How far before [t] a still must start rendering: an echo mixes in the frames before, so with one
     * on screen the render begins those frames early and keeps only the last.
     */
    private fun preroll(p: Project, t: Long): Long {
        val echo = p.tracks.filter { !it.hidden }.flatMap { it.clips }
            .any { c -> t >= c.startUs && t < c.endUs && (c.look.effect(EffectKind.ECHO)?.amount ?: 0.0) > 0 }
        return if (echo) minOf(t, (FxMath.ECHO_FRAMES - 1) * 1_000_000L / p.canvas.fps) else 0L
    }

    fun renderFrameBgra(p: Project, t: Long, base: String = "black", rough: Boolean = false): Pair<Pair<Int, Int>, ByteArray> {
        val (w, h) = previewSize(p)
        val pre = if (rough) 0L else preroll(p, t)
        LayerFeeds(ff, work).use { feeds ->
            val g = graph(p, t - pre, t + 1_000_000L / p.canvas.fps, w, h, feeds = feeds, base = base, threads = stillThreads, keyframesOnly = rough)
            val bytes = try {
                ff.run(ff.ffmpeg, listOf("-hide_banner", "-loglevel", "error") + g.build(audio = false) +
                    (if (stillThreads > 0) listOf("-filter_complex_threads", "$stillThreads") else emptyList()) +
                    listOf("-map", "[vout]") + (if (pre > 0) listOf("-ss", Ffmpeg.secs(pre)) else emptyList()) +
                    listOf("-frames:v", "1", "-f", "rawvideo", "-pix_fmt", "bgra", "-"), 60, work)
            } catch (e: FfmpegException) { feeds.check(); throw e } // a failed layer is the likelier cause
            feeds.check()
            return (w to h) to bytes
        }
    }

    override suspend fun layerSplit(project: Project, clipId: String, timeUs: Long): LayerSplit? = withContext(Dispatchers.IO) {
        val (bg, black, white) = splitFrames(project, clipId, timeUs) ?: return@withContext null
        val (w, h) = previewSize(project)
        LayerSplit(project, clipId, timeUs, toBitmap(bg, w, h),
            Image.makeRaster(ImageInfo(w, h, ColorType.BGRA_8888, ColorAlphaType.UNPREMUL), matte(black, white), w * 4).toComposeImageBitmap())
    }

    /** The frame without [clipId], and [clipId] alone over black and over white (BGRA), rendered side by side. */
    internal suspend fun splitFrames(project: Project, clipId: String, timeUs: Long): Triple<ByteArray, ByteArray, ByteArray>? = coroutineScope {
        val c = project.clip(clipId) ?: return@coroutineScope null
        val (without, alone) = splitProjects(project, c)
        val bg = async { renderFrameBgra(without, timeUs).second }
        val black = async { renderFrameBgra(alone, timeUs, "black").second }
        val white = async { renderFrameBgra(alone, timeUs, "white").second }
        Triple(bg.await(), black.await(), white.await())
    }

    override val frames = FrameSource { m, fromUs, toUs, fps, w, h, onFrame ->
        val file = fileOf(m) ?: return@FrameSource
        val p = ff.start(listOf("-ss", Ffmpeg.secs(fromUs), "-t", Ffmpeg.secs(toUs - fromUs), "-i", file.path,
            "-vf", "fps=$fps,scale=$w:$h,format=gray", "-f", "rawvideo", "-pix_fmt", "gray", "-"), work)
        try {
            val input = DataInputStream(p.inputStream.buffered(1 shl 16))
            var n = 0
            while (true) {
                val px = ByteArray(w * h)
                try { input.readFully(px) } catch (_: EOFException) { break }
                if (!onFrame(fromUs + n++ * 1_000_000L / fps, GrayFrame(w, h, px))) break
            }
        } finally {
            p.destroyForcibly()
        }
    }

    override fun sampleColor(media: Media, sourceUs: Long, nx: Float, ny: Float): Int? = runCatching {
        val file = fileOf(media) ?: return null
        val s = 128
        val rgb = ff.run(ff.ffmpeg, listOf("-hide_banner", "-loglevel", "error", "-ss", Ffmpeg.secs(sourceUs), "-i", file.path,
            "-frames:v", "1", "-vf", "scale=$s:$s", "-f", "rawvideo", "-pix_fmt", "rgb24", "-"), 30, work)
        if (rgb.size < s * s * 3) return null
        averageRgb(rgb, s, s, nx, ny)
    }.getOrNull()

    private val thumbs = java.util.concurrent.ConcurrentHashMap<String, ImageBitmap>()

    override suspend fun thumbnail(media: Media): ImageBitmap? = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val key = media.sha256 ?: return@withContext null
        thumbs[key]?.let { return@withContext it }
        if (media.kind == MediaKind.AUDIO) return@withContext null
        val file = fileOf(media) ?: return@withContext null
        val w = THUMB_W; val h = THUMB_H
        val at = if (media.kind == MediaKind.VIDEO) minOf(1_000_000L, media.durationUs / 3) else 0L
        runCatching {
            val bgra = ff.run(ff.ffmpeg, listOf("-hide_banner", "-loglevel", "error", "-ss", Ffmpeg.secs(at), "-i", file.path, "-frames:v", "1",
                "-vf", "scale=$w:$h:force_original_aspect_ratio=decrease,pad=$w:$h:(ow-iw)/2:(oh-ih)/2:color=black",
                "-f", "rawvideo", "-pix_fmt", "bgra", "-"), 30, work)
            if (bgra.size >= w * h * 4) toBitmap(bgra, w, h).also { thumbs[key] = it } else null
        }.getOrNull()
    }

    private val strips = java.util.concurrent.ConcurrentHashMap<String, com.editforge.ui.Filmstrip>()
    private val waves = java.util.concurrent.ConcurrentHashMap<String, com.editforge.ui.Waveform>()

    override suspend fun filmstrip(media: Media): com.editforge.ui.Filmstrip? = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val key = media.sha256 ?: return@withContext null
        strips[key]?.let { return@withContext it }
        if (media.kind == MediaKind.AUDIO) return@withContext null
        val file = fileOf(media) ?: return@withContext null
        val h = STRIP_H
        val w = if (media.width > 0 && media.height > 0) ((h * media.width / media.height.toDouble()) / 2).roundToInt().coerceIn(16, 80) * 2 else h * 16 / 9
        val still = media.kind == MediaKind.IMAGE
        val interval = if (still) Long.MAX_VALUE else maxOf(1_000_000L, media.durationUs / STRIP_MAX)
        // Long files: keyframes only (seconds apart on phones), so a strip doesn't decode the whole film.
        val fast = !still && media.durationUs > 120_000_000L
        runCatching {
            val args = listOf("-hide_banner", "-loglevel", "error") + (if (fast) listOf("-skip_frame", "nokey") else emptyList()) +
                listOf("-i", file.path, "-an") +
                (if (still) listOf("-frames:v", "1", "-vf", "scale=$w:$h")
                 else listOf("-vf", "fps=1000000/$interval,scale=$w:$h", "-frames:v", "${STRIP_MAX + 2}")) +
                listOf("-f", "rawvideo", "-pix_fmt", "bgra", "-")
            val bgra = ff.run(ff.ffmpeg, args, 300, work)
            val n = bgra.size / (w * h * 4)
            if (n == 0) return@runCatching null
            com.editforge.ui.Filmstrip((0 until n).map { i -> toBitmap(bgra.copyOfRange(i * w * h * 4, (i + 1) * w * h * 4), w, h) }, interval)
                .also { strips[key] = it }
        }.getOrNull()
    }

    override suspend fun waveform(media: Media): com.editforge.ui.Waveform? = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val key = media.sha256 ?: return@withContext null
        waves[key]?.let { return@withContext it }
        if (media.kind == MediaKind.IMAGE) return@withContext null
        val file = fileOf(media) ?: return@withContext null
        runCatching {
            val pcm = ff.run(ff.ffmpeg, listOf("-hide_banner", "-loglevel", "error", "-i", file.path, "-vn", "-ac", "1",
                "-ar", "$WAVE_RATE", "-f", "s16le", "-"), 300, work)
            val per = WAVE_RATE / 50 // 20 ms a peak
            val samples = pcm.size / 2
            if (samples == 0) return@runCatching null
            val peaks = FloatArray((samples + per - 1) / per)
            for (i in 0 until samples) {
                val v = kotlin.math.abs(((pcm[2 * i + 1].toInt() shl 8) or (pcm[2 * i].toInt() and 0xFF)).toShort().toInt()) / 32768f
                val k = i / per
                if (v > peaks[k]) peaks[k] = v
            }
            com.editforge.ui.Waveform(peaks, 20_000).also { waves[key] = it }
        }.getOrNull()
    }

    private fun renderFrame(p: Project, t: Long, rough: Boolean = false): ImageBitmap? {
        val (size, bytes) = renderFrameBgra(p, t, rough = rough)
        return if (bytes.size >= size.first * size.second * 4) toBitmap(bytes, size.first, size.second) else null
    }

    override fun seek(project: Project, timeUs: Long) = seek(project, timeUs, rough = false)

    override fun seek(project: Project, timeUs: Long, rough: Boolean) {
        if (_playing.value) return
        people.need(project)
        val s = Seek(project, timeUs.coerceAtLeast(0), rough)
        lastSeek = s
        seeks.trySend(s)
    }

    override fun play(project: Project, fromUs: Long) {
        pause()
        val start = if (fromUs >= project.durationUs - 100_000) 0L else fromUs
        _position.value = start
        _playing.value = true
        _problem.value = null
        people.need(project)
        playJob = scope.launch {
            // A failed playback (bad file, FFmpeg error) stops playing and says why; it must never take the app down.
            try { runPlayback(project, start) }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) {
                _playing.value = false
                if (currentCoroutineContext().isActive) _problem.value = "Playback stopped: ${e.message ?: e::class.simpleName}"
            }
        }
    }

    override fun pause() {
        _playing.value = false
        playJob?.cancel()
        playJob = null
    }

    private suspend fun runPlayback(p: Project, start: Long) {
        val (w, h) = previewSize(p)
        val end = p.durationUs
        val fps = p.canvas.fps
        val feeds = LayerFeeds(ff, work)
        val video = try {
            ff.start(graph(p, start, end, w, h, feeds = feeds).build(audio = false) +
                listOf("-map", "[vout]", "-f", "rawvideo", "-pix_fmt", "bgra", "-"), work)
        } catch (e: Exception) { feeds.close(); throw e }
        val audio = AudioOut.open(ff, graph(p, start, end, w, h).build(video = false) +
            listOf("-map", "[aout]", "-f", "s16le", "-ac", "2", "-ar", "48000", "-"), work)
        val t0 = System.nanoTime()
        val clock: () -> Long = audio?.let { a -> { a.positionUs() } } ?: { (System.nanoTime() - t0) / 1000 }
        val frameBytes = w * h * 4
        val input = DataInputStream(video.inputStream.buffered(frameBytes * 2))
        val buf = ByteArray(frameBytes)
        var index = 0L
        try {
            while (currentCoroutineContext().isActive && _playing.value) {
                try { runInterruptible { input.readFully(buf) } } catch (_: EOFException) { break }
                val pts = index * 1_000_000 / fps
                index++
                if (pts + 1_000_000 / fps < clock()) continue // late: drop
                val wait = pts - clock()
                if (wait > 0) delay(wait / 1000)
                frame.value = toBitmap(buf, w, h)
                _position.value = start + pts
            }
        } finally {
            video.destroyForcibly()
            audio?.close()
            feeds.error()?.let { _problem.value = "Playback: $it" }
            feeds.close()
            if (_playing.value) { _playing.value = false; _position.value = end }
        }
    }

    override fun startExport(project: Project) = startExport(project, ExportSettings())

    override val exportOptions = true

    override fun startExport(project0: Project, settings: ExportSettings) {
        val project = project0.copy(canvas = project0.canvas.copy(fps = settings.frameRate(project0)))
        if (_export.value?.running == true) return
        val missing = missing(project)
        if (missing.isNotEmpty()) {
            _export.value = ExportState(0f, "", error = "Waiting for ${missing.size} file(s) from your other device", running = false)
            return
        }
        exportDir.mkdirs()
        val safe = project.name.replace(Regex("[^A-Za-z0-9 _-]"), "").trim().ifEmpty { "EditForge" }
        val ext = if (settings.audioOnly) "m4a" else "mp4"
        var out = File(exportDir, "$safe.$ext")
        var n = 2
        while (out.exists()) out = File(exportDir, "$safe ($n).$ext").also { n++ }
        val target = out
        _export.value = ExportState(0f, "Starting…")
        scope.launch {
            // Person effects need the person found in their footage first.
            people.await(project) { p -> _export.value = ExportState(0f, "Finding the person… ${(p * 100).toInt()}%") }
            val job = Files.createTempDirectory(work.toPath(), "export").toFile()
            for (f in com.editforge.core.model.TextFont.entries) File(work, f.file).copyTo(File(job, f.file), overwrite = true)
            val feeds = LayerFeeds(ff, job)
            val (w, h) = settings.size(project)
            val g = graph(project, 0, project.durationUs, w, h, job, feeds)
            val enc = if (settings.audioOnly) "AAC" else ff.h264Encoder
            val audio = listOf("-c:a", "aac", "-b:a", "${ExportSettings.AUDIO_BITRATE / 1000}k")
            val args = if (settings.audioOnly) g.build(video = false) + listOf("-map", "[aout]") + audio +
                listOf("-movflags", "+faststart", "-t", Ffmpeg.secs(g.durationUs), "-progress", "pipe:1", "-y", target.path)
            else g.build() + listOf("-map", "[vout]", "-map", "[aout]",
                "-c:v", enc, "-b:v", settings.videoBitrate(project).toString(), "-maxrate", (settings.videoBitrate(project) * 3 / 2).toString(),
                "-bufsize", (settings.videoBitrate(project) * 2).toString(),
                "-pix_fmt", "yuv420p", "-r", project.canvas.fps.toString()) + audio +
                listOf("-movflags", "+faststart", "-t", Ffmpeg.secs(g.durationUs), "-progress", "pipe:1", "-y", target.path)
            val log = File(job, "ffmpeg.log")
            val p = ff.start(args, job, log)
            exportProcess = p
            p.inputStream.bufferedReader().forEachLine { line ->
                if (line.startsWith("out_time_us=")) line.substringAfter('=').toLongOrNull()?.let { us ->
                    _export.value = ExportState((us.toFloat() / g.durationUs).coerceIn(0f, 1f), "Exporting with $enc")
                }
            }
            val code = p.waitFor()
            val layerError = feeds.error()
            feeds.close()
            exportProcess = null
            _export.value = when {
                code == 0 && target.isFile && layerError != null -> ExportState(0f, "", error = "Export failed: $layerError", running = false)
                    .also { target.delete() }
                code == 0 && target.isFile -> {
                    if (settings.subtitles) com.editforge.core.model.Subtitles.cues(project).takeIf { it.isNotEmpty() }?.let { cues ->
                        File(target.parentFile, target.nameWithoutExtension + ".srt").writeText(com.editforge.core.model.Subtitles.srt(cues))
                    }
                    ExportState(1f, "Saved", outputPath = target.path, running = false)
                }
                _export.value?.message == "Cancelled" -> null
                else -> ExportState(0f, "", error = "Export failed: " + log.readText().lines().lastOrNull { it.isNotBlank() }.orEmpty(), running = false)
                    .also { target.delete() }
            }
            job.deleteRecursively()
        }
    }

    override fun cancelExport() {
        _export.value = ExportState(0f, "Cancelled", running = false)
        exportProcess?.destroyForcibly()
    }

    override fun dismissExport() { _export.value = null }

    override fun reveal(path: String) {
        runCatching { java.awt.Desktop.getDesktop().open(File(path).parentFile) }
    }

    override fun missing(project: Project): List<Media> =
        com.editforge.core.model.RenderPlan.usedMedia(project).filter { fileOf(it) == null }

    @Composable
    override fun Frame(project: Project, timeUs: Long, modifier: Modifier) {
        val img by frame.collectAsState()
        img?.let { Image(it, contentDescription = null, modifier = modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
    }

    companion object {
        private const val PREVIEW = "Preview: "
        private const val THUMB_W = 192
        private const val THUMB_H = 108
        private const val STRIP_H = 72
        private const val STRIP_MAX = 150
        private const val WAVE_RATE = 8000

        /**
         * The project without [c] (its canvas fill kept, if it has one: the clip is made invisible
         * instead), and the project with only [c], over nothing.
         */
        internal fun splitProjects(p: Project, c: com.editforge.core.model.Clip): Pair<Project, Project> {
            val keepsFill = p.backgroundOf(c).kind != com.editforge.core.model.BackgroundKind.NONE
            val without = p.copy(tracks = p.tracks.map { t ->
                t.copy(clips = t.clips.mapNotNull { if (it.id != c.id) it else if (keepsFill) it.copy(opacity = 0.0, keyframes = null, animations = null) else null })
            })
            val alone = p.copy(background = com.editforge.core.model.Background.NONE, tracks = p.tracks.map { t ->
                t.copy(hidden = false, clips = t.clips.filter { it.id == c.id }.map { it.copy(background = com.editforge.core.model.Background.NONE) })
            })
            return without to alone
        }

        /**
         * A layer's straight-alpha BGRA from renders over black and over white: over black a pixel is
         * a·C, over white a·C + (1 − a)·255, so a = 1 − (white − black)/255 and C = black / a.
         */
        internal fun matte(black: ByteArray, white: ByteArray): ByteArray {
            val out = ByteArray(black.size)
            var i = 0
            while (i + 3 < black.size) {
                var diff = 0
                for (k in 0..2) diff += (white[i + k].toInt() and 255) - (black[i + k].toInt() and 255)
                var a = 255 - diff / 3
                if (a < 6) a = 0 else if (a > 249) a = 255
                if (a > 0) for (k in 0..2) out[i + k] = ((black[i + k].toInt() and 255) * 255 / a).coerceAtMost(255).toByte()
                out[i + 3] = a.toByte()
                i += 4
            }
            return out
        }
    }

    fun close() {
        pause()
        people.close()
        scope.cancel()
        exportProcess?.destroyForcibly()
        work.deleteRecursively()
    }

    private fun toBitmap(bgra: ByteArray, w: Int, h: Int): ImageBitmap =
        Image.makeRaster(ImageInfo(w, h, ColorType.BGRA_8888, ColorAlphaType.PREMUL), bgra.copyOf(w * h * 4), w * 4).toComposeImageBitmap()
}

/** PCM from ffmpeg into the default sound device; the line's play position is the playback clock. */
class AudioOut private constructor(private val process: Process, private val line: SourceDataLine) {
    @Volatile private var closed = false
    private val pump = Thread {
        val buf = ByteArray(8192)
        try {
            while (!closed) {
                val n = process.inputStream.read(buf)
                if (n < 0) break
                line.write(buf, 0, n - n % 4)
            }
        } catch (_: Exception) {
        }
    }.apply { isDaemon = true; name = "editforge-audio" }

    init { line.start(); pump.start() }

    fun positionUs(): Long = line.microsecondPosition

    fun close() {
        closed = true
        process.destroyForcibly()
        runCatching { line.stop(); line.flush(); line.close() }
    }

    companion object {
        private val FORMAT = AudioFormat(48_000f, 16, 2, true, false)

        /** Null when there's no sound device; playback then follows the wall clock. */
        fun open(ff: Ffmpeg, args: List<String>, dir: File): AudioOut? = runCatching {
            val line = AudioSystem.getSourceDataLine(FORMAT)
            line.open(FORMAT, 48_000 * 4 / 5)
            AudioOut(ff.start(args, dir), line)
        }.getOrNull()
    }
}
