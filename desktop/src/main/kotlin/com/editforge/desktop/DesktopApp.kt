package com.editforge.desktop

import com.editforge.core.FileOpStore
import com.editforge.core.Workspace
import com.editforge.core.media.MediaStore
import com.editforge.desktop.media.DesktopMediaEngine
import com.editforge.desktop.media.Ffmpeg
import com.editforge.core.model.MediaKind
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
    private val settingsFile = File(dir, "device.properties")
    private val settings = Properties().apply { if (settingsFile.exists()) settingsFile.inputStream().use { load(it) } }

    val deviceId: String = setting("deviceId") { UUID.randomUUID().toString().take(8) }
    val deviceName: String = setting("deviceName") { runCatching { InetAddress.getLocalHost().hostName }.getOrNull() ?: "My PC" }
    val pairCode: String = setting("pairCode") { "%06d".format(Random.nextInt(0, 1_000_000)) }

    val workspace = Workspace(deviceId, FileOpStore(File(dir, "projects")))
    val media = MediaStore(File(dir, "media"))
    val hub = SyncHub(workspace, deviceName, pairCode, media)
    val ffmpeg: Ffmpeg? = Ffmpeg.locate()
    /** Preview and export; null when FFmpeg isn't installed (the editor then shows no frames). */
    val engine: DesktopMediaEngine? = ffmpeg?.let {
        DesktopMediaEngine(it, media, File(System.getProperty("user.home"), "Videos${File.separator}EditForge"))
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
