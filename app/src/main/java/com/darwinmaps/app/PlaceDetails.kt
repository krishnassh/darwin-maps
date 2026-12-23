package com.darwinmaps.app

import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import org.json.JSONObject

/** A number about a place, already worded for showing. */
data class Fact(val title: String, val value: String)

data class PlacePhoto(val title: String, val url: String, val credit: String)

data class Guide(val title: String, val publisher: String, val image: String, val url: String)

/** What /v1/place knows about a place, described in server/API.md. */
data class PlaceDetails(
    val id: String,
    val category: String,
    val facts: List<Fact>,
    val about: String,
    val aboutUrl: String,
    val photos: List<PlacePhoto>,
    val guides: List<Guide>,
    val location: List<String>,
    val coordinates: String,
    val phone: String,
    val website: String,
) {
    companion object {
        /** Only places with a number for an ID have a page to read. */
        fun hasPage(id: String) = id.length in 1..20 && id.all { it in '0'..'9' }

        /** Throws if this isn't the agreed JSON. */
        fun parse(id: String, json: String, imperial: Boolean): PlaceDetails {
            val place = JSONObject(json)
            val facts = place.optJSONArray("facts").objects().mapNotNull {
                val value = it.optDouble("value")
                if (value.isNaN()) null
                else Fact(it.optString("title"), factValue(value, it.optString("unit"), imperial))
            }
            val rating = place.optJSONObject("rating")?.let {
                Fact("${it.optInt("count")} ratings", "${it.optInt("percent")}%")
            }
            val about = place.optJSONObject("about")
            val location = place.optJSONArray("location")
            val lat = place.optDouble("lat")
            val lon = place.optDouble("lon")
            return PlaceDetails(
                id = id,
                category = place.optString("category"),
                facts = listOfNotNull(rating) + facts,
                about = about?.optString("text").orEmpty(),
                aboutUrl = about?.optString("url").orEmpty(),
                photos = place.optJSONArray("photos").objects().map {
                    PlacePhoto(it.optString("title"), it.optString("url"), it.optString("credit"))
                },
                guides = place.optJSONArray("guides").objects().map {
                    Guide(
                        it.optString("title"), it.optString("publisher"),
                        it.optString("image"), it.optString("url"))
                },
                location = (0 until (location?.length() ?: 0)).map { location!!.optString(it) },
                coordinates = if (lat.isNaN() || lon.isNaN()) "" else coordinates(lat, lon),
                phone = place.optString("phone"),
                website = place.optString("website"),
            )
        }

        fun factValue(value: Double, unit: String, imperial: Boolean): String = when {
            unit == "meters" && imperial -> "%,d ft".format(Locale.US, (value * 3.28084).roundToInt())
            unit == "meters" -> "%,d m".format(Locale.US, value.roundToInt())
            unit == "square_kilometers" && imperial -> area(value * 0.386102, "mi²")
            unit == "square_kilometers" -> area(value, "km²")
            else -> "%,d".format(Locale.US, value.toLong())
        }

        private fun area(value: Double, unit: String) =
            if (value < 10) "%.1f %s".format(Locale.US, value, unit)
            else "%,d %s".format(Locale.US, value.roundToInt(), unit)

        fun coordinates(lat: Double, lon: Double) = "%.5f° %s, %.5f° %s".format(
            Locale.US,
            abs(lat), if (lat < 0) "S" else "N",
            abs(lon), if (lon < 0) "W" else "E",
        )
    }
}
