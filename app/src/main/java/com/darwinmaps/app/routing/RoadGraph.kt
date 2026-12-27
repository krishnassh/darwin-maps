package com.darwinmaps.app.routing

import com.darwinmaps.app.LatLon
import com.darwinmaps.app.distanceOnEarth
import com.darwinmaps.app.map.Mercator
import kotlin.math.hypot

/** A meeting or bend of roads, in units of the zoom's tiles counted from the corner of the world. */
class Node(val x: Int, val y: Int, val lat: Double, val lon: Double) {
    val edges = ArrayList<Edge>(2)
}

/** A road between two nodes. */
class Edge(val from: Node, val to: Node, val meters: Double, val kind: RoadClass, val oneWay: Boolean, val name: String) {
    fun other(end: Node) = if (end === from) to else from
}

/** A point on a road, [along] of the way from its first end. */
class Snap(val edge: Edge, val along: Double, val lat: Double, val lon: Double, val away: Double)

/**
 * The roads of one zoom, read a tile at a time as they are needed. [tile] gives the pieces of
 * one, or null if it isn't on the phone.
 */
class RoadGraph(val zoom: Int, private val tile: (x: Int, y: Int) -> List<Piece>?) {
    private val nodes = HashMap<Long, Node>()
    private val read = HashSet<Long>()
    private val byTile = HashMap<Long, MutableList<Edge>>()
    private val tiles = 1 shl zoom

    val size get() = nodes.size

    private fun key(x: Int, y: Int) = x.toLong() shl 32 or (y.toLong() and 0xffffffffL)

    private fun load(tx: Int, ty: Int) {
        if (ty !in 0 until tiles || !read.add(key(tx, ty))) return
        val pieces = tile(Math.floorMod(tx, tiles), ty) ?: return
        val edges = byTile.getOrPut(key(tx, ty)) { ArrayList(pieces.size) }
        for (p in joined(pieces)) {
            val from = node(tx, ty, p.x0, p.y0)
            val to = node(tx, ty, p.x1, p.y1)
            if (from === to) continue
            val edge = Edge(from, to, distanceOnEarth(from.lat, from.lon, to.lat, to.lon), p.kind, p.oneWay, p.name)
            from.edges += edge
            to.edges += edge
            edges += edge
        }
    }

    /** The node at a point of a tile. Roads cut at a tile's edge go on from the same node in the next. */
    private fun node(tx: Int, ty: Int, px: Int, py: Int): Node {
        val x = when { px <= SEAM -> 0; px >= EXTENT - SEAM -> EXTENT; else -> px }
        val y = when { py <= SEAM -> 0; py >= EXTENT - SEAM -> EXTENT; else -> py }
        val gx = tx * EXTENT + x
        val gy = ty * EXTENT + y
        nodes[key(gx, gy)]?.let { return it }
        // The two sides of an edge can be a unit or two apart along it too.
        if (x == 0 || x == EXTENT) for (d in -SEAM..SEAM) nodes[key(gx, gy + d)]?.let { return it }
        if (y == 0 || y == EXTENT) for (d in -SEAM..SEAM) nodes[key(gx + d, gy)]?.let { return it }
        val world = tiles.toDouble() * EXTENT
        return Node(gx, gy, Mercator.lat(gy / world), Mercator.lon(gx / world)).also { nodes[key(gx, gy)] = it }
    }

    /** Reads whatever roads go on from a node. */
    fun reach(node: Node) {
        val tx = Math.floorDiv(node.x, EXTENT)
        val ty = Math.floorDiv(node.y, EXTENT)
        val left = Math.floorMod(node.x, EXTENT) == 0
        val up = Math.floorMod(node.y, EXTENT) == 0
        if (!left && !up) return
        load(tx, ty)
        if (left) load(tx - 1, ty)
        if (up) load(tx, ty - 1)
        if (left && up) load(tx - 1, ty - 1)
    }

    /**
     * The nearest roads to a point that pass [usable], the nearest first. Looks no further than
     * [within] metres, and gives only those not much further off than the first.
     */
    fun near(at: LatLon, within: Double, usable: (Edge) -> Boolean): List<Snap> {
        val wx = Mercator.x(at.lon) * tiles
        val wy = Mercator.y(at.lat) * tiles
        val metresPerTile = 40_075_016.0 * kotlin.math.cos(Math.toRadians(at.lat)) / tiles
        val around = within / metresPerTile
        val found = ArrayList<Snap>()
        for (tx in kotlin.math.floor(wx - around).toInt()..kotlin.math.floor(wx + around).toInt()) {
            for (ty in kotlin.math.floor(wy - around).toInt()..kotlin.math.floor(wy + around).toInt()) {
                load(tx, ty)
                for (e in byTile[key(tx, ty)].orEmpty()) {
                    if (!usable(e)) continue
                    val dx = (e.to.x - e.from.x).toDouble()
                    val dy = (e.to.y - e.from.y).toDouble()
                    val t = (((wx * EXTENT - e.from.x) * dx + (wy * EXTENT - e.from.y) * dy) / (dx * dx + dy * dy)).coerceIn(0.0, 1.0)
                    val away = hypot(e.from.x + t * dx - wx * EXTENT, e.from.y + t * dy - wy * EXTENT) / EXTENT * metresPerTile
                    if (away <= within) found += Snap(e, t,
                        e.from.lat + (e.to.lat - e.from.lat) * t, e.from.lon + (e.to.lon - e.from.lon) * t, away)
                }
            }
        }
        found.sortBy { it.away }
        val first = found.firstOrNull() ?: return found
        return found.takeWhile { it.away <= first.away + SPARE }.take(MOST_SNAPS)
    }

    private companion object {
        /** How close to a tile's edge a point counts as on it. */
        const val SEAM = 3
        /** A point can be nearest to a road that leads nowhere, so a few others are tried too. */
        const val SPARE = 60.0
        const val MOST_SNAPS = 8
    }
}
