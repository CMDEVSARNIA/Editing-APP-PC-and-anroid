package com.editforge.android

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore as AndroidMediaStore
import android.view.SurfaceView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.ChannelMixingAudioProcessor
import androidx.media3.common.audio.ChannelMixingMatrix
import androidx.media3.common.audio.SpeedProvider
import androidx.media3.common.util.ExperimentalApi
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.GaussianBlur
import androidx.media3.effect.Presentation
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
import com.editforge.core.model.LayerGeometry
import com.editforge.core.model.Media
import com.editforge.core.model.BackgroundKind
import com.editforge.core.model.MediaKind
import com.editforge.core.model.TextAlign
import com.editforge.core.model.TextFont
import com.editforge.core.model.TextStyle
import com.editforge.core.model.Project
import com.editforge.core.model.RenderPlan
import com.editforge.core.model.TrackKind
import com.editforge.core.tracking.FrameSource
import com.editforge.core.tracking.GrayFrame
import com.editforge.ui.ExportState
import com.editforge.ui.averageRgb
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
 * - Each visual track is its own video sequence, top track first (Media3's compositor draws the
 *   first sequence on top), padded with transparent frames so lower tracks show through. Every
 *   item is fitted to the canvas, or framed by camera tracking, and keyed if chroma key is on.
 * - Each unmuted track with sound becomes its own audio sequence, mixed together.
 * - Text clips are layers too (pictures of the text placed by [CornerPinEffect]), in preview and export.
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
    private val _problem = MutableStateFlow<String?>(null)
    override val problem: StateFlow<String?> = _problem
    override val playing: StateFlow<Boolean> = _playing
    override val position: StateFlow<Long> = _position
    override val export: StateFlow<ExportState?> = _export
    override val drawsText = true

    private var player: CompositionPlayer? = null
    private var loadedKey: Any? = null
    private var ticker: Job? = null
    private var transformer: Transformer? = null
    private var exportJob: Job? = null

    private fun solid(name: String, color: Int): Uri {
        val f = File(context.cacheDir, name)
        if (!f.isFile) f.outputStream().use { Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return Uri.fromFile(f)
    }
    private val blackFrame: Uri by lazy { solid("editforge-black.png", Color.BLACK) }
    private val clearFrame: Uri by lazy { solid("editforge-clear.png", Color.TRANSPARENT) }

    private fun fileOf(m: Media): File? = m.sha256?.let { media.file(it) }

    // ---- Analysis (camera tracking, colour picking) ---------------------------------------------

    /** Frames by seeking with MediaMetadataRetriever: simple and works everywhere, but slower than the PC. */
    override val frames = FrameSource { m, fromUs, toUs, fps, w, h, onFrame ->
        val file = fileOf(m) ?: return@FrameSource
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(file.absolutePath)
            val px = IntArray(w * h)
            var t = fromUs
            while (t <= toUs) {
                val bmp = frameAt(r, t, w, h) ?: break
                bmp.getPixels(px, 0, w, 0, 0, w, h)
                bmp.recycle()
                val gray = ByteArray(w * h) { i ->
                    val c = px[i]
                    ((((c shr 16) and 0xFF) * 77 + ((c shr 8) and 0xFF) * 150 + (c and 0xFF) * 29) shr 8).toByte()
                }
                if (!onFrame(t, GrayFrame(w, h, gray))) break
                t += 1_000_000L / fps
            }
        } finally {
            r.release() // not AutoCloseable before Android 10
        }
    }

    private fun frameAt(r: MediaMetadataRetriever, timeUs: Long, w: Int, h: Int): Bitmap? {
        val raw = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1)
            r.getScaledFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST, w, h)
        else r.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST)
        raw ?: return null
        if (raw.width == w && raw.height == h && raw.config == Bitmap.Config.ARGB_8888) return raw
        // getScaledFrameAtTime keeps the aspect ratio; analysis frames are exactly w×h.
        val out = Bitmap.createScaledBitmap(raw, w, h, true).copy(Bitmap.Config.ARGB_8888, false)
        raw.recycle()
        return out
    }

    override fun sampleColor(media: Media, sourceUs: Long, nx: Float, ny: Float): Int? = runCatching {
        val file = fileOf(media) ?: return null
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(file.absolutePath)
            val s = 128
            val bmp = if (media.kind == MediaKind.IMAGE) android.graphics.BitmapFactory.decodeFile(file.absolutePath)?.let {
                Bitmap.createScaledBitmap(it, s, s, true).copy(Bitmap.Config.ARGB_8888, false)
            } else frameAt(r, sourceUs, s, s)
            bmp ?: return null
            val px = IntArray(s * s).also { bmp.getPixels(it, 0, s, 0, 0, s, s) }
            val rgb = ByteArray(s * s * 3)
            for (i in px.indices) { rgb[i * 3] = (px[i] shr 16).toByte(); rgb[i * 3 + 1] = (px[i] shr 8).toByte(); rgb[i * 3 + 2] = px[i].toByte() }
            averageRgb(rgb, s, s, nx, ny)
        } finally {
            r.release()
        }
    }.getOrNull()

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

    /** One piece of a clip: timeline [fromUs, toUs) of [clip], playing [m]. Video items get the clip's look at [outW]×[outH]. */
    private fun item(
        p: Project, clip: Clip, m: Media, file: File, fromUs: Long, toUs: Long, fps: Int, audio: Boolean, outW: Int = 0, outH: Int = 0,
        /** Video effects in place of the clip's look (the blurred background uses the clip's frames). */
        video: List<Effect>? = null,
    ): EditedMediaItem {
        val uri = Uri.fromFile(file)
        val lengthUs = toUs - fromUs
        val fx = video ?: if (audio) emptyList() else look(p, clip, m, outW, outH)
        if (m.kind == MediaKind.IMAGE) {
            return EditedMediaItem.Builder(MediaItem.Builder().setUri(uri).setImageDurationMs((lengthUs / 1000).coerceAtLeast(1)).build())
                .setDurationUs(lengthUs).setFrameRate(fps).setEffects(Effects(emptyList(), fx)).build()
        }
        val srcStart = RenderPlan.sourceTimeUs(clip, fromUs)
        val srcEnd = RenderPlan.sourceTimeUs(clip, toUs)
        val item = MediaItem.Builder().setUri(uri).setClippingConfiguration(
            MediaItem.ClippingConfiguration.Builder().setStartPositionUs(srcStart).setEndPositionUs(srcEnd).build(),
        ).build()
        return EditedMediaItem.Builder(item)
            // CompositionPlayer needs the whole source's length (before clipping); without it, it throws.
            .setDurationUs(maxOf(m.durationUs, srcEnd, 1))
            .setRemoveAudio(!audio).setRemoveVideo(audio)
            .setSpeed(speedOf(clip.speed))
            .setEffects(if (audio) Effects(volumeOf(clip.volume), emptyList()) else Effects(emptyList(), fx))
            .build()
    }

    /** Chroma key, then camera tracking, a placement (moved/pinned/attached) or "fit inside the canvas", ending at the canvas size. */
    private fun look(p: Project, clip: Clip, m: Media, outW: Int, outH: Int): List<Effect> {
        val fx = mutableListOf<Effect>()
        clip.chroma?.let { fx += ChromaKeyEffect(it) }
        val cam = clip.camera?.takeIf { m.kind == MediaKind.VIDEO && m.width > 0 && m.height > 0 }
        // The look runs on the picture itself (Windows: at its fitted/placed size); for camera clips on
        // the framed result, as on Windows, so a zoomed-in camera doesn't magnify blur or grain.
        if (cam == null) fx += lookEffects(clip.look)
        if (clip.opacityAnimated || clip.opacity < 0.999) fx += OpacityEffect(clip)
        fx += when {
            cam != null -> CameraEffect(clip, cam, m, outW, outH)
            clip.placed -> CornerPinEffect(p, clip, outW, outH)
            else -> Presentation.createForWidthAndHeight(outW, outH, Presentation.LAYOUT_SCALE_TO_FIT)
        }
        if (cam != null) fx += lookEffects(clip.look)
        return fx
    }

    /**
     * Text tracks as layers above the footage (top track first): each text clip is drawn into a
     * transparent picture the size of its text box and placed by [CornerPinEffect], so text can be
     * moved, pinned or attached exactly like on Windows.
     */
    private fun textSequences(p: Project, outW: Int, outH: Int): List<EditedMediaItemSequence> {
        val total = p.durationUs
        return p.tracks.filter { it.kind == TrackKind.TEXT && !it.hidden }.asReversed().mapNotNull { track ->
            val items = mutableListOf<EditedMediaItem>()
            var at = 0L
            for (c in track.clips.filter { !it.text.isNullOrBlank() }.sortedBy { it.startUs }) {
                val start = maxOf(c.startUs, at)
                if (c.endUs - start < 1_000) continue
                if (start - at >= 1_000) items += gap(start - at, p.canvas.fps, outW, outH, bottom = false)
                val png = textPicture(c.text.orEmpty(), c.style, outW, outH)
                items += EditedMediaItem.Builder(MediaItem.Builder().setUri(Uri.fromFile(png)).setImageDurationMs(((c.endUs - start) / 1000).coerceAtLeast(1)).build())
                    .setDurationUs(c.endUs - start).setFrameRate(p.canvas.fps)
                    .setEffects(Effects(emptyList(), listOfNotNull(
                        OpacityEffect(c).takeIf { c.opacityAnimated || c.opacity < 0.999 }, CornerPinEffect(p, c, outW, outH))))
                    .build()
                at = c.endUs
            }
            if (items.isEmpty()) return@mapNotNull null
            if (total - at >= 1_000) items += gap(total - at, p.canvas.fps, outW, outH, bottom = false)
            EditedMediaItemSequence.Builder(setOf(C.TRACK_TYPE_VIDEO)).addItems(items).build()
        }
    }

    private val outfitBold: Typeface by lazy {
        runCatching { Typeface.create(context.resources.getFont(R.font.outfit), Typeface.BOLD) }.getOrDefault(Typeface.DEFAULT_BOLD)
    }

    private val typefaces = HashMap<TextFont, Typeface>()

    /** The bundled font files (the same ones the Windows renderer gives FFmpeg). */
    private fun typeface(f: TextFont): Typeface = synchronized(typefaces) {
        typefaces.getOrPut(f) { runCatching { Typeface.createFromAsset(context.assets, "fonts/${f.file}") }.getOrDefault(outfitBold) }
    }

    /**
     * The text drawn like the Windows renderer (FFmpeg drawtext): the style's font and colour, an
     * outline of the same width outside the letters, a label box around the whole block, a drop
     * shadow, lines aligned within the block, the block placed in the text box.
     */
    private fun textPicture(text: String, st: TextStyle, outW: Int, outH: Int): File {
        val (bw, bh) = LayerGeometry.textBoxSize(text, outW, outH, st)
        val key = Integer.toHexString((text + st.encode()).hashCode())
        val f = File(context.cacheDir, "text-$key-${text.length}-${bw}x$bh.png")
        if (f.isFile) return f
        val size = LayerGeometry.fontPx(outH, st).toFloat()
        fun argb(rgb: Int, a: Double) = Color.argb((a * 255).toInt().coerceIn(0, 255), rgb shr 16 and 255, rgb shr 8 and 255, rgb and 255)
        val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(bmp)
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = typeface(st.font); textSize = size; color = argb(st.color, 1.0); textAlign = Paint.Align.LEFT }
        // drawtext's border is outside the glyph; a stroke straddles the outline, so twice as wide.
        val border = if (st.outline > 0) maxOf(1f, Math.round(size * st.outline).toFloat()) else 0f
        val stroke = Paint(fill).apply { style = Paint.Style.STROKE; strokeWidth = border * 2; strokeJoin = Paint.Join.ROUND; color = argb(st.outlineColor, st.outlineOpacity) }
        val shadow = Paint(fill).apply { color = Color.argb(153, 0, 0, 0) }
        val lines = text.lines()
        val spacing = size / 5
        val fm = fill.fontMetrics
        val lineH = (fm.descent - fm.ascent) + spacing
        val widths = lines.map { fill.measureText(it) }
        val blockW = widths.maxOrNull() ?: 0f
        val blockH = lineH * lines.size - spacing
        val pad = Math.round(size * 0.4).toFloat()
        val left = when (st.align) { TextAlign.LEFT -> pad; TextAlign.CENTER -> (bw - blockW) / 2; TextAlign.RIGHT -> bw - blockW - pad }
        val top = (bh - blockH) / 2
        if (st.box) {
            val b = Math.round(size * 0.35).toFloat()
            canvas.drawRect(left - b, top - b, left + blockW + b, top + blockH + b, Paint().apply { color = argb(st.boxColor, st.boxOpacity) })
        }
        var y = top - fm.ascent
        lines.forEachIndexed { i, line ->
            val x = left + when (st.align) { TextAlign.LEFT -> 0f; TextAlign.CENTER -> (blockW - widths[i]) / 2; TextAlign.RIGHT -> blockW - widths[i] }
            if (st.shadow) { val o = maxOf(1f, Math.round(size * 0.06).toFloat()); canvas.drawText(line, x + o, y + o, shadow) }
            if (border > 0) canvas.drawText(line, x, y, stroke)
            canvas.drawText(line, x, y, fill)
            y += lineH
        }
        f.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()
        return f
    }

    private fun gap(lengthUs: Long, fps: Int, outW: Int, outH: Int, bottom: Boolean) =
        EditedMediaItem.Builder(MediaItem.Builder().setUri(if (bottom) blackFrame else clearFrame).setImageDurationMs((lengthUs / 1000).coerceAtLeast(1)).build())
            .setDurationUs(lengthUs).setFrameRate(fps)
            .setEffects(Effects(emptyList(), listOf(Presentation.createForWidthAndHeight(outW, outH, Presentation.LAYOUT_STRETCH_TO_FIT))))
            .build()

    /**
     * The canvas fill behind main-track clips, as its own sequence under everything: a colour, the
     * clip blurred (cover at quarter size, Gaussian blur, scale up, like Windows), or a picture.
     * Null when no clip has one.
     */
    private fun backgroundSequence(p: Project, outW: Int, outH: Int): EditedMediaItemSequence? {
        val main = RenderPlan.visualLayers(p).filter { it.track.id == p.mainTrack?.id }
        if (main.none { p.backgroundOf(it.clip).kind != BackgroundKind.NONE }) return null
        val fps = p.canvas.fps
        val qw = ((outW / 4) / 2 * 2).coerceAtLeast(2); val qh = ((outH / 4) / 2 * 2).coerceAtLeast(2)
        val cover = Presentation.createForWidthAndHeight(outW, outH, Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP)
        val items = mutableListOf<EditedMediaItem>()
        var at = 0L
        for (l in main.sortedBy { it.clip.startUs }) {
            val start = maxOf(l.clip.startUs, at)
            if (l.clip.endUs - start < 1_000) continue
            val bg = p.backgroundOf(l.clip)
            val len = l.clip.endUs - start
            val piece: EditedMediaItem = when (bg.kind) {
                BackgroundKind.NONE -> null
                BackgroundKind.COLOR -> still(solid("editforge-bg-%06x.png".format(bg.color), Color.rgb(bg.color shr 16 and 255, bg.color shr 8 and 255, bg.color and 255)), len, fps,
                    listOf(Presentation.createForWidthAndHeight(outW, outH, Presentation.LAYOUT_STRETCH_TO_FIT)))
                BackgroundKind.IMAGE -> p.media.firstOrNull { it.id == bg.mediaId }?.let(::fileOf)?.let { f -> still(Uri.fromFile(f), len, fps, listOf(cover)) }
                BackgroundKind.BLUR -> {
                    val m = l.media; val f = m?.let(::fileOf)
                    if (m == null || f == null) null else item(p, l.clip, m, f, start, l.clip.endUs, fps, audio = false, video = listOf(
                        Presentation.createForWidthAndHeight(qw, qh, Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP),
                    ) + colorOnly(l.clip.look) + listOf(
                        GaussianBlur(bg.sigma.toFloat()),
                        Presentation.createForWidthAndHeight(outW, outH, Presentation.LAYOUT_STRETCH_TO_FIT),
                    ))
                }
            } ?: continue
            if (start - at >= 1_000) items += gap(start - at, fps, outW, outH, bottom = true)
            items += piece
            at = l.clip.endUs
        }
        if (items.isEmpty()) return null
        if (p.durationUs - at >= 1_000) items += gap(p.durationUs - at, fps, outW, outH, bottom = true)
        return EditedMediaItemSequence.Builder(setOf(C.TRACK_TYPE_VIDEO)).addItems(items).build()
    }

    private fun still(uri: Uri, lengthUs: Long, fps: Int, effects: List<Effect>) =
        EditedMediaItem.Builder(MediaItem.Builder().setUri(uri).setImageDurationMs((lengthUs / 1000).coerceAtLeast(1)).build())
            .setDurationUs(lengthUs).setFrameRate(fps).setEffects(Effects(emptyList(), effects)).build()

    /** One sequence per visual track, top track first, each running the whole project length; the background last. */
    private fun videoSequences(p: Project, outW: Int, outH: Int): List<EditedMediaItemSequence> {
        val byTrack = RenderPlan.visualLayers(p).groupBy { it.track.id }
        val tracks = p.tracks.filter { it.id in byTrack }
        val total = p.durationUs
        val background = backgroundSequence(p, outW, outH)
        return tracks.asReversed().mapIndexedNotNull { i, track ->
            val bottom = i == tracks.size - 1 && background == null
            val items = mutableListOf<EditedMediaItem>()
            var at = 0L
            for (l in byTrack[track.id].orEmpty().sortedBy { it.clip.startUs }) {
                val start = maxOf(l.clip.startUs, at)
                if (l.clip.endUs - start < 1_000) continue
                val m = l.media; val f = m?.let(::fileOf)
                if (m == null || f == null) continue // not on this phone yet: shows as a gap
                if (start - at >= 1_000) items += gap(start - at, p.canvas.fps, outW, outH, bottom)
                items += item(p, l.clip, m, f, start, l.clip.endUs, p.canvas.fps, audio = false, outW = outW, outH = outH)
                at = l.clip.endUs
            }
            if (items.isEmpty()) return@mapIndexedNotNull null
            if (total - at >= 1_000) items += gap(total - at, p.canvas.fps, outW, outH, bottom)
            EditedMediaItemSequence.Builder(setOf(C.TRACK_TYPE_VIDEO)).addItems(items).build()
        } + listOfNotNull(background)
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
                b.addItem(item(p, l.clip, m, f, start, l.clip.endUs, p.canvas.fps, audio = true))
                at = l.clip.endUs
                any = true
            }
            if (any) b.build() else null
        }

    private fun composition(p: Project, width: Int, height: Int): Composition? {
        var visual = videoSequences(p, width, height)
        val text = textSequences(p, width, height)
        // Text only: put it on black, like Windows.
        if (visual.isEmpty() && text.isNotEmpty()) visual = listOf(EditedMediaItemSequence.Builder(setOf(C.TRACK_TYPE_VIDEO))
            .addItem(gap(p.durationUs, p.canvas.fps, width, height, bottom = true)).build())
        val sequences = text + visual + audioSequences(p)
        if (sequences.isEmpty()) return null
        return Composition.Builder(sequences).build()
    }

    // ---- Preview -------------------------------------------------------------------------------

    private fun player(): CompositionPlayer = player ?: CompositionPlayer.Builder(context).build().also { p ->
        p.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) { if (state == Player.STATE_ENDED) pause() }
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                android.util.Log.e("EditForge", "Preview failed", error)
                _problem.value = "Preview stopped: ${error.message ?: error.errorCodeName}"
                _playing.value = false; ticker?.cancel()
                loadedKey = null // try again on the next change
            }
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
        // Media3 checks a composition when it's set and throws on anything it dislikes; that must
        // become a message in the viewer, never a crash of the whole app.
        return try {
            val c = composition(p, w, h) ?: run { loadedKey = null; _problem.value = null; return false }
            player().apply { setComposition(c, atUs / 1000); prepare() }
            loadedKey = key
            _problem.value = null
            true
        } catch (e: Exception) {
            android.util.Log.e("EditForge", "Couldn't build the preview", e)
            loadedKey = null
            _problem.value = "Preview can't show this yet: ${e.message ?: e.javaClass.simpleName}"
            false
        }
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
        val view = androidx.compose.runtime.remember { arrayOfNulls<SurfaceView>(1) }
        AndroidView(factory = { SurfaceView(it).also { v -> view[0] = v; attach(v) } }, modifier = modifier)
        DisposableEffect(Unit) { onDispose { pause(); view[0]?.let(::detach) } }
    }

    /** The view the preview draws into now (a newer one can be attached before the old one is let go). */
    private var surface: SurfaceView? = null

    internal fun attach(v: SurfaceView) {
        surface = v
        player().setVideoSurfaceView(v)
    }

    /**
     * Lets go of [v] if the preview still draws into it. Media3 throws unless the view given is the one
     * it holds (clearVideoSurface() with none crashed 0.9.6 when the editor closed), and taking the
     * preview off the screen must never take the app down.
     */
    internal fun detach(v: SurfaceView) {
        if (surface !== v) return
        surface = null
        runCatching { player?.clearVideoSurfaceView(v) }.onFailure { android.util.Log.w("EditForge", "clearing the preview surface", it) }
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
        val c = runCatching { composition(project, project.canvas.width / 2 * 2, project.canvas.height / 2 * 2) }.getOrElse {
            _export.value = ExportState(0f, "Export failed", error = it.message ?: it.javaClass.simpleName, running = false)
            return
        } ?: run {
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
        try {
            t.start(c, tmp.absolutePath)
        } catch (e: Exception) {
            transformer = null
            _export.value = ExportState(0f, "Export failed", error = e.message ?: e.javaClass.simpleName, running = false)
            return
        }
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
        surface = null
        player?.release()
        player = null
        loadedKey = null
    }
}
