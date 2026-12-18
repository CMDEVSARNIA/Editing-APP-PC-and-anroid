package com.editforge.ui

import com.editforge.core.model.Transition
import com.editforge.core.model.TransitionKind
import com.editforge.core.model.Transitions
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.input.key.Key
import kotlin.math.roundToLong

import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import kotlinx.coroutines.launch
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
    /** Pick files and add them to the project's media bin only. Null: no Import button in the bin. */
    onImportMedia: (() -> Unit)? = null,
    /** Freeze frame: makes a still of the clip at the playhead and holds it there. Returns the still's clip id. */
    onFreezeFrame: ((clipId: String, atUs: Long) -> String?)? = null,
    /** Speech to captions on this device; null where there's none. */
    captions: AutoCaptions? = null,
    /** Picks a subtitle file and reads it (null: nothing picked). */
    onImportCaptions: (() -> List<com.editforge.core.model.Cue>?)? = null,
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
    val view = remember { TimelineView() }
    LaunchedEffect(engine, playing) { if (playing && engine != null) engine.position.collect { playheadState.longValue = it; view.reveal(it) } }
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
    var inspectorTab by remember { mutableStateOf(initialTab) }
    val clip = selected?.let { project.clip(it) }
    LaunchedEffect(clip == null) { if (clip == null) selected = null }
    // A selected cut (named by the clip before it) while it's still a cut between two touching clips.
    var selectedCutId by remember { mutableStateOf<String?>(null) }
    val cutClip = selectedCutId?.let { project.clip(it) }?.takeIf { engine?.transitions == true && Transitions.next(project, it) != null }
    val selectCut: (String?) -> Unit = { selectedCutId = it; if (it != null) selected = null }
    // A transition onto the selected cut, else the cut nearest the playhead (on the selected clip's track or the main one).
    val addTransition: (TransitionKind) -> Unit = { kind ->
        (cutClip ?: nearestCut(project, clip, playheadNow()))?.let { a ->
            editor.setTransition(a.id, Transition(kind, a.transition?.durationUs ?: Transition.DEFAULT_US))
            selectCut(a.id)
        }
    }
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
    val inspector = @Composable { mod: Modifier -> if (cutClip != null) TransitionInspector(project, cutClip, editor, mod) else {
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
                InspectorTab.EFFECTS -> {
                    val finding = engine?.personProgress?.collectAsState()?.value
                    VideoEffectsSection(c, editor, moving = engine?.movingEffects == true,
                        overlays = engine?.movingEffects == true && project.track(c.trackId)?.kind == TrackKind.EFFECT,
                        person = engine?.personEffects == true && project.track(c.trackId)?.kind != TrackKind.EFFECT && c.mediaId != null,
                        finding = c.mediaId?.let { finding?.get(it) })
                }
                InspectorTab.ANIMATION -> AnimationSection(c, editor)
            }
        }
    } }

    var exportOpen by remember { mutableStateOf(false) }
    var captionsOpen by remember { mutableStateOf(false) }
    val captionJob by (captions?.job ?: remember { kotlinx.coroutines.flow.MutableStateFlow<CaptionJob?>(null) }).collectAsState()
    var exportSettings by remember { mutableStateOf(ExportSettings()) }
    val live = if (peers.isEmpty()) "Only on this device" else "Live with " + peers.joinToString { it.name }
    val actions = EditActions(
        canUndo = editor.canUndo, canRedo = editor.canRedo,
        undo = { editor.undo() }, redo = { editor.redo() },
        split = { clipAtPlayhead(project, clip, playheadNow())?.let { c -> editor.splitClip(c.id, playheadNow())?.let { selected = it } } },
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
        canSplit = clipAtPlayhead(project, clip, playheadState.longValue) != null,
        export = engine?.let { e -> { if (e.exportOptions) exportOpen = true else e.startExport(project) } },
        freeze = onFreezeFrame?.let { f -> { freezable(project, clip, playheadNow())?.let { c -> f(c.id, playheadNow())?.let { selected = it } } } },
        canFreeze = freezable(project, clip, playheadState.longValue) != null,
        autoCaptions = captions?.let { { captionsOpen = true } },
        addEffect = if (engine?.movingEffects == true) { k -> selected = editor.addEffect(k, playheadNow()); selectedCutId = null } else null,
        importCaptions = onImportCaptions?.let { f -> { f()?.takeIf { it.isNotEmpty() }?.let { cues -> editor.addCaptions(cues); selected = null } } },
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
    val clipMenu = ClipMenu(
        split = { id -> editor.splitClip(id, playheadNow())?.let { selected = it } },
        duplicate = { id -> editor.duplicateClip(id)?.let { selected = it } },
        delete = { id -> editor.deleteClip(id); selected = null },
        rippleDelete = { id -> editor.rippleDelete(id); selected = null },
    )
    // Keyboard (the desktop window forwards keys here): always the current project, playhead and selection.
    val keys: (KeyPress) -> Boolean = { k -> editorKey(k, project, editor, clip, playheadNow(), view,
        setPlayhead = { t -> setPlayhead(t); view.reveal(t) }, select = { selected = it; selectedCutId = null }, togglePlay = togglePlay,
        cut = cutClip, addTransition = if (engine?.transitions == true) { { addTransition(TransitionKind.DISSOLVE) } } else null,
        play = { if (!playing) engine?.play(project, playheadNow()) }, pause = { engine?.pause() }) }
    SideEffect { EditorKeys.handle = keys }
    DisposableEffect(Unit) { onDispose { EditorKeys.handle = null } }
    val tracksScroll = rememberScrollState()
    // Filmstrips and waveforms for the timeline, made once per file in the background (again when a file arrives).
    val strips = remember { androidx.compose.runtime.mutableStateMapOf<String, Filmstrip>() }
    val waves = remember { androidx.compose.runtime.mutableStateMapOf<String, Waveform>() }
    LaunchedEffect(engine, project.media.map { it.id }, missing.size) {
        val e = engine ?: return@LaunchedEffect
        for (m in project.media) {
            if (m.kind != com.editforge.core.model.MediaKind.AUDIO && m.id !in strips) e.filmstrip(m)?.let { strips[m.id] = it }
            if (m.kind == com.editforge.core.model.MediaKind.AUDIO && m.id !in waves) e.waveform(m)?.let { waves[m.id] = it }
        }
    }
    // From the media bin: "+" (track null: the main track for pictures and video) or a drop on the timeline.
    val placeMedia: (com.editforge.core.model.Media, com.editforge.core.model.Track?, Long, Boolean) -> Unit = { m, track, at0, dropped ->
        val dur = m.durationUs.coerceAtLeast(100_000)
        val name = m.name.substringBeforeLast('.')
        val main = project.mainTrack
        val id = when {
            m.kind != com.editforge.core.model.MediaKind.AUDIO && main != null && (!dropped || track?.id == main.id) ->
                // The main track stays gap-free: in at the cut nearest the point, never past its end.
                editor.insertClip(main.id, at0.coerceAtMost(main.clips.maxOfOrNull { it.endUs } ?: 0L), dur, m.id, name)
            else -> {
                val aimed = track?.id?.takeIf { dropped && track.id != main?.id } ?: Editor.NEW_LAYER
                editor.addClip(editor.laneForImport(aimed, m.kind, at0, at0 + dur), at0, dur, m.id, name)
            }
        }
        selected = id
    }
    val timeline = @Composable { mod: Modifier ->
        Timeline(project, playheadNow, setPlayhead, selected, { selected = it; selectedCutId = null },
            { id, start, track -> editor.dropClip(id, start, track) }, view, mod, trackActions, onScrub = { scrubbing.value = it },
            onTrim = { id, start, inUs, dur -> editor.trimClip(id, start, inUs, dur) }, menu = clipMenu,
            tracksOverflow = { tracksScroll.maxValue > 0 }, strips = strips, waves = waves,
            selectedCut = cutClip?.id, onSelectCut = if (engine?.transitions == true) selectCut else null)
    }

    BoxWithConstraints(Modifier.fillMaxSize().background(Night)) {
        val wide = maxWidth > 840.dp
        SideEffect { view.centered = !wide }
        var showBin by remember(maxWidth > 1100.dp) { mutableStateOf(maxWidth > 1100.dp) }
        val timelineMax = maxHeight * 0.42f
        Column(Modifier.fillMaxSize()) {
            TopBar(project, logo, live, peers.isNotEmpty(), wide, actions, onBack)
            if (wide) {
                Row(Modifier.weight(1f).fillMaxWidth()) {
                    if (showBin) MediaBin(project, engine, view, onImportMedia, onAdd = { m -> placeMedia(m, null, playheadNow(), false) },
                        onDrop = { m, root -> view.dropAt(project, root, playheadNow(), m.durationUs)?.let { (track, at) -> placeMedia(m, track, at, true) } },
                        onHide = { showBin = false }, modifier = Modifier.width(250.dp).fillMaxHeight(),
                        onTransition = if (engine?.transitions == true) addTransition else null,
                        onEffect = if (engine?.movingEffects == true) { k -> selected = editor.addEffect(k, playheadNow()); selectedCutId = null } else null)
                    else MediaBinTab({ showBin = true })
                    Preview(project, playheadNow, engine, missing, transfers, Modifier.weight(1f).fillMaxHeight().padding(20.dp), overlay, noEngine)
                    inspector(Modifier.width(300.dp).fillMaxHeight())
                }
                Column(Modifier.fillMaxWidth().background(Color(0xFF0C0E12)).padding(horizontal = 16.dp, vertical = 10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        PlayButton(actions)
                        EditTools(actions)
                        Grow()
                        PlayheadTime(project, playheadNow, withFrames = true)
                        Hint("Zoom out (Ctrl + wheel, Ctrl+-)") { TextButton(onClick = { view.zoomAroundPlayhead(1 / 1.5f, playheadNow()) }) { Text("−", color = Snow) } }
                        Hint("Zoom in (Ctrl + wheel, Ctrl+=)") { TextButton(onClick = { view.zoomAroundPlayhead(1.5f, playheadNow()) }) { Text("+", color = Snow) } }
                        Hint("Fit the whole project (Shift+Z)") { TextButton(onClick = { view.fit(project.durationUs) }) { Text("Fit", color = Snow, fontSize = 13.sp) } }
                    }
                    Box(Modifier.padding(top = 6.dp).heightIn(max = timelineMax).verticalScroll(tracksScroll)) { timeline(Modifier) }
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
                    .verticalScroll(tracksScroll)) { timeline(Modifier.padding(start = 6.dp)) }
                if (clip != null || cutClip != null) inspector(Modifier.fillMaxWidth().height(220.dp))
                Row(Modifier.fillMaxWidth().background(NightLow).horizontalScroll(rememberScrollState()).padding(8.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)) { EditTools(actions) }
            }
        }
        val ex = exportState
        if (ex != null && engine != null) ExportSheet(ex, engine, Modifier.align(Alignment.Center))
        else if (captionsOpen && captions != null) CaptionsSheet(captions, captionJob,
            onStart = { captions.start(project) { cues -> scope.launch { editor.addCaptions(cues) } } }, // edits on the UI thread
            onClose = { captions.dismiss(); captionsOpen = false }, modifier = Modifier.align(Alignment.Center))
        else if (exportOpen && engine != null) ExportDialog(project, exportSettings, { exportSettings = it },
            onExport = { exportOpen = false; engine.startExport(project, exportSettings) }, onCancel = { exportOpen = false },
            modifier = Modifier.align(Alignment.Center))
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
    val setAspect: (Int, Int) -> Unit, val hasClip: Boolean, val canSplit: Boolean = hasClip,
    val export: (() -> Unit)?, val togglePlay: (() -> Unit)?, val playing: Boolean,
    val freeze: (() -> Unit)? = null, val canFreeze: Boolean = false,
    val autoCaptions: (() -> Unit)? = null, val importCaptions: (() -> Unit)? = null,
    /** Puts a moving effect on an Effects track at the playhead. */
    val addEffect: ((com.editforge.core.model.EffectKind) -> Unit)? = null,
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
            QuietButton("Undo", a.undo, a.canUndo, hint = "Undo (Ctrl+Z)")
            QuietButton("Redo", a.redo, a.canRedo, hint = "Redo (Ctrl+Y)")
        }
        EmberButton("Export", onClick = { a.export?.invoke() }, enabled = a.export != null)
    }
}

@Composable
private fun EditTools(a: EditActions) {
    QuietButton("+ Media", a.import, hint = "Add video or pictures to the end of the main track")
    QuietButton("+ Overlay", a.importOverlay, hint = "Add a layer over the video at the playhead")
    QuietButton("+ Text", a.addText, hint = "Add text at the playhead")
    QuietButton("+ Audio", a.importAudio, hint = "Add music or sound at the playhead")
    QuietButton("Split", a.split, a.canSplit, hint = "Split at the playhead (Ctrl+B or S)")
    QuietButton("Duplicate", a.duplicate, a.hasClip, hint = "Duplicate the selected clip (Ctrl+D)")
    a.freeze?.let { QuietButton("Freeze", it, a.canFreeze, hint = "Freeze frame: hold this frame for 3 seconds, the rest moves right") }
    if (a.autoCaptions != null || a.importCaptions != null) {
        var open by remember { mutableStateOf(false) }
        Box {
            QuietButton("Captions ▾", { open = true }, hint = "Auto captions from speech, or a subtitle file")
            androidx.compose.material3.DropdownMenu(open, { open = false }) {
                a.autoCaptions?.let { f -> androidx.compose.material3.DropdownMenuItem(
                    text = { Column { Text("Auto captions"); Text("Turn what's said into captions", color = Mist, fontSize = 11.sp) } },
                    onClick = { open = false; f() }) }
                a.importCaptions?.let { f -> androidx.compose.material3.DropdownMenuItem(
                    text = { Column { Text("Import subtitles"); Text("An .srt or .vtt file", color = Mist, fontSize = 11.sp) } },
                    onClick = { open = false; f() }) }
            }
        }
    }
    a.addEffect?.let { add ->
        var open by remember { mutableStateOf(false) }
        Box {
            QuietButton("+ Effect ▾", { open = true }, hint = "A moving effect over everything below it, at the playhead for 3 s")
            androidx.compose.material3.DropdownMenu(open, { open = false }) {
                com.editforge.core.model.EffectKind.entries.filter { it.moving }.forEach { k ->
                    androidx.compose.material3.DropdownMenuItem(
                        text = { Column { Text(k.label); Text(k.hint, color = Mist, fontSize = 11.sp) } },
                        onClick = { open = false; add(k) }, modifier = Modifier.testTag("add-fx-${k.name}"))
                }
            }
        }
    }
    QuietButton("Delete", a.delete, a.hasClip, hint = "Delete the selected clip (Del; Shift+Del closes the gap)")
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
    // An effect clip is all look: its effects first, then a filter and adjustments for everything beneath.
    if (kind == TrackKind.EFFECT) return listOf(InspectorTab.EFFECTS, InspectorTab.FILTERS, InspectorTab.ADJUST)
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
            ProjectPanel(project, editor)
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
            val others = project.track(clip.trackId)?.clips?.count { it.id != clip.id && it.style != clip.style } ?: 0
            if (others > 0) QuietButton("Use this style for the whole track", { editor.setTrackTextStyle(clip.trackId, clip.style) },
                hint = "Give the other $others clips on this track (e.g. all captions) the same look")
            extra(clip)
        } else {
            if (basics) SpeedAndVolume(clip, editor, hasSound = kind == TrackKind.AUDIO ||
                project.mediaOf(clip)?.kind == com.editforge.core.model.MediaKind.VIDEO)
            extra(clip)
        }
    }
}

@Composable
private fun SpeedAndVolume(clip: Clip, editor: com.editforge.core.model.Editor, hasSound: Boolean = true) {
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
    if (!hasSound) return
    // Sound fades, each up to half the clip (and 10 s).
    val most = (minOf(clip.durationUs / 2, 10_000_000L) / 1_000_000f).coerceAtLeast(0.1f)
    var fin by remember(clip.id, clip.fadeInUs) { mutableFloatStateOf(clip.fadeInUs / 1_000_000f) }
    var fout by remember(clip.id, clip.fadeOutUs) { mutableFloatStateOf(clip.fadeOutUs / 1_000_000f) }
    fun commit() = editor.setAudioFades(clip.id, (fin * 1_000_000).toLong(), (fout * 1_000_000).toLong())
    Text("Fade in %.1f s".format(fin), fontSize = 13.sp)
    Slider(fin.coerceAtMost(most), { fin = it }, valueRange = 0f..most, onValueChangeFinished = ::commit,
        colors = SliderDefaults.colors(thumbColor = Ember, activeTrackColor = Ember), modifier = Modifier.testTag("fade-in"))
    Text("Fade out %.1f s".format(fout), fontSize = 13.sp)
    Slider(fout.coerceAtMost(most), { fout = it }, valueRange = 0f..most, onValueChangeFinished = ::commit,
        colors = SliderDefaults.colors(thumbColor = Ember, activeTrackColor = Ember), modifier = Modifier.testTag("fade-out"))
}

/** The clip a freeze frame is made from: a video clip at the playhead (the selected one first). */
private fun freezable(p: Project, selected: Clip?, t: Long): Clip? {
    val c = selected?.takeIf { t >= it.startUs && t <= it.endUs } ?: p.displayTracks.filter { it.visual && !it.hidden }
        .firstNotNullOfOrNull { tr -> tr.clips.firstOrNull { t in it } }
    return c?.takeIf { p.mediaOf(it)?.kind == com.editforge.core.model.MediaKind.VIDEO }
}

/** Export choices (Windows): video or sound only, size, frame rate and quality, with the file size to expect. */
@Composable
private fun ExportDialog(project: Project, s: ExportSettings, onChange: (ExportSettings) -> Unit, onExport: () -> Unit, onCancel: () -> Unit,
                         modifier: Modifier) {
    @Composable fun chip(on: Boolean, label: String, tag: String, click: () -> Unit) =
        FilterChip(on, click, label = { Text(label) }, modifier = Modifier.testTag(tag),
            colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Color(0xFF2A1C14), selectedLabelColor = EmberTop))
    Column(
        modifier.width(440.dp).clip(RoundedCornerShape(16.dp)).background(NightRaised).border(1.dp, Line, RoundedCornerShape(16.dp)).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("Export", fontSize = 20.sp, fontWeight = FontWeight.Bold)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            chip(!s.audioOnly, "Video (MP4)", "export-video") { onChange(s.copy(audioOnly = false)) }
            chip(s.audioOnly, "Sound only (M4A)", "export-audio") { onChange(s.copy(audioOnly = true)) }
        }
        if (!s.audioOnly) {
            val native = minOf(project.canvas.width, project.canvas.height)
            Text("Resolution", fontSize = 13.sp)
            androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                (ExportSettings.SIZES + native).distinct().sorted().forEach { z ->
                    chip((s.shortSide ?: native) == z, ExportSettings.sizeLabel(z), "export-size-$z") { onChange(s.copy(shortSide = z)) }
                }
            }
            Text("Frame rate", fontSize = 13.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                (listOf(24, 25, 30, 50, 60) + project.canvas.fps).distinct().sorted().forEach { f ->
                    chip(s.frameRate(project) == f, "$f", "export-fps-$f") { onChange(s.copy(fps = f)) }
                }
            }
            Text("Quality", fontSize = 13.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ExportQuality.entries.forEach { q -> chip(s.quality == q, q.label, "export-q-${q.name}") { onChange(s.copy(quality = q)) } }
            }
            Text(s.quality.hint, color = Mist, fontSize = 12.sp)
        }
        if (com.editforge.core.model.Subtitles.cues(project).isNotEmpty()) Row(verticalAlignment = Alignment.CenterVertically) {
            androidx.compose.material3.Checkbox(s.subtitles, { onChange(s.copy(subtitles = it)) }, modifier = Modifier.testTag("export-srt"))
            Text("Also save the captions as a subtitle file (.srt)", fontSize = 13.sp)
        }
        val mb = s.estimateBytes(project) / 1_000_000.0
        val (w, h) = s.size(project)
        Text((if (s.audioOnly) "Sound" else "${w}×$h · ${s.frameRate(project)} fps") + " · ${formatTime(project.durationUs)} · about " +
            (if (mb < 10) "%.1f MB".format(mb) else "%.0f MB".format(mb)), color = Snow, fontSize = 13.sp, modifier = Modifier.testTag("export-estimate"))
        Text("Saved in Videos\\EditForge.", color = Mist, fontSize = 12.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            EmberButton("Export", onExport, modifier = Modifier.testTag("export-go"))
            QuietButton("Cancel", onCancel)
        }
    }
}

/** The clip before the cut nearest [t] on the selected clip's picture track, else the main track. */
private fun nearestCut(p: Project, selected: Clip?, t: Long): Clip? {
    val track = selected?.let { p.track(it.trackId) }?.takeIf { it.visual } ?: p.mainTrack ?: return null
    return track.clips.mapNotNull { a -> Transitions.next(p, a)?.let { b -> a to kotlin.math.abs(b.startUs - t) } }.minByOrNull { it.second }?.first
}

/** The inspector for a selected cut: which transition, how long, remove it or put it on every cut. */
@Composable
private fun TransitionInspector(project: Project, a: Clip, editor: Editor, modifier: Modifier) {
    val b = Transitions.next(project, a) ?: return
    val t = a.transition
    Column(
        modifier.background(NightLow).border(BorderStroke(1.dp, Color(0xFF232832))).verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SectionLabel("Transition")
        Text("${a.name} → ${b.name} at ${formatTime(b.startUs, true)}", color = Mist, fontSize = 12.sp)
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(t == null, { editor.setTransition(a.id, null) }, label = { Text("None") },
                colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Color(0xFF2A1C14), selectedLabelColor = EmberTop))
            TransitionKind.entries.forEach { k ->
                FilterChip(t?.kind == k, { editor.setTransition(a.id, Transition(k, t?.durationUs ?: Transition.DEFAULT_US)) },
                    label = { Text(k.label) }, modifier = Modifier.testTag("cut-${k.name}"),
                    leadingIcon = { TransitionPicture(k, Modifier.size(width = 22.dp, height = 13.dp).clip(RoundedCornerShape(2.dp))) },
                    colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Color(0xFF2A1C14), selectedLabelColor = EmberTop))
            }
        }
        if (t == null) {
            Text("Pick one to blend these clips. It sits across the cut, half on each clip, so nothing moves.", color = Mist, fontSize = 12.sp)
            return@Column
        }
        Text(t.kind.hint, color = Mist, fontSize = 12.sp)
        // It can't be longer than either clip; a longer setting is kept and shortened when it plays.
        val most = minOf(Transition.MAX_US, a.durationUs, b.durationUs).coerceAtLeast(Transition.MIN_US + 1)
        var secs by remember(a.id, t.durationUs) { mutableFloatStateOf(t.durationUs.coerceAtMost(most) / 1_000_000f) }
        Text("Duration %.1f s".format(secs), fontSize = 13.sp)
        Slider(secs, { secs = it }, valueRange = Transition.MIN_US / 1_000_000f..most / 1_000_000f,
            onValueChangeFinished = { editor.setTransition(a.id, t.copy(durationUs = (secs * 1_000_000).toLong())) },
            colors = SliderDefaults.colors(thumbColor = Ember, activeTrackColor = Ember), modifier = Modifier.testTag("cut-duration"))
        if (t.kind != TransitionKind.BLACK && (a.mediaId != null || b.mediaId != null))
            Text("Where a clip has no more footage past the cut, its first or last frame is held for the overlap.", color = Mist, fontSize = 11.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            QuietButton("Apply to all", { editor.setTransitionForTrack(a.trackId, t) }, hint = "Put this transition on every cut of this track")
            QuietButton("Remove", { editor.setTransition(a.id, null) }, hint = "Back to a plain cut (Del)")
        }
    }
}

/** The clip a split or Q/W works on: the selected one if the playhead is on it, else the main track's. */
private fun clipAtPlayhead(p: Project, selected: Clip?, t: Long): Clip? =
    selected?.takeIf { t in it } ?: p.mainTrack?.clips?.firstOrNull { t in it }

/** Every cut on the visible tracks (clip starts and ends), for Up/Down. */
private fun cuts(p: Project): List<Long> =
    (p.tracks.filter { !it.hidden }.flatMap { t -> t.clips.flatMap { listOf(it.startUs, it.endUs) } } + 0L).distinct().sorted()

private fun frameIndex(us: Long, fps: Int): Long = Math.round(us * fps / 1_000_000.0)
private fun frameTime(index: Long, fps: Int): Long = (index * 1_000_000.0 / fps).roundToLong()

/** One keyboard shortcut (see [EditorKeys.HELP]). True when it did something. */
private fun editorKey(
    k: KeyPress, p: Project, editor: Editor, selected: Clip?, ph: Long, view: TimelineView,
    setPlayhead: (Long) -> Unit, select: (String?) -> Unit, togglePlay: () -> Unit, play: () -> Unit, pause: () -> Unit,
    cut: Clip? = null, addTransition: (() -> Unit)? = null,
): Boolean {
    val fps = p.canvas.fps.coerceAtLeast(1)
    val at = clipAtPlayhead(p, selected, ph)
    fun go(t: Long) = setPlayhead(t.coerceIn(0, p.durationUs))
    when {
        k.ctrl && k.key == Key.Z && !k.shift -> editor.undo()
        k.ctrl && (k.key == Key.Y || (k.shift && k.key == Key.Z)) -> editor.redo()
        (k.ctrl && k.key == Key.B) || (!k.ctrl && !k.alt && k.key == Key.S) -> {
            val c = at ?: return false
            editor.splitClip(c.id, ph)?.let(select)
        }
        k.ctrl && k.key == Key.D -> editor.duplicateClip((selected ?: return false).id)?.let(select)
        k.ctrl && k.key == Key.T -> (addTransition ?: return false)()
        (k.key == Key.Delete || k.key == Key.Backspace) && cut != null -> editor.setTransition(cut.id, null)
        k.key == Key.Delete || k.key == Key.Backspace -> {
            val c = selected ?: return false
            if (k.shift) editor.rippleDelete(c.id) else editor.deleteClip(c.id)
            select(null)
        }
        !k.ctrl && (k.key == Key.Q || k.key == Key.W) -> editor.trimToPlayhead((at ?: return false).id, ph, before = k.key == Key.Q)
        // Frame steps land exactly on the frame grid (adding 33 333 µs thirty times drifts).
        k.key == Key.DirectionLeft -> go(if (k.shift) ph - 1_000_000 else frameTime(frameIndex(ph, fps) - 1, fps))
        k.key == Key.DirectionRight -> go(if (k.shift) ph + 1_000_000 else frameTime(frameIndex(ph, fps) + 1, fps))
        k.key == Key.DirectionUp -> go(cuts(p).lastOrNull { it < ph } ?: 0)
        k.key == Key.DirectionDown -> go(cuts(p).firstOrNull { it > ph } ?: p.durationUs)
        k.key == Key.MoveHome -> go(0)
        k.key == Key.MoveEnd -> go(p.durationUs)
        !k.ctrl && k.key == Key.K -> pause()
        !k.ctrl && k.key == Key.L -> play()
        k.ctrl && (k.key == Key.Equals || k.key == Key.Plus || k.key == Key.NumPadAdd) -> view.zoomAroundPlayhead(1.5f, ph)
        k.ctrl && (k.key == Key.Minus || k.key == Key.NumPadSubtract) -> view.zoomAroundPlayhead(1 / 1.5f, ph)
        k.shift && !k.ctrl && k.key == Key.Z -> view.fit(p.durationUs)
        k.key == Key.Escape -> select(null)
        else -> return false
    }
    return true
}

/** The inspector with nothing selected (CapCut's project Details): name, shape, frame rate, totals and the keyboard shortcuts. */
@Composable
private fun ProjectPanel(project: Project, editor: Editor) {
    SectionLabel("Project")
    var name by remember(project.id) { mutableStateOf(project.name) }
    OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true,
        modifier = Modifier.fillMaxWidth().onFocusChanged { f ->
            EditorKeys.typing = f.isFocused
            if (!f.isFocused && name.trim() != project.name) editor.rename(name)
        })
    Text("${project.canvas.width}×${project.canvas.height} · ${formatTime(project.durationUs)} · " +
        "${project.tracks.sumOf { it.clips.size }} clips · ${project.media.size} files", color = Mist, fontSize = 12.sp)
    Text("Shape", fontSize = 13.sp)
    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        com.editforge.core.model.Aspect.PRESETS.forEach { r ->
            FilterChip(r.matches(project.canvas.width, project.canvas.height), { editor.setAspect(r.w, r.h) }, label = { Text(r.label) },
                colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Color(0xFF2A1C14), selectedLabelColor = EmberTop))
        }
    }
    Text("Frame rate", fontSize = 13.sp)
    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf(24, 25, 30, 50, 60).forEach { f ->
            FilterChip(project.canvas.fps == f, { editor.setCanvas(project.canvas.copy(fps = f)) }, label = { Text("$f") },
                colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Color(0xFF2A1C14), selectedLabelColor = EmberTop))
        }
    }
    Text("Select a clip on the timeline (or in the viewer) to edit it.", color = Mist, fontSize = 12.sp)
    Spacer(Modifier.height(6.dp))
    SectionLabel("Keyboard")
    EditorKeys.HELP.forEach { (keys, what) ->
        Row {
            Text(keys, fontSize = 12.sp, color = EmberTop, fontWeight = FontWeight.SemiBold, modifier = Modifier.width(112.dp))
            Text(what, fontSize = 12.sp, color = Mist)
        }
    }
}
