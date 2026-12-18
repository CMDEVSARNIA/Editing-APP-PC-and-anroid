package com.editforge.desktop.media

import com.editforge.core.model.Background
import com.editforge.core.model.BackgroundKind
import com.editforge.core.model.CameraTrack
import com.editforge.core.geometry.Homography
import com.editforge.core.geometry.Pt
import com.editforge.core.geometry.UNIT_SQUARE
import com.editforge.core.model.Clip
import com.editforge.core.model.ClipSpan
import com.editforge.core.model.TransitionEdge
import com.editforge.core.model.TransitionKind
import com.editforge.core.model.Transitions
import com.editforge.core.model.LayerGeometry
import com.editforge.core.model.CropRect
import com.editforge.core.model.EffectKind
import com.editforge.core.model.FxMath
import com.editforge.core.model.Look
import com.editforge.core.model.Media
import com.editforge.core.model.MediaKind
import com.editforge.core.model.Overlays
import com.editforge.core.model.Project
import com.editforge.core.model.RenderPlan
import com.editforge.core.model.TextAlign
import com.editforge.core.model.TextStyle
import com.editforge.core.person.PersonFx
import com.editforge.core.person.PersonMasks
import com.editforge.core.person.Segmenter
import java.io.File
import java.util.Locale
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Turns a project (or a stretch of it) into one ffmpeg command. Export and preview both use this,
 * so the preview shows exactly what the export will contain.
 *
 * Video: a black canvas, then every visual clip overlaid in layer order (fit inside the canvas,
 * centered, speed applied), then text clips drawn on top. Audio: every audible clip trimmed, sped
 * up/down, volume-adjusted, delayed to its place, mixed.
 *
 * Text and the font go to [workDir] and ffmpeg runs there, so filter arguments never contain paths
 * that need escaping.
 */
class RenderGraph(
    private val project: Project,
    /** How this ffmpeg takes a filter graph from a file (`-/filter_complex` from 7.0, `-filter_complex_script` before). */
    private val scriptArgs: (String) -> List<String>,
    private val fileOf: (Media) -> File?,
    private val hasAudio: (File) -> Boolean,
    private val fromUs: Long,
    private val toUs: Long,
    private val width: Int,
    private val height: Int,
    private val fps: Int,
    private val workDir: File,
    private val fontFile: File,
    /** Starts a moved/pinned layer (warped outside FFmpeg, see [LayerFeed]); returns the URL to read it from. */
    private val feed: (LayerFeed) -> String = { error("this render has no layer feeds") },
    /** Serves frames drawn here (width, height, count, frame n as RGBA); returns the URL to read them from. */
    private val generate: (Int, Int, Int, (Int) -> ByteArray) -> String = { _, _, _, _ -> error("this render has no layer feeds") },
    /** The empty canvas's colour (white too when matting a layer out, see DesktopMediaEngine.layerSplit). */
    private val base: String = "black",
    /** Decoder threads per input (0: FFmpeg's choice, every core). Previews use few, so the editor stays smooth. */
    private val threads: Int = 0,
    /**
     * Scrubbing: each video shows its nearest earlier keyframe, which decodes at once (an exact frame
     * can need up to a second of video decoded). Not for export.
     */
    private val keyframesOnly: Boolean = false,
    /** A media file's person masks, if this device has worked them out (person effects are skipped until then). */
    private val masks: (Media) -> PersonMasks? = { null },
) {
    val durationUs: Long get() = (toUs - fromUs).coerceAtLeast(1)

    private val inputs = mutableListOf<String>()
    private var inputCount = 0
    private val filters = mutableListOf<String>()

    /** Clips as they play with their transitions (see [ClipSpan]). */
    private val spans = Transitions.spans(project)
    private fun span(c: Clip) = spans[c.id] ?: ClipSpan.plain(c)

    /** Media the range needs but this device doesn't have (yet). */
    val missing: List<Media> = ((RenderPlan.visualLayers(project) + RenderPlan.audioLayers(project))
        .filter { overlaps(it.clip) }.mapNotNull { it.media } + RenderPlan.backgroundMedia(project))
        .filter { fileOf(it) == null }.distinctBy { it.id }

    private fun overlaps(c: Clip) = span(c).let { it.endUs > fromUs && it.startUs < toUs }
    private fun s(us: Long) = Ffmpeg.secs(us)
    private fun f(v: Double) = String.format(Locale.US, "%.6f", v)

    private data class Input(val index: Int, val clip: Clip, val media: Media, val file: File, val offUs: Long, val lenUs: Long,
                             val headPadUs: Long = 0, val tailPadUs: Long = 0, val skipUs: Long = 0)


    /**
     * A clip's part of this range: where it goes ([offUs], [lenUs]), where its source starts and how
     * much real footage to read, and how long its first / last frame is held around that.
     */
    private data class Seg(val offUs: Long, val lenUs: Long, val srcUs: Long, val realUs: Long, val headPadUs: Long, val tailPadUs: Long,
                           val skipUs: Long = 0)

    private fun seg(sp: ClipSpan): Seg {
        val segStart = maxOf(sp.startUs, fromUs); val segEnd = minOf(sp.endUs, toUs)
        val len = segEnd - segStart
        val rs = sp.startUs + sp.headHoldUs; val re = maxOf(rs, sp.endUs - sp.tailHoldUs)
        if (segStart >= re && re > rs) {
            // All of it is after the footage ends: seeking there reads nothing, so read the footage's last
            // moments, hold its last frame and drop what was read ([Seg.skipUs]).
            val lead = minOf(250_000L, re - rs)
            return Seg(segStart - fromUs, len, sp.sourceUs(re - lead), lead, 0, len, skipUs = lead)
        }
        val a = segStart.coerceIn(rs, re); val b = segEnd.coerceIn(rs, re)
        val real = maxOf(b - a, minOf(1_000_000L / fps, len)) // at least a frame of footage
        val head = (a - segStart).coerceIn(0, len)
        return Seg(segStart - fromUs, len, sp.sourceUs(a), real, head, (len - head - real).coerceAtLeast(0))
    }

    /** The input arguments reading a clip's part of this range from [file]. */
    private fun inputArgs(sp: ClipSpan, media: Media, file: File): List<String> {
        val g = seg(sp)
        val th = if (threads > 0) listOf("-threads", "$threads") else emptyList()
        return if (media.kind == MediaKind.IMAGE) th + listOf("-loop", "1", "-framerate", fps.toString(), "-t", s(g.lenUs), "-i", file.path)
        else th + (if (keyframesOnly) listOf("-skip_frame", "nokey", "-noaccurate_seek") else emptyList()) +
            listOf("-ss", s(g.srcUs), "-t", s((g.realUs * sp.clip.speed).toLong()), "-i", file.path)
    }

    /** Holds the first / last frame where a transition runs past the footage (source time, before retiming). */
    private fun holds(sp: ClipSpan, media: Media): String {
        if (media.kind == MediaKind.IMAGE) return ""
        val g = seg(sp)
        if (g.headPadUs <= 0 && g.tailPadUs <= 0) return ""
        val k = sp.clip.speed
        return "tpad=start_mode=clone:start_duration=${s((g.headPadUs * k).toLong())}:stop_mode=clone:stop_duration=${s((g.tailPadUs * k).toLong())}," +
            (if (g.skipUs > 0) "trim=start=${s((g.skipUs * k).toLong())}," else "")
    }

    private fun addInput(sp: ClipSpan, media: Media, file: File): Input {
        val g = seg(sp)
        inputs += inputArgs(sp, media, file)
        return Input(inputCount++, sp.clip, media, file, g.offUs, g.lenUs, g.headPadUs, g.tailPadUs, g.skipUs)
    }

    /** 0 → 1 across a transition, as an FFmpeg expression of t (seconds into this render). */
    private fun progress(e: TransitionEdge) =
        "clip((t-${f((e.fromUs - fromUs) / 1_000_000.0)})/${f(e.durationUs / 1_000_000.0)},0,1)"

    /**
     * Fades the picture in (alpha) across [e]. fade only takes a start ≥ 0, so the timestamps are
     * moved to start at the transition for it and back again: a frame in the middle of a dissolve
     * gets the right mix even when the render starts there.
     */
    private fun fadeIn(e: TransitionEdge): String {
        val k = f((fromUs - e.fromUs) / 1_000_000.0)
        return "format=yuva420p,setpts=PTS+($k)/TB,fade=t=in:st=0:d=${f(e.durationUs / 1_000_000.0)}:alpha=1,setpts=PTS-($k)/TB,"
    }

    /** Dip to black: black over everything so far, fading in (out = false) or away (out = true) across [e]. */
    private fun dip(e: TransitionEdge, under: String, i: Int, away: Boolean): String {
        val skip = maxOf(0L, fromUs - e.fromUs)
        if (skip >= e.durationUs || e.fromUs >= toUs) return under
        val d = f(e.durationUs / 1_000_000.0)
        filters += "color=c=black:s=${width}x$height:r=$fps:d=$d,format=yuva420p,fade=t=${if (away) "out" else "in"}:st=0:d=$d:alpha=1," +
            "trim=start=${f(skip / 1_000_000.0)},setpts=PTS-STARTPTS+${f(maxOf(0L, e.fromUs - fromUs) / 1_000_000.0)}/TB[dk$i${if (away) "a" else "b"}]"
        val out = "dd$i${if (away) "a" else "b"}"
        filters += "[$under][dk$i${if (away) "a" else "b"}]overlay=0:0:eof_action=pass[$out]"
        return out
    }

    /** ffmpeg arguments for the inputs and filter graph; outputs are labelled [vout] and [aout]. */
    fun build(video: Boolean = true, audio: Boolean = true): List<String> {
        val byClip = HashMap<String, Input>()
        fun inputFor(clip: Clip, media: Media, file: File) = byClip.getOrPut(clip.id) { addInput(span(clip), media, file) }

        if (video) {
            filters += "color=c=$base:s=${width}x$height:r=$fps:d=${s(durationUs)}[base]"
            var last = "base"
            RenderPlan.visualLayers(project).filter { overlaps(it.clip) }.forEachIndexed { i, layer ->
                val media = layer.media ?: return@forEachIndexed
                val file = fileOf(media) ?: return@forEachIndexed
                val inp = inputFor(layer.clip, media, file)
                val sp = span(layer.clip)
                val off = inp.offUs / 1_000_000.0
                val speed = if (media.kind == MediaKind.IMAGE) 1.0 else layer.clip.speed
                val srcStart = sp.sourceUs(inp.offUs + fromUs)
                // Transitions: the incoming clip fades in (dissolve) or slides in over the outgoing one, which slides out.
                val enter = sp.enter; val exit = sp.exit
                val fade = if (enter?.kind == TransitionKind.DISSOLVE || (enter?.kind == TransitionKind.SLIDE && layer.clip.camera != null)) fadeIn(enter) else ""
                val shift = buildString {
                    if (enter?.kind == TransitionKind.SLIDE) append("+W*(1-${progress(enter)})")
                    if (exit?.kind == TransitionKind.SLIDE) append("-W*${progress(exit)}")
                }
                val cam = layer.clip.camera?.takeIf { media.kind == MediaKind.VIDEO && media.width > 0 && media.height > 0 }
                val end = (inp.offUs + inp.lenUs) / 1_000_000.0
                val retime = "setpts=(PTS-STARTPTS)/${f(speed)}+${f(off)}/TB,"
                val rect = if (layer.clip.placed) LayerGeometry.baseRect(project, layer.clip, width, height) ?: return@forEachIndexed else null
                // Canvas fill behind a main-track clip (colour, the clip blurred, or a picture).
                var src = "[${inp.index}:v]"
                val hold = holds(sp, media)
                if (hold.isNotEmpty()) { filters += "$src${hold.dropLast(1)}[h$i]"; src = "[h$i]" }
                background(project.backgroundOf(layer.clip), i, inp, retime, src)?.let { bg ->
                    if (bg.second) src = "[src$i]"
                    var bgl = "bg$i"
                    if (fade.isNotEmpty()) { filters += "[$bgl]${fade.dropLast(1)}[bgf$i]"; bgl = "bgf$i" }
                    filters += "[$last][$bgl]overlay=x='0$shift':y=0:eof_action=pass:enable='between(t,${f(off)},${f(end)})'[b$i]"
                    last = "b$i"
                }
                if (rect != null) {
                    // The layer is decoded again by its own ffmpeg (see LayerFeed); this copy isn't needed.
                    if (src != "[${inp.index}:v]") filters += "${src}nullsink"
                    val pp = person(layer.clip, media, sp, "pp$i")
                    val feedInputs = inputArgs(sp, media, file) + (pp?.inputs?.flatten() ?: emptyList())
                    placed(feedInputs, "[0:v]" + holds(sp, media) + chroma(layer.clip) + (pp?.chain?.invoke(pp.inputs.indices.map { "[${it + 1}:v]" }) ?: ""),
                        layer.clip, rect, inp.offUs, inp.lenUs, retime, "v$i", fade)
                    filters += "[$last][v$i]overlay=x='0$shift':y=0:eof_action=pass:enable='between(t,${f(off)},${f(end)})'[o$i]"
                } else {
                    // Chroma key and camera work in source time (t = 0 at the segment's first source frame), before retiming.
                    // The look runs on the frame at its final size (the canvas for camera clips, the fitted size otherwise).
                    val fit = fitInside(media.width, media.height).takeIf { !layer.clip.look.isEmpty && cam == null }
                    val pp = person(layer.clip, media, sp, "pp$i")
                    val personChain = pp?.let { p -> p.chain(p.inputs.map { args -> inputs += args; "[${inputCount++}:v]" }) } ?: ""
                    filters += src + chroma(layer.clip) + personChain +
                        (if (cam != null) camera(cam, media, srcStart, (inp.lenUs * layer.clip.speed).toLong()) +
                            look(layer.clip, width, height, localS = (inp.offUs + fromUs - layer.clip.startUs) / 1e6) else "") +
                        retime +
                        when {
                            cam != null -> ""
                            fit != null -> "scale=${fit.first}:${fit.second}," + look(layer.clip, fit.first, fit.second,
                                localS = (inp.offUs + fromUs - layer.clip.startUs) / 1e6, placeS = off)
                            else -> "scale=$width:$height:force_original_aspect_ratio=decrease,"
                        } + fade + "setsar=1[v$i]"
                    filters += "[$last][v$i]overlay=x='(W-w)/2$shift':y=(H-h)/2:eof_action=pass:enable='between(t,${f(off)},${f(end)})'[o$i]"
                }
                last = "o$i"
                if (exit?.kind == TransitionKind.BLACK) last = dip(exit, last, i, away = false)
                if (enter?.kind == TransitionKind.BLACK) last = dip(enter, last, i, away = true)
            }
            last = effects(last)
            RenderPlan.textClips(project).filter { overlaps(it) }.forEachIndexed { i, clip ->
                val text = clip.text.orEmpty()
                val txt = File(workDir, "text-${Integer.toHexString(text.hashCode())}-${text.length}.txt").apply { if (!isFile) writeText(text) }
                val segStart = maxOf(clip.startUs, fromUs); val segEnd = minOf(clip.endUs, toUs)
                val a = (segStart - fromUs) / 1_000_000.0
                val b = (segEnd - fromUs) / 1_000_000.0
                val st = clip.style
                val size = LayerGeometry.fontPx(height, st)
                val draw = drawText(st, size, txt.name)
                val pad = (size * 0.4).roundToInt()
                fun x(boxW: String) = when (st.align) {
                    TextAlign.LEFT -> "$pad"; TextAlign.CENTER -> "($boxW-text_w)/2"; TextAlign.RIGHT -> "$boxW-text_w-$pad"
                }
                if (clip.placed) {
                    // Text as its own transparent layer, so it can be moved, pinned or attached like footage.
                    val (bw, bh) = LayerGeometry.textBoxSize(text, width, height, st)
                    val rect = LayerGeometry.baseRect(project, clip, width, height) ?: return@forEachIndexed
                    placed(emptyList(), "color=c=black@0:s=${bw}x$bh:r=$fps:d=${s(segEnd - segStart)},format=yuva420p," +
                        draw + "x=${x("w")}:y=(h-text_h)/2,", clip, rect, segStart - fromUs, segEnd - segStart, "setpts=PTS-STARTPTS+${f(a)}/TB,", "tl$i")
                    filters += "[$last][tl$i]overlay=0:0:eof_action=pass:enable='between(t,${f(a)},${f(b)})'[t$i]"
                } else {
                    val margin = (width * 0.05).roundToInt()
                    val bx = when (st.align) { TextAlign.LEFT -> "${margin + pad}"; TextAlign.CENTER -> "(w-text_w)/2"; TextAlign.RIGHT -> "w-text_w-${margin + pad}" }
                    filters += "[$last]" + draw + "x=$bx:y=h*0.72-text_h/2:enable='between(t,${f(a)},${f(b)})'[t$i]"
                }
                last = "t$i"
            }
            filters += "[$last]null[vout]"
        }

        if (audio) {
            val labels = mutableListOf<String>()
            RenderPlan.audioLayers(project).filter { overlaps(it.clip) }.forEachIndexed { i, layer ->
                val media = layer.media ?: return@forEachIndexed
                val file = fileOf(media) ?: return@forEachIndexed
                if (!hasAudio(file)) return@forEachIndexed
                val inp = inputFor(layer.clip, media, file)
                if (inp.skipUs > 0) return@forEachIndexed // only a held picture here: no sound
                val sp = span(layer.clip)
                val delayMs = (inp.offUs + inp.headPadUs) / 1000
                // Transitions cross-fade the sound over the same window as the picture.
                val c = layer.clip
                val ramps = listOfNotNull(sp.enter?.let { progress(it) }, sp.exit?.let { "(1-${progress(it)})" },
                    // The clip's own fade in / out.
                    c.fadeInUs.takeIf { it > 0 }?.let { "clip((t-${f((c.startUs - fromUs) / 1e6)})/${f(it / 1e6)},0,1)" },
                    c.fadeOutUs.takeIf { it > 0 }?.let { "clip((${f((c.endUs - fromUs) / 1e6)}-t)/${f(it / 1e6)},0,1)" })
                    .joinToString("") { ",volume='$it':eval=frame" }
                filters += "[${inp.index}:a]asetpts=PTS-STARTPTS,aformat=sample_rates=48000:channel_layouts=stereo," +
                    atempo(layer.clip.speed) + "volume=${f(layer.clip.volume)},adelay=$delayMs|$delayMs$ramps[a$i]"
                labels += "[a$i]"
            }
            filters += if (labels.isEmpty()) "anullsrc=r=48000:cl=stereo,atrim=0:${s(durationUs)}[aout]"
            else labels.joinToString("") + "amix=inputs=${labels.size}:normalize=0:duration=longest,apad,atrim=0:${s(durationUs)}[aout]"
        }
        // The graph goes in a file: tracked layers make it longer than Windows allows on a command line.
        val graph = filters.joinToString(";\n")
        val file = File(workDir, "graph-${Integer.toHexString(graph.hashCode())}-${graph.length}.txt").apply { if (!isFile) writeText(graph) }
        return inputs + scriptArgs(file.name)
    }

    /** drawtext for a [TextStyle]: font, colour, outline, label box, shadow, line alignment (x/y added by the caller). */
    private fun drawText(st: TextStyle, size: Int, textFile: String): String {
        fun c(rgb: Int, a: Double) = String.format(Locale.US, "0x%06X@%.3f", rgb and 0xFFFFFF, a)
        val sb = StringBuilder("drawtext=fontfile=${st.font.file}:textfile=$textFile:fontsize=$size:fontcolor=${c(st.color, 1.0)}:")
        if (st.outline > 0) sb.append("borderw=${(size * st.outline).roundToInt().coerceAtLeast(1)}:bordercolor=${c(st.outlineColor, st.outlineOpacity)}:")
        if (st.box) sb.append("box=1:boxcolor=${c(st.boxColor, st.boxOpacity)}:boxborderw=${(size * 0.35).roundToInt()}:")
        if (st.shadow) { val o = (size * 0.06).roundToInt().coerceAtLeast(1); sb.append("shadowx=$o:shadowy=$o:shadowcolor=black@0.6:") }
        sb.append("text_align=${st.align.name.lowercase()}:line_spacing=${size / 5}:")
        return sb.toString()
    }

    /**
     * A placed layer (moved, pinned or attached), as [label]. Its own ffmpeg ([feedInputs], then
     * [head]) styles it: the picture at its on-canvas size, look, speed, opacity, with a transparent
     * 2 px border so edges stay smooth. EditForge then warps each frame so its corners land on
     * [LayerGeometry.corners] (see [LayerFeed]), and this graph reads the result as an input.
     * [offUs]/[lenUs] are the layer's place in this render.
     */
    private fun placed(feedInputs: List<String>, head: String, clip: Clip, rect: List<Pt>, offUs: Long, lenUs: Long, retime: String, label: String,
                       fade: String = "") {
        val cw = evenAtLeast2(hypot(rect[1].x - rect[0].x, rect[1].y - rect[0].y))
        val ch = evenAtLeast2(hypot(rect[3].x - rect[0].x, rect[3].y - rect[0].y))
        val keys = (0..(lenUs / LAYER_STEP_US).toInt() + 1).map { minOf(it * LAYER_STEP_US, lenUs) }.distinct()
        // Opacity, on the small frame after retiming (timestamps are timeline time): fixed → scale alpha
        // once; animated (keyframes, fades) → sendcmd sets the alpha gain on every frame, from the same
        // curve Android evaluates per frame. One value per frame, not a per-pixel expression.
        val alpha = when {
            clip.opacityAnimated -> {
                val tag = "op${Integer.toHexString(clip.id.hashCode())}${offUs}"
                val cmds = keys.joinToString("\n") { dt ->
                    "${f((offUs + dt) / 1_000_000.0)} colorchannelmixer@$tag aa ${f(clip.opacityAt((fromUs + offUs + dt).coerceAtMost(clip.endUs - 1)))};"
                }
                val file = File(workDir, "$tag-${Integer.toHexString(cmds.hashCode())}.cmd").apply { if (!isFile) writeText(cmds) }
                "sendcmd=f=${file.name},colorchannelmixer@$tag=aa=${f(clip.opacityAt(fromUs + offUs))},format=yuva420p,"
            }
            clip.opacityAt(clip.startUs) < 0.999 -> "colorchannelmixer=aa=${f(clip.opacityAt(clip.startUs))},format=yuva420p,"
            else -> ""
        }
        val chain = head + "scale=$cw:$ch,format=yuva420p," + look(clip, cw, ch, offUs, localS = (offUs + fromUs - clip.startUs) / 1e6) + retime + "fps=$fps," + alpha +
            "pad=w=iw+4:h=ih+4:x=2:y=2:color=black@0,setsar=1,format=rgba,setpts=PTS-STARTPTS[out]"
        val script = File(workDir, "feed-${Integer.toHexString(chain.hashCode())}-${chain.length}.txt").apply { if (!isFile) writeText(chain) }
        // Source pixels → the unit square (the picture inside the border) → the layer's corners on the canvas.
        val toUnit = Homography(doubleArrayOf(1.0 / cw, 0.0, -2.0 / cw, 0.0, 1.0 / ch, -2.0 / ch, 0.0, 0.0, 1.0))
        val url = feed(LayerFeed(
            args = feedInputs + scriptArgs(script.name) + listOf("-map", "[out]", "-f", "rawvideo", "-pix_fmt", "rgba", "-"),
            srcW = cw + 4, srcH = ch + 4, outW = width, outH = height,
        ) { n ->
            val at = (fromUs + offUs + n * 1_000_000L / fps).coerceAtMost(clip.endUs - 1)
            val c = LayerGeometry.corners(project, clip, at, width, height) ?: rect
            Homography.fromQuads(UNIT_SQUARE, c) * toUnit
        })
        inputs += listOf("-f", "rawvideo", "-pixel_format", "rgba", "-video_size", "${width}x$height", "-framerate", "$fps", "-i", url)
        filters += "[${inputCount++}:v]setpts=PTS-STARTPTS+${f(offUs / 1_000_000.0)}/TB,$fade" + "setsar=1[$label]"
    }

    /**
     * Adds the filters producing [bg$i] for a background, or returns null when there is none.
     * The flag says whether the clip's input was split (blur uses the clip itself), so the clip
     * must read [src$i]. Blur: cover the canvas at quarter size, Gaussian blur, scale up; the Android
     * renderer does the same steps, so the two look alike.
     */
    private fun background(bg: Background, i: Int, inp: Input, retime: String, src: String = "[${inp.index}:v]"): Pair<String, Boolean>? {
        val qw = evenAtLeast2(width / 4.0); val qh = evenAtLeast2(height / 4.0)
        fun cover(w: Int, h: Int) = "scale=$w:$h:force_original_aspect_ratio=increase,crop=$w:$h"
        when (bg.kind) {
            BackgroundKind.NONE -> return null
            BackgroundKind.COLOR -> filters += "color=c=" + String.format(Locale.US, "0x%06X", bg.color and 0xFFFFFF) +
                ":s=${width}x$height:r=$fps:d=${s(durationUs)}[bg$i]"
            BackgroundKind.BLUR -> {
                filters += "${src}split=2[src$i][bs$i]"
                // The fill takes the clip's colour grade too (not its effects), so it matches the picture.
                val grade = inp.clip.look.takeIf { it.hasColor }?.let { ",lut3d=file=${cubeFile(it)}:interp=trilinear" } ?: ""
                filters += "[bs$i]" + retime + cover(qw, qh) + grade + ",gblur=sigma=${f(bg.sigma)},scale=$width:$height,setsar=1[bg$i]"
                return "bg$i" to true
            }
            BackgroundKind.IMAGE -> {
                val m = project.media.firstOrNull { it.id == bg.mediaId } ?: return null
                val file = fileOf(m) ?: return null
                inputs += listOf("-loop", "1", "-framerate", fps.toString(), "-t", s(inp.lenUs), "-i", file.path)
                val k = inputCount++
                filters += "[$k:v]" + cover(width, height) + ",setsar=1,setpts=PTS-STARTPTS+${f(inp.offUs / 1_000_000.0)}/TB[bg$i]"
            }
        }
        return "bg$i" to false
    }

    /** The canvas-fitting size of a [w]×[h] picture (even, as large as fits), or null if the size is unknown. */
    private fun fitInside(w: Int, h: Int): Pair<Int, Int>? {
        if (w <= 0 || h <= 0) return null
        val k = minOf(width.toDouble() / w, height.toDouble() / h)
        return evenAtLeast2(w * k).coerceAtMost(width) to evenAtLeast2(h * k).coerceAtMost(height)
    }

    /**
     * A clip's [Look] on a [w]×[h] frame, as filters ending in "," ("" when there is none), in the
     * order the Android renderer uses: mirror, pixelate, blur, colour LUT, sharpen, RGB split,
     * vignette, grain. Every step keeps the alpha channel, so keyed and see-through layers stay so.
     */
    private fun look(c: Clip, w: Int, h: Int, part: Long = 0, localS: Double = 0.0, placeS: Double = 0.0): String {
        val lk = c.look
        if (lk.isEmpty) return ""
        val tag = "lk" + Integer.toHexString(c.id.hashCode()) + "x" + part
        val sb = StringBuilder()
        if (lk.effect(EffectKind.MIRROR) != null) sb.append("split[${tag}a][${tag}b];[${tag}b]crop=iw/2:ih:0:0,hflip[${tag}c];" +
            "[${tag}a]crop=iw/2:ih:0:0[${tag}d];[${tag}d][${tag}c]hstack,")
        lk.effect(EffectKind.PIXELATE)?.takeIf { it.amount > 0 }?.let { val b = Look.pixelBlock(it.amount, h); sb.append("pixelize=w=$b:h=$b:m=avg,") }
        lk.effect(EffectKind.BLUR)?.takeIf { it.amount > 0 }?.let { sb.append("gblur=sigma=${f(Look.blurSigma(it.amount, h))},") }
        if (lk.hasColor) sb.append("lut3d=file=${cubeFile(lk)}:interp=trilinear,")
        Look.sharpenKernel(lk.adjust.sharpen).takeIf { it[4] != 64 }?.joinToString(" ")?.let { m ->
            sb.append("convolution=0m='$m':1m='$m':2m='$m':0rdiv=1/64:1rdiv=1/64:2rdiv=1/64,")
        }
        lk.effect(EffectKind.RGB_SPLIT)?.takeIf { it.amount > 0 }?.let { val d = Look.rgbShift(it.amount, w); sb.append("rgbashift=rh=-$d:bh=$d:edge=smear,") }
        if (lk.adjust.vignette > 0) {
            // A one-frame brightness mask (cos⁴ falloff, see Look.vignetteFactor), multiplied in; blend repeats it.
            val a = f(Look.vignetteAngle(lk.adjust.vignette))
            sb.append("format=gbrap[${tag}v];color=c=white:s=${w}x$h:r=$fps:d=${f(1.0 / fps)},format=gray," +
                "geq=lum='255*pow(cos(min($a*hypot(X-W/2,Y-H/2)/hypot(W/2,H/2),PI/2)),4)',format=gbrap[${tag}m];" +
                "[${tag}v][${tag}m]blend=all_mode=multiply,")
        }
        lk.effect(EffectKind.GRAIN)?.takeIf { it.amount > 0 }?.let { sb.append("format=yuva420p,noise=c0s=${Look.grainStrength(it.amount)}:c0f=t+u,") }
        sb.append(stillExtras(lk, w, h, tag))
        sb.append(moving(lk, w, h, localS, placeS, tag))
        lk.effect(EffectKind.BARS)?.takeIf { it.amount > 0 }?.let { val b = FxMath.barHeight(it.amount, h)
            if (b > 0) sb.append("drawbox=x=0:y=0:w=iw:h=$b:c=black:t=fill,drawbox=x=0:y=ih-$b:w=iw:h=$b:c=black:t=fill,")
        }
        return sb.toString()
    }

    /**
     * The look's moving effects. They run on the clip's own clock (t = seconds since it starts, so a
     * still rendered mid-clip is the right moment of a shake or flash) and are put back at [placeS].
     */
    /**
     * Glow, fisheye, split screen, edge glow and negative ([FxMath]), after grain. All in RGB with alpha, which
     * every step keeps (blend leaves its alpha plane, c3, as the picture's).
     */
    private fun stillExtras(lk: Look, w: Int, h: Int, tag: String): String {
        val sb = StringBuilder()
        lk.effect(EffectKind.GLOW)?.takeIf { it.amount > 0 }?.let { e ->
            val th = FxMath.GLOW_THRESHOLD
            val lut = "'clip((val-$th)*2,0,255)'"
            val o = f(e.amount)
            sb.append("format=gbrap,split[${tag}ga][${tag}gb];[${tag}gb]lutrgb=r=$lut:g=$lut:b=$lut,gblur=sigma=${f(FxMath.glowSigma(h))}:planes=7[${tag}gc];" +
                "[${tag}ga][${tag}gc]blend=all_mode=screen:c0_opacity=$o:c1_opacity=$o:c2_opacity=$o:c3_opacity=0,")
        }
        lk.effect(EffectKind.FISHEYE)?.takeIf { it.amount > 0 }?.let { e ->
            sb.append("format=gbrap,lenscorrection=k1=${f(FxMath.fisheyeK1(e.amount))}:k2=0:i=bilinear,")
        }
        lk.effect(EffectKind.SPLIT)?.let { e ->
            val n = FxMath.splitCount(e.amount)
            val cw = (w.toDouble() / n).roundToInt().coerceAtLeast(1); val ch = (h.toDouble() / n).roundToInt().coerceAtLeast(1)
            val cols = (0 until n).joinToString("") { "[${tag}s$it]" }; val rows = (0 until n).joinToString("") { "[${tag}r$it]" }
            sb.append("format=gbrap,scale=$cw:$ch,split=$n$cols;${cols}hstack=inputs=$n,split=$n$rows;${rows}vstack=inputs=$n,scale=$w:$h,")
        }
        lk.effect(EffectKind.EDGE_GLOW)?.takeIf { it.amount > 0 }?.let { e ->
            val m = FxMath.edgeMixer().map { f(it) }
            sb.append("format=gbrap,split[${tag}ea][${tag}eb];[${tag}eb]sobel=planes=7:scale=${f(FxMath.edgeScale(e.amount))}," +
                "colorchannelmixer=${m[0]}:${m[1]}:${m[2]}:0:${m[3]}:${m[4]}:${m[5]}:0:${m[6]}:${m[7]}:${m[8]}:0[${tag}ec];" +
                "[${tag}ea][${tag}ec]blend=all_mode=screen:c3_opacity=0,")
        }
        if (lk.effect(EffectKind.NEGATIVE) != null) sb.append("format=gbrap,negate,")
        return sb.toString()
    }

    /**
     * A strip of light ([FxMath.leak] or [FxMath.rainbow]) [strip] frame widths wide, drawn once at a
     * quarter size and scaled up, scrolled by [scroll] (an FFmpeg expression of t, in frame widths)
     * and blended ([mode]) over the picture at [opacity]. The strip runs on the picture's clock.
     */
    private fun light(tag: String, w: Int, h: Int, localS: Double, strip: Int, rgb: List<String>, scroll: String, mode: String, opacity: Double): String {
        val qw = (strip * w / 4.0).roundToInt().coerceAtLeast(2); val qh = (h / 4.0).roundToInt().coerceAtLeast(2)
        val o = f(opacity)
        return "format=gbrap[${tag}lm];color=c=black:s=${qw}x$qh:r=$fps:d=${f(1.0 / fps)},format=gbrp," +
            "geq=r='${rgb[0]}':g='${rgb[1]}':b='${rgb[2]}',scale=${strip * w}:$h:flags=bilinear,loop=loop=-1:size=1," +
            "setpts=N/($fps*TB)+${f(localS)}/TB,crop=w=$w:h=$h:x='floor(($scroll)*$w)':y=0,format=gbrap[${tag}lp];" +
            "[${tag}lm][${tag}lp]blend=all_mode=$mode:c0_opacity=$o:c1_opacity=$o:c2_opacity=$o:c3_opacity=0:shortest=1,"
    }

    private fun moving(lk: Look, w: Int, h: Int, localS: Double, placeS: Double, tag: String): String {
        val fx = lk.effects.filter { it.kind.moving && !it.kind.overlay && it.amount > 0 }
        if (fx.isEmpty()) return ""
        val local = "setpts=PTS-STARTPTS+${f(localS)}/TB,"
        val sb = StringBuilder("format=yuva420p,").append(local)
        for (e in fx) {
            val a = e.amount
            when (e.kind) {
                EffectKind.SHAKE -> {
                    val m = f(1 - 0.12 * a)
                    sb.append("crop=w=iw*$m:h=ih*$m:x='(iw-ow)/2*(1+sin(t*31)*sin(t*7.3))':y='(ih-oh)/2*(1+cos(t*27)*sin(t*5.1))',scale=$w:$h,")
                }
                // zoompan numbers its frames from 0 but passes on its input's end time as it is (in the
                // input's time base): fed anything but time 0 on a 1/fps clock, a later fps filter pads
                // the stream without end. So it gets time 0 and the clip's clock is added in the formula,
                // then the frames go back on the clip's clock.
                EffectKind.ZOOM_PULSE -> sb.append("setpts=PTS-STARTPTS,settb=1/$fps,zoompan=z='1+${f(0.3 * a)}*pow(max(0,1-mod(in_time+${f(localS)},0.75)/0.45),2)':" +
                    "x='iw/2-iw/zoom/2':y='ih/2-ih/zoom/2':d=1:s=${w}x$h:fps=$fps,").append(local)
                EffectKind.FLASH -> sb.append("hue=b='${f(9 * a)}*pow(max(0,1-mod(t,1)/0.3),2)',")
                EffectKind.GLITCH -> {
                    val burst = "lt(mod(t,0.9),0.14)"
                    val d = (w * 0.03 * a).roundToInt().coerceAtLeast(1)
                    sb.append("crop=w=iw*0.94:h=ih:x='(iw-ow)/2+if($burst,(random(1)-0.5)*(iw-ow),0)':y=0,scale=$w:$h," +
                        "rgbashift=rh=-$d:bh=$d:edge=smear:enable='$burst',hue=s='if($burst,2.2,1)',")
                }
                EffectKind.VHS -> {
                    val d = (w * 0.006 * a).roundToInt() + 1
                    sb.append("rgbashift=rh=-$d:bh=$d:edge=smear,hue=s=${f(1 - 0.35 * a)},gblur=sigma=${f(0.3 + 0.0015 * h * a)}," +
                        "noise=c0s=${(18 * a).roundToInt().coerceAtLeast(1)}:c0f=t+u," +
                        "drawgrid=w=iw:h=${(h / 180).coerceAtLeast(2)}:t=1:c=black@${f(0.3 * a)},")
                }
                EffectKind.OLD_FILM -> {
                    // Sepia mixed in by the amount, a flicker of brightness, heavy grain.
                    val sepia = listOf(.393, .769, .189, .349, .686, .168, .272, .534, .131)
                    val id = listOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0)
                    val m = sepia.zip(id) { s, i -> f(i + (s - i) * a) }
                    sb.append("colorchannelmixer=${m[0]}:${m[1]}:${m[2]}:0:${m[3]}:${m[4]}:${m[5]}:0:${m[6]}:${m[7]}:${m[8]},")
                    sb.append("hue=b='${f(1.2 * a)}*sin(t*43)*sin(t*17)',noise=c0s=${(30 * a).roundToInt().coerceAtLeast(1)}:c0f=t+u,")
                }
                // Black at this opacity over a YUV frame scales its RGB by (1 − opacity), as the phone does.
                EffectKind.STROBE -> sb.append("drawbox=x=0:y=0:w=iw:h=ih:c=black@${f(FxMath.strobeDarkness(a))}:t=fill:" +
                    "enable='gte(mod(t,${f(1 / FxMath.STROBE_HZ)}),${f(0.5 / FxMath.STROBE_HZ)})',")
                EffectKind.SWING -> {
                    val z = FxMath.swingZoom(a, w, h)
                    val zw = ((w * z / 2).roundToInt() * 2).coerceAtLeast(w); val zh = ((h * z / 2).roundToInt() * 2).coerceAtLeast(h)
                    sb.append("scale=$zw:$zh,rotate=a='${f(FxMath.swingMaxAngle(a))}*sin(2*PI*t/${f(FxMath.SWING_PERIOD)})':ow=$w:oh=$h:c=none,format=yuva420p,")
                }
                EffectKind.ECHO -> sb.append("tmix=frames=${FxMath.ECHO_FRAMES}:weights='${FxMath.echoWeights(a).joinToString(" ") { f(it) }}',")
                EffectKind.LIGHT_LEAK -> {
                    val u = "(${FxMath.LEAK_STRIP}*X/W)"; val v = "(Y/H)"
                    val la = "exp(-pow(($u-1.5)/0.22,2)-pow(($v-0.4)/0.7,2))"; val lb = "exp(-pow(($u-1.7)/0.12,2)-pow(($v-0.75)/0.3,2))"
                    val rgb = listOf("255*min(1,$la+0.7*$lb)", "255*min(1,0.5*$la+0.21*$lb)", "255*min(1,0.15*$la+0.28*$lb)")
                    sb.append(light(tag + "k", w, h, localS, FxMath.LEAK_STRIP, rgb, "2*mod(t/${f(FxMath.LEAK_PERIOD)}+0.25,1)", "screen", a)).append("format=yuva420p,")
                }
                EffectKind.RAINBOW -> {
                    val u = "(${FxMath.RAINBOW_STRIP}*X/W)"
                    val rgb = listOf(0.0, 1 / 3.0, 2 / 3.0).map { p -> "255*(0.5+0.5*cos(2*PI*($u-${f(p)})))" }
                    sb.append(light(tag + "r", w, h, localS, FxMath.RAINBOW_STRIP, rgb, "mod(t/${f(FxMath.RAINBOW_PERIOD)},1)", "screen", a * FxMath.RAINBOW_OPACITY)).append("format=yuva420p,")
                }
                else -> {}
            }
        }
        return sb.append("setpts=PTS-STARTPTS+${f(placeS)}/TB,").toString()
    }

    /**
     * Effect tracks (adjustment layers): each effect clip's look over the picture so far, for its time
     * only. The picture is split, the copy cut to the clip's time and given the look on the clip's own
     * clock, and laid back over the original.
     */
    private fun effects(below: String): String {
        var last = below
        RenderPlan.effectClips(project).filter { it.endUs > fromUs && it.startUs < toUs }.forEachIndexed { i, c ->
            val segStart = maxOf(c.startUs, fromUs); val segEnd = minOf(c.endUs, toUs)
            val a = f((segStart - fromUs) / 1e6); val b = f((segEnd - fromUs) / 1e6)
            val (drawn, changes) = c.look.effects.partition { it.kind.overlay }
            val plain = c.copy(look = c.look.copy(effects = changes))
            val chain = if (plain.look.isEmpty) "" else look(plain, width, height, part = 900_000L + i, localS = (segStart - c.startUs) / 1e6, placeS = (segStart - fromUs) / 1e6)
            if (chain.isNotEmpty()) {
                filters += "[$last]split[fa$i][fb$i]"
                filters += "[fb$i]trim=start=$a:end=$b,setpts=PTS-STARTPTS+${f((segStart - c.startUs) / 1e6)}/TB," + chain +
                    "setpts=PTS-STARTPTS+$a/TB,format=yuv420p[fc$i]"
                filters += "[fa$i][fc$i]overlay=0:0:eof_action=pass:enable='between(t,$a,$b)'[fx$i]"
                last = "fx$i"
            }
            // Snow, sparkles…: frames drawn by [Overlays] on the effect's own clock, laid over the picture.
            drawn.filter { it.amount > 0 }.forEachIndexed { j, e ->
                val frames = ((segEnd - segStart) * fps / 1_000_000.0).let { kotlin.math.ceil(it - 1e-9).toInt() }.coerceAtLeast(1)
                val clock = (segStart - c.startUs) / 1e6
                val painter = Overlays.Painter(width, height)
                val url = generate(width, height, frames) { n -> painter.frame(e.kind, e.amount, clock + n.toDouble() / fps) }
                inputs += listOf("-f", "rawvideo", "-pixel_format", "rgba", "-video_size", "${width}x$height", "-framerate", "$fps", "-i", url)
                filters += "[${inputCount++}:v]setpts=PTS-STARTPTS+$a/TB,setsar=1[po$i$j]"
                filters += "[$last][po$i$j]overlay=0:0:eof_action=pass:format=auto[pf$i$j]"
                last = "pf$i$j"
            }
        }
        return last
    }

    /** Mask feeds (input arguments) and the filters using them, given the feeds' input labels. */
    private class PersonPart(val inputs: List<List<String>>, val chain: (List<String>) -> String)

    /**
     * Person effects ([PersonFx]) on the clip's own frames, right after the chroma key (source time,
     * t = 0 at the segment's first frame). The layers come from Kotlin as [Segmenter.SIZE]² RGBA feeds
     * (white, the layer in alpha), one frame per output frame, scaled up here; null when the clip has
     * none or this device hasn't found the person in the footage yet.
     */
    private fun person(clip: Clip, media: Media, sp: ClipSpan, tag: String): PersonPart? {
        val lk = clip.look
        if (!PersonFx.active(lk) || media.width <= 0 || media.height <= 0 || media.kind == MediaKind.AUDIO) return null
        val m = masks(media) ?: return null
        val g = seg(sp)
        val k = if (media.kind == MediaKind.IMAGE) 1.0 else clip.speed
        val count = kotlin.math.ceil(g.lenUs * k / 1e6 * fps).toInt() + 2
        val mw = media.width; val mh = media.height
        val n = Segmenter.SIZE
        // The feeds read the same moments; work each moment's layers out once.
        val timeline = PersonFx.Timeline(lk, m, mw, mh)
        val recent = object : LinkedHashMap<Int, ByteArray>(8, 0.75f, true) {
            override fun removeEldestEntry(e: MutableMap.MutableEntry<Int, ByteArray>?) = size > 8
        }
        fun layersAt(i: Int): ByteArray = synchronized(recent) {
            recent.getOrPut(i) {
                timeline.at(if (media.kind == MediaKind.IMAGE) 0L else (g.srcUs + (i * 1e6 / fps - g.headPadUs * k).toLong()).coerceAtLeast(0))
            }
        }
        val channels = buildList {
            if (lk.effect(EffectKind.CLONES) != null || lk.effect(EffectKind.BLUR_BG) != null) add(0)
            if (lk.effect(EffectKind.OUTLINE) != null) add(1)
            if (lk.effect(EffectKind.CUTOUT) != null) add(2)
        }
        val inputs = channels.map { ch ->
            val url = generate(n, n, count) { i -> PersonFx.layer(layersAt(i), ch) }
            listOf("-f", "rawvideo", "-pixel_format", "rgba", "-video_size", "${n}x$n", "-framerate", "$fps", "-i", url)
        }
        return PersonPart(inputs) { labels ->
            val feed = channels.zip(labels).toMap()
            val clones = lk.effect(EffectKind.CLONES); val blur = lk.effect(EffectKind.BLUR_BG)
            val sb = StringBuilder("null[${tag}s0];")
            fun scaled(ch: Int, out: String, alphaOnly: Boolean) =
                sb.append("${feed[ch]}setsar=1,scale=$mw:$mh:flags=bilinear,format=rgba" + (if (alphaOnly) ",alphaextract" else "") + "[$out];")
            // The matte goes to each step that needs it: clones twice, blur once.
            val users = (if (clones != null) 2 else 0) + (if (blur != null) 1 else 0)
            if (0 in feed) {
                scaled(0, "${tag}m", true)
                sb.append("[${tag}m]split=$users" + (1..users).joinToString("") { "[${tag}m$it]" } + ";")
            }
            if (1 in feed) scaled(1, "${tag}o", false)
            if (2 in feed) scaled(2, "${tag}c", true)
            var cur = 0
            fun step(body: String) { sb.append(body.replace("IN", "[${tag}s$cur]").replace("OUT", "[${tag}s${cur + 1}]")); cur++ }
            var matte = 1
            step("INformat=yuva444pOUT;")
            clones?.let { e ->
                val dx = (PersonFx.cloneShift(e.amount) * mw).roundToInt()
                val m1 = "[${tag}m${matte++}]"; val m2 = "[${tag}m${matte++}]"
                step("INsplit=3[${tag}ka][${tag}kb][${tag}kc];[${tag}kb]${m1}alphamerge,split[${tag}kl][${tag}kr];" +
                    "[${tag}ka][${tag}kl]overlay=x=-$dx:y=0:format=auto[${tag}k1];[${tag}k1][${tag}kr]overlay=x=$dx:y=0:format=auto[${tag}k2];" +
                    "[${tag}kc]${m2}alphamerge[${tag}kp];[${tag}k2][${tag}kp]overlay=0:0:format=autoOUT;")
            }
            blur?.let { e ->
                val sigma = Look.blurSigma(e.amount.coerceAtLeast(0.05), mh)
                val m = "[${tag}m${matte++}]"
                step("INsplit[${tag}ba][${tag}bb];[${tag}ba]gblur=sigma=${f(sigma)}[${tag}bc];[${tag}bb]${m}alphamerge[${tag}bp];" +
                    "[${tag}bc][${tag}bp]overlay=0:0:format=autoOUT;")
            }
            if (1 in feed) step("IN[${tag}o]overlay=0:0:format=autoOUT;")
            if (2 in feed) step("IN[${tag}c]alphamergeOUT;")
            sb.append("[${tag}s$cur]format=yuva420p,")
            sb.toString()
        }
    }

    /** The look's colour grade as a .cube file in the work folder (red fastest, as the format wants). */
    private fun cubeFile(lk: Look): String {
        val n = Look.LUT_SIZE
        val cube = lk.cube(n)
        val name = "look-" + Integer.toHexString(cube.contentHashCode()) + ".cube"
        val file = File(workDir, name)
        if (!file.isFile) {
            val sb = StringBuilder(n * n * n * 28).append("LUT_3D_SIZE ").append(n).append('\n')
            for (b in 0 until n) for (g in 0 until n) for (r in 0 until n) {
                val k = ((r * n + g) * n + b) * 3
                sb.append(String.format(Locale.US, "%.5f %.5f %.5f\n", cube[k], cube[k + 1], cube[k + 2]))
            }
            file.writeText(sb.toString())
        }
        return name
    }

    private fun evenAtLeast2(v: Double) = ((v / 2).roundToInt() * 2).coerceAtLeast(2)

    /** FFmpeg's chromakey (soft edge = blend) then despill, which the Android shader mirrors. */
    private fun chroma(c: Clip): String {
        val k = c.chroma ?: return ""
        val color = String.format(Locale.US, "0x%06X", k.color and 0xFFFFFF)
        var out = "format=yuva420p,chromakey=color=$color:similarity=${f(k.similarity.coerceIn(0.00001, 1.0))}:blend=${f(k.smoothness)},"
        if (k.spill > 0) {
            val (g, b) = if (k.greenScreen) -k.spill to 0.0 else 0.0 to -k.spill
            out += "despill=type=${if (k.greenScreen) "green" else "blue"}:mix=0.5:expand=0:red=0:green=${f(g)}:blue=${f(b)}:brightness=0:alpha=0,"
        }
        return out
    }

    /**
     * Camera tracking: zoom the source so the crop window becomes exactly the output size, then crop
     * the window, both following [CameraTrack.cropAt] through per-frame expressions in t.
     */
    private fun camera(cam: CameraTrack, media: Media, srcStartUs: Long, srcLenUs: Long): String {
        val keys = (0..(srcLenUs / KEY_STEP_US).toInt() + 1).map { i ->
            val dt = minOf(i * KEY_STEP_US, srcLenUs)
            dt to cam.cropAt(srcStartUs + dt, media.width, media.height, width, height)
        }.distinctBy { it.first }
        fun path(v: (CropRect) -> Double) = piecewise(keys.map { it.first / 1_000_000.0 to v(it.second) })
        val w = path { it.w }; val h = path { it.h }
        return "scale=w='2*ceil($width/($w)/2)':h='2*ceil($height/($h)/2)':eval=frame," +
            "crop=w=$width:h=$height:x='clip((${path { it.x }})*iw,0,iw-ow)':y='clip((${path { it.y }})*ih,0,ih-oh)',"
    }

    /** A piecewise-linear function of t as an FFmpeg expression, simplified to at most [MAX_KEYS] points. */
    private fun piecewise(points: List<Pair<Double, Double>>, variable: String = "t", maxKeys: Int = MAX_KEYS, tolerance: Double = 0.0005): String {
        var tol = tolerance
        var pts = simplify(points, tol)
        while (pts.size > maxKeys) { tol *= 2; pts = simplify(points, tol) }
        if (pts.size == 1 || pts.all { kotlin.math.abs(it.second - pts[0].second) < 1e-6 }) return f(pts[0].second)
        val t = variable
        val terms = mutableListOf("lt($t,${f(pts[0].first)})*${f(pts[0].second)}")
        for ((a, b) in pts.zipWithNext()) {
            val slope = (b.second - a.second) / (b.first - a.first)
            terms += "gte($t,${f(a.first)})*lt($t,${f(b.first)})*(${f(a.second)}+${f(slope)}*($t-${f(a.first)}))"
        }
        terms += "gte($t,${f(pts.last().first)})*${f(pts.last().second)}"
        return terms.joinToString("+")
    }

    /** Ramer–Douglas–Peucker: drop points that a straight line already covers within [tol]. */
    private fun simplify(p: List<Pair<Double, Double>>, tol: Double): List<Pair<Double, Double>> {
        if (p.size < 3) return p
        var idx = 0; var dmax = 0.0
        val (a, b) = p.first() to p.last()
        for (i in 1 until p.size - 1) {
            val lerp = a.second + (b.second - a.second) * (p[i].first - a.first) / (b.first - a.first)
            val d = kotlin.math.abs(p[i].second - lerp)
            if (d > dmax) { dmax = d; idx = i }
        }
        if (dmax <= tol) return listOf(a, b)
        return simplify(p.subList(0, idx + 1), tol).dropLast(1) + simplify(p.subList(idx, p.size), tol)
    }

    /** atempo only takes 0.5–2.0 per stage; chain stages for bigger changes. */
    private fun atempo(speed: Double): String {
        if (speed == 1.0) return ""
        val stages = mutableListOf<Double>()
        var s = speed
        while (s > 2.0) { stages += 2.0; s /= 2.0 }
        while (s < 0.5) { stages += 0.5; s /= 0.5 }
        stages += s
        return stages.joinToString("") { "atempo=${f(it)}," }
    }

    companion object {
        private const val KEY_STEP_US = 100_000L
        private const val MAX_KEYS = 40
        private const val LAYER_STEP_US = 1_000_000L / 30

        /** Even dimensions that fit the canvas inside maxW×maxH (preview size). */
        fun fit(w: Int, h: Int, maxW: Int, maxH: Int): Pair<Int, Int> {
            val scale = minOf(maxW.toDouble() / w, maxH.toDouble() / h, 1.0)
            fun even(v: Double) = (v.toInt() / 2 * 2).coerceAtLeast(2)
            return even(w * scale) to even(h * scale)
        }
    }
}
