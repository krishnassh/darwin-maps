package com.darwinmaps.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Chooses what the map looks like, from small pictures of it, and whether it names things. Apple's map also has
 * traffic and public transport, which its web data does not hold.
 */
@Composable
fun MapModes(
    selected: MapType, onSelect: (MapType) -> Unit, labels: Boolean, onLabels: (Boolean) -> Unit,
    onCredits: () -> Unit, onClose: () -> Unit,
) {
    SheetTitle("Map Modes", onClose)
    val night = isDark()
    Row(
        Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 20.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        MapType.entries.forEach { type ->
            val chosen = type == selected
            Column(Modifier.weight(1f).pressable({ onSelect(type) }), horizontalAlignment = Alignment.CenterHorizontally) {
                Canvas(
                    Modifier.widthIn(max = 104.dp).fillMaxWidth().aspectRatio(1f)
                        .border(3.dp, if (chosen) AppleBlue else Color.Transparent, RoundedCornerShape(26.dp))
                        .padding(5.dp).clip(RoundedCornerShape(21.dp)),
                ) {
                    when (type) {
                        MapType.Default -> explore(if (night) NIGHT else DAY)
                        MapType.Driving -> driving(if (night) NIGHT else DAY)
                        MapType.Satellite -> fromAbove()
                    }
                }
                Text(type.label, Modifier.padding(top = 6.dp), if (chosen) AppleBlue else ink(), 15.sp,
                    if (chosen) FontWeight.SemiBold else FontWeight.Medium)
            }
        }
    }
    Group(Modifier.padding(horizontal = 16.dp)) {
        Line("Labels", { onLabels(!labels) }) { Switch(labels) }
    }
    Text(
        "© Apple and other data providers",
        Modifier.fillMaxWidth().pressable(onCredits).padding(top = 14.dp, bottom = 16.dp),
        secondaryInk(), 13.sp, align = TextAlign.Center)
}

/** The colours of the small maps. */
private class Ground(val land: Color, val block: Color, val park: Color, val street: Color, val main: Color)

private val DAY = Ground(
    Color(0xFFF1F0EB), Color(0xFFDFDDD4), Color(0xFFBCE8A0), Color(0xFFFFFFFF), Color(0xFFB9C0D0))
private val NIGHT = Ground(
    Color(0xFF3D536D), Color(0xFF55677F), Color(0xFF2F6B66), Color(0xFF2E343F), Color(0xFF252A33))

/** Blocks, a park and streets, with a wide road slanting across. */
private fun DrawScope.streets(ground: Ground) {
    val w = size.width
    val h = size.height
    drawRect(ground.land)
    drawCircle(ground.park, h * 0.45f, Offset(w * 0.95f, h * 0.1f))
    for ((x, y) in listOf(0.08f to 0.62f, 0.3f to 0.74f, 0.62f to 0.3f, 0.74f to 0.5f)) {
        drawRoundRect(ground.block, Offset(w * x, h * y), Size(w * 0.18f, h * 0.13f), CornerRadius(3.dp.toPx()))
    }
    for (i in 0..3) {
        drawLine(ground.street, Offset(w * i / 3f - w * 0.3f, 0f), Offset(w * i / 3f + w * 0.1f, h), 3.dp.toPx())
    }
    drawLine(ground.street, Offset(0f, h * 0.45f), Offset(w, h * 0.2f), 3.dp.toPx())
    drawLine(ground.main, Offset(0f, h * 0.05f), Offset(w * 0.9f, h), 11.dp.toPx())
}

private fun DrawScope.explore(ground: Ground) {
    streets(ground)
    for ((x, y, color) in listOf(
        Triple(0.62f, 0.14f, 0xFFFF9B3B), Triple(0.72f, 0.42f, 0xFFFFBA00), Triple(0.84f, 0.68f, 0xFFFF6A6C),
        Triple(0.2f, 0.56f, 0xFF3B92F0), Triple(0.3f, 0.84f, 0xFF47BF38),
    )) drawCircle(Color(color), 3.5.dp.toPx(), Offset(size.width * x, size.height * y))
}

/** The main road marked out, as drivers see it. */
private fun DrawScope.driving(ground: Ground) {
    streets(ground)
    val from = Offset(0f, size.height * 0.05f)
    val to = Offset(size.width * 0.9f, size.height)
    drawLine(Color(0xFFC4901C), from, to, 12.dp.toPx())
    drawLine(Color(0xFFFFD25A), from, to, 8.dp.toPx())
}

/** A road, roofs and trees, as from the air. */
private fun DrawScope.fromAbove() {
    val w = size.width
    val h = size.height
    drawRect(Color(0xFF7B8460))
    drawRect(Color(0xFFA8956F), Offset(w * 0.6f, h * 0.55f), Size(w * 0.4f, h * 0.45f))
    drawLine(Color(0xFFB9B9AE), Offset(w * 0.1f, 0f), Offset(w * 0.85f, h), 13.dp.toPx())
    for ((x, y) in listOf(0.62f to 0.14f, 0.68f to 0.32f, 0.16f to 0.62f)) {
        rotate(-15f, Offset(w * x, h * y)) {
            drawRect(Color(0xFFE4E2DC), Offset(w * x, h * y), Size(w * 0.22f, h * 0.12f))
        }
    }
    for ((x, y) in listOf(0.05f to 0.2f, 0.14f to 0.32f, 0.3f to 0.9f, 0.15f to 0.92f, 0.92f to 0.2f, 0.88f to 0.45f)) {
        drawCircle(Color(0xFF35502F), 6.dp.toPx(), Offset(w * x, h * y))
    }
}
