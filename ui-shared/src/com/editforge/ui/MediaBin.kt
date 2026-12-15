package com.editforge.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.editforge.core.model.Media
import com.editforge.core.model.MediaKind
import com.editforge.core.model.Project
import com.editforge.core.model.TransitionKind
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * The media bin (CapCut's Media tab, on the left): everything imported into the project. Drag a
 * tile onto the timeline to put it there (the timeline shows where it will land), or press its "+"
 * to add it at the playhead. Importing here doesn't touch the timeline.
 */
@Composable
fun MediaBin(
    project: Project,
    engine: MediaEngine?,
    view: TimelineView,
    onImport: (() -> Unit)?,
    onAdd: (Media) -> Unit,
    onDrop: (Media, androidx.compose.ui.geometry.Offset) -> Unit,
    onHide: () -> Unit,
    modifier: Modifier = Modifier,
    /** Puts a transition on the selected cut (or the one nearest the playhead). Null: no Transitions tab. */
    onTransition: ((TransitionKind) -> Unit)? = null,
    /** Puts an effect on an Effects track at the playhead. Null: no Effects tab. */
    onEffect: ((com.editforge.core.model.EffectKind) -> Unit)? = null,
) {
    val used = remember(project) { project.tracks.flatMap { t -> t.clips.mapNotNull { it.mediaId } }.toSet() }
    var tab by remember { mutableStateOf(0) }
    Column(modifier.background(NightLow).padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            val tabs = listOfNotNull("Media", "Transitions".takeIf { onTransition != null }, "Effects".takeIf { onEffect != null })
            if (tabs.size == 1) SectionLabel("Media")
            else tabs.forEachIndexed { i, label ->
                Text(label, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = if (tab == i) Snow else Mist,
                    modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(if (tab == i) NightCard else Color.Transparent)
                        .clickable { tab = i }.padding(horizontal = 8.dp, vertical = 4.dp).testTag("bin-tab-$label"))
            }
            Grow()
            Hint("Hide the media panel") {
                Text("‹", color = Mist, fontSize = 18.sp, modifier = Modifier.clip(RoundedCornerShape(6.dp)).clickable(onClick = onHide)
                    .padding(horizontal = 8.dp))
            }
        }
        val tabName = listOfNotNull("Media", "Transitions".takeIf { onTransition != null }, "Effects".takeIf { onEffect != null }).getOrElse(tab) { "Media" }
        if (tabName == "Transitions" && onTransition != null) { TransitionList(onTransition); return@Column }
        if (tabName == "Effects" && onEffect != null) { EffectList(onEffect); return@Column }
        if (onImport != null) QuietButton("Import", onImport, modifier = Modifier.fillMaxWidth(),
            hint = "Add video, pictures or music to the project (not the timeline yet)")
        if (project.media.isEmpty()) {
            Text("Import video, pictures and music here, then drag them onto the timeline.", color = Mist, fontSize = 12.sp)
            return@Column
        }
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            project.media.chunked(2).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { m -> MediaTile(m, m.id in used, engine, view, { onAdd(m) }, { at -> onDrop(m, at) }, Modifier.weight(1f)) }
                    if (row.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

/** The narrow strip shown when the bin is hidden. */
@Composable
fun MediaBinTab(onShow: () -> Unit, modifier: Modifier = Modifier) {
    Box(modifier.width(28.dp).fillMaxHeight().background(NightLow).clickable(onClick = onShow), contentAlignment = Alignment.TopCenter) {
        Hint("Show the media panel") { Text("›", color = Mist, fontSize = 18.sp, modifier = Modifier.padding(top = 12.dp)) }
    }
}

@Composable
private fun MediaTile(
    m: Media, used: Boolean, engine: MediaEngine?, view: TimelineView, onAdd: () -> Unit,
    onDrop: (androidx.compose.ui.geometry.Offset) -> Unit, modifier: Modifier,
) {
    val thumb by produceState<ImageBitmap?>(null, m.sha256, engine) { value = engine?.thumbnail(m) }
    val hover = remember { MutableInteractionSource() }
    val hovered by hover.collectIsHoveredAsState()
    val coords = remember { arrayOfNulls<LayoutCoordinates>(1) }
    Column(modifier.hoverable(hover).testTag("bin-${m.name}"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(8.dp)).background(Color.Black)
                .border(1.dp, if (hovered) EmberTop else Line, RoundedCornerShape(8.dp))
                .onGloballyPositioned { coords[0] = it }
                .pointerInput(m.id) {
                    detectDragGestures(
                        onDragStart = { at ->
                            view.incoming = TimelineView.Incoming(m.id, m.kind, m.durationUs, m.name).also { inc ->
                                inc.root = coords[0]?.localToRoot(at) ?: at
                            }
                        },
                        onDragEnd = { view.incoming?.let { onDrop(it.root) }; view.incoming = null },
                        onDragCancel = { view.incoming = null },
                    ) { change, drag -> change.consume(); view.incoming?.let { it.root = it.root + drag } }
                },
            contentAlignment = Alignment.Center,
        ) {
            val t = thumb
            if (t != null) Image(t, contentDescription = m.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            else Text(if (m.kind == MediaKind.AUDIO) "♪" else if (m.kind == MediaKind.IMAGE) "Picture" else "Video",
                color = Mist, fontSize = if (m.kind == MediaKind.AUDIO) 22.sp else 11.sp, textAlign = TextAlign.Center)
            if (m.kind != MediaKind.IMAGE) Text(formatTime(m.durationUs), color = Snow, fontSize = 10.sp,
                modifier = Modifier.align(Alignment.BottomEnd).padding(4.dp).clip(RoundedCornerShape(4.dp))
                    .background(Night.copy(alpha = 0.75f)).padding(horizontal = 4.dp, vertical = 1.dp))
            if (used) Box(Modifier.align(Alignment.TopStart).padding(5.dp).size(7.dp).clip(CircleShape).background(Teal))
            if (hovered) Box(Modifier.align(Alignment.TopEnd)) {
                Hint("Add at the playhead") {
                    Box(Modifier.padding(4.dp).size(24.dp).clip(CircleShape).background(EmberBrush).clickable(onClick = onAdd).testTag("bin-add-${m.name}"),
                        contentAlignment = Alignment.Center) { Text("+", color = Ink, fontWeight = FontWeight.Bold, fontSize = 15.sp) }
                }
            }
        }
        Text(m.name, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, color = if (used) Snow else Mist)
    }
}

/** The Transitions tab: each kind with a small picture of what it does. A click puts it on a cut. */
@Composable
private fun TransitionList(onPick: (TransitionKind) -> Unit) {
    Text("Click one to put it on the selected cut, or on the cut nearest the playhead (Ctrl+T adds a dissolve). " +
        "Click a cut's marker on the timeline to change it.", color = Mist, fontSize = 12.sp)
    TransitionKind.entries.forEach { k ->
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(NightCard).clickable { onPick(k) }
                .padding(8.dp).testTag("trans-${k.name}"),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            TransitionPicture(k, Modifier.width(72.dp).aspectRatio(16f / 9).clip(RoundedCornerShape(5.dp)))
            Column(Modifier.weight(1f)) {
                Text(k.label, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                Text(k.hint, fontSize = 11.sp, color = Mist, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** A still of a transition halfway through: orange going to teal. */
@Composable
internal fun TransitionPicture(k: TransitionKind, modifier: Modifier) {
    androidx.compose.foundation.Canvas(modifier) {
        val a = Ember; val b = Teal
        when (k) {
            TransitionKind.DISSOLVE -> drawRect(androidx.compose.ui.graphics.Brush.horizontalGradient(listOf(a, a, b, b)))
            TransitionKind.BLACK -> drawRect(androidx.compose.ui.graphics.Brush.horizontalGradient(listOf(a, Color.Black, Color.Black, b)))
            TransitionKind.SLIDE -> {
                drawRect(a, size = size.copy(width = size.width * 0.45f))
                drawRect(b, topLeft = androidx.compose.ui.geometry.Offset(size.width * 0.45f, 0f), size = size.copy(width = size.width * 0.55f))
                drawLine(Snow, androidx.compose.ui.geometry.Offset(size.width * 0.45f, 0f), androidx.compose.ui.geometry.Offset(size.width * 0.45f, size.height), 2f)
            }
        }
    }
}

/** The Effects tab: moving effects first, then the still ones. A click puts one on an Effects track at the playhead, over everything beneath. */
@Composable
private fun EffectList(onPick: (com.editforge.core.model.EffectKind) -> Unit) {
    Text("Click one to put it at the playhead for 3 s, over everything beneath it. Drag its ends on the timeline to change when it runs.",
        color = Mist, fontSize = 12.sp)
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        com.editforge.core.model.EffectKind.entries.sortedBy { !it.moving }.forEach { k ->
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(NightCard).clickable { onPick(k) }
                    .padding(8.dp).testTag("fx-${k.name}"),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(Modifier.size(34.dp).clip(RoundedCornerShape(6.dp)).background(if (k.moving) Coral else Teal.copy(alpha = 0.7f)),
                    contentAlignment = Alignment.Center) {
                    Text(k.label.take(1), color = Night, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                }
                Column(Modifier.weight(1f)) {
                    Text(k.label, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    Text(k.hint, fontSize = 11.sp, color = Mist, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}
