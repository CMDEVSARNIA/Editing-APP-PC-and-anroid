package com.editforge.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.editforge.core.model.Adjust
import com.editforge.core.model.Clip
import com.editforge.core.model.Editor
import com.editforge.core.model.EffectKind
import com.editforge.core.model.FilterPreset
import com.editforge.core.model.Look
import kotlin.math.roundToInt

/** The inspector's tabs, CapCut's bottom-bar groups. */
enum class InspectorTab(val label: String) { TEXT("Text"), EDIT("Edit"), FILTERS("Filters"), ADJUST("Adjust"), EFFECTS("Effects"), ANIMATION("Animation") }

@Composable
fun InspectorTabs(tabs: List<InspectorTab>, current: InspectorTab, onPick: (InspectorTab) -> Unit) =
    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        tabs.forEach { t ->
            val on = t == current
            Box(
                Modifier.clip(RoundedCornerShape(8.dp)).background(if (on) Color(0xFF2A1C14) else NightCard)
                    .border(1.dp, if (on) EmberTop else Line, RoundedCornerShape(8.dp))
                    .clickable { onPick(t) }.padding(horizontal = 10.dp, vertical = 6.dp),
            ) { Text(t.label, color = if (on) EmberTop else Snow, fontSize = 13.sp, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal) }
        }
    }

/** Sky, skin, leaves and shadow: how a filter treats typical colours, for its chip. */
private val SAMPLES = listOf(doubleArrayOf(0.45, 0.65, 0.9), doubleArrayOf(0.88, 0.66, 0.52), doubleArrayOf(0.3, 0.55, 0.25), doubleArrayOf(0.18, 0.16, 0.2))

private fun color(c: DoubleArray) = Color(c[0].toFloat(), c[1].toFloat(), c[2].toFloat())

@Composable
private fun FilterChipSwatch(name: String, look: Look, on: Boolean, onClick: () -> Unit) =
    Column(
        Modifier.width(64.dp).clip(RoundedCornerShape(8.dp)).border(if (on) 2.dp else 1.dp, if (on) EmberTop else Line, RoundedCornerShape(8.dp))
            .clickable(onClick = onClick).padding(4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(Modifier.clip(RoundedCornerShape(5.dp))) {
            SAMPLES.forEach { s -> Box(Modifier.size(14.dp, 30.dp).background(color(look.color(s[0], s[1], s[2])))) }
        }
        Text(name, fontSize = 11.sp, color = if (on) EmberTop else Snow, maxLines = 1, modifier = Modifier.padding(top = 3.dp))
    }

/** Filters: one-tap colour looks with a strength, and "Apply to all" for the clip's track. */
@Composable
fun FilterSection(clip: Clip, editor: Editor) {
    val lk = clip.look
    SectionLabel("Filters")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        FilterChipSwatch("None", Look.NONE, lk.filter == null) { editor.setLook(clip.id, lk.copy(filter = null), "Filter off") }
        FilterPreset.entries.forEach { f ->
            FilterChipSwatch(f.label, Look(f), lk.filter == f) { editor.setLook(clip.id, lk.copy(filter = f, strength = if (lk.filter == null) 1.0 else lk.strength), "Filter") }
        }
    }
    if (lk.filter != null) KeySlider("Strength", lk.strength, 0.0..1.0) { editor.setLook(clip.id, lk.copy(strength = it), "Filter strength") }
    QuietButton("Apply look to all clips on this track", { editor.applyLookToTrack(clip.id) }, modifier = Modifier.fillMaxWidth())
}

/** Adjust: the colour sliders, plus vignette and sharpen. */
@Composable
fun AdjustSection(clip: Clip, editor: Editor) {
    val lk = clip.look
    val a = lk.adjust
    val set = { n: Adjust -> editor.setLook(clip.id, lk.copy(adjust = n), "Adjust") }
    val signed = { v: Double -> (v * 100).roundToInt().let { if (it > 0) "+$it" else "$it" } }
    val plain = { v: Double -> "${(v * 100).roundToInt()}" }
    SectionLabel("Adjust")
    KeySlider("Brightness", a.brightness, -1.0..1.0, signed) { set(a.copy(brightness = it)) }
    KeySlider("Contrast", a.contrast, -1.0..1.0, signed) { set(a.copy(contrast = it)) }
    KeySlider("Saturation", a.saturation, -1.0..1.0, signed) { set(a.copy(saturation = it)) }
    KeySlider("Exposure", a.exposure, -1.0..1.0, signed) { set(a.copy(exposure = it)) }
    KeySlider("Temperature", a.temperature, -1.0..1.0, signed) { set(a.copy(temperature = it)) }
    KeySlider("Tint", a.tint, -1.0..1.0, signed) { set(a.copy(tint = it)) }
    KeySlider("Highlights", a.highlights, -1.0..1.0, signed) { set(a.copy(highlights = it)) }
    KeySlider("Shadows", a.shadows, -1.0..1.0, signed) { set(a.copy(shadows = it)) }
    KeySlider("Fade", a.fade, 0.0..1.0, plain) { set(a.copy(fade = it)) }
    KeySlider("Vignette", a.vignette, 0.0..1.0, plain) { set(a.copy(vignette = it)) }
    KeySlider("Sharpen", a.sharpen, 0.0..1.0, plain) { set(a.copy(sharpen = it)) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        QuietButton("Reset", { set(Adjust.NONE) }, enabled = a != Adjust.NONE)
        QuietButton("Apply to track", { editor.applyLookToTrack(clip.id) })
    }
}

/**
 * Effects, each with an amount: mirror, pixelate, blur, RGB split, grain…, where [moving] the moving
 * ones (shake, flash…), and where [overlays] (an Effects-track clip) the overlays (snow, sparkles…).
 */
@Composable
fun VideoEffectsSection(clip: Clip, editor: Editor, moving: Boolean = false, overlays: Boolean = false,
                        /** Person effects (on a clip's own footage, so not on Effects-track clips). */
                        person: Boolean = false,
                        /** How far finding the person in this clip's footage has got (0–1), while it runs. */
                        finding: Float? = null) {
    val lk = clip.look
    SectionLabel("Effects")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        // Overlays (snow, sparkles…) cover the whole canvas, so they're offered on Effects-track clips only.
        EffectKind.entries.filter { (moving || !it.moving) && (overlays || !it.overlay) && !it.person }.forEach { k ->
            val on = lk.effect(k) != null
            FilterChip(on, { editor.setLook(clip.id, lk.withEffect(k, if (on) null else k.defaultAmount), if (on) "${k.label} off" else k.label) },
                label = { Text(k.label) }, colors = chipColors)
        }
    }
    if (person) {
        SectionLabel("Person")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            EffectKind.entries.filter { it.person }.forEach { k ->
                val on = lk.effect(k) != null
                FilterChip(on, { editor.setLook(clip.id, lk.withEffect(k, if (on) null else k.defaultAmount), if (on) "${k.label} off" else k.label) },
                    label = { Text(k.label) }, colors = chipColors)
            }
        }
        if (finding != null) Text("Finding the person in this clip… ${(finding * 100).toInt()}%", color = Mist, fontSize = 12.sp,
            modifier = Modifier.padding(top = 4.dp))
        else if (lk.effects.none { it.kind.person }) Text("Finds the person in the clip by itself (on this device; a minute or so for a long clip).",
            color = Mist, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
    }
    lk.effects.filter { it.kind.hasAmount }.forEach { fx ->
        KeySlider(fx.kind.label, fx.amount, 0.0..1.0) { editor.setLook(clip.id, lk.withEffect(fx.kind, it), fx.kind.label) }
    }
    Text(if (moving) "To put an effect over several clips at once, use the Effects tab on the left: it goes on an Effects track."
        else "Shake and zoom pulse are loop animations (Animation tab).", color = Mist, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
    Box(Modifier.height(2.dp))
}
