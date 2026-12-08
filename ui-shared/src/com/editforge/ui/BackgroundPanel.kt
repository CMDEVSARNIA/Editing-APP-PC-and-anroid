package com.editforge.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.editforge.core.model.Background
import com.editforge.core.model.BackgroundKind
import com.editforge.core.model.Clip
import com.editforge.core.model.Editor
import com.editforge.core.model.Project

/**
 * CapCut's Canvas: what fills the frame around a main-track clip that doesn't cover it (after a
 * ratio change, or a portrait clip in a landscape project). Changes apply to this clip; "Apply to
 * all" makes it the project's and resets the others.
 */
@Composable
fun BackgroundSection(project: Project, clip: Clip, editor: Editor, pickImage: (((String) -> Unit) -> Unit)?) {
    if (clip.trackId != project.mainTrack?.id || clip.camera != null) return
    val bg = project.backgroundOf(clip)
    SectionLabel("Background")
    Text("Fills the frame where the clip doesn't." + if (clip.background == null) " Same as all clips." else " This clip only.",
        color = Mist, fontSize = 12.sp)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        FilterChip(bg.kind == BackgroundKind.NONE, { editor.setBackground(clip.id, Background.NONE) }, label = { Text("Black") }, colors = chipColors)
        FilterChip(bg.kind == BackgroundKind.BLUR, { editor.setBackground(clip.id, if (bg.kind == BackgroundKind.BLUR) bg else Background.BLUR) },
            label = { Text("Blur") }, colors = chipColors)
        FilterChip(bg.kind == BackgroundKind.COLOR, {
            editor.setBackground(clip.id, if (bg.kind == BackgroundKind.COLOR) bg else Background(BackgroundKind.COLOR, color = Background.SWATCHES[1]))
        }, label = { Text("Colour") }, colors = chipColors)
        FilterChip(bg.kind == BackgroundKind.IMAGE, { pickImage?.invoke { id -> editor.setBackground(clip.id, Background(BackgroundKind.IMAGE, mediaId = id)) } },
            enabled = pickImage != null, label = { Text("Picture") }, colors = chipColors)
    }
    when (bg.kind) {
        BackgroundKind.BLUR -> KeySlider("Blur", bg.blur, 0.0..1.0) { editor.setBackground(clip.id, bg.copy(blur = it)) }
        BackgroundKind.COLOR -> FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Background.SWATCHES.forEach { c ->
                val on = c == bg.color
                Box(Modifier.size(28.dp).clip(CircleShape).background(Color(0xFF000000 or c.toLong()))
                    .border(if (on) 2.dp else 1.dp, if (on) EmberTop else Line, CircleShape)
                    .clickable { editor.setBackground(clip.id, Background(BackgroundKind.COLOR, color = c)) })
            }
        }
        BackgroundKind.IMAGE -> if (pickImage != null) QuietButton("Choose another picture", {
            pickImage { id -> editor.setBackground(clip.id, Background(BackgroundKind.IMAGE, mediaId = id)) }
        })
        BackgroundKind.NONE -> {}
    }
    QuietButton("Apply to all clips", { editor.setBackgroundForAll(bg) }, enabled = clip.background != null || bg != project.background)
}
