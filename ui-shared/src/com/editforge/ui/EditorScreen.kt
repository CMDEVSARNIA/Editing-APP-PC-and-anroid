package com.editforge.ui

import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.focus.onFocusChanged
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
import androidx.compose.foundation.layout.heightIn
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
import com.editforge.core.model.Editor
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
    engine: MediaEngine? = null,
    /** Pick music or sound files (Android needs a different picker); defaults to [onImport]. */
    onImportAudio: (trackId: String, atUs: Long) -> Unit = onImport,
    /** Pick one picture and add it to the project's media (not the timeline); gives its media id. Null: not offered. */
    onPickImage: (((mediaId: String) -> Unit) -> Unit)? = null,
    /** The bundled text fonts as Compose fonts, for previews in the text panel. */
    fontFor: ((com.editforge.core.model.TextFont) -> androidx.compose.ui.text.font.FontFamily?)? = null,
    /** Clip to select when the editor opens. */
    initialClip: String? = null,
    /** The inspector tab to open on (screenshots and tests). */
    initialTab: InspectorTab? = null,
    /** Shown in the viewer while there is no [engine] (e.g. the PC has no FFmpeg yet): what's wrong and how to fix it. */
    noEngine: (@Composable () -> Unit)? = null,
) {
    val revision by workspace.revision.collectAsState()
    val peers by hub.peers.collectAsState()
    val editor = remember(projectId) { workspace.editor(projectId) }
    val project = remember(revision, projectId) { editor.snapshot() }
    // The playhead is read only where it's shown (timeline, viewer, time), so scrubbing doesn't
    // rebuild the whole screen on every mouse move.
    val playheadState = remember { mutableLongStateOf(initialClip?.let { editor.snapshot().clip(it)?.startUs?.plus(1_000_000) } ?: 0L) }
    val playheadNow: () -> Long = { playheadState.longValue }
    val playing by (engine?.playing ?: remember { kotlinx.coroutines.flow.MutableStateFlow(false) }).collectAsState()
    val exportState by (engine?.export ?: remember { kotlinx.coroutines.flow.MutableStateFlow<ExportState?>(null) }).collectAsState()
    val transfers by hub.transfers.collectAsState()
    LaunchedEffect(engine, playing) { if (playing && engine != null) engine.position.collect { playheadState.longValue = it } }
    // Paused: show the real frame under the playhead, re-rendered after every edit.
    // While the timeline is dragged the viewer shows quick rough frames; the exact one follows on release.
    val scrubbing = remember { mutableStateOf(false) }
    LaunchedEffect(project, playing) {
        if (!playing && engine != null) androidx.compose.runtime.snapshotFlow { playheadState.longValue to scrubbing.value }
            .collect { (t, rough) -> engine.seek(project, t, rough) }
    }
    val setPlayhead: (Long) -> Unit = { t -> if (playing) engine?.pause(); playheadState.longValue = t }
    val togglePlay: () -> Unit = { if (playing) engine?.pause() else engine?.play(project, playheadState.longValue) }
    // Space bar (the desktop window forwards it): always the current project, playhead and state.
    SideEffect { EditorKeys.togglePlay = if (engine != null) togglePlay else null }
    DisposableEffect(Unit) { onDispose { EditorKeys.togglePlay = null; EditorKeys.typing = false } }
    val missing = remember(project, revision) { engine?.missing(project).orEmpty() }
    var selected by remember { mutableStateOf(initialClip) }
    var zoom by remember { mutableFloatStateOf(60f) }
    var inspectorTab by remember { mutableStateOf(initialTab) }
    val clip = selected?.let { project.clip(it) }
    LaunchedEffect(clip == null) { if (clip == null) selected = null }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val effects = remember { EffectsState(scope) }
    LaunchedEffect(selected) { effects.reset(); effects.message = null }
    LaunchedEffect(project) { effects.split?.let { s -> if (project.clip(s.clipId) == null) effects.split = null } }
    val overlay: @Composable androidx.compose.foundation.layout.BoxScope.() -> Unit = {
        val playhead = playheadState.longValue
        if (engine != null && effects.mode == PreviewMode.Normal && !playing)
            LayerHandles(effects, project, clip, playhead, engine, editor, onSelect = { selected = it })
        EffectsOverlay(effects, project, clip, playhead, engine, editor)
    }
    val inspector = @Composable { mod: Modifier ->
        val tabs = clip?.let { inspectorTabs(project, it) }.orEmpty()
        // The tab stays put when another clip is selected, as in CapCut, if that clip has it.
        val current = inspectorTab?.takeIf { it in tabs } ?: tabs.firstOrNull()
        Inspector(clip, project, editor, mod, basics = current == InspectorTab.EDIT,
            tabs = { if (tabs.size > 1 && current != null) InspectorTabs(tabs, current) { inspectorTab = it } }) { c ->
            when (current) {
                InspectorTab.TEXT -> TextSection(c, editor, fontFor)
                InspectorTab.EDIT, null -> {
                    BackgroundSection(project, c, editor, onPickImage)
                    EffectsInspector(effects, project, c, playheadNow, engine, editor, onSeek = setPlayhead)
                }
                InspectorTab.FILTERS -> FilterSection(c, editor)
                InspectorTab.ADJUST -> AdjustSection(c, editor)
                InspectorTab.EFFECTS -> VideoEffectsSection(c, editor)
                InspectorTab.ANIMATION -> AnimationSection(c, editor)
            }
        }
    }

    val live = if (peers.isEmpty()) "Only on this device" else "Live with " + peers.joinToString { it.name }
    val actions = EditActions(
        canUndo = editor.canUndo, canRedo = editor.canRedo,
        undo = { editor.undo() }, redo = { editor.redo() },
        split = { clip?.let { c -> editor.splitClip(c.id, playheadNow())?.let { selected = it } } },
        delete = { clip?.let { editor.deleteClip(it.id) }; selected = null },
        duplicate = { clip?.let { c -> editor.duplicateClip(c.id)?.let { selected = it } } },
        addText = {
            // Onto the selected text track if it's free here, else any free text track, else a new one.
            val at = playheadNow()
            val track = editor.laneFor(TrackKind.TEXT, at, at + 3_000_000, clip?.trackId)
            selected = editor.addClip(track, at, 3_000_000, name = "Text", text = "Your text")
        },
        import = {
            val main = project.tracks.firstOrNull { it.kind == TrackKind.VIDEO }
            onImport(main?.id ?: editor.addTrack(TrackKind.VIDEO), main?.clips?.maxOfOrNull { it.endUs } ?: 0L)
        },
        importOverlay = {
            // Picture-in-picture / green screen: at the playhead on the selected layer, or the first free
            // layer, or a new one (the platform picks the lane once it knows each file's length).
            val aimed = clip?.trackId?.takeIf { it != project.mainTrack?.id && project.track(it)?.visual == true }
            onImport(aimed ?: Editor.NEW_LAYER, playheadNow())
        },
        importAudio = {
            onImportAudio(clip?.trackId?.takeIf { project.track(it)?.kind == TrackKind.AUDIO } ?: Editor.NEW_LAYER, playheadNow())
        },
        setAspect = { w, h -> editor.setAspect(w, h) },
        hasClip = clip != null,
        export = engine?.let { e -> { e.startExport(project) } },
        togglePlay = engine?.let { togglePlay },
        playing = playing,
    )

    val trackActions = TrackActions(
        add = { editor.addTrack(it) },
        setMuted = { t, m -> editor.setTrackMuted(t.id, m) },
        setHidden = { t, h -> editor.setTrackHidden(t.id, h) },
        move = { t, up -> editor.moveTrack(t.id, up) },
        delete = { t -> if (clip?.trackId == t.id) selected = null; editor.deleteTrack(t.id) },
    )
    val timeline = @Composable { mod: Modifier ->
        Timeline(project, playheadNow, setPlayhead, selected, { selected = it },
            { id, start, track -> editor.dropClip(id, start, track) }, zoom, mod, trackActions, onScrub = { scrubbing.value = it })
    }

    BoxWithConstraints(Modifier.fillMaxSize().background(Night)) {
        val wide = maxWidth > 840.dp
        val timelineMax = maxHeight * 0.42f
        Column(Modifier.fillMaxSize()) {
            TopBar(project, logo, live, peers.isNotEmpty(), wide, actions, onBack)
            if (wide) {
                Row(Modifier.weight(1f).fillMaxWidth()) {
                    Preview(project, playheadNow, engine, missing, transfers, Modifier.weight(1f).fillMaxHeight().padding(20.dp), overlay, noEngine)
                    inspector(Modifier.width(300.dp).fillMaxHeight())
                }
                Column(Modifier.fillMaxWidth().background(Color(0xFF0C0E12)).padding(horizontal = 16.dp, vertical = 10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        PlayButton(actions)
                        EditTools(actions)
                        Grow()
                        PlayheadTime(project, playheadNow, withFrames = true)
                        TextButton(onClick = { zoom = (zoom / 1.5f).coerceAtLeast(8f) }) { Text("−", color = Snow) }
                        TextButton(onClick = { zoom = (zoom * 1.5f).coerceAtMost(600f) }) { Text("+", color = Snow) }
                    }
                    Box(Modifier.padding(top = 6.dp).heightIn(max = timelineMax).verticalScroll(rememberScrollState())) { timeline(Modifier) }
                }
            } else {
                Preview(project, playheadNow, engine, missing, transfers, Modifier.weight(1f).fillMaxWidth().padding(vertical = 8.dp), overlay, noEngine)
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    PlayheadTime(project, playheadNow, withFrames = false)
                    Grow()
                    PlayButton(actions)
                    Grow()
                    TextButton(onClick = actions.undo, enabled = actions.canUndo) { Text("Undo") }
                    TextButton(onClick = actions.redo, enabled = actions.canRedo) { Text("Redo") }
                }
                Box(Modifier.fillMaxWidth().background(Color(0xFF0C0E12)).padding(vertical = 8.dp).heightIn(max = 210.dp)
                    .verticalScroll(rememberScrollState())) { timeline(Modifier.padding(start = 6.dp)) }
                if (clip != null) inspector(Modifier.fillMaxWidth().height(220.dp))
                Row(Modifier.fillMaxWidth().background(NightLow).horizontalScroll(rememberScrollState()).padding(8.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)) { EditTools(actions) }
            }
        }
        val ex = exportState
        if (ex != null && engine != null) ExportSheet(ex, engine, Modifier.align(Alignment.Center))
    }
}

/** "00:00:04:12 / 0:30": reads the playhead itself, so only this text redraws while scrubbing. */
@Composable
private fun PlayheadTime(project: Project, playhead: () -> Long, withFrames: Boolean) {
    val t = playhead()
    Text((if (withFrames) formatTime(t, withFrames = true, fps = project.canvas.fps) else formatTime(t)) + " / " + formatTime(project.durationUs),
        color = Mist, fontSize = 12.sp)
}

@Composable
private fun PlayButton(a: EditActions) {
    val toggle = a.togglePlay ?: return
    androidx.compose.material3.Button(
        onClick = toggle, shape = androidx.compose.foundation.shape.CircleShape,
        colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = Snow, contentColor = Night),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp), modifier = Modifier.size(44.dp),
    ) {
        androidx.compose.foundation.Canvas(Modifier.size(16.dp)) {
            if (a.playing) {
                val w = size.width * 0.3f
                drawRect(Night, androidx.compose.ui.geometry.Offset(size.width * 0.12f, 0f), androidx.compose.ui.geometry.Size(w, size.height))
                drawRect(Night, androidx.compose.ui.geometry.Offset(size.width * 0.58f, 0f), androidx.compose.ui.geometry.Size(w, size.height))
            } else {
                drawPath(androidx.compose.ui.graphics.Path().apply {
                    moveTo(size.width * 0.18f, 0f); lineTo(size.width, size.height / 2); lineTo(size.width * 0.18f, size.height); close()
                }, Night)
            }
        }
    }
}

@Composable
private fun ExportSheet(s: ExportState, engine: MediaEngine, modifier: Modifier) {
    Column(
        modifier.width(380.dp).clip(RoundedCornerShape(16.dp)).background(NightRaised).border(1.dp, Line, RoundedCornerShape(16.dp)).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(when { s.error != null -> "Can't export yet"; s.running -> "Exporting"; else -> "Exported" },
            fontSize = 20.sp, fontWeight = FontWeight.Bold)
        when {
            s.error != null -> Text(s.error, color = Mist, fontSize = 14.sp)
            s.running -> {
                androidx.compose.material3.LinearProgressIndicator(progress = { s.progress }, color = Ember, trackColor = NightCard,
                    modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)))
                Text("${(s.progress * 100).toInt()}% · ${s.message}", color = Mist, fontSize = 13.sp)
            }
            else -> Text(s.outputPath.orEmpty(), color = Mist, fontSize = 13.sp)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (s.running) QuietButton("Cancel", { engine.cancelExport() })
            else {
                s.outputPath?.let { path -> EmberButton("Show file", { engine.reveal(path) }) }
                QuietButton("Close", { engine.dismissExport() })
            }
        }
    }
}

private class EditActions(
    val canUndo: Boolean, val canRedo: Boolean, val undo: () -> Unit, val redo: () -> Unit,
    val split: () -> Unit, val delete: () -> Unit, val duplicate: () -> Unit,
    val addText: () -> Unit, val import: () -> Unit, val importOverlay: () -> Unit, val importAudio: () -> Unit,
    val setAspect: (Int, Int) -> Unit, val hasClip: Boolean,
    val export: (() -> Unit)?, val togglePlay: (() -> Unit)?, val playing: Boolean,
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
        RatioButton(project, a.setAspect)
        if (wide) {
            LivePill(live, connected)
            QuietButton("Undo", a.undo, a.canUndo)
            QuietButton("Redo", a.redo, a.canRedo)
        }
        EmberButton("Export", onClick = { a.export?.invoke() }, enabled = a.export != null)
    }
}

@Composable
private fun EditTools(a: EditActions) {
    QuietButton("+ Media", a.import)
    QuietButton("+ Overlay", a.importOverlay)
    QuietButton("+ Text", a.addText)
    QuietButton("+ Audio", a.importAudio)
    QuietButton("Split", a.split, a.hasClip)
    QuietButton("Duplicate", a.duplicate, a.hasClip)
    QuietButton("Delete", a.delete, a.hasClip)
}

/**
 * CapCut's "Ratio": the canvas shape, which is also the export's. "Original" takes the main
 * footage's shape. Everything on the canvas keeps its relative place; clips are re-fitted.
 */
@Composable
private fun RatioButton(project: Project, setAspect: (Int, Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        QuietButton(project.canvas.aspectLabel + " ▾", { open = true })
        androidx.compose.material3.DropdownMenu(open, { open = false }) {
            project.originalAspect?.let { (w, h) ->
                androidx.compose.material3.DropdownMenuItem(
                    text = { Column { Text("Original"); Text("Same shape as your footage", color = Mist, fontSize = 11.sp) } },
                    onClick = { open = false; setAspect(w, h) })
            }
            com.editforge.core.model.Aspect.PRESETS.forEach { r ->
                val current = r.matches(project.canvas.width, project.canvas.height)
                androidx.compose.material3.DropdownMenuItem(
                    text = { Column {
                        Text(r.label, color = if (current) EmberTop else Snow, fontWeight = if (current) FontWeight.Bold else FontWeight.Normal)
                        Text(r.hint, color = Mist, fontSize = 11.sp)
                    } },
                    onClick = { open = false; setAspect(r.w, r.h) })
            }
        }
    }
}

/** The canvas: the platform engine's real frame, text overlays (unless the engine burns them in), and download notices. */
@Composable
private fun Preview(
    project: Project, playhead: () -> Long, engine: MediaEngine?, missing: List<com.editforge.core.model.Media>,
    transfers: Map<String, com.editforge.core.sync.Transfer>, modifier: Modifier,
    overlay: @Composable androidx.compose.foundation.layout.BoxScope.() -> Unit = {},
    noEngine: (@Composable () -> Unit)? = null,
) {
    // Derived, so scrubbing only recomposes this when what's under the playhead changes.
    val texts by remember(project) { androidx.compose.runtime.derivedStateOf {
        project.tracks.filter { it.kind == TrackKind.TEXT && !it.hidden }.flatMap { it.clips }.filter { playhead() in it }
    } }
    val hasVisual by remember(project) { androidx.compose.runtime.derivedStateOf { com.editforge.core.model.RenderPlan.topVisualAt(project, playhead()) != null } }
    Box(modifier, contentAlignment = Alignment.Center) {
        Box(
            Modifier.aspectRatio(project.canvas.width.toFloat() / project.canvas.height).clip(RoundedCornerShape(12.dp))
                .background(Color.Black).border(1.dp, Line, RoundedCornerShape(12.dp)),
            contentAlignment = Alignment.Center,
        ) {
            engine?.Frame(project, 0L, Modifier.fillMaxSize())
            if (engine == null && noEngine != null) noEngine()
            else if (!hasVisual && texts.isEmpty()) Text("Nothing at this point.\nAdd media to start.", color = Mist, textAlign = TextAlign.Center, fontSize = 13.sp)
            if (engine == null || !engine.drawsText) texts.forEach { t ->
                Text(t.text.orEmpty(), color = Snow, fontSize = 20.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center,
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 48.dp, start = 12.dp, end = 12.dp))
            }
            overlay()
            val problem by (engine?.problem ?: remember { kotlinx.coroutines.flow.MutableStateFlow<String?>(null) }).collectAsState()
            problem?.let {
                Text(it, color = Snow, fontSize = 12.sp, textAlign = TextAlign.Center,
                    modifier = Modifier.align(Alignment.BottomCenter).padding(8.dp).clip(RoundedCornerShape(8.dp))
                        .background(Color(0xCC5A1A10)).padding(horizontal = 10.dp, vertical = 6.dp))
            }
            if (missing.isNotEmpty()) {
                val t = missing.firstNotNullOfOrNull { m -> m.sha256?.let { transfers[it] } }
                val label = if (t != null && t.total > 0) "Getting ${t.name} from your other device · ${(t.received * 100 / t.total)}%"
                else "${missing.size} file(s) are on your other device. Connect it to bring them here."
                Text(label, color = Snow, fontSize = 12.sp, textAlign = TextAlign.Center,
                    modifier = Modifier.align(Alignment.TopCenter).padding(8.dp).clip(RoundedCornerShape(8.dp))
                        .background(Night.copy(alpha = 0.8f)).padding(horizontal = 10.dp, vertical = 6.dp))
            }
        }
    }
}

private fun inspectorTabs(project: Project, c: Clip): List<InspectorTab> {
    val kind = project.track(c.trackId)?.kind
    val picture = c.mediaId?.let { id -> project.media.firstOrNull { it.id == id } }?.kind.let { it != null && it != com.editforge.core.model.MediaKind.AUDIO }
    return buildList {
        if (!c.text.isNullOrEmpty() || kind == TrackKind.TEXT) add(InspectorTab.TEXT)
        add(InspectorTab.EDIT)
        if (picture) { add(InspectorTab.FILTERS); add(InspectorTab.ADJUST); add(InspectorTab.EFFECTS) }
        if (kind != TrackKind.AUDIO && c.camera == null) add(InspectorTab.ANIMATION)
    }
}

/** The clip panel: name and timing, the [tabs] row, speed and volume when [basics], then the tab's [extra] content. */
@Composable
private fun Inspector(clip: Clip?, project: Project, editor: com.editforge.core.model.Editor, modifier: Modifier,
                      basics: Boolean = true, tabs: @Composable () -> Unit = {}, extra: @Composable (Clip) -> Unit = {}) {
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
        tabs()
        if (kind == TrackKind.TEXT) {
            var text by remember(clip.id) { mutableStateOf(clip.text.orEmpty()) }
            OutlinedTextField(text, { text = it; editor.setText(clip.id, it) }, label = { Text("Text") },
                modifier = Modifier.fillMaxWidth().onFocusChanged { EditorKeys.typing = it.isFocused })
            extra(clip)
        } else {
            if (basics) SpeedAndVolume(clip, editor)
            extra(clip)
        }
    }
}

@Composable
private fun SpeedAndVolume(clip: Clip, editor: com.editforge.core.model.Editor) {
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
