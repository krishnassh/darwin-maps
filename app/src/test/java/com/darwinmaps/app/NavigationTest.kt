package com.darwinmaps.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.json.JSONException
import org.junit.Test

class NavigationTest {
    // A made-up route: about 1.1 km north, then about 890 m east.
    private val json = """
    {"routes": [{
      "distance": 1997, "duration": 200, "name": "Test Road",
      "geometry": [[0.000, 0.000], [0.000, 0.010], [0.008, 0.010]],
      "steps": [
        {"at": 0, "type": "STRAIGHT", "instruction": ""},
        {"at": 1, "type": "RIGHT_TURN", "instruction": "Turn right"}
      ]
    }]}
    """

    private val route = RouteParser.parse(json).single()

    @Test
    fun readsARoute() {
        assertEquals(3, route.points.size)
        assertEquals("Turn right", route.steps.single().instruction)
        assertEquals(1111.9, route.steps.single().offset, 0.1)
        assertThrows(JSONException::class.java) { RouteParser.parse("not json") }
        assertTrue(RouteParser.parse("""{"routes": []}""").isEmpty())
    }

    @Test
    fun guidesAlongTheRoute() {
        val navigator = Navigator(route, "driving")
        val start = navigator.update(0.000, 0.000)
        assertEquals(1111.9, start.toNext, 1.0)
        assertNull(start.speak)
        assertEquals(0.0, start.bearing, 0.5)

        val near = navigator.update(0.0062, 0.0001)
        assertEquals("In 420 metres, Turn right", near.speak)
        assertNull(navigator.update(0.0063, 0.0).speak)
        assertEquals("Turn right", navigator.update(0.0098, 0.0).speak)

        val after = navigator.update(0.010, 0.002)
        assertNull(after.next)
        assertEquals(90.0, after.bearing, 0.5)
        assertTrue(navigator.update(0.010, 0.008).arrived)
    }

    @Test
    fun noticesLeavingTheRoute() {
        val navigator = Navigator(route, "driving")
        navigator.update(0.002, 0.000)
        // One wild reading leaves the arrow on the road.
        val stray = navigator.update(0.0025, 0.002, speed = 10.0)
        assertFalse(stray.offRoute)
        assertEquals(0.000, stray.lng, 1e-9)
        // The same one again says nothing more.
        repeat(20) { assertFalse(navigator.update(0.0025, 0.002, speed = 10.0).offRoute) }
        // Readings that keep moving away do.
        val last = (3..8).map { navigator.update(0.0025, it * 0.001, speed = 10.0) }.last()
        assertTrue(last.offRoute)
        assertEquals(0.008, last.lng, 1e-9)
    }

    @Test
    fun neverSlipsBackwards() {
        val navigator = Navigator(route, "driving")
        val there = navigator.update(0.005, 0.000).along!!
        assertEquals(there, navigator.update(0.0049, 0.0001).along!!, 0.0)
        // Standing still, neither does it creep forwards.
        assertEquals(there, navigator.update(0.00505, 0.000, 10.0, speed = 0.0).along!!, 0.0)
        assertTrue(navigator.update(0.0052, 0.000, 10.0, speed = 8.0).along!! > there)
    }

    @Test
    fun keepsToTheWayOutWhereTheRouteComesBack() {
        // About 1.1 km north and back again, 11 m to the east.
        val there = RouteParser.parse(
            """{"routes": [{"geometry": [[0, 0], [0, 0.01], [0.0001, 0.01], [0.0001, 0]]}]}"""
        ).single()
        val navigator = Navigator(there, "driving")
        navigator.update(0.001, 0.0)
        val fix = navigator.update(0.002, 0.00009)
        assertEquals(0.0, fix.bearing, 0.5)
        assertEquals(0.0, fix.lng, 1e-9)
    }

    @Test
    fun ignoresRepeatedPointsForTheBearing() {
        val doubled = RouteParser.parse(
            """{"routes": [{"geometry": [[0, 0], [0.01, 0], [0.01, 0], [0.02, 0]]}]}"""
        ).single()
        assertEquals(90.0, doubled.bearingAt(doubled.points[1].offset), 0.5)
    }

    @Test
    fun takesTheBetterReading() {
        val second = 1_000_000_000L
        // A rough network position right after a good satellite one.
        assertFalse(betterFix(40f, second, 0f, 5f, 0, 0f))
        // The same once the good one has grown old.
        assertTrue(betterFix(40f, 10 * second, 0f, 5f, 0, 0f))
        assertFalse(betterFix(5f, 0, 0f, 5f, second, 0f))
    }

    @Test
    fun formats() {
        assertEquals("420 m", formatDistance(418.0, false))
        assertEquals("1.0 mi", formatDistance(1609.344, true))
        assertEquals("1 h 5 min", formatDuration(3900))
    }
}
