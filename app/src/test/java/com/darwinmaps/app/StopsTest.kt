package com.darwinmaps.app

import com.darwinmaps.app.apple.route

import org.junit.Assert.*
import org.junit.Test

class StopsTest {
    // About 1.1 km north to the stop, then about 890 m east.
    private fun leg(from: LatLon, to: LatLon, name: String) = route(
        name, distanceMeters(from, to), 100, "", listOf(from, to),
        listOf(Triple(0, "STRAIGHT", "Head off"), Triple(1, "ARRIVE", "Arrive at your destination")))!!

    private val start = LatLon(0.0, 0.0)
    private val stop = LatLon(0.010, 0.0)
    private val end = LatLon(0.010, 0.008)
    private val both = joined(listOf(leg(start, stop, "First"), leg(stop, end, "Second")), listOf("Cafe"))

    @Test
    fun goesByWayOfTheStop() {
        assertEquals("First", both.name)
        assertEquals(200, both.seconds)
        assertEquals(3, both.points.size)
        assertEquals(1111.9 + 889.6, both.points.last().offset, 1.0)
        assertEquals(1111.9, both.stops.single(), 1.0)
        assertEquals(
            listOf("Head off", "Arrive at Cafe", "Head off", "Arrive at your destination"),
            both.steps.map { it.instruction })
        assertEquals(both.points.last().offset, both.steps.last().offset, 0.01)
    }

    @Test
    fun arrivesOnlyAtTheEnd() {
        val navigator = Navigator(both, "driving")
        assertFalse(navigator.update(Fix(0.000, 0.0)).arrived)
        val there = navigator.update(Fix(0.0099, 0.0))
        assertFalse(there.arrived)
        assertEquals("Arrive at Cafe", there.next?.instruction)
        assertEquals("Arrive at your destination", navigator.update(Fix(0.010, 0.004)).next?.instruction)
        assertTrue(navigator.update(Fix(0.010, 0.008)).arrived)
    }
}
