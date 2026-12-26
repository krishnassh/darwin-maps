package com.darwinmaps.app

import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** A number about a place, already worded for showing. */
data class Fact(val title: String, val value: String)

data class PlacePhoto(val title: String, val url: String, val credit: String)

data class Guide(val title: String, val publisher: String, val image: String, val url: String)

/** What Apple's page about a place says. */
data class PlaceDetails(
    val id: String,
    val category: String = "",
    val icon: String = "",
    val facts: List<Fact> = emptyList(),
    val about: String = "",
    val aboutUrl: String = "",
    val photos: List<PlacePhoto> = emptyList(),
    val guides: List<Guide> = emptyList(),
    val location: List<String> = emptyList(),
    val coordinates: String = "",
    val phone: String = "",
    val website: String = "",
) {
    companion object {
        /** Only places with a number for an ID have a page to read. */
        fun hasPage(id: String) = id.length in 1..20 && id.all { it in '0'..'9' }

        fun factValue(value: Double, unit: String, imperial: Boolean): String = when {
            unit == "meters" && imperial -> "%,d ft".format(Locale.US, (value * 3.28084).roundToInt())
            unit == "meters" -> "%,d m".format(Locale.US, value.roundToInt())
            unit == "kilometers" && imperial -> measure(value * 0.621371, "mi")
            unit == "kilometers" -> measure(value, "km")
            unit == "square_kilometers" && imperial -> measure(value * 0.386102, "mi²")
            unit == "square_kilometers" -> measure(value, "km²")
            else -> "%,d".format(Locale.US, value.toLong())
        }

        private fun measure(value: Double, unit: String) =
            if (value < 10) "%.1f %s".format(Locale.US, value, unit)
            else "%,d %s".format(Locale.US, value.roundToInt(), unit)

        fun coordinates(lat: Double, lon: Double) = "%.5f° %s, %.5f° %s".format(
            Locale.US,
            abs(lat), if (lat < 0) "S" else "N",
            abs(lon), if (lon < 0) "W" else "E",
        )
    }
}
