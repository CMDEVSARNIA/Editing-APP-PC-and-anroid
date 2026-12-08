package com.editforge.desktop.media

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.zip.ZipFile

/**
 * Gets FFmpeg for a PC that doesn't have it: the LGPL 64-bit Windows build from BtbN/FFmpeg-Builds
 * (the same build the installer bundles), unpacked into EditForge's own folder. Only ffmpeg.exe,
 * ffprobe.exe and the licence are kept.
 */
object FfmpegInstaller {
    val supported: Boolean = System.getProperty("os.name").orEmpty().startsWith("Windows", true)

    private const val RELEASE_API = "https://api.github.com/repos/BtbN/FFmpeg-Builds/releases/tags/latest"
    private const val DOWNLOAD = "https://github.com/BtbN/FFmpeg-Builds/releases/download/latest/"
    private const val FALLBACK = "ffmpeg-master-latest-win64-lgpl.zip"
    private val RELEASE = Regex("""ffmpeg-n(\d+(?:\.\d+)*)-latest-win64-lgpl-[\d.]+\.zip""")

    /** The newest numbered LGPL release build in [names], else the rolling master build if listed. */
    fun pickAsset(names: List<String>): String? {
        fun key(n: String) = RELEASE.matchEntire(n)!!.groupValues[1].split('.').map { it.toInt() }
        val cmp = Comparator<List<Int>> { a, b -> (0 until maxOf(a.size, b.size)).map { (a.getOrElse(it) { 0 }).compareTo(b.getOrElse(it) { 0 }) }.firstOrNull { it != 0 } ?: 0 }
        return names.filter { RELEASE.matches(it) }.maxWithOrNull { a, b -> cmp.compare(key(a), key(b)) } ?: names.firstOrNull { it == FALLBACK }
    }

    /** Copies ffmpeg(.exe), ffprobe(.exe) and the licence out of a build's zip into [into]. */
    fun extract(zip: File, into: File) {
        into.mkdirs()
        ZipFile(zip).use { z ->
            val wanted = mapOf("bin/ffmpeg.exe" to "ffmpeg.exe", "bin/ffprobe.exe" to "ffprobe.exe", "LICENSE.txt" to "FFMPEG-LICENSE.txt")
            var found = 0
            for (e in z.entries()) {
                val target = wanted.entries.firstOrNull { e.name.endsWith(it.key) && e.name.count { c -> c == '/' } <= 3 }?.value ?: continue
                val tmp = File(into, "$target.part")
                z.getInputStream(e).use { input -> tmp.outputStream().use { input.copyTo(it) } }
                File(into, target).delete(); tmp.renameTo(File(into, target))
                if (target.endsWith(".exe")) found++
            }
            check(found == 2) { "The download didn't contain ffmpeg.exe and ffprobe.exe" }
        }
    }

    /** Downloads and unpacks FFmpeg into [into]; [progress] gets 0–1. Returns it ready to use. */
    fun install(into: File, progress: (Float) -> Unit): Ffmpeg {
        val http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.ALWAYS).connectTimeout(Duration.ofSeconds(20)).build()
        fun get(url: String) = HttpRequest.newBuilder(URI(url)).header("User-Agent", "EditForge").timeout(Duration.ofMinutes(10)).GET().build()
        val names = runCatching {
            val r = http.send(get(RELEASE_API), HttpResponse.BodyHandlers.ofString())
            check(r.statusCode() == 200) { "GitHub answered ${r.statusCode()}" }
            Json.parseToJsonElement(r.body()).jsonObject["assets"]!!.jsonArray.map { it.jsonObject["name"]!!.jsonPrimitive.content }
        }.getOrDefault(listOf(FALLBACK))
        val asset = pickAsset(names) ?: FALLBACK
        val zip = File(into.parentFile ?: into, "ffmpeg-download.zip")
        try {
            val r = http.send(get(DOWNLOAD + asset), HttpResponse.BodyHandlers.ofInputStream())
            check(r.statusCode() == 200) { "Download failed (${r.statusCode()})" }
            val total = r.headers().firstValueAsLong("Content-Length").orElse(-1)
            r.body().use { input ->
                zip.outputStream().use { out ->
                    val buf = ByteArray(1 shl 16)
                    var done = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n); done += n
                        if (total > 0) progress((done.toFloat() / total * 0.95f).coerceAtMost(0.95f))
                    }
                }
            }
            extract(zip, into)
            progress(1f)
        } finally {
            zip.delete()
        }
        return Ffmpeg.locate(listOf(into)) ?: error("FFmpeg was downloaded but can't be found in $into")
    }
}
