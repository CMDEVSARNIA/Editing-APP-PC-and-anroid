package com.editforge.android

import android.app.Application
import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import com.editforge.core.FileOpStore
import com.editforge.core.Workspace
import com.editforge.core.media.MediaStore
import com.editforge.core.sync.LanScanner
import com.editforge.core.sync.Msg
import com.editforge.core.sync.SyncHub
import java.io.File
import java.util.UUID

/** The phone side: its workspace, the link to the PC, and the scanner that finds PCs on Wi-Fi. */
class EditForgeApp : Application() {
    lateinit var workspace: Workspace
    lateinit var hub: SyncHub
    lateinit var media: MediaStore
    lateinit var engine: AndroidMediaEngine
    val scanner = LanScanner()
    private var multicastLock: WifiManager.MulticastLock? = null
    private val prefs by lazy { getSharedPreferences("editforge", Context.MODE_PRIVATE) }

    private val crashFile by lazy { File(filesDir, "last-crash.txt") }

    override fun onCreate() {
        super.onCreate()
        // If the app ever crashes, keep what happened so the next launch can show and share it.
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            runCatching {
                val version = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull()
                crashFile.writeText("EditForge $version · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · ${Build.MANUFACTURER} ${Build.MODEL}\n" +
                    "${java.util.Date()} · thread ${thread.name}\n\n" + e.stackTraceToString())
            }
            previous?.uncaughtException(thread, e)
        }
        val deviceId = prefs.getString("deviceId", null) ?: UUID.randomUUID().toString().take(8).also {
            prefs.edit().putString("deviceId", it).apply()
        }
        workspace = Workspace(deviceId, FileOpStore(File(filesDir, "projects")))
        media = MediaStore(File(filesDir, "media"))
        hub = SyncHub(workspace, deviceName(), code = "", media = media)
        engine = AndroidMediaEngine(this, media)
        // Reconnect to the last PC automatically.
        val host = prefs.getString("host", null)
        val code = prefs.getString("code", null)
        if (host != null && code != null) hub.connect(host, prefs.getInt("port", Msg.DEFAULT_PORT), code)
    }

    /** The report of the last crash, once (it's deleted when read), or null. */
    fun takeLastCrash(): String? = crashFile.takeIf { it.isFile }?.let { f -> runCatching { f.readText() }.getOrNull().also { f.delete() } }

    fun deviceName(): String = Build.MODEL?.takeIf { it.isNotBlank() } ?: "Android phone"

    fun connect(host: String, port: Int, code: String) {
        prefs.edit().putString("host", host).putInt("port", port).putString("code", code).apply()
        hub.connect(host, port, code)
    }

    fun forgetPc() {
        prefs.edit().remove("host").remove("code").apply()
        hub.disconnect()
    }

    fun savedHost(): String? = prefs.getString("host", null)

    fun startScanning() {
        if (multicastLock == null) {
            val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            multicastLock = wifi.createMulticastLock("editforge-discovery").apply { setReferenceCounted(false); acquire() }
            scanner.start()
        }
    }
}
