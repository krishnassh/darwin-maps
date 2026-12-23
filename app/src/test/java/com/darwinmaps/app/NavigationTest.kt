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

    private fun Navigator.at(
        lat: Double, lng: Double, speed: Double? = null, accuracy: Double = 0.0,
    ) = update(Fix(lat, lng, accuracy, speed))

    @Test
    fun guidesAlongTheRoute() {
        val navigator = Navigator(route, "driving")
        val start = navigator.at(0.000, 0.000)
        assertEquals(1111.9, start.toNext, 1.0)
        assertNull(start.speak)
        assertEquals(0.0, start.bearing, 0.5)

        val near = navigator.at(0.0070, 0.0001, speed = 10.0)
        assertEquals("In 300 metres, Turn right", near.speak)
        assertNull(navigator.at(0.0086, 0.0, speed = 10.0).speak)
        assertEquals("Turn right", navigator.at(0.0095, 0.0, speed = 10.0).speak)

        val after = navigator.at(0.010, 0.002)
        assertNull(after.next)
        assertEquals(90.0, after.bearing, 0.5)
        assertTrue(navigator.at(0.010, 0.008).arrived)
    }

    @Test
    fun noticesLeavingTheRoute() {
        val navigator = Navigator(route, "driving")
        navigator.at(0.002, 0.000)
        // A wild reading is shown where it is, without giving up on the route.
        val stray = navigator.at(0.0025, 0.002, speed = 10.0)
        assertFalse(stray.offRoute)
        assertEquals(0.002, stray.lng, 1e-9)
        // The same one again says nothing more.
        repeat(20) { assertFalse(navigator.at(0.0025, 0.002, speed = 10.0).offRoute) }
        // Readings that keep moving away do.
        val last = (3..8).map { navigator.at(0.0025, it * 0.001, speed = 10.0) }.last()
        assertTrue(last.offRoute)
        // One that is back on the road takes it up again.
        assertFalse(navigator.at(0.003, 0.0).offRoute)
    }

    @Test
    fun keepsTheArrowOnTheRoadWithinReach() {
        // About 33 m to the side: inside what driving allows, outside what walking does.
        val driven = Navigator(route, "driving").at(0.002, 0.0003)
        assertEquals(0.000, driven.lng, 1e-9)
        assertTrue(driven.steering)
        val walked = Navigator(route, "walking").at(0.002, 0.0003)
        assertEquals(0.0003, walked.lng, 1e-9)
        assertFalse(walked.steering)
    }

    @Test
    fun keepsToTheWayOutWhereTheRouteComesBack() {
        // About 1.1 km north and back again, 11 m to the east, a point every 110 m.
        val points = (0..10).map { "[0, ${it * 0.001}]" } +
            (10 downTo 0).map { "[0.0001, ${it * 0.001}]" }
        val there = RouteParser.parse("""{"routes": [{"geometry": $points}]}""").single()
        val navigator = Navigator(there, "driving")
        navigator.at(0.001, 0.0)
        val fix = navigator.at(0.002, 0.00009)
        assertEquals(0.0, fix.bearing, 0.5)
        assertEquals(0.0, fix.lng, 1e-9)
    }

    @Test
    fun guessesBetweenReadings() {
        val before = Fix(0.000, 0.0, speed = 10.0, millis = 0)
        val last = Fix(0.0001, 0.0, speed = 10.0, millis = 1000)
        assertEquals(0.00012, Extrapolator.extrapolate(before, last, 200).lat, 1e-9)
        // Not across a jump, nor after a long silence.
        assertEquals(last.copy(lat = 0.01), Extrapolator.extrapolate(before, last.copy(lat = 0.01), 200))
        assertFalse(Extrapolator.good(before, last.copy(millis = 5000)))
    }

    @Test
    fun movesTheArrowAndCamera() {
        assertEquals(0.2, PositionController.arrowSeconds(10.0, 1000.0, 0.0), 1e-9)
        assertEquals(0.375, PositionController.arrowSeconds(10.0, 1000.0, 90.0), 1e-9)
        assertEquals(0.0, PositionController.arrowSeconds(20_000.0, 1000.0, 0.0), 0.0)
        val half = PositionController.between(
            ArrowPose(0.0, 0.0, 350.0), ArrowPose(1.0, 1.0, 10.0), 0.5)
        assertEquals(0.0, half.bearing, 1e-9)
        assertTrue(PositionController.autoZoom(5.0, 0.0) > PositionController.autoZoom(30.0, 0.0))
        assertEquals(0.0, PositionController.tilt(10.0, 3f), 0.0)
        assertTrue(PositionController.tilt(17.0, 3f) > 40)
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
