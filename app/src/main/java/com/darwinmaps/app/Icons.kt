package com.darwinmaps.app

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

private fun icon(name: String, data: String, fillType: PathFillType = PathFillType.NonZero) =
    ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
        .addPath(addPathNodes(data), pathFillType = fillType, fill = SolidColor(Color.Black))
        .build()

/** The few icons the app needs, so no icon library is pulled in. */
object Icons {
    val Search = icon("search", "M10,3a7,7 0,1 0,4.2 12.6l5.1,5.1 1.4,-1.4 -5.1,-5.1A7,7 0,0 0,10 3zM10,5a5,5 0,1 1,0 10,5 5,0 0,1 0,-10z")
    val Close = icon("close", "M6.4,5L5,6.4 10.6,12 5,17.6 6.4,19 12,13.4 17.6,19 19,17.6 13.4,12 19,6.4 17.6,5 12,10.6z")
    val Layers = icon("layers", "M12,3L2,9l10,6 10,-6zM4,13.2L2,14.5l10,6 10,-6 -2,-1.3 -8,4.8z")
    val Location = icon("location", "M11,2h2v2.1A8,8 0,0 1,19.9 11H22v2h-2.1A8,8 0,0 1,13 19.9V22h-2v-2.1A8,8 0,0 1,4.1 13H2v-2h2.1A8,8 0,0 1,11 4.1zM12,6a6,6 0,1 0,0 12,6 6,0 0,0 0,-12zM12,9a3,3 0,1 1,0 6,3 3,0 0,1 0,-6z")
    val Directions = icon("directions", "M14,5l6,5 -6,5v-3H9v7H6v-8a2,2 0,0 1,2 -2h6z")
    val Arrow = icon("arrow", "M12,3l8,9h-5v9H9v-9H4z")
    val Mute = icon("mute", "M4,9v6h4l5,5V4L8,9zM16,9l1.4,-1.4 1.6,1.6 1.6,-1.6L22,9l-1.6,1.6L22,12.2l-1.4,1.4 -1.6,-1.6 -1.6,1.6 -1.4,-1.4 1.6,-1.6z")
    val Sound = icon("sound", "M4,9v6h4l5,5V4L8,9zM16,8a5,5 0,0 1,0 8v-2a3,3 0,0 0,0 -4z")
    val Map = icon("map", "M9,3L3,5v16l6,-2 6,2 6,-2V3l-6,2zM9,5l6,2v12l-6,-2z", PathFillType.EvenOdd)
    val Track = icon("track", "M21,3L3,10.5v1l7,2.5 2.5,7h1zM17.5,6.5L13,17.5l-1.8,-4.7 -4.7,-1.8z", PathFillType.EvenOdd)
    val Tracking = icon("tracking", "M21,3L3,10.5v1l7,2.5 2.5,7h1z")
    val Compass = icon("compass", "M11,1h2v4h-2zM12,7l6,15 -6,-4 -6,4z")
    val Home = icon("home", "M12,3L2,12h3v9h5v-6h4v6h5v-9h3z")
    val Work = icon("work", "M9,4h6a2,2 0,0 1,2 2v1h3a2,2 0,0 1,2 2v9a2,2 0,0 1,-2 2H4a2,2 0,0 1,-2 -2V9a2,2 0,0 1,2 -2h3V6a2,2 0,0 1,2 -2zM9,6v1h6V6z")
    val Plus = icon("plus", "M11,4h2v7h7v2h-7v7h-2v-7H4v-2h7z")
    val Person = icon("person", "M12,3a4.5,4.5 0,1 1,0 9a4.5,4.5 0,1 1,0 -9zM3,21c0,-4 4,-6.5 9,-6.5s9,2.5 9,6.5z")
    val Mic = icon("mic", "M12,2a3,3 0,0 1,3 3v6a3,3 0,0 1,-6 0V5a3,3 0,0 1,3 -3zM5,11h2a5,5 0,0 0,10 0h2a7,7 0,0 1,-6 6.9V21h3v2H8v-2h3v-3.1a7,7 0,0 1,-6 -6.9z")
    val Share = icon("share", "M12,2l5,5 -1.4,1.4L13,5.8V15h-2V5.8L8.4,8.4 7,7zM5,11h3v2H7v7h10v-7h-1v-2h3v11H5z")
    val Pin = icon("pin", "M12,2a5,5 0,0 1,1 9.9V20l-1,2 -1,-2v-8.1A5,5 0,0 1,12 2z")
    val Star = icon("star", "M12,2l3,6.5 7,0.8 -5.2,4.8 1.4,7L12,17.5 5.8,21.1l1.4,-7L2,9.3l7,-0.8z")
    val Chevron = icon("chevron", "M9,5l1.4,-1.4L18.8,12l-8.4,8.4L9,19l7,-7z")
    val Bookmark = icon("bookmark", "M6,3h12v18l-6,-4 -6,4z")
    val Sliders = icon("sliders", "M4,6h9v2H4zM17,4a3,3 0,1 1,0 6a3,3 0,1 1,0 -6zM11,16h9v2h-9zM7,14a3,3 0,1 1,0 6a3,3 0,1 1,0 -6z")
}
