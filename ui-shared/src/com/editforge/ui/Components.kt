package com.editforge.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Logo mark + "EditForge" wordmark ("Forge" in ember), as on the brand sheet. */
@Composable
fun BrandLockup(logo: Painter, size: Dp = 30.dp) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Image(logo, contentDescription = null, modifier = Modifier.size(size))
        Text(buildAnnotatedString {
            append("Edit")
            withStyle(SpanStyle(color = Ember)) { append("Forge") }
        }, fontSize = 18.sp, fontWeight = FontWeight.Bold)
    }
}

/** The one ember-gradient primary action per screen. */
@Composable
fun EmberButton(text: String, onClick: () -> Unit, enabled: Boolean = true, modifier: Modifier = Modifier, hint: String? = null) {
    if (hint != null) return Hint(hint) { EmberButton(text, onClick, enabled, modifier) }
    Button(
        onClick = onClick, enabled = enabled, shape = RoundedCornerShape(10.dp), contentPadding = ButtonDefaults.ContentPadding,
        colors = ButtonDefaults.buttonColors(containerColor = Color.Transparent, contentColor = Ink,
            disabledContainerColor = NightRaised, disabledContentColor = Mist),
        modifier = modifier.clip(RoundedCornerShape(10.dp)).then(if (enabled) Modifier.background(EmberBrush) else Modifier),
    ) { Text(text, fontWeight = FontWeight.Bold) }
}

@Composable
fun QuietButton(text: String, onClick: () -> Unit, enabled: Boolean = true, modifier: Modifier = Modifier, hint: String? = null) {
    if (hint != null) return Hint(hint) { QuietButton(text, onClick, enabled, modifier) }
    OutlinedButton(
        onClick = onClick, enabled = enabled, shape = RoundedCornerShape(10.dp), border = BorderStroke(1.dp, Line),
        colors = ButtonDefaults.outlinedButtonColors(containerColor = NightCard, contentColor = Snow),
        contentPadding = ButtonDefaults.TextButtonContentPadding, modifier = modifier.defaultMinSize(minHeight = 40.dp),
    ) { Text(text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
}

/** "Live with Pixel 9" pill: teal dot when another device is connected. */
@Composable
fun LivePill(status: String, connected: Boolean) {
    Row(
        Modifier.clip(CircleShape).background(NightCard).border(1.dp, Line, CircleShape).padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(if (connected) Teal else Mist.copy(alpha = 0.5f)))
        Spacer(Modifier.width(8.dp))
        Text(status, fontSize = 13.sp, maxLines = 1)
    }
}

@Composable
fun RowScope.Grow() = Spacer(Modifier.weight(1f))

@Composable
fun SectionLabel(text: String) =
    Text(text.uppercase(), color = Mist, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.6.sp,
        modifier = Modifier.padding(bottom = 4.dp).height(16.dp))

/**
 * A tooltip: [text] (usually what it does and its shortcut) appears above [content] after the mouse
 * rests on it for a moment. Touch screens never hover, so phones don't show it.
 */
@Composable
fun Hint(text: String, content: @Composable () -> Unit) {
    val source = androidx.compose.runtime.remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val hovered by source.collectIsHoveredAsState()
    var show by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(hovered) { show = false; if (hovered) { kotlinx.coroutines.delay(450); show = true } }
    Box(Modifier.hoverable(source)) {
        content()
        if (show) androidx.compose.ui.window.Popup(popupPositionProvider = AbovePosition) {
            Text(text, color = Snow, fontSize = 12.sp, modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(NightRaised)
                .border(1.dp, Line, RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 5.dp))
        }
    }
}

/** Centred above the anchor (below it if there's no room), kept inside the window. */
private object AbovePosition : androidx.compose.ui.window.PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: androidx.compose.ui.unit.IntRect, windowSize: androidx.compose.ui.unit.IntSize,
        layoutDirection: androidx.compose.ui.unit.LayoutDirection, popupContentSize: androidx.compose.ui.unit.IntSize,
    ): androidx.compose.ui.unit.IntOffset {
        val x = (anchorBounds.center.x - popupContentSize.width / 2).coerceIn(0, (windowSize.width - popupContentSize.width).coerceAtLeast(0))
        val above = anchorBounds.top - popupContentSize.height - 6
        val y = if (above >= 0) above else anchorBounds.bottom + 6
        return androidx.compose.ui.unit.IntOffset(x, y)
    }
}
