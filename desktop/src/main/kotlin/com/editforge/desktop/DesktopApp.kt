package com.editforge.desktop

import com.editforge.core.FileOpStore
import com.editforge.core.Workspace
import com.editforge.core.media.MediaStore
import com.editforge.desktop.media.DesktopMediaEngine
import com.editforge.desktop.media.Ffmpeg
import com.editforge.desktop.media.FfmpegInstaller
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import com.editforge.core.model.MediaKind
import com.editforge.core.model.RenderPlan
import com.editforge.core.sync.LanBeacon
import com.editforge.core.sync.Msg
import com.editforge.core.sync.SyncHub
import com.editforge.core.sync.localIpv4Addresses
import java.io.File
import java.net.InetAddress
import java.util.Properties
import java.util.UUID
import kotlin.random.Random

/** Where EditForge keeps projects and settings: %LOCALAPPDATA%\EditForge on Windows. */
object AppDirs {
    val data: File by lazy {
        System.getProperty("editforge.data.dir")?.takeIf { it.isNotBlank() }?.let { return@lazy File(it).apply { mkdirs() } }
        val os = System.getProperty("os.name").orEmpty()
        val home = System.getProperty("user.home")
        val dir = when {
            os.startsWith("Windows", true) -> File(System.getenv("LOCALAPPDATA") ?: "$home\\AppData\\Local", "EditForge")
            os.startsWith("Mac", true) -> File(home, "Library/Application Support/EditForge")
            else -> File(System.getenv("XDG_DATA_HOME") ?: "$home/.local/share", "editforge")
        }
        dir.apply { mkdirs() }
    }
}

/**
 * The PC side: owns the workspace, runs the sync server phones connect to, and announces itself on
 * the LAN. The pairing code is generated once and shown in the app; phones need it to connect.
 */
class DesktopApp(dir: File = AppDirs.data, listen: Boolean = true) : AutoCloseable {
    private val dataDir = dir
    private val settingsFile = File(dir, "device.properties")
    private val settings = Properties().apply { if (settingsFile.exists()) settingsFile.inputStream().use { load(it) } }

    val deviceId: String = setting("deviceId") { UUID.randomUUID().toString().take(8) }
    val deviceName: String = setting("deviceName") { runCatching { InetAddress.getLocalHost().hostName }.getOrNull() ?: "My PC" }
    val pairCode: String = setting("pairCode") { "%06d".format(Random.nextInt(0, 1_000_000)) }

    val workspace = Workspace(deviceId, FileOpStore(File(dir, "projects")))
    val media = MediaStore(File(dir, "media"))

    /** Auto captions: on Windows (whisper.cpp is fetched on first use), elsewhere when whisper-cli is installed. */
    var captions: DesktopCaptions? = run {
        val onPath = System.getenv("PATH").orEmpty().split(File.pathSeparator).any { File(it, "whisper-cli").canExecute() }
        if (com.editforge.desktop.media.Whisper.windows || onPath) DesktopCaptions(File(dir, "whisper"), { engine }) else null
    }
    val hub = SyncHub(workspace, deviceName, pairCode, media)
    /** Where EditForge puts the FFmpeg it downloads itself ([installFfmpeg]). */
    val ffmpegDir = File(dir, "ffmpeg")
    @Volatile var ffmpeg: Ffmpeg? = Ffmpeg.locate(Ffmpeg.candidates(ffmpegDir)); private set
    private val _engine = MutableStateFlow<DesktopMediaEngine?>(null)
    /** Preview and export; null until FFmpeg is found (the editor then says so and offers to get it). */
    val engines: StateFlow<DesktopMediaEngine?> = _engine
    val engine: DesktopMediaEngine? get() = _engine.value

    init { ffmpeg?.let(::useFfmpeg) }

    private fun useFfmpeg(f: Ffmpeg) {
        ffmpeg = f
        _engine.value = DesktopMediaEngine(f, media, File(System.getProperty("user.home"), "Videos${File.separator}EditForge"), File(dataDir, "people"))
        reprobe()
    }

    /** Downloads FFmpeg into [ffmpegDir] and switches preview and export on, no restart needed. Blocking. */
    fun installFfmpeg(progress: (Float) -> Unit) {
        val f = FfmpegInstaller.install(ffmpegDir, progress)
        if (engine == null) useFfmpeg(f)
    }

    /** Files imported while FFmpeg was missing got no size and a guessed length: read them now. */
    fun reprobe() {
        val ff = ffmpeg ?: return
        for (summary in workspace.projects()) {
            val e = workspace.editor(summary.id)
            for (m in e.snapshot().media) {
                if (m.kind == MediaKind.AUDIO || (m.width > 0 && m.height > 0)) continue
                val file = m.sha256?.let { media.file(it) } ?: continue
                val p = runCatching { ff.probe(file) }.getOrNull() ?: continue
                if (p.width > 0 && p.height > 0) e.setMediaInfo(m.id, if (m.kind == MediaKind.IMAGE) 0 else p.durationUs, p.width, p.height)
            }
        }
    }
    val port: Int = if (listen) runCatching { hub.listen(Msg.DEFAULT_PORT) }.getOrElse { hub.listen(0) } else 0
    private val beacon = LanBeacon(deviceId, deviceName, port).also { if (listen) it.start() }

    fun addresses(): List<String> = localIpv4Addresses()

    /** Adds a file to the timeline. The file stays where it is; phones fetch it by content hash. */
    fun import(projectId: String, trackId: String, atUs: Long, file: File): Long {
        val e = workspace.editor(projectId)
        val (m, kind, durationUs) = importMedia(projectId, file)
        // Audio goes on an audio track; layers never overlap on one track (a free or new one is used).
        val track = e.laneForImport(trackId, kind, atUs, atUs + durationUs)
        e.addClip(track, atUs, durationUs, mediaId = m, name = file.nameWithoutExtension)
        return durationUs
    }

    /** Adds a file to the project's media only (e.g. a background picture). Returns its id, kind and length. */
    fun importMedia(projectId: String, file: File): Triple<String, MediaKind, Long> {
        val e = workspace.editor(projectId)
        val ext = file.extension.lowercase()
        val kind = when (ext) {
            in setOf("mp3", "wav", "m4a", "aac", "flac", "ogg") -> MediaKind.AUDIO
            in setOf("jpg", "jpeg", "png", "webp", "gif", "bmp") -> MediaKind.IMAGE
            else -> MediaKind.VIDEO
        }
        val probe = runCatching { ffmpeg?.probe(file) }.getOrNull()
        val durationUs = if (kind == MediaKind.IMAGE) 3_000_000 else probe?.durationUs?.takeIf { it > 0 } ?: 5_000_000
        val sha = media.register(file)
        val m = e.addMedia(file.name, kind, durationUs, probe?.width ?: 0, probe?.height ?: 0, sha, file.length(), ext)
        return Triple(m, kind, durationUs)
    }

    /**
     * Freeze frame: a still of [clipId] at timeline time [atUs] (its source frame, saved in the app's
     * frames folder and added to the project), held for [holdUs]. Returns the still's clip id.
     */
    fun freezeFrame(projectId: String, clipId: String, atUs: Long, holdUs: Long = 3_000_000): String? {
        val ff = ffmpeg ?: return null
        val e = workspace.editor(projectId)
        val p = e.snapshot()
        val c = p.clip(clipId) ?: return null
        val m = p.mediaOf(c)?.takeIf { it.kind == MediaKind.VIDEO } ?: return null
        val src = m.sha256?.let { media.file(it) } ?: return null
        // At the very end of the clip, its last frame.
        val t = atUs.coerceIn(c.startUs, maxOf(c.startUs, c.endUs - 1_000_000L / p.canvas.fps.coerceAtLeast(1)))
        val frames = File(dataDir, "frames").apply { mkdirs() }
        val safe = c.name.replace(Regex("[^A-Za-z0-9 _-]"), "").trim().ifEmpty { "Clip" }
        var out = File(frames, "$safe freeze.png"); var n = 2
        while (out.exists()) out = File(frames, "$safe freeze $n.png").also { n++ }
        ff.run(ff.ffmpeg, listOf("-hide_banner", "-loglevel", "error", "-y", "-ss", Ffmpeg.secs(RenderPlan.sourceTimeUs(c, t)),
            "-i", src.path, "-frames:v", "1", out.path))
        if (!out.isFile || out.length() == 0L) return null
        val (still, _, _) = importMedia(projectId, out)
        return e.freezeFrame(clipId, atUs, still, holdUs)
    }

    private fun setting(key: String, default: () -> String): String =
        settings.getProperty(key) ?: default().also {
            settings.setProperty(key, it)
            settingsFile.parentFile.mkdirs()
            settingsFile.outputStream().use { o -> settings.store(o, "EditForge device") }
        }

    override fun close() {
        engine?.close()
        beacon.close()
        hub.close()
    }
}
