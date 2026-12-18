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
import com.editforge.core.model.ClipSpan
import com.editforge.core.model.Transitions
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
 * - Each visual track is one video sequence per lane, top track first (Media3's compositor draws the
 *   first sequence on top), padded with transparent frames so lower tracks show through. A sequence
 *   plays one clip at a time, so clips that cross-fade or slide (and so play at once) go in
 *   different lanes ([Transitions.lanes]). Every item is fitted to the canvas, or framed by camera
 *   tracking, and keyed if chroma key is on; then its transitions, then the Effects-track clips
 *   over that time, so they change every picture layer but not the text above.
 * - Each unmuted track with sound becomes its own audio sequence(s), mixed together, with the
 *   transitions' cross-fades and the clips' fades ([GainProcessor]).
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
    override val transitions = true
    override val movingEffects = true
    override val personEffects = true

    /** Person masks for person effects (found on this phone; nothing extra syncs). */
    internal val people = com.editforge.core.person.PersonCache(File(context.filesDir, "people"), scope) { m ->
        fileOf(m)?.let { personFrames(context, m, it) }
    }
    override val personProgress: StateFlow<Map<String, Float>> get() = people.progress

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
        // Person effects on the clip's own frames, once the person has been found in its footage.
        if (com.editforge.core.person.PersonFx.active(clip.look) && m.kind != MediaKind.AUDIO) people.masks(m)?.let { fx += PersonEffect(clip, m, it) }
        val cam = clip.camera?.takeIf { m.kind == MediaKind.VIDEO && m.width > 0 && m.height > 0 }
        // The look runs on the picture itself (Windows: at its fitted/placed size); for camera clips on
        // the framed result, as on Windows, so a zoomed-in camera doesn't magnify blur or grain.
        if (cam == null) fx += lookEffects(clip.look, clip.startUs)
        if (clip.opacityAnimated || clip.opacity < 0.999) fx += OpacityEffect(clip)
        fx += when {
            cam != null -> CameraEffect(clip, cam, m, outW, outH)
            clip.placed -> CornerPinEffect(p, clip, outW, outH)
            else -> Presentation.createForWidthAndHeight(outW, outH, Presentation.LAYOUT_SCALE_TO_FIT)
        }
        if (cam != null) fx += lookEffects(clip.look, clip.startUs)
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

    private fun gap(lengthUs: Long, fps: Int, outW: Int, outH: Int, bottom: Boolean, extra: List<Effect> = emptyList()) =
        EditedMediaItem.Builder(MediaItem.Builder().setUri(if (bottom) blackFrame else clearFrame).setImageDurationMs((lengthUs / 1000).coerceAtLeast(1)).build())
            .setDurationUs(lengthUs).setFrameRate(fps)
            .setEffects(Effects(emptyList(), listOf(Presentation.createForWidthAndHeight(outW, outH, Presentation.LAYOUT_STRETCH_TO_FIT)) + extra))
            .build()

    /**
     * The Effects-track clips that overlap timeline [fromUs, toUs), as effects for a canvas-sized
     * layer: each clip's look, on only for its own time, its moving effects on its own clock.
     */
    private fun overEffects(p: Project, fromUs: Long, toUs: Long): List<Effect> =
        RenderPlan.effectClips(p).filter { it.endUs > fromUs && it.startUs < toUs }
            .flatMap { lookEffects(it.look, clockUs = it.startUs, gate = it.startUs until it.endUs) }

    /** A black gap at the bottom of the picture, with the Effects track over it (a flash over black still flashes). */
    private fun bottomGap(p: Project, fromUs: Long, toUs: Long, outW: Int, outH: Int) =
        gap(toUs - fromUs, p.canvas.fps, outW, outH, bottom = true, extra = overEffects(p, fromUs, toUs))

    /**
     * The overlay effects of the Effects track (snow, sparkles…) as one transparent, canvas-sized
     * layer over the picture (under text, which stays readable): each drawn only in its clip's time.
     */
    private fun overlaySequence(p: Project, outW: Int, outH: Int): EditedMediaItemSequence? {
        val fx = RenderPlan.effectClips(p).flatMap { c ->
            c.look.effects.filter { it.kind.overlay && it.amount > 0 }.map { overlayEffect(it.kind, it.amount, c.startUs, c.startUs until c.endUs) }
        }
        if (fx.isEmpty() || p.durationUs <= 0) return null
        return EditedMediaItemSequence.Builder(setOf(C.TRACK_TYPE_VIDEO))
            .addItem(gap(p.durationUs, p.canvas.fps, outW, outH, bottom = false, extra = fx)).build()
    }

    /** One item of a lane, at timeline [startUs, endUs). */
    private class Piece(val startUs: Long, val endUs: Long, val item: EditedMediaItem)

    /** A lane's pieces in order, with gaps (black at the bottom of the picture, else see-through) between and after. */
    private fun laneSequence(p: Project, pieces: List<Piece>, outW: Int, outH: Int, bottom: Boolean): EditedMediaItemSequence? {
        if (pieces.isEmpty()) return null
        val items = mutableListOf<EditedMediaItem>()
        var at = 0L
        fun fill(to: Long) {
            if (to - at < 1_000) return
            items += if (bottom) bottomGap(p, at, to, outW, outH) else gap(to - at, p.canvas.fps, outW, outH, bottom = false)
        }
        for (pc in pieces.sortedBy { it.startUs }) {
            if (pc.endUs - maxOf(pc.startUs, at) < 1_000) continue
            fill(pc.startUs)
            items += pc.item
            at = maxOf(at, pc.endUs)
        }
        fill(p.durationUs)
        return EditedMediaItemSequence.Builder(setOf(C.TRACK_TYPE_VIDEO)).addItems(items).build()
    }

    /** A video clip's frame at source time [sourceUs], as a picture for held frames (cached); null if it can't be read. */
    private fun heldFrame(m: Media, file: File, sourceUs: Long): File? {
        val out = File(context.cacheDir, "hold-${m.sha256 ?: m.id}-$sourceUs.png")
        if (out.isFile) return out
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(file.absolutePath)
            val s = minOf(1f, 1920f / maxOf(m.width, m.height, 1))
            val w = (m.width * s).roundToInt().coerceAtLeast(2); val h = (m.height * s).roundToInt().coerceAtLeast(2)
            val bmp = frameAt(r, sourceUs.coerceIn(0, maxOf(0, m.durationUs - 1)), w, h) ?: return null
            out.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bmp.recycle()
            out
        } catch (e: Exception) {
            android.util.Log.w("EditForge", "couldn't read a frame to hold", e)
            null
        } finally {
            r.release()
        }
    }

    /**
     * A visual clip as it plays with its transitions ([sp]): its first frame held before its footage
     * where the source has none to spare, the footage (run on past the clip's own ends), its last frame
     * held after. Every piece gets the clip's look and placement, then [after] (its transitions and the
     * Effects track over it).
     */
    private fun visualPieces(p: Project, sp: ClipSpan, m: Media, file: File, outW: Int, outH: Int, after: (Long, Long) -> List<Effect>): List<Piece> {
        val clip = sp.clip
        val fps = p.canvas.fps
        fun effects(from: Long, to: Long) = look(p, clip, m, outW, outH) + after(from, to)
        fun still(uri: Uri, from: Long, to: Long) = Piece(from, to, still(uri, to - from, fps, effects(from, to)))
        if (m.kind == MediaKind.IMAGE) return listOf(still(Uri.fromFile(file), sp.startUs, sp.endUs))
        val realStart = sp.startUs + sp.headHoldUs
        val realEnd = sp.endUs - sp.tailHoldUs
        val srcStart = sp.inUs
        val srcEnd = sp.inUs + ((realEnd - realStart) * clip.speed).toLong()
        val out = mutableListOf<Piece>()
        if (sp.headHoldUs >= 1_000) heldFrame(m, file, srcStart)?.let { out += still(Uri.fromFile(it), sp.startUs, realStart) }
        if (realEnd - realStart >= 1_000) {
            val item = MediaItem.Builder().setUri(Uri.fromFile(file)).setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder().setStartPositionUs(srcStart).setEndPositionUs(srcEnd).build(),
            ).build()
            out += Piece(realStart, realEnd, EditedMediaItem.Builder(item)
                .setDurationUs(maxOf(m.durationUs, srcEnd, 1))
                .setRemoveAudio(true)
                .setSpeed(speedOf(clip.speed))
                .setEffects(Effects(emptyList(), effects(realStart, realEnd)))
                .build())
        }
        if (sp.tailHoldUs >= 1_000) heldFrame(m, file, (srcEnd - 1_000_000L / fps).coerceAtLeast(srcStart))?.let { out += still(Uri.fromFile(it), realEnd, sp.endUs) }
        return out
    }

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
                    listOf(Presentation.createForWidthAndHeight(outW, outH, Presentation.LAYOUT_STRETCH_TO_FIT)) + overEffects(p, start, l.clip.endUs))
                BackgroundKind.IMAGE -> p.media.firstOrNull { it.id == bg.mediaId }?.let(::fileOf)?.let { f -> still(Uri.fromFile(f), len, fps, listOf(cover) + overEffects(p, start, l.clip.endUs)) }
                BackgroundKind.BLUR -> {
                    val m = l.media; val f = m?.let(::fileOf)
                    if (m == null || f == null) null else item(p, l.clip, m, f, start, l.clip.endUs, fps, audio = false, video = listOf(
                        Presentation.createForWidthAndHeight(qw, qh, Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP),
                    ) + colorOnly(l.clip.look) + listOf(
                        GaussianBlur(bg.sigma.toFloat()),
                        Presentation.createForWidthAndHeight(outW, outH, Presentation.LAYOUT_STRETCH_TO_FIT),
                    ) + overEffects(p, start, l.clip.endUs))
                }
            } ?: continue
            if (start - at >= 1_000) items += bottomGap(p, at, start, outW, outH)
            items += piece
            at = l.clip.endUs
        }
        if (items.isEmpty()) return null
        if (p.durationUs - at >= 1_000) items += bottomGap(p, at, p.durationUs, outW, outH)
        return EditedMediaItemSequence.Builder(setOf(C.TRACK_TYPE_VIDEO)).addItems(items).build()
    }

    private fun still(uri: Uri, lengthUs: Long, fps: Int, effects: List<Effect>) =
        EditedMediaItem.Builder(MediaItem.Builder().setUri(uri).setImageDurationMs((lengthUs / 1000).coerceAtLeast(1)).build())
            .setDurationUs(lengthUs).setFrameRate(fps).setEffects(Effects(emptyList(), effects)).build()

    /**
     * The visual tracks, top track first and each track's lanes top lane first, each sequence running
     * the whole project length; the background last. Of two clips in a dissolve, whichever is drawn on
     * top fades (the incoming one in, or the outgoing one out), so the mix is the same either way.
     */
    private fun videoSequences(p: Project, outW: Int, outH: Int, simple: Boolean = false): List<EditedMediaItemSequence> {
        // Simple: the main track alone, as plain cuts in one sequence (the fallback preview).
        val byTrack = RenderPlan.visualLayers(p).filter { !simple || it.track.id == p.mainTrack?.id }.groupBy { it.track.id }
        val tracks = p.tracks.filter { it.id in byTrack }
        val spans = if (simple) emptyMap() else Transitions.spans(p)
        val background = if (simple) null else backgroundSequence(p, outW, outH)
        return tracks.asReversed().flatMapIndexed { i, track ->
            val layers = byTrack[track.id].orEmpty()
            val trackSpans = layers.map { spans[it.clip.id] ?: ClipSpan.plain(it.clip) }
            val lane = Transitions.lanes(trackSpans)
            // Who's on top in each cross-fade.
            val fadesIn = HashSet<String>(); val fadesOut = HashSet<String>()
            for (l in layers) {
                val next = Transitions.active(p, l.clip)?.second ?: continue
                if ((lane[next.id] ?: 0) > (lane[l.clip.id] ?: 0)) fadesIn += next.id else fadesOut += l.clip.id
            }
            val pieces = layers.zip(trackSpans).flatMap { (l, sp) ->
                val m = l.media; val f = m?.let(::fileOf)
                if (m == null || f == null) return@flatMap emptyList() // not on this phone yet: shows as a gap
                val transition = transitionEffect(sp, fadeIn = l.clip.id in fadesIn, fadeOut = l.clip.id in fadesOut)
                visualPieces(p, sp, m, f, outW, outH) { from, to -> listOfNotNull(transition) + overEffects(p, from, to) }
                    .map { (lane[l.clip.id] ?: 0) to it }
            }
            val lanes = (pieces.maxOfOrNull { it.first } ?: -1) downTo 0
            lanes.mapNotNull { n ->
                val bottom = i == tracks.size - 1 && n == 0 && background == null
                laneSequence(p, pieces.filter { it.first == n }.map { it.second }, outW, outH, bottom)
            }
        } + listOfNotNull(background)
    }

    /**
     * Sound, one sequence per lane of each track: each clip's real footage (held frames are silent, as
     * on Windows), at its volume, with the cross-fades of its transitions and its own fades.
     */
    private fun audioSequences(p: Project): List<EditedMediaItemSequence> {
        val spans = Transitions.spans(p)
        return RenderPlan.audioLayers(p).groupBy { it.track.id }.values.flatMap { layers ->
            // Where each clip's real sound plays.
            val real = layers.associate { l ->
                val sp = spans[l.clip.id] ?: ClipSpan.plain(l.clip)
                l.clip.id to (sp to sp.copy(startUs = sp.startUs + sp.headHoldUs, endUs = sp.endUs - sp.tailHoldUs))
            }
            val lane = Transitions.lanes(real.values.map { it.second })
            val count = (lane.values.maxOrNull() ?: -1) + 1
            (0 until count).mapNotNull { n ->
                val b = EditedMediaItemSequence.Builder(setOf(C.TRACK_TYPE_AUDIO))
                var at = 0L
                var any = false
                for (l in layers.filter { lane[it.clip.id] == n }.sortedBy { real[it.clip.id]!!.second.startUs }) {
                    val m = l.media ?: continue
                    val f = fileOf(m) ?: continue
                    val (sp, r) = real[l.clip.id]!!
                    val start = maxOf(r.startUs, at)
                    if (r.endUs - start < 1_000) continue
                    if (start > at) b.addGap(start - at)
                    val srcStart = sp.inUs + ((start - r.startUs) * l.clip.speed).toLong()
                    val srcEnd = sp.inUs + ((r.endUs - r.startUs) * l.clip.speed).toLong()
                    val item = MediaItem.Builder().setUri(Uri.fromFile(f)).setClippingConfiguration(
                        MediaItem.ClippingConfiguration.Builder().setStartPositionUs(srcStart).setEndPositionUs(srcEnd).build(),
                    ).build()
                    val gain = GainProcessor(sp, start)
                    b.addItem(EditedMediaItem.Builder(item)
                        .setDurationUs(maxOf(m.durationUs, srcEnd, 1))
                        .setRemoveVideo(true)
                        .setSpeed(speedOf(l.clip.speed))
                        .setEffects(Effects(volumeOf(l.clip.volume) + listOfNotNull(gain.takeIf { it.needed }), emptyList()))
                        .build())
                    at = r.endUs
                    any = true
                }
                if (any) b.build() else null
            }
        }
    }

    @androidx.annotation.VisibleForTesting
    internal fun composition(p: Project, width: Int, height: Int, simple: Boolean = false): Composition? {
        var visual = videoSequences(p, width, height, simple)
        val text = if (simple) emptyList() else textSequences(p, width, height)
        // Text only: put it on black, like Windows.
        if (visual.isEmpty() && text.isNotEmpty()) visual = listOf(EditedMediaItemSequence.Builder(setOf(C.TRACK_TYPE_VIDEO))
            .addItem(bottomGap(p, 0, p.durationUs, width, height)).build())
        val overlay = if (simple || visual.isEmpty()) null else overlaySequence(p, width, height)
        val sequences = text + listOfNotNull(overlay) + visual + audioSequences(p)
        if (sequences.isEmpty()) return null
        return Composition.Builder(sequences).build()
    }

    // ---- Preview -------------------------------------------------------------------------------

    /** Whether the current player composites several video inputs. */
    private var playerMulti = false

    /**
     * The preview player. Text, overlays, the canvas fill and transition lanes are each their own
     * video sequence; the player's default graph takes one video input and fails on a second (it only
     * logs a warning), so a project with several gets the multi-input graph that export uses. A
     * project with one keeps the default, which is what 0.9 previewed with.
     */
    private fun player(multi: Boolean): CompositionPlayer {
        player?.let { if (playerMulti == multi) return it; it.release(); player = null }
        val b = CompositionPlayer.Builder(context)
        if (multi) b.setVideoGraphFactory(androidx.media3.effect.MultipleInputVideoGraph.Factory())
        return b.build().also { p ->
            p.addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(state: Int) { if (state == Player.STATE_ENDED) pause() }
                override fun onPlayerError(error: androidx.media3.common.PlaybackException) = failed(error)
            })
            surface?.let { p.setVideoSurfaceView(it) }
            player = p
            playerMulti = multi
        }
    }

    /** What the preview is showing: everything, or (after the full preview failed) the main track only. */
    private var simpleFor: Any? = null
    private var shown: Project? = null
    private var shownSummary = ""

    private val _report = MutableStateFlow<String?>(null)
    /** A full account of the last preview failure (device, error chain, what was being played), to share. */
    val report: StateFlow<String?> = _report
    fun dismissReport() { _report.value = null }

    private fun failed(error: Throwable) {
        android.util.Log.e("EditForge", "Preview failed", error)
        _playing.value = false; ticker?.cancel()
        val root = generateSequence(error) { it.cause }.last()
        val why = "${root.javaClass.simpleName}${root.message?.let { ": $it" } ?: ""}"
        _report.value = describe(error)
        val p = shown
        val key = (loadedKey as? Pair<*, *>)?.first
        loadedKey = null // try again on the next change
        if (p != null && simpleFor == null && key != null) {
            // Fall back to the main track alone on the one-input player, so there's still something to see.
            simpleFor = key
            _problem.value = "Full preview failed ($why). Showing the main track only; export still has everything."
            main.post { load(p, _position.value) }
        } else {
            _problem.value = "Preview stopped: $why"
        }
    }

    private fun describe(error: Throwable): String {
        val version = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull()
        return "EditForge $version preview · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · ${Build.MANUFACTURER} ${Build.MODEL}\n" +
            "${java.util.Date()} · ${if (playerMulti) "multi-input" else "single-input"} graph\n$shownSummary\n\n" + error.stackTraceToString()
    }

    private fun previewSize(p: Project): Pair<Int, Int> {
        val s = minOf(1f, 960f / maxOf(p.canvas.width, p.canvas.height))
        return ((p.canvas.width * s).roundToInt() / 2 * 2) to ((p.canvas.height * s).roundToInt() / 2 * 2)
    }

    /** Loads [p] if it changed since last time; false if there is nothing to play. */
    private fun load(p: Project, atUs: Long): Boolean {
        people.need(p)
        val key = p.copy(name = "") to (RenderPlan.usedMedia(p).map { fileOf(it) != null } + people.version.value)
        if (key == loadedKey) return true
        val (w, h) = previewSize(p)
        // Media3 checks a composition when it's set and throws on anything it dislikes; that must
        // become a message in the viewer, never a crash of the whole app.
        return try {
            val simple = simpleFor == key.first
            if (!simple) simpleFor = null
            val c = composition(p, w, h, simple) ?: run { loadedKey = null; _problem.value = null; return false }
            val videoInputs = c.sequences.count { C.TRACK_TYPE_VIDEO in it.trackTypes }
            shown = p
            shownSummary = "${if (simple) "main track only · " else ""}${c.sequences.size} sequences, $videoInputs with pictures: " +
                c.sequences.joinToString(" | ") { sq -> sq.editedMediaItems.joinToString(",") { it.durationUs.div(1000).toString() + "ms" } }
            player(multi = videoInputs > 1).apply { setComposition(c, atUs / 1000); prepare() }
            loadedKey = key
            if (!simple) _problem.value = null
            true
        } catch (e: Exception) {
            android.util.Log.e("EditForge", "Couldn't build the preview", e)
            loadedKey = null
            _report.value = describe(e)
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
        player?.setVideoSurfaceView(v) // a player made later picks up [surface] itself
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
        // Person effects need the person found in their footage first.
        if (people.pending(project).isNotEmpty() && missing(project).isEmpty()) {
            _export.value = ExportState(0f, "Finding the person…")
            exportJob = scope.launch {
                people.await(project) { p -> _export.value = ExportState(0f, "Finding the person… ${(p * 100).toInt()}%") }
                _export.value = null
                if (people.pending(project).isEmpty()) startExport(project)
                else _export.value = ExportState(0f, "Export failed", error = "Couldn't find the person in a clip.", running = false)
            }
            return
        }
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

    init {
        // Masks just found: rebuild the preview so the person effects show.
        scope.launch {
            people.version.collect { v ->
                if (v > 0 && !_playing.value) shown?.let { p -> loadedKey = null; seek(p, _position.value) }
            }
        }
    }

    fun release() {
        people.close()
        pause()
        surface = null
        player?.release()
        player = null
        loadedKey = null
    }
}
