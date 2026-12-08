package com.editforge.android

import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.editforge.core.model.MediaKind
import com.editforge.core.sync.Msg
import com.editforge.ui.EditForgeTheme
import com.editforge.ui.EditorScreen
import com.editforge.ui.EmberButton
import com.editforge.ui.EmberTop
import com.editforge.ui.HomeScreen
import com.editforge.ui.Line
import com.editforge.ui.Mist
import com.editforge.ui.NightCard
import com.editforge.ui.Night
import com.editforge.ui.QuietButton
import com.editforge.ui.SectionLabel

private fun outfit(weight: Int) = Font(R.font.outfit, weight = FontWeight(weight),
    variationSettings = FontVariation.Settings(FontVariation.weight(weight)))

val Outfit = FontFamily(outfit(400), outfit(600), outfit(700))

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as EditForgeApp
        setContent {
            EditForgeTheme(Outfit) {
                Box(Modifier.fillMaxSize().background(Night).safeDrawingPadding()) { Root(app) }
            }
        }
    }

    private val fontFamilies = HashMap<com.editforge.core.model.TextFont, androidx.compose.ui.text.font.FontFamily>()

    @Composable
    private fun Root(app: EditForgeApp) {
        var open by remember { mutableStateOf<String?>(null) }
        var pending by remember { mutableStateOf<Pair<String, Long>?>(null) } // track, at
        val logo = painterResource(R.drawable.ic_brand)
        val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris ->
            val id = open ?: return@rememberLauncherForActivityResult
            val (track, start) = pending ?: return@rememberLauncherForActivityResult
            lifecycleScope.launch {
                var at = start
                uris.forEach { uri -> at += importUri(app, id, track, at, uri) }
            }
        }
        // Music and sound effects: the photo picker can't show audio, so use the documents picker.
        val audioPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            val id = open ?: return@rememberLauncherForActivityResult
            val (track, start) = pending ?: return@rememberLauncherForActivityResult
            lifecycleScope.launch {
                var at = start
                uris.forEach { uri -> at += importUri(app, id, track, at, uri) }
            }
        }
        var pickedImage by remember { mutableStateOf<((String) -> Unit)?>(null) }
        val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
            val id = open ?: return@rememberLauncherForActivityResult
            val done = pickedImage ?: return@rememberLauncherForActivityResult
            if (uri != null) lifecycleScope.launch { importMedia(app, id, uri)?.let { done(it.mediaId) } }
        }
        val id = open
        if (id == null) {
            HomeScreen(app.workspace, app.hub, logo, onOpen = { open = it }) { ConnectCard(app) }
        } else {
            BackHandler { app.engine.pause(); open = null }
            EditorScreen(app.workspace, id, app.hub, logo, engine = app.engine, onBack = { app.engine.pause(); open = null }, onImport = { track, at ->
                pending = track to at
                picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
            }, onImportAudio = { track, at ->
                pending = track to at
                audioPicker.launch(arrayOf("audio/*"))
            }, fontFor = { f -> fontFamilies.getOrPut(f) { androidx.compose.ui.text.font.FontFamily(androidx.compose.ui.text.font.Font("fonts/${f.file}", assets)) } },
            onPickImage = { done ->
                pickedImage = done
                imagePicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            })
        }
    }

    /**
     * Copies the picked file into EditForge's media folder (so it can be sent to the PC and survives the
     * gallery deleting it), then adds it to the timeline. Returns its length.
     */
    private suspend fun importUri(app: EditForgeApp, projectId: String, trackId: String, atUs: Long, uri: Uri): Long {
        val (media, kind, durationUs, name) = importMedia(app, projectId, uri) ?: return 0L
        val e = app.workspace.editor(projectId)
        // Layers never overlap on one track: a free (or new) one is used, like CapCut.
        e.addClip(e.laneForImport(trackId, kind, atUs, atUs + durationUs), atUs, durationUs, mediaId = media, name = name.substringBeforeLast('.'))
        return durationUs
    }

    private data class Imported(val mediaId: String, val kind: MediaKind, val durationUs: Long, val name: String)

    /** Copies a picked file into EditForge's media and adds it to the project's media (not the timeline). */
    private suspend fun importMedia(app: EditForgeApp, projectId: String, uri: Uri): Imported? {
        val name = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: "Clip"
        val mime = contentResolver.getType(uri).orEmpty()
        val isImage = mime.startsWith("image/")
        val ext = name.substringAfterLast('.', "").lowercase().takeIf { it.length in 1..5 }
            ?: MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) ?: when {
                isImage -> "jpg"; mime.startsWith("audio/") -> "m4a"; else -> "mp4"
            }
        val (sha, file) = withContext(Dispatchers.IO) {
            val sha = contentResolver.openInputStream(uri)?.use { app.media.importStream(it, ext) } ?: return@withContext null
            sha to app.media.file(sha)
        } ?: return null
        var w = 0; var h = 0
        val durationUs = if (isImage) 3_000_000L else withContext(Dispatchers.IO) {
            runCatching {
                val r = MediaMetadataRetriever()
                try {
                    r.setDataSource(file?.absolutePath)
                    w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                    h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                    val rotation = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                    if (rotation == 90 || rotation == 270) { val t = w; w = h; h = t }
                    (r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 5_000L) * 1000
                } finally {
                    r.release() // not AutoCloseable before Android 10
                }
            }.getOrDefault(5_000_000L)
        }
        val kind = when {
            isImage -> MediaKind.IMAGE
            mime.startsWith("audio/") -> MediaKind.AUDIO
            else -> MediaKind.VIDEO
        }
        val media = app.workspace.editor(projectId).addMedia(name, kind, durationUs, w, h, sha256 = sha, sizeBytes = file?.length() ?: 0L, ext = ext)
        return Imported(media, kind, durationUs, name)
    }
}

/** Finds EditForge on PCs on the same Wi-Fi; one tap + the PC's pairing code connects. */
@Composable
private fun ConnectCard(app: EditForgeApp) {
    LaunchedEffect(Unit) { app.startScanning() }
    val hosts by app.scanner.hosts.collectAsState()
    val peers by app.hub.peers.collectAsState()
    val status by app.hub.status.collectAsState()
    var host by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    Column(
        Modifier.fillMaxWidth().background(NightCard, RoundedCornerShape(12.dp)).border(1.dp, Line, RoundedCornerShape(12.dp)).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        SectionLabel("Edit with your PC at the same time")
        if (peers.isNotEmpty() || app.savedHost() != null) {
            Text(status, fontSize = 14.sp)
            TextButton(onClick = { app.forgetPc() }) { Text("Disconnect", color = Mist) }
            return@Column
        }
        if (hosts.isEmpty()) Text("Looking for EditForge on this Wi-Fi… Open it on your PC.", color = Mist, fontSize = 13.sp)
        hosts.forEach { h ->
            Row(Modifier.fillMaxWidth().clickable { host = "${h.address}:${h.port}" }.padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(h.name, fontSize = 15.sp, modifier = Modifier.weight(1f))
                Text(h.address, color = Mist, fontSize = 12.sp)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(host, { host = it }, label = { Text("PC address") }, singleLine = true, modifier = Modifier.weight(1f))
            OutlinedTextField(code, { code = it.filter(Char::isDigit).take(6) }, label = { Text("Code") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.width(110.dp))
        }
        EmberButton("Connect", enabled = host.isNotBlank() && code.length == 6, onClick = {
            val parts = host.trim().split(':')
            app.connect(parts[0], parts.getOrNull(1)?.toIntOrNull() ?: Msg.DEFAULT_PORT, code)
        })
        if (status.startsWith("Refused")) Text(status, color = EmberTop, fontSize = 13.sp)
    }
}
