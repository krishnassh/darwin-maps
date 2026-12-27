package com.darwinmaps.app

import com.darwinmaps.app.map.Camera
import com.darwinmaps.app.map.Flight
import com.darwinmaps.app.map.Kind
import com.darwinmaps.app.map.Mercator
import com.darwinmaps.app.map.TileKey
import com.darwinmaps.app.map.fitting
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MapTest {
    private val tilted = Camera(Mercator.x(-122.4), Mercator.y(37.8), 15.3, 33.0, 50.0, 200.0, 1080, 2200, 2.6f)
    private val out = FloatArray(3)

    @Test
    fun findsPointsOnTheScreen() {
        val (x, y) = tilted.unproject(300.0, 700.0)
        tilted.project(x, y, out)
        assertEquals(300f, out[0], 0.1f)
        assertEquals(700f, out[1], 0.1f)
        assertEquals(37.8, tilted.lat, 1e-9)
        assertEquals(-122.4, tilted.lon, 1e-9)
    }

    @Test
    fun keepsWhatIsHeldUnderTheFinger() {
        val held = tilted.unproject(200.0, 1500.0)
        tilted.copy(zoom = 16.1, bearing = 80.0).holding(held, 640.0, 900.0).project(held.first, held.second, out)
        assertEquals(640f, out[0], 0.5f)
        assertEquals(900f, out[1], 0.5f)
    }

    @Test
    fun goesRoundTheWorld() {
        val edge = Camera(0.999, 0.5, 3.0, width = 1080, height = 2200, density = 2.6f)
        assertEquals(0.002, edge.copy(x = 1.002).valid().x, 1e-9)
    }

    @Test
    fun fliesFromPlaceToPlace() {
        val from = Camera(0.2, 0.4, 14.0, width = 1080, height = 2200, density = 2.6f)
        val to = from.copy(x = 0.3, y = 0.45, zoom = 12.0, bearing = 350.0)
        val flight = Flight(from, to)
        assertEquals(from.x, flight.at(0.0).x, 1e-9)
        assertEquals(from.zoom, flight.at(0.0).zoom, 1e-9)
        assertEquals(to.x, flight.at(0.999999).x, 1e-5)
        assertEquals(to.zoom, flight.at(0.999999).zoom, 1e-3)
        assertTrue(flight.at(0.5).zoom < 10)
        // The short way round, over the date line and through north.
        assertEquals(0.0, Flight(from.copy(x = 0.99), from.copy(x = 0.01)).at(0.5).x.let { it - Math.rint(it) }, 1e-3)
        assertEquals(355.0, flight.at(0.5).bearing, 1e-9)
    }

    @Test
    fun fitsABox() {
        val camera = tilted.fitting(0.2, 0.3, 0.21, 0.31, 100, 200, 100, 900)
        camera.project(0.2, 0.3, out)
        assertTrue(out[0] >= 99 && out[1] >= 199)
        camera.project(0.21, 0.31, out)
        assertTrue(out[0] <= 981 && out[1] <= 1301)
    }

    @Test
    fun namesTilesInOneNumber() {
        for (key in listOf(TileKey(Kind.Satellite, false, 20, 1_048_575, 1_000_003), TileKey(Kind.Place, true, 3, 0, 7)))
            assertEquals(key, TileKey(key.packed))
    }

    @Test
    fun opensAndClosesSessions() {
        val a = Place("1", "A", "", LatLon(0.0, 0.0))
        val many = Sessions().open(Session.Results(listOf(a, a.copy(id = "2"))))
        val card = many.open(Session.Card(a))
        val driving = card.open(Session.Planning(LatLon(1.0, 1.0), a, "driving")).open(Session.Navigating())
        assertEquals(listOf(a), listOf(driving.find<Session.Card>()?.place))
        assertEquals(card, driving.back().back())
        assertEquals(many, card.back())
        // Another place takes the place of the first, and of what was opened from it.
        assertEquals(2, driving.open(Session.Card(a.copy(id = "2"))).stack.size)
        // A list of one is not worth going back to.
        assertTrue(Sessions().open(Session.Results(listOf(a))).open(Session.Card(a)).back().stack.isEmpty())
    }
}
