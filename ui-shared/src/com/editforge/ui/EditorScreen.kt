package com.editforge.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.editforge.core.Workspace
import com.editforge.core.model.Clip
import com.editforge.core.model.Project
import com.editforge.core.model.TrackKind
import com.editforge.core.sync.SyncHub

/**
 * The editor, shared by Windows and Android. Wide windows get the desktop layout (preview +
 * inspector over the timeline); phones get CapCut's mobile layout (preview, timeline, tool tray).
 */
@Composable
fun EditorScreen(
    workspace: Workspace,
    projectId: String,
    hub: SyncHub,
    logo: Painter,
    onBack: () -> Unit,
    onImport: (trackId: String, atUs: Long) -> Unit,
) {
    val revision by workspace.revision.collectAsState()
    val peers by hub.peers.collectAsState()
    val editor = remember(projectId) { workspace.editor(projectId) }
    val project = remember(revision, projectId) { editor.snapshot() }
    var playhead by remember { mutableLongStateOf(0L) }
    var selected by remember { mutableStateOf<String?>(null) }
    var zoom by remember { mutableFloatStateOf(60f) }
    val clip = selected?.let { project.clip(it) }
    LaunchedEffect(clip == null) { if (clip == null) selected = null }

    val live = if (peers.isEmpty()) "Only on this device" else "Live with " + peers.joinToString { it.name }
    val actions = EditActions(
        canUndo = editor.canUndo, canRedo = editor.canRedo,
        undo = { editor.undo() }, redo = { editor.redo() },
        split = { clip?.let { c -> editor.splitClip(c.id, playhead)?.let { selected = it } } },
        delete = { clip?.let { editor.deleteClip(it.id) }; selected = null },
        duplicate = { clip?.let { c -> editor.duplicateClip(c.id)?.let { selected = it } } },
        addText = {
            val track = project.tracks.firstOrNull { it.kind == TrackKind.TEXT } ?: project.track(editor.addTrack(TrackKind.TEXT))
            if (track != null) selected = editor.addClip(track.id, playhead, 3_000_000, name = "Text", text = "Your text")
        },
        import = {
            val main = project.tracks.firstOrNull { it.kind == TrackKind.VIDEO }
            onImport(main?.id ?: editor.addTrack(TrackKind.VIDEO), main?.clips?.maxOfOrNull { it.endUs } ?: 0L)
        },
        hasClip = clip != null,
    )

    val timeline = @Composable { mod: Modifier ->
        Timeline(project, playhead, { playhead = it }, selected, { selected = it },
            { id, start, track -> editor.moveClip(id, start, track) }, zoom, mod)
    }

    BoxWithConstraints(Modifier.fillMaxSize().background(Night)) {
        val wide = maxWidth > 840.dp
        Column(Modifier.fillMaxSize()) {
            TopBar(project, logo, live, peers.isNotEmpty(), wide, actions, onBack)
            if (wide) {
                Row(Modifier.weight(1f).fillMaxWidth()) {
                    Preview(project, playhead, Modifier.weight(1f).fillMaxHeight().padding(20.dp))
                    Inspector(clip, project, editor, Modifier.width(300.dp).fillMaxHeight())
                }
                Column(Modifier.fillMaxWidth().background(Color(0xFF0C0E12)).padding(horizontal = 16.dp, vertical = 10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        EditTools(actions)
                        Grow()
                        Text(formatTime(playhead, withFrames = true, fps = project.canvas.fps) + " / " + formatTime(project.durationUs),
                            color = Mist, fontSize = 12.sp)
                        TextButton(onClick = { zoom = (zoom / 1.5f).coerceAtLeast(8f) }) { Text("−", color = Snow) }
                        TextButton(onClick = { zoom = (zoom * 1.5f).coerceAtMost(600f) }) { Text("+", color = Snow) }
                    }
                    timeline(Modifier.padding(top = 6.dp))
                }
            } else {
                Preview(project, playhead, Modifier.weight(1f).fillMaxWidth().padding(vertical = 8.dp))
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(formatTime(playhead) + " / " + formatTime(project.durationUs), color = Mist, fontSize = 12.sp)
                    Grow()
                    TextButton(onClick = actions.undo, enabled = actions.canUndo) { Text("Undo") }
                    TextButton(onClick = actions.redo, enabled = actions.canRedo) { Text("Redo") }
                }
                Column(Modifier.fillMaxWidth().background(Color(0xFF0C0E12)).padding(vertical = 8.dp)) { timeline(Modifier) }
                if (clip != null) Inspector(clip, project, editor, Modifier.fillMaxWidth().height(170.dp))
                Row(Modifier.fillMaxWidth().background(NightLow).horizontalScroll(rememberScrollState()).padding(8.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)) { EditTools(actions) }
            }
        }
    }
}

private class EditActions(
    val canUndo: Boolean, val canRedo: Boolean, val undo: () -> Unit, val redo: () -> Unit,
    val split: () -> Unit, val delete: () -> Unit, val duplicate: () -> Unit,
    val addText: () -> Unit, val import: () -> Unit, val hasClip: Boolean,
)

@Composable
private fun TopBar(project: Project, logo: Painter, live: String, connected: Boolean, wide: Boolean, a: EditActions, onBack: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().background(Color(0xFF0C0E12)).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        TextButton(onClick = onBack) { Text(if (wide) "‹ Projects" else "‹", color = Snow, fontSize = 15.sp) }
        if (wide) BrandLockup(logo)
        Column(Modifier.weight(1f, fill = false)) {
            Text(project.name, fontWeight = FontWeight.SemiBold, maxLines = 1)
            if (wide) Text("${project.canvas.aspectLabel} · ${project.canvas.width}×${project.canvas.height} · ${project.canvas.fps} fps",
                color = Mist, fontSize = 12.sp, maxLines = 1)
            else Text((if (connected) "● " else "") + live, color = if (connected) Teal else Mist, fontSize = 12.sp, maxLines = 1)
        }
        Grow()
        if (wide) {
            LivePill(live, connected)
            QuietButton("Undo", a.undo, a.canUndo)
            QuietButton("Redo", a.redo, a.canRedo)
        }
        EmberButton("Export", onClick = {}, enabled = false) // Export arrives with the render engine (roadmap phase 3)
    }
}

@Composable
private fun EditTools(a: EditActions) {
    QuietButton("+ Media", a.import)
    QuietButton("+ Text", a.addText)
    QuietButton("Split", a.split, a.hasClip)
    QuietButton("Duplicate", a.duplicate, a.hasClip)
    QuietButton("Delete", a.delete, a.hasClip)
}

/** Placeholder renderer until the GPU engine lands: shows what is under the playhead, with text overlays. */
@Composable
private fun Preview(project: Project, playheadUs: Long, modifier: Modifier) {
    val visual = project.tracks.filter { it.kind == TrackKind.VIDEO || it.kind == TrackKind.OVERLAY }
        .flatMap { it.clips }.lastOrNull { playheadUs in it }
    val texts = project.tracks.filter { it.kind == TrackKind.TEXT }.flatMap { it.clips }.filter { playheadUs in it }
    Box(modifier, contentAlignment = Alignment.Center) {
        Box(
            Modifier.aspectRatio(project.canvas.width.toFloat() / project.canvas.height).clip(RoundedCornerShape(12.dp))
                .background(if (visual != null) Brush.verticalGradient(listOf(Color(0xFF3B5A78), Color(0xFFE9A15C), Color(0xFF1D2620)))
                else Brush.verticalGradient(listOf(NightCard, NightCard)))
                .border(1.dp, Line, RoundedCornerShape(12.dp)),
            contentAlignment = Alignment.Center,
        ) {
            if (visual == null) Text("Nothing at this point.\nAdd media to start.", color = Mist, textAlign = TextAlign.Center, fontSize = 13.sp)
            else Text(visual.name, color = Snow.copy(alpha = 0.85f), fontSize = 13.sp, modifier = Modifier.align(Alignment.TopCenter).padding(10.dp))
            texts.forEach { t ->
                Text(t.text.orEmpty(), color = Snow, fontSize = 20.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center,
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 48.dp, start = 12.dp, end = 12.dp))
            }
        }
    }
}

@Composable
private fun Inspector(clip: Clip?, project: Project, editor: com.editforge.core.model.Editor, modifier: Modifier) {
    Column(
        modifier.background(NightLow).border(BorderStroke(1.dp, Color(0xFF232832))).verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (clip == null) {
            SectionLabel("Inspector")
            Text("Select a clip on the timeline to edit it.", color = Mist, fontSize = 13.sp)
            Spacer(Modifier.height(8.dp))
            SectionLabel("Project")
            Text("${project.tracks.sumOf { it.clips.size }} clips · ${formatTime(project.durationUs)}", fontSize = 13.sp)
            return@Column
        }
        val kind = project.track(clip.trackId)?.kind
        SectionLabel(clip.name)
        Text("Starts ${formatTime(clip.startUs, true)} · ${formatTime(clip.durationUs, true)} long", color = Mist, fontSize = 12.sp)
        if (kind == TrackKind.TEXT) {
            var text by remember(clip.id) { mutableStateOf(clip.text.orEmpty()) }
            OutlinedTextField(text, { text = it; editor.setText(clip.id, it) }, label = { Text("Text") }, modifier = Modifier.fillMaxWidth())
        } else {
            Text("Speed", fontSize = 13.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(0.5, 1.0, 2.0, 3.0).forEach { s ->
                    FilterChip(selected = clip.speed == s, onClick = { editor.setSpeed(clip.id, s) }, label = { Text("${s}×".replace(".0×", "×")) },
                        colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Color(0xFF2A1C14), selectedLabelColor = EmberTop))
                }
            }
            Text("Volume ${(clip.volume * 100).toInt()}%", fontSize = 13.sp)
            var vol by remember(clip.id) { mutableFloatStateOf(clip.volume.toFloat()) }
            Slider(vol, { vol = it }, valueRange = 0f..2f, onValueChangeFinished = { editor.setVolume(clip.id, vol.toDouble()) },
                colors = SliderDefaults.colors(thumbColor = Ember, activeTrackColor = Ember))
        }
    }
}
