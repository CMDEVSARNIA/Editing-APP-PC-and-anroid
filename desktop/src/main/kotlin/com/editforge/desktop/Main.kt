package com.editforge.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.width
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.text.style.TextAlign
import com.editforge.desktop.media.FfmpegInstaller
import com.editforge.ui.EditorKeys
import com.editforge.ui.EmberButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.res.loadSvgPainter
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.Font
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.editforge.ui.EditForgeTheme
import com.editforge.ui.EditorScreen
import com.editforge.ui.EmberTop
import com.editforge.ui.HomeScreen
import com.editforge.ui.Line
import com.editforge.ui.Mist
import com.editforge.ui.NightCard
import com.editforge.ui.SectionLabel
import java.awt.Dimension
import java.awt.FileDialog
import java.awt.Frame
import java.io.File

val Outfit = FontFamily(
    Font("fonts/Outfit-Regular.ttf", FontWeight.Normal),
    Font("fonts/Outfit-SemiBold.ttf", FontWeight.SemiBold),
    Font("fonts/Outfit-Bold.ttf", FontWeight.Bold),
)

fun painter(resource: String): Painter =
    Thread.currentThread().contextClassLoader.getResourceAsStream(resource)!!.use { loadSvgPainter(it, Density(1f)) }

fun logoPainter(): Painter = painter("logo.svg")

fun main() {
    val app = DesktopApp()
    application {
        val state = rememberWindowState(size = DpSize(1360.dp, 860.dp))
        Window(onCloseRequest = { app.close(); exitApplication() }, state = state, title = "EditForge", icon = remember { painter("icon.svg") },
            onPreviewKeyEvent = ::shortcut) {
            window.minimumSize = Dimension(900, 620)
            EditForgeTheme(Outfit) { AppRoot(app, pickFiles = { pickFiles(window) }) }
        }
    }
}

/** Editing shortcuts (Space plays and pauses, Ctrl+B splits, ...), unless a text field is being typed in. */
fun shortcut(e: KeyEvent): Boolean =
    shortcut(e.type == KeyEventType.KeyDown, e.key, e.isCtrlPressed || e.isMetaPressed, e.isShiftPressed, e.isAltPressed)

internal fun shortcut(down: Boolean, key: Key, ctrl: Boolean = false, shift: Boolean = false, alt: Boolean = false): Boolean {
    if (!down || EditorKeys.typing) return false
    if (key == Key.Spacebar && !ctrl && !alt) {
        val toggle = EditorKeys.togglePlay ?: return false
        toggle()
        return true
    }
    return EditorKeys.handle?.invoke(com.editforge.ui.KeyPress(key, ctrl, shift, alt)) ?: false
}

private val textFonts = HashMap<com.editforge.core.model.TextFont, FontFamily>()

/** A bundled text font for previews (the same file the renderer uses). */
fun textFont(f: com.editforge.core.model.TextFont): FontFamily = textFonts.getOrPut(f) { FontFamily(Font("fonts/${f.file}")) }

@Composable
fun AppRoot(app: DesktopApp, pickFiles: () -> List<File>, initialProject: String? = null, initialClip: String? = null,
            initialTab: com.editforge.ui.InspectorTab? = null) {
    var open by remember { mutableStateOf(initialProject) }
    val logo = remember { logoPainter() }
    val id = open
    if (id == null) {
        HomeScreen(app.workspace, app.hub, logo, onOpen = { open = it }) { PairingCard(app) }
    } else {
        val engine by app.engines.collectAsState()
        EditorScreen(app.workspace, id, app.hub, logo, onBack = { engine?.pause(); open = null },
            onImport = { track, at -> pickFiles().fold(at) { t, f -> t + app.import(id, track, t, f) } },
            onPickImage = { done -> pickFiles().firstOrNull()?.let { done(app.importMedia(id, it).first) } },
            fontFor = ::textFont,
            engine = engine, initialClip = initialClip, initialTab = initialTab, noEngine = { FfmpegNotice(app) },
            onImportMedia = { pickFiles().forEach { app.importMedia(id, it) } },
            onFreezeFrame = { clipId, at -> app.freezeFrame(id, clipId, at) },
            captions = app.captions,
            onImportCaptions = {
                pickFiles().firstOrNull { it.extension.lowercase() in setOf("srt", "vtt") }
                    ?.let { com.editforge.core.model.Subtitles.parse(it.readText()) }
            })
    }
}

/**
 * In the viewer when FFmpeg is missing: preview, playback and export all need it. On Windows one
 * click downloads it into EditForge's folder and switches them on.
 */
@Composable
internal fun FfmpegNotice(app: DesktopApp) {
    var progress by remember { mutableStateOf<Float?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    Column(Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Preview and export need FFmpeg", fontSize = 17.sp, fontWeight = FontWeight.Bold)
        Text(
            if (FfmpegInstaller.supported) "It isn't on this PC (or EditForge can't find it). Get it once (about 100 MB) and the viewer, Play and Export switch on."
            else "Install FFmpeg with your package manager, then reopen EditForge.",
            color = Mist, fontSize = 13.sp, textAlign = TextAlign.Center,
        )
        val p = progress
        when {
            p != null -> {
                LinearProgressIndicator(progress = { p }, color = EmberTop, trackColor = NightCard, modifier = Modifier.width(260.dp))
                Text("Downloading FFmpeg… ${(p * 100).toInt()}%", color = Mist, fontSize = 12.sp)
            }
            FfmpegInstaller.supported -> EmberButton("Get FFmpeg", {
                error = null; progress = 0f
                scope.launch {
                    val r = withContext(Dispatchers.IO) { runCatching { app.installFfmpeg { v -> progress = v } } }
                    progress = null
                    r.exceptionOrNull()?.let { error = "Couldn't get FFmpeg: ${it.message}" }
                }
            })
        }
        error?.let { Text(it, color = EmberTop, fontSize = 12.sp, textAlign = TextAlign.Center) }
        Text("Already installed? Put ffmpeg.exe and ffprobe.exe in ${app.ffmpegDir.path} and reopen EditForge.",
            color = Mist, fontSize = 11.sp, textAlign = TextAlign.Center)
    }
}

/** What a phone needs to connect: this PC's address and the pairing code. */
@Composable
private fun PairingCard(app: DesktopApp) {
    val peers by app.hub.peers.collectAsState()
    Column(
        Modifier.fillMaxWidth().background(NightCard, RoundedCornerShape(12.dp)).border(1.dp, Line, RoundedCornerShape(12.dp)).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        SectionLabel("Work on your phone at the same time")
        Row(horizontalArrangement = Arrangement.spacedBy(28.dp)) {
            Column {
                Text("Pairing code", color = Mist, fontSize = 12.sp)
                Text(app.pairCode.chunked(3).joinToString(" "), color = EmberTop, fontSize = 26.sp, fontWeight = FontWeight.Bold)
            }
            Column {
                Text("This PC", color = Mist, fontSize = 12.sp)
                Text(app.deviceName, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Text(app.addresses().joinToString { "$it:${app.port}" }.ifEmpty { "No network" }, color = Mist, fontSize = 12.sp)
            }
        }
        Text(
            if (peers.isEmpty()) "Open EditForge on your Android phone on the same Wi-Fi: this PC shows up there. Enter the code once."
            else "${peers.size} device(s) connected. Edits appear on both screens as you make them.",
            color = Mist, fontSize = 13.sp,
        )
    }
}

private fun pickFiles(owner: Frame): List<File> {
    val dialog = FileDialog(owner, "Add media", FileDialog.LOAD).apply { isMultipleMode = true; isVisible = true }
    return dialog.files?.toList().orEmpty()
}
