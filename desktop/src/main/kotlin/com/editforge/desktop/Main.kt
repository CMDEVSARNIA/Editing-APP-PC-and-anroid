package com.editforge.desktop

import androidx.compose.foundation.background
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
        Window(onCloseRequest = { app.close(); exitApplication() }, state = state, title = "EditForge", icon = remember { painter("icon.svg") }) {
            window.minimumSize = Dimension(900, 620)
            EditForgeTheme(Outfit) { AppRoot(app, pickFiles = { pickFiles(window) }) }
        }
    }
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
        EditorScreen(app.workspace, id, app.hub, logo, onBack = { app.engine?.pause(); open = null },
            onImport = { track, at -> pickFiles().fold(at) { t, f -> t + app.import(id, track, t, f) } },
            onPickImage = { done -> pickFiles().firstOrNull()?.let { done(app.importMedia(id, it).first) } },
            fontFor = ::textFont,
            engine = app.engine, initialClip = initialClip, initialTab = initialTab)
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
