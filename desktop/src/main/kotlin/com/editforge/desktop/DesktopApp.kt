package com.editforge.desktop

import com.editforge.core.FileOpStore
import com.editforge.core.Workspace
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
    val hub = SyncHub(workspace, deviceName, pairCode)
    val port: Int = if (listen) runCatching { hub.listen(Msg.DEFAULT_PORT) }.getOrElse { hub.listen(0) } else 0
    private val beacon = LanBeacon(deviceId, deviceName, port).also { if (listen) it.start() }

    fun addresses(): List<String> = localIpv4Addresses()

    /** Adds a file to the project's main track. Duration comes from ffprobe when it's installed. */
    fun import(projectId: String, trackId: String, atUs: Long, file: File) {
        val e = workspace.editor(projectId)
        val ext = file.extension.lowercase()
        val kind = when (ext) {
            in setOf("mp3", "wav", "m4a", "aac", "flac", "ogg") -> MediaKind.AUDIO
            in setOf("jpg", "jpeg", "png", "webp", "gif", "bmp") -> MediaKind.IMAGE
            else -> MediaKind.VIDEO
        }
        val durationUs = if (kind == MediaKind.IMAGE) 3_000_000 else probeDurationUs(file) ?: 5_000_000
        val media = e.addMedia(file.name, kind, durationUs)
        e.addClip(trackId, atUs, durationUs, mediaId = media, name = file.nameWithoutExtension)
    }

    private fun probeDurationUs(file: File): Long? = runCatching {
        val p = ProcessBuilder("ffprobe", "-v", "error", "-show_entries", "format=duration", "-of", "csv=p=0", file.absolutePath)
            .redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText().trim()
        p.waitFor()
        (out.toDouble() * 1_000_000).toLong()
    }.getOrNull()

    private fun setting(key: String, default: () -> String): String =
        settings.getProperty(key) ?: default().also {
            settings.setProperty(key, it)
            settingsFile.parentFile.mkdirs()
            settingsFile.outputStream().use { o -> settings.store(o, "EditForge device") }
        }

    override fun close() {
        beacon.close()
        hub.close()
    }
}
