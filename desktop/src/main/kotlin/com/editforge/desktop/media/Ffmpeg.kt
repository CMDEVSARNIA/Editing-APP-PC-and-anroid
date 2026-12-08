package com.editforge.desktop.media

import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

class FfmpegException(message: String) : Exception(message)

/**
 * The bundled ffmpeg/ffprobe (same layout as ClipForge). Search order: the `editforge.ffmpeg.dir`
 * property, the installer's app resources (`compose.application.resources.dir`), then the PATH.
 */
class Ffmpeg(val ffmpeg: File, val ffprobe: File) {
    private val audioCache = ConcurrentHashMap<String, Boolean>()

    /** Runs a short command; returns stdout. Throws with the last stderr line on failure. */
    fun run(tool: File, args: List<String>, timeoutS: Long = 120, dir: File? = null): ByteArray {
        lgplGuard(args, dir)
        val p = ProcessBuilder(listOf(tool.path) + args).directory(dir).start()
        val err = StringBuffer()
        val errReader = Thread { err.append(String(p.errorStream.readBytes()).takeLast(1500)) }.apply { isDaemon = true; start() }
        try {
            val out = p.inputStream.readBytes()
            if (!p.waitFor(timeoutS, TimeUnit.SECONDS)) throw FfmpegException("${tool.name} timed out")
            errReader.join(1000)
            if (p.exitValue() != 0) throw FfmpegException("${tool.name} failed: ${err.toString().trim().lines().takeLast(3).joinToString(" | ")}")
            return out
        } finally {
            p.destroyForcibly()
        }
    }

    /** A long-running ffmpeg whose stdout the caller streams (preview, export). */
    fun start(args: List<String>, dir: File? = null, stderrTo: File? = null): Process =
        lgplGuard(args, dir).let { _ -> ProcessBuilder(listOf(ffmpeg.path, "-hide_banner", "-loglevel", "error", "-nostdin") + args)
            .directory(dir)
            .redirectError(stderrTo?.let { ProcessBuilder.Redirect.to(it) } ?: ProcessBuilder.Redirect.DISCARD)
            .start() }

    /** Duration (µs), width, height of a media file. Width and height are as shown (phone videos stored sideways are turned). */
    fun probe(file: File): Probe {
        val out = String(run(ffprobe, listOf("-v", "error", "-show_entries",
            "format=duration:stream=codec_type,width,height:stream_side_data=rotation:stream_tags=rotate",
            "-of", "default=nw=1", file.path), 30))
        val kv = out.lines().mapNotNull { l -> l.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] } }
        val types = kv.filter { it.first == "codec_type" }.map { it.second }
        audioCache[file.path] = "audio" in types
        val w = kv.firstOrNull { it.first == "width" }?.second?.toIntOrNull() ?: 0
        val h = kv.firstOrNull { it.first == "height" }?.second?.toIntOrNull() ?: 0
        // FFmpeg turns such frames upright when decoding, so the sizes must be swapped to match.
        val rotation = kv.firstOrNull { it.first == "rotation" || it.first == "TAG:rotate" }?.second?.toDoubleOrNull()?.toInt() ?: 0
        val sideways = Math.floorMod(rotation, 180) == 90
        return Probe(
            durationUs = ((kv.firstOrNull { it.first == "duration" }?.second?.toDoubleOrNull() ?: 0.0) * 1_000_000).toLong(),
            width = if (sideways) h else w,
            height = if (sideways) w else h,
            hasAudio = "audio" in types,
            hasVideo = "video" in types,
        )
    }

    fun hasAudio(file: File): Boolean = audioCache[file.path] ?: runCatching { probe(file).hasAudio }.getOrDefault(false)

    /**
     * The best H.264 encoder that actually works on this PC: hardware first (NVIDIA, Intel, AMD,
     * Windows Media Foundation), then OpenH264, then x264 if this build has it.
     */
    /** Major version (e.g. 7), or 0 if unknown. */
    val major: Int by lazy {
        runCatching { Regex("""version n?(\d+)""").find(String(run(ffmpeg, listOf("-hide_banner", "-version"), 20)))?.groupValues?.get(1)?.toInt() }
            .getOrNull() ?: 0
    }

    /** Arguments that read the filter graph from [file] (relative to the working directory). */
    fun filterScript(file: String): List<String> =
        if (major >= 7 || major == 0) listOf("-/filter_complex", file) else listOf("-filter_complex_script", file)

    val h264Encoder: String by lazy {
        val listed = runCatching { String(run(ffmpeg, listOf("-hide_banner", "-encoders"), 20)) }.getOrDefault("")
        listOf("h264_nvenc", "h264_qsv", "h264_amf", "h264_mf", "libopenh264", "libx264").firstOrNull { enc ->
            Regex("\\s$enc\\s").containsMatchIn(listed) && runCatching {
                run(ffmpeg, listOf("-hide_banner", "-loglevel", "error", "-f", "lavfi", "-i", "color=c=black:s=320x240:d=0.2",
                    "-c:v", enc, "-pix_fmt", "yuv420p", "-f", "null", "-"), 30)
            }.isSuccess
        } ?: "mpeg4"
    }

    companion object {
        private val windows = System.getProperty("os.name").orEmpty().startsWith("Windows", true)
        private fun exe(name: String) = if (windows) "$name.exe" else name

        /**
         * Where FFmpeg may be: the override property, the installer's bundled copy, the copy EditForge
         * downloaded itself ([ownDir]), the PATH, then where the usual Windows installers put it
         * (winget, Chocolatey, Scoop, a manual C:\ffmpeg), since the PATH an app sees is often stale.
         */
        fun candidates(ownDir: File? = null): List<File> = buildList {
            System.getProperty("editforge.ffmpeg.dir")?.takeIf { it.isNotBlank() }?.let { add(File(it)) }
            System.getProperty("compose.application.resources.dir")?.takeIf { it.isNotBlank() }?.let { add(File(it)); add(File(it, "ffmpeg")) }
            ownDir?.let { add(it) }
            System.getenv("PATH")?.split(File.pathSeparatorChar)?.filter { it.isNotBlank() }?.forEach { add(File(it)) }
            if (windows) {
                val local = System.getenv("LOCALAPPDATA")
                val home = System.getProperty("user.home")
                local?.let { l ->
                    add(File(l, "Microsoft\\WinGet\\Links"))
                    // winget's Gyan/BtbN packages unpack to Packages\<id>\ffmpeg-<version>\bin.
                    File(l, "Microsoft\\WinGet\\Packages").listFiles { f -> f.name.contains("FFmpeg", true) }?.forEach { pkg ->
                        pkg.listFiles()?.forEach { add(File(it, "bin")) }
                    }
                }
                System.getenv("ProgramData")?.let { add(File(it, "chocolatey\\bin")) }
                add(File(home, "scoop\\shims"))
                add(File("C:\\ffmpeg\\bin"))
                System.getenv("ProgramFiles")?.let { add(File(it, "ffmpeg\\bin")) }
            }
        }

        fun locate(dirs: List<File> = candidates()): Ffmpeg? {
            @Suppress("NAME_SHADOWING") val dirs = dirs.distinct()
            for (d in dirs) {
                val f = File(d, exe("ffmpeg")); val p = File(d, exe("ffprobe"))
                if (f.isFile && p.isFile) return Ffmpeg(f, p)
            }
            return null
        }

        /**
         * Filters only in GPL builds of FFmpeg. The Windows app bundles an LGPL build, which lacks
         * them, so using one breaks preview and export there while working on a GPL FFmpeg.
         */
        val GPL_FILTERS = listOf("blackframe", "boxblur", "colormatrix", "cover_rect", "cropdetect", "delogo", "eq", "find_rect",
            "fspp", "histeq", "hqdn3d", "interlace", "kerndeint", "mcdeint", "mpdecimate", "nnedi", "owdenoise", "perspective",
            "phase", "pp", "pp7", "pullup", "repeatfields", "sab", "smartblur", "spp", "stereo3d", "super2xsai", "tinterlace",
            "uspp", "vaguedenoiser", "vidstabdetect", "vidstabtransform", "frei0r", "ocr", "zmq")
        private val gplFilter = Regex("""(?:^|[\[\],;\s])(${GPL_FILTERS.joinToString("|")})(?=[=,;\[\s]|$)""")

        /** The GPL filters a filter graph uses (empty = fine for the LGPL build). */
        fun gplFiltersIn(graph: String): List<String> = gplFilter.findAll(graph).map { it.groupValues[1] }.distinct().toList()

        /** Tests run with `editforge.lgplOnly`, so a GPL filter fails them on any FFmpeg, as it would on Windows. */
        private fun lgplGuard(args: List<String>, dir: File?) {
            if (System.getProperty("editforge.lgplOnly") != "true") return
            val graphs = args.zipWithNext().mapNotNull { (k, v) ->
                when (k) {
                    "-vf", "-af", "-filter_complex", "-lavfi" -> v
                    "-/filter_complex", "-filter_complex_script" -> File(v).let { if (it.isAbsolute) it else File(dir, v) }.takeIf { it.isFile }?.readText()
                    else -> null
                }
            }
            val bad = graphs.flatMap(::gplFiltersIn).distinct()
            if (bad.isNotEmpty()) throw FfmpegException("GPL-only FFmpeg filter(s) ${bad.joinToString()}: the LGPL build EditForge ships doesn't have them")
        }

        fun secs(us: Long): String = String.format(Locale.US, "%.6f", us / 1_000_000.0)
    }
}

data class Probe(val durationUs: Long, val width: Int, val height: Int, val hasAudio: Boolean, val hasVideo: Boolean)
