package com.darwinmaps.app.routing

import com.darwinmaps.app.LatLon
import com.darwinmaps.app.Route
import com.darwinmaps.app.distanceOnEarth
import com.darwinmaps.app.map.Kind
import com.darwinmaps.app.map.Mercator
import com.darwinmaps.app.map.Offline
import com.darwinmaps.app.map.TileKey
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Directions over the maps that are kept on the phone, worked out on it. */
class OfflineRoutes(private val offline: Offline, private val working: CoroutineDispatcher = Dispatchers.Default) {
    /** Whether roads around a point are kept, at any zoom. */
    private fun has(at: LatLon, zoom: Int): Boolean {
        val n = 1 shl zoom
        val x = (Mercator.x(at.lon) * n).toInt().coerceIn(0, n - 1)
        val y = (Mercator.y(at.lat) * n).toInt().coerceIn(0, n - 1)
        return offline.all.any { it.covers(Kind.Road, zoom, x, y) && TileKey(Kind.Road, false, zoom, x, y).packed in it.pack }
    }

    suspend fun covers(from: LatLon, to: LatLon) =
        // Off the caller's thread: a kept map is read through the first time it is looked into.
        withContext(working) { ZOOMS.any { has(from, it.zoom) && has(to, it.zoom) } }

    /**
     * The quickest way, and perhaps one or two others. Empty if the kept roads don't join the
     * two points, and null if nothing is kept of one of them.
     */
    suspend fun routes(from: LatLon, to: LatLon, mode: String, avoidHighways: Boolean): List<Route>? = withContext(working) {
        val travel = Travel.of(mode)
        val far = distanceOnEarth(from.lat, from.lon, to.lat, to.lon)
        val kept = ZOOMS.filter { has(from, it.zoom) && has(to, it.zoom) }
        if (kept.isEmpty()) return@withContext null
        // The finest roads, unless there would be too many of them on the way. If they don't join,
        // coarser ones may: a download of main roads alone can go further than one of streets.
        val zooms = kept.filter { far <= it.reach }.ifEmpty { listOf(kept.last()) }
        for (level in zooms) {
            val graph = RoadGraph(level.zoom) { x, y ->
                offline.tile(TileKey(Kind.Road, false, level.zoom, x, y), true)?.let { RoadTile.read(it, level.zoom) }
            }
            val found = search(graph, travel, avoidHighways, from, to, level.snap, far)
            if (found.isNotEmpty()) return@withContext found
        }
        emptyList()
    }

    private suspend fun search(
        graph: RoadGraph, travel: Travel, avoidHighways: Boolean, from: LatLon, to: LatLon, snap: Double, far: Double,
    ): List<Route> {
        val running = coroutineContext
        val router = Router(graph, travel, avoidHighways) { running.ensureActive() }
        val starts = graph.near(from, snap, router::usable)
        val goals = graph.near(to, snap, router::usable)
        val best = router.find(starts, goals) ?: return emptyList()
        val paths = mutableListOf(best)
        // Other ways, found by making the ones already known dearer. Not worth the wait for long journeys.
        if (far < ALTERNATIVES_WITHIN) {
            val penalty = HashMap<Edge, Double>()
            for (again in 0 until 2) {
                paths.last().legs.forEach { penalty[it.edge] = (penalty[it.edge] ?: 1.0) * 1.5 }
                val other = router.find(starts, goals, penalty) ?: break
                if (other.seconds < best.seconds * 1.4 && paths.all { shared(it, other) < 0.7 }) paths += other
            }
        }
        return paths.mapNotNull { Directions.route(it, travel, NOTE) }
    }

    /** How much of [b] is also in [a]. */
    private fun shared(a: Path, b: Path): Double {
        val edges = a.legs.mapTo(HashSet()) { it.edge }
        val whole = b.legs.sumOf { it.meters }
        return if (whole == 0.0) 1.0 else b.legs.filter { it.edge in edges }.sumOf { it.meters } / whole
    }

    /** A zoom to take roads from: for journeys up to [reach] metres, from points [snap] metres off a road. */
    private class Level(val zoom: Int, val reach: Double, val snap: Double)

    companion object {
        const val NOTE = "Offline, without traffic"
        private val ZOOMS = listOf(Level(15, 40_000.0, 500.0), Level(13, 250_000.0, 800.0), Level(10, Double.MAX_VALUE, 5_000.0))
        private const val ALTERNATIVES_WITHIN = 40_000.0
    }
}
