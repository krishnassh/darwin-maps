package com.darwinmaps.app

import android.os.Build
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.vibrancy
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.shadow.Shadow

/** What shows through glass, which is the map. */
class Behind(val layer: LayerBackdrop) {
    /** Counts the map's frames. The map redraws itself unseen by the interface, and glass has to follow. */
    var frame by mutableIntStateOf(0)
}

@Composable
fun rememberBehind(): Behind {
    val layer = rememberLayerBackdrop()
    return remember(layer) { Behind(layer) }
}

/** Marks what this holds as being behind the glass. */
fun Modifier.behindGlass(behind: Behind) = layerBackdrop(behind.layer)

val LocalBehind = staticCompositionLocalOf<Behind> { error("Nothing is behind the glass") }

/** How much of the glass's own colour covers what is behind it: nearly all where Android can't blur. */
@Composable
fun glassCover() = if (Build.VERSION.SDK_INT < 31) 0.94f else if (isDark()) 0.58f else 0.48f

@Composable
fun glassTint() = if (isDark()) Color(0xFF1E1E21) else Color(0xFFFAFAFC)

/** Stands this on glass over the map. */
@Composable
fun Modifier.glass(
    radius: Dp,
    alpha: () -> Float = { 1f },
    tint: Color = glassTint(),
    cover: Float = glassCover(),
): Modifier {
    val shape = remember(radius) { RoundedCornerShape(radius) }
    return glass({ shape }, alpha, { tint }, { cover })
}

/** Glass whose look is read anew for each frame. */
@Composable
fun Modifier.glass(shape: () -> Shape, alpha: () -> Float, tint: () -> Color, cover: () -> Float): Modifier {
    val behind = LocalBehind.current
    val dark = isDark()
    return drawBackdrop(
        backdrop = behind.layer,
        shape = shape,
        effects = {
            vibrancy()
            blur(7.dp.toPx())
            // The edge bends what is behind it, as thick glass does.
            lens(12.dp.toPx(), 22.dp.toPx())
        },
        highlight = { Highlight.Default.copy(alpha = if (cover() >= 1f) 0f else if (dark) 0.5f else 1f) },
        shadow = { Shadow(radius = 18.dp, color = Color.Black.copy(alpha = 0.14f)) },
        layerBlock = { this.alpha = alpha() },
        onDrawBackdrop = { draw ->
            if (cover() < 1f) {
                behind.frame
                draw()
            }
        },
        onDrawSurface = { drawRect(tint(), alpha = cover()) },
    )
}

/** A round glass button over the map. */
@Composable
fun GlassButton(
    icon: ImageVector,
    description: String,
    modifier: Modifier = Modifier,
    color: Color = ink(),
    size: Dp = 48.dp,
    onClick: () -> Unit,
) {
    Box(modifier.glass(size / 2).pressable(onClick).size(size), contentAlignment = Alignment.Center) {
        Icon(icon, description, color = color)
    }
}

/** One of the buttons that share a piece of glass at the side of the map. */
@Composable
fun MapButton(
    icon: ImageVector, description: String, onClick: () -> Unit,
) = MapButton(icon, description, AppleBlue, onClick)

@Composable
fun MapButton(
    icon: ImageVector, description: String, color: Color, onClick: () -> Unit,
) {
    Box(Modifier.pressable(onClick).size(48.dp), contentAlignment = Alignment.Center) {
        Icon(icon, description, color = color, size = 26.dp)
    }
}
