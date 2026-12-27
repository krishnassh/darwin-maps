package com.darwinmaps.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val POINTS = listOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")

/**
 * The compass on the map, as Apple draws it: a ring of ticks with a red mark for north, which turns with the map,
 * and in the middle the direction that is up the screen. [bearing] is that in degrees from north.
 */
@Composable
fun CompassButton(bearing: () -> Double, onClick: () -> Unit, alpha: () -> Float) {
    // Only the letter makes this be composed anew. The ring is turned while drawing.
    val letter by remember { derivedStateOf { POINTS[((bearing() + 22.5) / 45).toInt().mod(POINTS.size)] } }
    val tick = secondaryInk()
    val strong = ink()
    val north = AppleRed
    Box(
        Modifier.glass(24.dp, alpha).pressable(onClick).size(48.dp).semantics { contentDescription = "Turn north up" },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val outer = size.minDimension / 2 - 4.dp.toPx()
            rotate(-bearing().toFloat()) {
                // North has the red mark instead of a tick.
                for (i in 1 until 12) rotate(i * 30f) {
                    val main = i % 3 == 0
                    val long = (if (main) 5.dp else 3.5.dp).toPx()
                    drawLine(
                        if (main) strong.copy(alpha = 0.7f) else tick, Offset(center.x, center.y - outer),
                        Offset(center.x, center.y - outer + long), 1.5.dp.toPx(), StrokeCap.Round)
                }
                val top = center.y - outer - 1.dp.toPx()
                drawPath(Path().apply {
                    moveTo(center.x, top)
                    lineTo(center.x + 3.5.dp.toPx(), top + 6.dp.toPx())
                    lineTo(center.x - 3.5.dp.toPx(), top + 6.dp.toPx())
                    close()
                }, north)
            }
        }
        Text(letter, size = if (letter.length > 1) 15.sp else 19.sp, weight = FontWeight.Bold)
    }
}
