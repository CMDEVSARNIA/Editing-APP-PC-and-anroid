package com.editforge.android

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore as AndroidMediaStore
import android.text.Spannable
import android.text.SpannableString
import android.text.style.AbsoluteSizeSpan
import android.text.style.ForegroundColorSpan
import android.view.SurfaceView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.OverlaySettings
import androidx.media3.common.Player
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.ChannelMixingAudioProcessor
import androidx.media3.common.audio.ChannelMixingMatrix
import androidx.media3.common.audio.SpeedProvider
import androidx.media3.common.util.ExperimentalApi
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.Presentation
import androidx.media3.effect.StaticOverlaySettings
import androidx.media3.effect.TextOverlay
import androidx.media3.transformer.Composition
import androidx.media3.transformer.CompositionPlayer
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import com.editforge.core.media.MediaStore
import com.editforge.core.model.Clip
import com.editforge.core.model.Media
import com.editforge.core.model.MediaKind
import com.editforge.core.model.Project
import com.editforge.core.model.RenderPlan
import com.editforge.core.model.TrackKind
import com.editforge.ui.ExportState
import com.editforge.ui.MediaEngine
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.roundToInt

/**
 * Android preview and export with Media3. Preview ([CompositionPlayer]) and export ([Transformer])
 * are built from the same [Composition], so what plays is what exports.
 *
 * How a project maps to a Composition:
 * - Visual layers are flattened into one video sequence: at any moment the top layer
 *   ([RenderPlan.topVisualAt]) is shown, gaps are black frames. (Windows composites every layer;
 *   on Android a letterboxed overlay hides the layer below. Full multi-layer compositing is a follow-up.)
 * - Each unmuted track with sound becomes its own audio sequence, mixed together.
 * - Text is drawn by the shared UI during preview and burned in with an [OverlayEffect] on export.
 *
 * All calls happen on the main thread (Compose effects and click handlers), which is also the
 * thread Media3 requires for the player and the transformer.
 */
@androidx.annotation.OptIn(UnstableApi::class, ExperimentalApi::class)
class AndroidMediaEngine(private val context: Context, private val media: MediaStore) : MediaEngine {
    private val scope = MainScope()
    private val main = Handler(Looper.getMainLooper())
    private val _playing = MutableStateFlow(false)
    private val _position = MutableStateFlow(0L)
    private val _export = MutableStateFlow<ExportState?>(null)
    override val playing: StateFlow<Boolean> = _playing
    override val position: StateFlow<Long> = _position
    override val export: StateFlow<ExportState?> = _export
    override val drawsText = false

    private var player: CompositionPlayer? = null
    private var loadedKey: Any? = null
    private var ticker: Job? = null
    private var transformer: Transformer? = null
    private var exportJob: Job? = null

    private val blackFrame: Uri by lazy {
        val f = File(context.cacheDir, "editforge-black.png")
        if (!f.isFile) f.outputStream().use { Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLACK) }.compress(Bitmap.CompressFormat.PNG, 100, it) }
        Uri.fromFile(f)
    }

    private fun fileOf(m: Media): File? = m.sha256?.let { media.file(it) }

    override fun missing(project: Project): List<Media> = RenderPlan.usedMedia(project).filter { fileOf(it) == null }

    // ---- Composition ---------------------------------------------------------------------------

    private fun speedOf(speed: Double) = object : SpeedProvider {
        override fun getSpeed(timeUs: Long) = speed.toFloat()
        override fun getNextSpeedChangeTimeUs(timeUs: Long) = C.TIME_UNSET
    }

    private fun volumeOf(volume: Double): List<AudioProcessor> {
        if (volume == 1.0) return emptyList()
        val mixer = ChannelMixingAudioProcessor()
        for (ch in 1..2) mixer.putChannelMixingMatrix(ChannelMixingMatrix.createForConstantGain(ch, ch).scaleBy(volume.toFloat()))
        return listOf(mixer)
    }

    /** One piece of a clip: timeline [fromUs, toUs) of [clip], playing [m]. */
    private fun item(clip: Clip, m: Media, file: File, fromUs: Long, toUs: Long, fps: Int, audio: Boolean): EditedMediaItem {
        val uri = Uri.fromFile(file)
        val lengthUs = toUs - fromUs
        return if (m.kind == MediaKind.IMAGE) {
            EditedMediaItem.Builder(MediaItem.Builder().setUri(uri).setImageDurationMs((lengthUs / 1000).coerceAtLeast(1)).build())
                .setDurationUs(lengthUs).setFrameRate(fps).build()
        } else {
            val srcStart = RenderPlan.sourceTimeUs(clip, fromUs)
            val srcEnd = RenderPlan.sourceTimeUs(clip, toUs)
            val item = MediaItem.Builder().setUri(uri).setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder().setStartPositionUs(srcStart).setEndPositionUs(srcEnd).build(),
            ).build()
            EditedMediaItem.Builder(item)
                .setRemoveAudio(!audio).setRemoveVideo(audio)
                .setSpeed(speedOf(clip.speed))
                .setEffects(Effects(if (audio) volumeOf(clip.volume) else emptyList(), emptyList()))
                .build()
        }
    }

    private fun gap(lengthUs: Long, fps: Int) =
        EditedMediaItem.Builder(MediaItem.Builder().setUri(blackFrame).setImageDurationMs((lengthUs / 1000).coerceAtLeast(1)).build())
            .setDurationUs(lengthUs).setFrameRate(fps).build()

    private fun videoSequence(p: Project): EditedMediaItemSequence? {
        val layers = RenderPlan.visualLayers(p)
        if (layers.isEmpty()) return null
        val cuts = layers.flatMap { listOf(it.clip.startUs, it.clip.endUs) }.plus(0L).distinct().sorted()
        val items = mutableListOf<EditedMediaItem>()
        for ((a, b) in cuts.zipWithNext()) {
            if (b - a < 1_000) continue
            val top = RenderPlan.topVisualAt(p, a)
            val m = top?.media
            val f = m?.let(::fileOf)
            items += if (top == null || m == null || f == null) gap(b - a, p.canvas.fps)
            else item(top.clip, m, f, a, b, p.canvas.fps, audio = false)
        }
        if (items.isEmpty()) return null
        return EditedMediaItemSequence.Builder(setOf(C.TRACK_TYPE_VIDEO)).addItems(items).build()
    }

    private fun audioSequences(p: Project): List<EditedMediaItemSequence> =
        RenderPlan.audioLayers(p).groupBy { it.track.id }.values.mapNotNull { layers ->
            val b = EditedMediaItemSequence.Builder(setOf(C.TRACK_TYPE_AUDIO))
            var at = 0L
            var any = false
            for (l in layers.sortedBy { it.clip.startUs }) {
                val m = l.media ?: continue
                val f = fileOf(m) ?: continue
                val start = maxOf(l.clip.startUs, at)
                if (l.clip.endUs - start < 1_000) continue
                if (start > at) b.addGap(start - at)
                b.addItem(item(l.clip, m, f, start, l.clip.endUs, p.canvas.fps, audio = true))
                at = l.clip.endUs
                any = true
            }
            if (any) b.build() else null
        }

    private fun composition(p: Project, width: Int, height: Int, burnText: Boolean): Composition? {
        val sequences = listOfNotNull(videoSequence(p)) + audioSequences(p)
        if (sequences.isEmpty()) return null
        val video = mutableListOf<Effect>(Presentation.createForWidthAndHeight(width, height, Presentation.LAYOUT_SCALE_TO_FIT))
        if (burnText && RenderPlan.textClips(p).isNotEmpty()) video += OverlayEffect(listOf(Captions(p, height)))
        return Composition.Builder(sequences).setEffects(Effects(emptyList(), video)).build()
    }

    /** Text clips, positioned like the Windows renderer (centred, 72% down, 4.5% of the height). */
    @androidx.annotation.OptIn(UnstableApi::class, ExperimentalApi::class)
    private class Captions(p: Project, height: Int) : TextOverlay() {
        private val clips = RenderPlan.textClips(p)
        private val size = (height * 0.045).roundToInt().coerceAtLeast(10)
        private val shown = StaticOverlaySettings.Builder().setBackgroundFrameAnchor(0f, -0.44f).build()
        private val hidden = StaticOverlaySettings.Builder().setAlphaScale(0f).build()
        private fun at(t: Long) = clips.lastOrNull { t in it }
        override fun getText(presentationTimeUs: Long): SpannableString {
            val s = SpannableString(at(presentationTimeUs)?.text ?: " ")
            s.setSpan(AbsoluteSizeSpan(size), 0, s.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            s.setSpan(ForegroundColorSpan(Color.WHITE), 0, s.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            return s
        }
        override fun getOverlaySettings(presentationTimeUs: Long): OverlaySettings =
            if (at(presentationTimeUs) != null) shown else hidden
    }

    // ---- Preview -------------------------------------------------------------------------------

    private fun player(): CompositionPlayer = player ?: CompositionPlayer.Builder(context).build().also { p ->
        p.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) { if (state == Player.STATE_ENDED) pause() }
        })
        player = p
    }

    private fun previewSize(p: Project): Pair<Int, Int> {
        val s = minOf(1f, 960f / maxOf(p.canvas.width, p.canvas.height))
        return ((p.canvas.width * s).roundToInt() / 2 * 2) to ((p.canvas.height * s).roundToInt() / 2 * 2)
    }

    /** Loads [p] if it changed since last time; false if there is nothing to play. */
    private fun load(p: Project, atUs: Long): Boolean {
        val key = p.copy(name = "") to RenderPlan.usedMedia(p).map { fileOf(it) != null }
        if (key == loadedKey) return true
        val (w, h) = previewSize(p)
        val c = composition(p, w, h, burnText = false) ?: run { loadedKey = null; return false }
        player().apply { setComposition(c, atUs / 1000); prepare() }
        loadedKey = key
        return true
    }

    override fun seek(project: Project, timeUs: Long) {
        val fresh = loadedKey == null
        if (!load(project, timeUs)) return
        if (!fresh) player?.seekTo(timeUs / 1000)
        _position.value = timeUs
    }

    override fun play(project: Project, fromUs: Long) {
        val start = if (fromUs >= project.durationUs - 50_000) 0L else fromUs
        if (!load(project, start)) return
        player?.apply { seekTo(start / 1000); play() }
        _playing.value = true
        ticker?.cancel()
        ticker = scope.launch {
            while (isActive) {
                player?.let { _position.value = it.currentPosition * 1000 }
                delay(33)
            }
        }
    }

    override fun pause() {
        player?.pause()
        ticker?.cancel()
        player?.let { _position.value = it.currentPosition * 1000 }
        _playing.value = false
    }

    @Composable
    override fun Frame(project: Project, timeUs: Long, modifier: Modifier) {
        AndroidView(factory = { SurfaceView(it).also { v -> player().setVideoSurfaceView(v) } }, modifier = modifier)
        DisposableEffect(Unit) { onDispose { pause(); player?.clearVideoSurface() } }
    }

    // ---- Export --------------------------------------------------------------------------------

    override fun startExport(project: Project) {
        if (_export.value?.running == true) return
        pause()
        val missing = missing(project)
        if (missing.isNotEmpty()) {
            _export.value = ExportState(0f, "Waiting for ${missing.size} file(s) from your other device", error = "Some media isn't on this phone yet.", running = false)
            return
        }
        val c = composition(project, project.canvas.width, project.canvas.height, burnText = true) ?: run {
            _export.value = ExportState(0f, "Nothing to export", error = "Add a clip first.", running = false)
            return
        }
        val name = safeName(project.name) + ".mp4"
        val tmp = File(context.cacheDir, "export-$name").apply { delete() }
        _export.value = ExportState(0f, "Exporting ${project.canvas.width}×${project.canvas.height}…")
        val t = Transformer.Builder(context)
            .setVideoMimeType(MimeTypes.VIDEO_H264)
            .setAudioMimeType(MimeTypes.AUDIO_AAC)
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    exportJob?.cancel()
                    val out = runCatching { publish(tmp, name) }
                    tmp.delete()
                    _export.value = out.fold(
                        { ExportState(1f, "Saved to Movies/EditForge", outputPath = it, running = false) },
                        { ExportState(1f, "Couldn't save the video", error = it.message, running = false) },
                    )
                    transformer = null
                }
                override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                    exportJob?.cancel()
                    tmp.delete()
                    _export.value = ExportState(0f, "Export failed", error = exportException.message, running = false)
                    transformer = null
                }
            })
            .build()
        transformer = t
        t.start(c, tmp.absolutePath)
        val holder = ProgressHolder()
        exportJob = scope.launch {
            while (isActive) {
                if (t.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) {
                    _export.value = _export.value?.takeIf { it.running }?.copy(progress = holder.progress / 100f)
                }
                delay(200)
            }
        }
    }

    /** Copies the finished file into the shared Movies/EditForge folder; returns a uri or path for [reveal]. */
    private fun publish(file: File, name: String): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(AndroidMediaStore.Video.Media.DISPLAY_NAME, name)
                put(AndroidMediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(AndroidMediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/EditForge")
                put(AndroidMediaStore.Video.Media.IS_PENDING, 1)
            }
            val uri = resolver.insert(AndroidMediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: error("No storage available")
            resolver.openOutputStream(uri)!!.use { out -> file.inputStream().use { it.copyTo(out) } }
            resolver.update(uri, ContentValues().apply { put(AndroidMediaStore.Video.Media.IS_PENDING, 0) }, null, null)
            return uri.toString()
        }
        // Android 8–9: the app's own Movies folder (no storage permission needed).
        val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_MOVIES), "EditForge").apply { mkdirs() }
        val dest = File(dir, name)
        file.copyTo(dest, overwrite = true)
        return dest.absolutePath
    }

    private fun safeName(s: String) = s.replace(Regex("[^A-Za-z0-9 _-]"), "").trim().ifEmpty { "EditForge export" }

    override fun cancelExport() {
        transformer?.cancel()
        transformer = null
        exportJob?.cancel()
        _export.value = ExportState(0f, "Export cancelled", running = false)
    }

    override fun dismissExport() { if (_export.value?.running != true) _export.value = null }

    override fun reveal(path: String) {
        if (!path.startsWith("content://")) return
        val open = Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(path), "video/mp4")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(Intent.createChooser(open, "Open video").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    fun release() {
        pause()
        player?.release()
        player = null
        loadedKey = null
    }
}
