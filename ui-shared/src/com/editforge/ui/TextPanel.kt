package com.editforge.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle as UiTextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.editforge.core.model.AnimIn
import com.editforge.core.model.AnimLoop
import com.editforge.core.model.AnimOut
import com.editforge.core.model.Animations
import com.editforge.core.model.Clip
import com.editforge.core.model.Editor
import com.editforge.core.model.TextAlign
import com.editforge.core.model.TextFont
import com.editforge.core.model.TextStyle

private fun rgb(c: Int) = Color(0xFF000000 or (c.toLong() and 0xFFFFFF))

@Composable
private fun Swatches(colors: List<Int>, selected: Int, onPick: (Int) -> Unit) =
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        colors.forEach { c ->
            val on = c == selected
            Box(Modifier.size(26.dp).clip(CircleShape).background(rgb(c)).border(if (on) 2.dp else 1.dp, if (on) EmberTop else Line, CircleShape)
                .clickable { onPick(c) })
        }
    }

/**
 * CapCut's Text panel: one-tap styles, font, size, colour, outline, label box, shadow and
 * alignment. [fontFor] gives each bundled font for previews (null: the UI font).
 */
@Composable
fun TextSection(clip: Clip, editor: Editor, fontFor: ((TextFont) -> FontFamily?)?) {
    val st = clip.style
    val set = { n: TextStyle -> editor.setTextStyle(clip.id, n) }
    SectionLabel("Styles")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        TextStyle.PRESETS.forEach { (name, p) ->
            val on = p.copy(size = st.size) == st.copy(size = st.size) && p.size == st.size
            Box(
                Modifier.clip(RoundedCornerShape(8.dp)).background(if (p.box) rgb(p.boxColor).copy(alpha = p.boxOpacity.toFloat()) else NightCard)
                    .border(if (on) 2.dp else 1.dp, if (on) EmberTop else Line, RoundedCornerShape(8.dp))
                    .clickable { set(p) }.padding(horizontal = 10.dp, vertical = 6.dp),
            ) {
                Text(name, color = rgb(p.color), fontSize = 14.sp, fontFamily = fontFor?.invoke(p.font), fontWeight = FontWeight.Bold,
                    style = UiTextStyle(shadow = if (p.outline > 0) androidx.compose.ui.graphics.Shadow(rgb(p.outlineColor), blurRadius = 3f) else null))
            }
        }
    }
    SectionLabel("Font")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        TextFont.entries.forEach { f ->
            FilterChip(st.font == f, { set(st.copy(font = f)) }, colors = chipColors,
                label = { Text(f.label, fontFamily = fontFor?.invoke(f), fontSize = 15.sp) })
        }
    }
    KeySlider("Size", st.size, 0.4..3.0, format = { "${(it * 100).toInt()}%" }) { set(st.copy(size = it)) }
    Text("Colour", fontSize = 13.sp)
    Swatches(TextStyle.COLORS, st.color) { set(st.copy(color = it)) }
    KeySlider("Outline", st.outline, 0.0..0.3, format = { if (it < 0.005) "Off" else "${(it * 100).toInt()}" }) {
        set(st.copy(outline = it, outlineOpacity = if (st.outline == 0.0) 1.0 else st.outlineOpacity))
    }
    if (st.outline > 0) Swatches(TextStyle.COLORS, st.outlineColor) { set(st.copy(outlineColor = it, outlineOpacity = 1.0)) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        FilterChip(st.box, { set(st.copy(box = !st.box)) }, label = { Text("Label box") }, colors = chipColors)
        FilterChip(st.shadow, { set(st.copy(shadow = !st.shadow)) }, label = { Text("Shadow") }, colors = chipColors)
    }
    if (st.box) {
        Swatches(TextStyle.COLORS, st.boxColor) { set(st.copy(boxColor = it)) }
        KeySlider("Box opacity", st.boxOpacity, 0.1..1.0) { set(st.copy(boxOpacity = it)) }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf(TextAlign.LEFT to "Left", TextAlign.CENTER to "Centre", TextAlign.RIGHT to "Right").forEach { (a, l) ->
            FilterChip(st.align == a, { set(st.copy(align = a)) }, label = { Text(l) }, colors = chipColors)
        }
    }
}

/** CapCut's Animation panel: In, Out and Loop, for text and any layer. */
@Composable
fun AnimationSection(clip: Clip, editor: Editor) {
    val a = clip.animations ?: Animations.NONE
    val set = { n: Animations -> editor.setAnimations(clip.id, n) }
    SectionLabel("Animation")
    Text("In", fontSize = 13.sp)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        AnimIn.entries.forEach { k -> FilterChip(a.inKind == k, { set(a.copy(inKind = k)) }, label = { Text(k.label) }, colors = chipColors) }
    }
    if (a.inKind != AnimIn.NONE) KeySlider("In length", a.inUs / 1e6, 0.1..3.0, format = { "%.1f s".format(it) }) { set(a.copy(inUs = (it * 1e6).toLong())) }
    Text("Out", fontSize = 13.sp)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        AnimOut.entries.forEach { k -> FilterChip(a.outKind == k, { set(a.copy(outKind = k)) }, label = { Text(k.label) }, colors = chipColors) }
    }
    if (a.outKind != AnimOut.NONE) KeySlider("Out length", a.outUs / 1e6, 0.1..3.0, format = { "%.1f s".format(it) }) { set(a.copy(outUs = (it * 1e6).toLong())) }
    Text("Loop", fontSize = 13.sp)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        AnimLoop.entries.forEach { k -> FilterChip(a.loop == k, { set(a.copy(loop = k)) }, label = { Text(k.label) }, colors = chipColors) }
    }
    if (a.loop != AnimLoop.NONE) KeySlider("Loop speed", a.loopSpeed, 0.25..3.0, format = { "%.2f×".format(it) }) { set(a.copy(loopSpeed = it)) }
}
