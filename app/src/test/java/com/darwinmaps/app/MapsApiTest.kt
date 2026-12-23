package com.darwinmaps.app

import org.json.JSONException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test

class MapsApiTest {
    @Test
    fun buildsRequests() {
        val api = MapsApi { Answer(200, "") }
        assertEquals("/v1/styles", api.target("styles"))
        assertEquals(
            "/v1/search?q=fish+%26+chips&limit=20",
            api.target("search", "q" to " fish & chips ", "near" to null, "limit" to 20),
        )
        assertEquals("/v1/route?from=1.5%2C-2.0", api.target("route", "from" to LatLon(1.5, -2.0)))
    }

    @Test
    fun readsPlaces() {
        val places = MapsApi.parsePlaces(
            """{"places": [{"id": "a", "name": "Pier 39", "lat": 1.0, "lon": 2.0},
                           {"name": "Nowhere"}]}""")
        assertEquals(listOf(Place("a", "Pier 39", "", LatLon(1.0, 2.0))), places)
        assertThrows(JSONException::class.java) { MapsApi.parsePlaces("<html>") }
    }

    @Test
    fun readsStyles() {
        val style = MapsApi.parseStyles("""{"styles": [{"id": "default", "light": "l"}]}""").single()
        assertEquals(MapStyle("default", "default", "l", "l"), style)
    }

    @Test
    fun explainsFailures() {
        assertEquals("Busy", MapsApi.errorMessage("""{"error": "Busy"}""", 503))
        assertEquals("The maps server answered with error 502", MapsApi.errorMessage("<html>", 502))
    }

    @Test
    fun readsAboutAPlace() {
        val place = PlaceDetails.parse(
            "11",
            """{"category": "City · Florida, US", "lat": 27.947896, "lon": -82.457335,
                "location": ["Hillsborough County", "Florida"],
                "facts": [{"title": "Population", "value": 399700, "unit": "count"},
                    {"title": "Elevation", "value": 14.6, "unit": "meters"},
                    {"title": "Area", "value": 453.855712, "unit": "square_kilometers"}],
                "photos": [], "guides": []}""",
            imperial = true,
        )
        assertEquals(listOf("399,700", "48 ft", "175 mi²"), place.facts.map { it.value })
        assertEquals("27.94790° N, 82.45734° W", place.coordinates)
        assertEquals(2, place.location.size)
        assertEquals("", place.about)
        assertTrue(PlaceDetails.hasPage("11185518534925965097"))
        assertFalse(PlaceDetails.hasPage("27.9,-82.4"))
    }
}
