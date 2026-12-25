package com.darwinmaps.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Chooses what the map looks like, from small pictures of it. */
@Composable
fun MapModes(selected: MapType, onSelect: (MapType) -> Unit, onClose: () -> Unit) {
    SheetTitle("Map Modes", onClose)
    Row(
        Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 34.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        MapType.entries.forEach { type ->
            val chosen = type == selected
            Column(Modifier.weight(1f).pressable({ onSelect(type) }), horizontalAlignment = Alignment.CenterHorizontally) {
                Canvas(
                    Modifier.fillMaxWidth().height(104.dp)
                        .border(3.dp, if (chosen) AppleBlue else Color.Transparent, RoundedCornerShape(26.dp))
                        .padding(5.dp).clip(RoundedCornerShape(21.dp)),
                ) { if (type == MapType.Satellite) fromAbove() else drawn() }
                Text(type.label, Modifier.padding(top = 6.dp), if (chosen) AppleBlue else ink(), 15.sp,
                    if (chosen) FontWeight.SemiBold else FontWeight.Medium)
            }
        }
    }
}

private fun DrawScope.streets(block: Color, park: Color, water: Color, street: Color, main: Color) {
    val w = size.width
    val h = size.height
    drawRect(block)
    drawCircle(water, h * 0.75f, Offset(w * 0.98f, h * 0.02f))
    drawCircle(park, h * 0.42f, Offset(w * 0.12f, h * 0.95f))
    for (i in -2..9) {
        drawLine(street, Offset(w * i / 7f, 0f), Offset(w * i / 7f + h * 0.35f, h), 3.dp.toPx())
        drawLine(street, Offset(0f, h * i / 4f + h * 0.2f), Offset(w * 0.8f, h * i / 4f), 3.dp.toPx())
    }
    drawLine(main, Offset(0f, h * 0.62f), Offset(w, h * 0.42f), 8.dp.toPx())
}

private fun DrawScope.drawn() = streets(
    Color(0xFFF6F4EB), Color(0xFFBCE8A0), Color(0xFF8EDBF8), Color(0xFFDADDE6), Color(0xFFAEB6CB))

private fun DrawScope.fromAbove() = streets(
    Color(0xFF5E6650), Color(0xFF35502F), Color(0xFF1D3B52), Color(0xFF858A7C), Color(0xFFB9B6A8))
