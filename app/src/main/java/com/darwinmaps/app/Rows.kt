package com.darwinmaps.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties

/** One thing a menu offers. */
class Choice(val label: String, val icon: ImageVector? = null, val danger: Boolean = false, val action: () -> Unit)

/** A picture, a name and what is known about it, on a card. */
@Composable
fun Entry(
    title: AnnotatedString,
    detail: String,
    onClick: () -> Unit,
    choices: List<Choice> = emptyList(),
    icon: @Composable () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().row(onClick).padding(start = 16.dp, end = 6.dp).heightIn(min = 64.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        icon()
        Column(Modifier.weight(1f).padding(start = 13.dp, top = 10.dp, bottom = 10.dp)) {
            Text(title, lines = 1)
            if (detail.isNotEmpty()) Text(detail, size = 15.sp, color = secondaryInk(), lines = 1)
        }
        if (choices.isEmpty()) Spacer(Modifier.width(10.dp)) else More(choices)
    }
}

/** A place in a list, with its distance from [from]. */
@Composable
fun PlaceRow(
    place: Place, from: LatLon?, onClick: () -> Unit, choices: List<Choice> = emptyList(), typed: String? = null,
) {
    val distance = from?.let { formatDistance(distanceMeters(it, place.location), imperial()) }
    val name = if (typed == null) AnnotatedString(place.name, SpanStyle(fontWeight = FontWeight.SemiBold))
    else matched(place.name, typed)
    Entry(
        name, listOfNotNull(distance, place.address.ifBlank { null }).joinToString(" · "), onClick, choices,
    ) { PlaceIcon(place.icon) }
}

/** The part of a name that was typed stands out. */
private fun matched(name: String, typed: String) = buildAnnotatedString {
    append(name)
    typed.trim().split(' ').filter { it.isNotEmpty() }.forEach { word ->
        val at = name.indexOf(word, ignoreCase = true)
        if (at >= 0) addStyle(SpanStyle(fontWeight = FontWeight.SemiBold), at, at + word.length)
    }
}

/** Three dots that open a menu. */
@Composable
fun More(choices: List<Choice>, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        Box(Modifier.pressable({ open = true }).size(44.dp), contentAlignment = Alignment.Center) {
            Icon(Icons.More, "More", size = 26.dp)
        }
        if (open) Menu(choices) { open = false }
    }
}

/** A menu by whatever it is put in. */
@Composable
fun Menu(choices: List<Choice>, onDismiss: () -> Unit) {
    Popup(Beside, onDismiss, PopupProperties(focusable = true)) {
        Column(
            Modifier.padding(8.dp).width(240.dp).shadow(16.dp, RoundedCornerShape(22.dp))
                .clip(RoundedCornerShape(22.dp))
                .background(if (isDark()) Color(0xFF2C2C2E) else Color(0xFFFBFBFD)).padding(vertical = 6.dp),
        ) {
            choices.forEach { choice ->
                val color = if (choice.danger) AppleRed else ink()
                Row(
                    Modifier.fillMaxWidth().row {
                        onDismiss()
                        choice.action()
                    }.padding(horizontal = 18.dp).height(46.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(choice.label, Modifier.weight(1f), color, lines = 1)
                    choice.icon?.let { Icon(it, null, color = color) }
                }
            }
        }
    }
}

/** Just under its button, lined up on the right, or above it if there is no room below. */
private object Beside : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize,
    ): IntOffset {
        val below = anchorBounds.bottom + popupContentSize.height <= windowSize.height
        return IntOffset(
            (anchorBounds.right - popupContentSize.width).coerceAtLeast(0),
            if (below) anchorBounds.bottom else anchorBounds.top - popupContentSize.height)
    }
}

/** A row that names a setting or a fact, with something at its end. */
@Composable
fun Line(title: String, onClick: () -> Unit, color: Color = ink(), end: @Composable () -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth().row(onClick).padding(horizontal = 18.dp).heightIn(min = 52.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, Modifier.weight(1f), color)
        end()
    }
}
