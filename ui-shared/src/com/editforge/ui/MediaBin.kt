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
) {
    val used = remember(project) { project.tracks.flatMap { t -> t.clips.mapNotNull { it.mediaId } }.toSet() }
    Column(modifier.background(NightLow).padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel("Media")
            Grow()
            Hint("Hide the media panel") {
                Text("‹", color = Mist, fontSize = 18.sp, modifier = Modifier.clip(RoundedCornerShape(6.dp)).clickable(onClick = onHide)
                    .padding(horizontal = 8.dp))
            }
        }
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
