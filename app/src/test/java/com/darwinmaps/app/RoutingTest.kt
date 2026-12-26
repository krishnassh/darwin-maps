package com.darwinmaps.app

import com.darwinmaps.app.map.Mercator
import com.darwinmaps.app.routing.*
import org.junit.Assert.*
import org.junit.Test

class RoutingTest {
    // A tile near the middle of a town, and points of it in its own units.
    private val x = 5242
    private val y = 12663
    private fun at(px: Int, py: Int, tx: Int = x, ty: Int = y) = LatLon(
        Mercator.lat((ty + py / 8192.0) / 32768), Mercator.lon((tx + px / 8192.0) / 32768))

    private fun road(vararg points: Pair<Int, Int>, name: String = "", kind: RoadClass = RoadClass.Street, oneWay: Boolean = false) =
        points.toList().zipWithNext { a, b -> Piece(a.first, a.second, b.first, b.second, kind, oneWay, name) }

    private fun graph(vararg roads: List<Piece>) = RoadGraph(15) { tx, ty -> if (tx == x && ty == y) roads.flatMap { it } else null }

    private fun find(graph: RoadGraph, from: LatLon, to: LatLon, travel: Travel = Travel.Driving): Path? {
        val router = Router(graph, travel)
        return router.find(graph.near(from, 200.0, router::usable), graph.near(to, 200.0, router::usable))
    }

    // Two streets along, and two across.
    private val south = road(1000 to 5000, 3000 to 5000, 5000 to 5000, name = "South St")
    private val north = road(1000 to 3000, 3000 to 3000, 5000 to 3000, name = "North St")
    private val west = road(1000 to 5000, 1000 to 3000, name = "West St")
    private val middle = road(3000 to 5000, 3000 to 3000, name = "Middle St")

    @Test
    fun turnsAtTheCorner() {
        val path = find(graph(south, north, west, middle), at(1500, 5000), at(3000, 3500))!!
        val route = Directions.route(path, Travel.Driving, "")!!
        assertEquals(listOf("STRAIGHT", "LEFT_TURN", "ARRIVE"), route.steps.map { it.type })
        assertEquals("Head east on South St", route.steps[0].instruction)
        assertEquals("Turn left onto Middle St", route.steps[1].instruction)
        assertEquals("South St", route.name)
        assertTrue(route.seconds > 0)
        assertEquals(route.points.last().offset, route.meters, 0.01)
    }

    @Test
    fun countsAWideCornerOnce() {
        // A left turn over a road with two carriageways, which meet it only a few metres apart.
        val to = road(1000 to 5000, 3000 to 5000, 3000 to 4985, 3000 to 3000, name = "Across Ave")
        val nearer = road(3000 to 5000, 5000 to 5000, name = "East St")
        val further = road(3000 to 4985, 5000 to 4985, name = "East St")
        val g = graph(to, nearer, further)
        val path = find(g, at(1500, 5000), at(3000, 3500))!!
        val route = Directions.route(path, Travel.Driving, "")!!
        assertEquals(listOf("STRAIGHT", "LEFT_TURN", "ARRIVE"), route.steps.map { it.type })
    }

    @Test
    fun goesRoundAOneWayStreetInACarButNotOnFoot() {
        val east = road(1000 to 5000, 3000 to 5000, oneWay = true)
        val around = road(3000 to 5000, 3000 to 3000, 1000 to 3000, 1000 to 5000)
        val g = graph(east, around)
        val driving = find(g, at(2500, 5000), at(1500, 5000))!!
        val walking = find(g, at(2500, 5000), at(1500, 5000), Travel.Walking)!!
        assertTrue(driving.legs.sumOf { it.meters } > 4 * walking.legs.sumOf { it.meters })
        // With the traffic there is no need to.
        assertEquals(1, find(g, at(1500, 5000), at(2500, 5000))!!.legs.size)
    }

    @Test
    fun keepsCarsOffPathsAndWalkersOffMotorways() {
        val path = road(1000 to 5000, 5000 to 5000, kind = RoadClass.Path)
        val motorway = road(1000 to 4990, 5000 to 4990, kind = RoadClass.Motorway)
        val g = graph(path, motorway)
        assertEquals(RoadClass.Motorway, find(g, at(1200, 5000), at(4800, 5000))!!.legs[0].edge.kind)
        assertEquals(RoadClass.Path, find(g, at(1200, 5000), at(4800, 5000), Travel.Walking)!!.legs[0].edge.kind)
    }

    @Test
    fun goesOnIntoTheNextTile() {
        val first = road(7000 to 4000, 8191 to 4000)
        val second = road(0 to 4001, 1000 to 4000)
        val g = RoadGraph(15) { tx, _ -> if (tx == x) first else if (tx == x + 1) second else null }
        val path = find(g, at(7100, 4000), at(900, 4000, x + 1))!!
        assertEquals(2, path.legs.size)
    }

    @Test
    fun saysWhenThereIsNoWay() {
        val g = graph(road(1000 to 5000, 2000 to 5000), road(4000 to 5000, 5000 to 5000))
        assertNull(find(g, at(1500, 5000), at(4500, 5000)))
        assertNull(find(g, at(1500, 5000), at(4500, 100)))
    }

    @Test
    fun readsNamesAndKinds() {
        assertEquals("O'Farrell St", RoadTile.readable("O'FARRELL ST"))
        assertEquals("Macy's Way", RoadTile.readable("MACY'S WAY"))
        assertEquals("3rd St", RoadTile.readable("3RD ST"))
        assertEquals("Rue de la Paix", RoadTile.readable("Rue de la Paix"))
        assertNull(RoadClass.of(3, 0))
        assertNull(RoadClass.of(4, 0))
        assertNull(RoadClass.of(20, 19))
        assertEquals(RoadClass.Path, RoadClass.of(4, 4))
        assertEquals(RoadClass.Motorway, RoadClass.of(5, 13))
        assertTrue(RoadTile.read(ByteArray(40) { 7 }, 15).isEmpty())
        assertTrue(RoadTile.read(ByteArray(3), 15).isEmpty())
    }
}
