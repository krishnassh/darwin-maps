package com.darwinmaps.app

import kotlin.math.abs

/** Reads a point on the earth out of what was typed, in the ways that people and other maps write one. */
object Coordinates {
    private const val NUMBER = "[+-]?\\d{1,3}(?:\\.\\d*)?"
    // Degrees, and perhaps minutes and seconds.
    private const val ANGLE = "($NUMBER)(?:\\s*(°)\\s*(?:(\\d{1,2}(?:\\.\\d*)?)\\s*'\\s*(?:(\\d{1,2}(?:\\.\\d*)?)\\s*\")?)?)?"
    private const val BETWEEN = "(\\s*[,;]\\s*|\\s+|(?<=[°'\"NSEW]))"
    // The side of the earth comes either before both or after both.
    private val BEFORE = Regex("([NSEW])\\s*$ANGLE()(?:\\s*[,;]\\s*|\\s*)()([NSEW])\\s*$ANGLE()")
    private val AFTER = Regex("()$ANGLE\\s*([NSEW]?)$BETWEEN()$ANGLE\\s*([NSEW]?)")

    private class Part(val value: Double, val side: Char?, val marked: Boolean, val decimal: Boolean)

    private fun part(g: List<String>): Part? {
        val (before, number, degree, minutes, seconds) = g
        val after = g[5]
        val side = (before + after).firstOrNull()
        val degrees = number.toDoubleOrNull() ?: return null
        val m = minutes.ifEmpty { "0" }.toDouble()
        val s = seconds.ifEmpty { "0" }.toDouble()
        if (m >= 60 || s >= 60) return null
        val size = abs(degrees) + m / 60 + s / 3600
        val below = number.startsWith('-') != (side == 'S' || side == 'W')
        return Part(if (below) -size else size, side, side != null || degree.isNotEmpty(), '.' in number)
    }

    fun read(text: String): LatLon? {
        val plain = text.trim().removePrefix("geo:").substringBefore('?').trim().removeSurrounding("(", ")").trim()
            .uppercase(java.util.Locale.ROOT)
            .replace('\u2212', '-').replace('º', '°').replace(Regex("[’‘′`]"), "'").replace(Regex("[”“″]|''"), "\"")
        val g = (AFTER.matchEntire(plain) ?: BEFORE.matchEntire(plain))?.groupValues ?: return null
        val a = part(g.subList(1, 7)) ?: return null
        val b = part(g.subList(8, 14)) ?: return null
        // Two bare whole numbers are more likely part of an address.
        if (g[7].isBlank() && !(a.marked && b.marked) && !(a.decimal && b.decimal)) return null
        fun across(p: Part) = p.side == 'E' || p.side == 'W'
        fun up(p: Part) = p.side == 'N' || p.side == 'S'
        if (across(a) && across(b) || up(a) && up(b)) return null
        // Latitude comes first, unless it says or can't be so.
        val turned = across(a) || up(b) || a.side == null && b.side == null && abs(a.value) > 90
        val at = if (turned) LatLon(b.value, a.value) else LatLon(a.value, b.value)
        return at.takeIf { abs(it.lat) <= 90 && abs(it.lon) <= 180 }
    }

    /** A point that is no place in particular. */
    fun place(at: LatLon, name: String = "Marked Location") = Place("", name, PlaceDetails.coordinates(at.lat, at.lon), at)

    fun isPoint(place: Place) = place.id.isEmpty() && place.address == PlaceDetails.coordinates(place.location.lat, place.location.lon)
}
