package com.darwinmaps.app.routing

import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Apple's roads often cross, or end against one another, with no point in common: a straight
 * avenue need not have one where a street meets it. Cuts the pieces there, so that one can turn.
 *
 * Nothing else tells a bridge from a junction, so motorways are only joined where a road ends on
 * them or on another motorway.
 */
internal fun joined(pieces: List<Piece>): List<Piece> {
    // How many pieces end at each point, and which pieces pass through each cell.
    val ends = HashMap<Long, Int>()
    val grid = HashMap<Int, MutableList<Int>>()
    pieces.forEachIndexed { i, p ->
        ends.merge(point(p.x0, p.y0), 1, Int::plus)
        ends.merge(point(p.x1, p.y1), 1, Int::plus)
        for (cx in (minOf(p.x0, p.x1) - TOUCH shr CELL)..(maxOf(p.x0, p.x1) + TOUCH shr CELL)) {
            for (cy in (minOf(p.y0, p.y1) - TOUCH shr CELL)..(maxOf(p.y0, p.y1) + TOUCH shr CELL)) {
                grid.getOrPut(cx * 1000 + cy) { ArrayList() } += i
            }
        }
    }

    // Where to cut each piece: how far along, by the point.
    val cuts = HashMap<Int, HashMap<Long, Float>>()
    fun cut(i: Int, x: Int, y: Int, along: Float) {
        cuts.getOrPut(i) { HashMap(4) }[point(x, y)] = along
    }

    /** Cuts piece [i] if the end of [other] at [x], [y] lies on it. */
    fun touch(x: Int, y: Int, other: Piece, i: Int): Boolean {
        val p = pieces[i]
        if (x == p.x0 && y == p.y0 || x == p.x1 && y == p.y1) return false
        // A motorway that goes on from a point over it is a bridge, not a turning.
        val motorway = p.kind == RoadClass.Motorway || other.kind == RoadClass.Motorway
        if (motorway && other.kind != p.kind && ends[point(x, y)] != 1) return false
        val dx = (p.x1 - p.x0).toFloat()
        val dy = (p.y1 - p.y0).toFloat()
        val along = ((x - p.x0) * dx + (y - p.y0) * dy) / (dx * dx + dy * dy)
        if (along <= 0 || along >= 1 || hypot(p.x0 + along * dx - x, p.y0 + along * dy - y) > TOUCH) return false
        cut(i, x, y, along)
        return true
    }

    fun meet(i: Int, j: Int) {
        val a = pieces[i]
        val b = pieces[j]
        if (a.level != b.level) return
        var touching = touch(a.x0, a.y0, a, j)
        touching = touch(a.x1, a.y1, a, j) || touching
        touching = touch(b.x0, b.y0, b, i) || touching
        touching = touch(b.x1, b.y1, b, i) || touching
        if (touching || a.kind == RoadClass.Motorway || b.kind == RoadClass.Motorway) return
        val ax = (a.x1 - a.x0).toFloat()
        val ay = (a.y1 - a.y0).toFloat()
        val bx = (b.x1 - b.x0).toFloat()
        val by = (b.y1 - b.y0).toFloat()
        val across = ax * by - ay * bx
        if (across == 0f) return
        val alongA = ((b.x0 - a.x0) * by - (b.y0 - a.y0) * bx) / across
        val alongB = ((b.x0 - a.x0) * ay - (b.y0 - a.y0) * ax) / across
        if (alongA <= 0 || alongA >= 1 || alongB <= 0 || alongB >= 1) return
        val x = (a.x0 + alongA * ax).roundToInt()
        val y = (a.y0 + alongA * ay).roundToInt()
        cut(i, x, y, alongA)
        cut(j, x, y, alongB)
    }

    for (among in grid.values) {
        for (i in among.indices) for (j in i + 1 until among.size) meet(among[i], among[j])
    }

    if (cuts.isEmpty()) return pieces
    val out = ArrayList<Piece>(pieces.size + cuts.size * 2)
    pieces.forEachIndexed { i, p ->
        var x = p.x0
        var y = p.y0
        fun to(nx: Int, ny: Int) {
            if (nx != x || ny != y) out += Piece(x, y, nx, ny, p.kind, p.oneWay, p.name, p.level)
            x = nx
            y = ny
        }
        cuts[i]?.entries?.sortedBy { it.value }?.forEach { to((it.key shr 32).toInt(), it.key.toInt()) }
        to(p.x1, p.y1)
    }
    return out
}

private fun point(x: Int, y: Int) = x.toLong() shl 32 or (y.toLong() and 0xffffffffL)

/** The side of the cells that pieces are sorted into, as a power of two. */
private const val CELL = 8
/** How close to a road another's end counts as on it, in the units of a tile. */
private const val TOUCH = 3
