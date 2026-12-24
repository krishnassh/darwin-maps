package com.darwinmaps.app

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.darwinmaps.app.apple.signColor

/** Finds Apple's icon by its name, for the night or not. Null if there is none. */
typealias IconSource = suspend (name: String, dark: Boolean) -> ImageBitmap?

val LocalIcons = staticCompositionLocalOf<IconSource> { { _, _ -> null } }

// By day and by night, as on the map.
val CYAN = Color(0xFF00C8F6) to Color(0xFF35ABE0)
val BROWN = Color(0xFFB57040) to Color(0xFFBA8B72)
val RED = Color(0xFFFF6A6C) to Color(0xFFF3757B)
val GREY = Color(0xFFA6A5A3) to Color(0xFF9BA7B5)
val BLUE = Color(0xFF3B92F0) to Color(0xFF65A1FD)

/** A sign on a round, flat colour, as Apple's map marks places. */
@Composable
fun Disc(icon: ImageVector, colors: Pair<Color, Color>, size: Dp = 32.dp) {
    val dark = isDark()
    Box(
        Modifier.size(size).background(if (dark) colors.second else colors.first, PillShape),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, null, color = Color(signColor(dark)), size = size * 0.6f) }
}

/** Apple's own icon for the kind of [place], or a pin. */
@Composable
fun PlaceIcon(name: String, size: Dp = 32.dp) {
    val find = LocalIcons.current
    val dark = isDark()
    val picture by produceState<ImageBitmap?>(null, name, dark) {
        value = if (name.isEmpty()) null else find(name, dark)
    }
    val shown = picture
    if (shown == null) return Disc(Icons.Pin, if (name.isEmpty()) RED else GREY, size)
    Box(Modifier.size(size).clip(PillShape)) {
        Image(shown, null, Modifier.fillMaxSize(), filterQuality = FilterQuality.High)
    }
}
