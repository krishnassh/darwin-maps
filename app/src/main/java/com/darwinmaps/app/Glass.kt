package com.darwinmaps.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

val PillShape = RoundedCornerShape(50)
val SheetShape = RoundedCornerShape(34.dp)

/**
 * A Liquid Glass surface: a translucent fill with light caught on its rim and a soft shadow.
 * It does not sample the map behind. Blurring and refracting a moving map redraws it
 * again for every frame, which is what made panning stutter and flicker.
 */
@Composable
fun Modifier.glass(shape: RoundedCornerShape, tint: Color = Color.Unspecified): Modifier {
    val dark = isSystemInDarkTheme()
    val surface = when {
        tint != Color.Unspecified -> tint
        dark -> Color(0xFF1C1C1E).copy(alpha = 0.72f)
        else -> Color(0xFFFAFAFC).copy(alpha = 0.76f)
    }
    val light = if (dark) 0.28f else 0.95f
    val rim = Brush.linearGradient(
        listOf(
            Color.White.copy(alpha = light),
            Color.White.copy(alpha = light * 0.15f),
            Color.White.copy(alpha = light * 0.6f),
        )
    )
    // The shadow is left faint: a strong one shows through the translucent fill.
    return shadow(6.dp, shape, ambientColor = SHADOW, spotColor = SHADOW)
        .clip(shape)
        .background(surface)
        .background(
            Brush.verticalGradient(
                listOf(Color.White.copy(alpha = light * 0.22f), Color.Transparent)))
        .border(1.dp, rim, shape)
}

private val SHADOW = Color.Black.copy(alpha = 0.5f)

/** A round glass button. */
@Composable
fun GlassButton(
    icon: ImageVector,
    description: String,
    onClick: () -> Unit,
    size: Dp = 52.dp,
    tint: Color = Color.Unspecified,
    iconColor: Color = ink(),
) {
    Box(
        Modifier.size(size).glass(PillShape, tint).clip(CircleShape).pressable(onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, description, color = iconColor)
    }
}
