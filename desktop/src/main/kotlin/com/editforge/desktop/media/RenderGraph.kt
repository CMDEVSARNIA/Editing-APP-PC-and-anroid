package com.editforge.desktop.media

import com.editforge.core.model.CameraTrack
import com.editforge.core.model.Clip
import com.editforge.core.model.CropRect
import com.editforge.core.model.Media
import com.editforge.core.model.MediaKind
import com.editforge.core.model.Project
import com.editforge.core.model.RenderPlan
import java.io.File
import java.util.Locale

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
    private val fileOf: (Media) -> File?,
    private val hasAudio: (File) -> Boolean,
    private val fromUs: Long,
    private val toUs: Long,
    private val width: Int,
    private val height: Int,
    private val fps: Int,
    private val workDir: File,
    private val fontFile: File,
) {
    val durationUs: Long get() = (toUs - fromUs).coerceAtLeast(1)

    private val inputs = mutableListOf<String>()
    private var inputCount = 0
    private val filters = mutableListOf<String>()

    /** Media the range needs but this device doesn't have (yet). */
    val missing: List<Media> = (RenderPlan.visualLayers(project) + RenderPlan.audioLayers(project))
        .filter { overlaps(it.clip) }.mapNotNull { it.media }.filter { fileOf(it) == null }.distinctBy { it.id }

    private fun overlaps(c: Clip) = c.endUs > fromUs && c.startUs < toUs
    private fun s(us: Long) = Ffmpeg.secs(us)
    private fun f(v: Double) = String.format(Locale.US, "%.6f", v)

    private data class Input(val index: Int, val clip: Clip, val media: Media, val file: File, val offUs: Long, val lenUs: Long)

    private fun addInput(clip: Clip, media: Media, file: File): Input {
        val segStart = maxOf(clip.startUs, fromUs)
        val segEnd = minOf(clip.endUs, toUs)
        val len = segEnd - segStart
        if (media.kind == MediaKind.IMAGE) {
            inputs += listOf("-loop", "1", "-framerate", fps.toString(), "-t", s(len), "-i", file.path)
        } else {
            inputs += listOf("-ss", s(RenderPlan.sourceTimeUs(clip, segStart)), "-t", s((len * clip.speed).toLong()), "-i", file.path)
        }
        return Input(inputCount++, clip, media, file, segStart - fromUs, len)
    }

    /** ffmpeg arguments for the inputs and filter graph; outputs are labelled [vout] and [aout]. */
    fun build(video: Boolean = true, audio: Boolean = true): List<String> {
        val byClip = HashMap<String, Input>()
        fun inputFor(clip: Clip, media: Media, file: File) = byClip.getOrPut(clip.id) { addInput(clip, media, file) }

        if (video) {
            filters += "color=c=black:s=${width}x$height:r=$fps:d=${s(durationUs)}[base]"
            var last = "base"
            RenderPlan.visualLayers(project).filter { overlaps(it.clip) }.forEachIndexed { i, layer ->
                val media = layer.media ?: return@forEachIndexed
                val file = fileOf(media) ?: return@forEachIndexed
                val inp = inputFor(layer.clip, media, file)
                val off = inp.offUs / 1_000_000.0
                val speed = if (media.kind == MediaKind.IMAGE) 1.0 else layer.clip.speed
                val srcStart = RenderPlan.sourceTimeUs(layer.clip, inp.offUs + fromUs)
                val cam = layer.clip.camera?.takeIf { media.kind == MediaKind.VIDEO && media.width > 0 && media.height > 0 }
                // Chroma key and camera work in source time (t = 0 at the segment's first source frame), before retiming.
                filters += "[${inp.index}:v]" + chroma(layer.clip) +
                    (if (cam != null) camera(cam, media, srcStart, (inp.lenUs * layer.clip.speed).toLong()) else "") +
                    "setpts=(PTS-STARTPTS)/${f(speed)}+${f(off)}/TB," +
                    (if (cam != null) "" else "scale=$width:$height:force_original_aspect_ratio=decrease,") + "setsar=1[v$i]"
                val end = (inp.offUs + inp.lenUs) / 1_000_000.0
                filters += "[$last][v$i]overlay=x=(W-w)/2:y=(H-h)/2:eof_action=pass:enable='between(t,${f(off)},${f(end)})'[o$i]"
                last = "o$i"
            }
            RenderPlan.textClips(project).filter { overlaps(it) }.forEachIndexed { i, clip ->
                val txt = File(workDir, "text$i.txt").apply { writeText(clip.text.orEmpty()) }
                val a = (maxOf(clip.startUs, fromUs) - fromUs) / 1_000_000.0
                val b = (minOf(clip.endUs, toUs) - fromUs) / 1_000_000.0
                val size = (height * 0.045).toInt().coerceAtLeast(10)
                filters += "[$last]drawtext=fontfile=${fontFile.name}:textfile=${txt.name}:fontsize=$size:fontcolor=white:" +
                    "borderw=${(size / 10).coerceAtLeast(1)}:bordercolor=black@0.55:line_spacing=${size / 5}:" +
                    "x=(w-text_w)/2:y=h*0.72-text_h/2:enable='between(t,${f(a)},${f(b)})'[t$i]"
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
                val delayMs = inp.offUs / 1000
                filters += "[${inp.index}:a]asetpts=PTS-STARTPTS,aformat=sample_rates=48000:channel_layouts=stereo," +
                    atempo(layer.clip.speed) + "volume=${f(layer.clip.volume)},adelay=$delayMs|$delayMs[a$i]"
                labels += "[a$i]"
            }
            filters += if (labels.isEmpty()) "anullsrc=r=48000:cl=stereo,atrim=0:${s(durationUs)}[aout]"
            else labels.joinToString("") + "amix=inputs=${labels.size}:normalize=0:duration=longest,apad,atrim=0:${s(durationUs)}[aout]"
        }
        return inputs + listOf("-filter_complex", filters.joinToString(";"))
    }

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
    private fun piecewise(points: List<Pair<Double, Double>>): String {
        var tol = 0.0005
        var pts = simplify(points, tol)
        while (pts.size > MAX_KEYS) { tol *= 2; pts = simplify(points, tol) }
        if (pts.size == 1 || pts.all { kotlin.math.abs(it.second - pts[0].second) < 1e-6 }) return f(pts[0].second)
        val terms = mutableListOf("lt(t,${f(pts[0].first)})*${f(pts[0].second)}")
        for ((a, b) in pts.zipWithNext()) {
            val slope = (b.second - a.second) / (b.first - a.first)
            terms += "gte(t,${f(a.first)})*lt(t,${f(b.first)})*(${f(a.second)}+${f(slope)}*(t-${f(a.first)}))"
        }
        terms += "gte(t,${f(pts.last().first)})*${f(pts.last().second)}"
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

        /** Even dimensions that fit the canvas inside maxW×maxH (preview size). */
        fun fit(w: Int, h: Int, maxW: Int, maxH: Int): Pair<Int, Int> {
            val scale = minOf(maxW.toDouble() / w, maxH.toDouble() / h, 1.0)
            fun even(v: Double) = (v.toInt() / 2 * 2).coerceAtLeast(2)
            return even(w * scale) to even(h * scale)
        }
    }
}
