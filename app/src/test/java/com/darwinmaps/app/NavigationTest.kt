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
        assertFalse(navigator.update(0.005, 0.005).offRoute)
        assertFalse(navigator.update(0.005, 0.005).offRoute)
        assertTrue(navigator.update(0.005, 0.005).offRoute)
    }

    @Test
    fun formats() {
        assertEquals("420 m", formatDistance(418.0, false))
        assertEquals("1.0 mi", formatDistance(1609.344, true))
        assertEquals("1 h 5 min", formatDuration(3900))
    }
}
