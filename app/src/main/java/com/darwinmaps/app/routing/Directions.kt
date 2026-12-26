package com.darwinmaps.app.routing

import com.darwinmaps.app.LatLon
import com.darwinmaps.app.apple.route
import com.darwinmaps.app.distanceOnEarth
import com.darwinmaps.app.metres
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.roundToInt

/** Says what to do where along a path, from the shape of the roads that meet. */
object Directions {
    /** A manoeuvre at a point of the line. [turn] is in degrees, to the right if positive. */
    private class Move(val at: Int, val turn: Double, val arrow: String, val road: String)

    fun route(path: Path, travel: Travel, note: String) = build(path, travel).let { (line, steps, name) ->
        route(name, line.zipWithNext { a, b -> distanceOnEarth(a.lat, a.lon, b.lat, b.lon) }.sum(),
            path.seconds.roundToInt(), note, line, steps)
    }

    private fun build(path: Path, travel: Travel): Triple<List<LatLon>, List<Triple<Int, String, String>>, String> {
        val line = ArrayList<LatLon>()
        line += LatLon(path.legs[0].fromLat, path.legs[0].fromLon)
        // Which point of the line each leg ends at.
        val ends = IntArray(path.legs.size)
        val roads = LinkedHashMap<String, Double>()
        path.legs.forEachIndexed { i, leg ->
            val to = LatLon(leg.toLat, leg.toLon)
            if (leg.meters > 0.05) line += to
            ends[i] = line.lastIndex
            if (leg.edge.name.isNotEmpty()) roads.merge(leg.edge.name, leg.meters, Double::plus)
        }
        if (line.size < 2) line += LatLon(path.legs.last().toLat, path.legs.last().toLon)

        val moves = ArrayList<Move>()
        path.joints.forEachIndexed { i, node ->
            val move = move(line, ends[i], node, path.legs[i].edge, path.legs[i + 1].edge, travel) ?: return@forEachIndexed
            val last = moves.lastOrNull()
            // Across a road with two carriageways, two turns are one.
            if (last != null && between(line, last.at, move.at) < TOGETHER) {
                moves.removeAt(moves.lastIndex)
                // From the way in before the first to the way out after the second. Adding the two up would
                // count a corner twice where the second still sees it behind itself.
                val turn = angle(bearing(line, last.at, forwards = false), bearing(line, move.at, forwards = true))
                moves += Move(last.at, turn, if (abs(turn) > SLIGHT) arrow(turn) else move.arrow, move.road)
            } else {
                moves += move
            }
        }

        val first = path.legs.firstOrNull { it.meters > 0.05 }?.edge ?: path.legs[0].edge
        val steps = ArrayList<Triple<Int, String, String>>()
        steps += Triple(0, "STRAIGHT", "Head ${compass(bearing(line, 0, forwards = true))}" + on(first.name, "on"))
        for (move in moves) steps += Triple(move.at, move.arrow, words(move.arrow, move.road))
        steps += Triple(line.lastIndex, "ARRIVE", "Arrive at your destination")
        return Triple(line, steps, roads.maxByOrNull { it.value }?.key.orEmpty())
    }

    private fun move(line: List<LatLon>, at: Int, node: Node, into: Edge, out: Edge, travel: Travel): Move? {
        fun open(e: Edge) = travel.speed(e.kind) > 0 && (!travel.limitsDirection || !e.oneWay || e.from === node)
        val others = node.edges.filter { it !== into && it !== out && open(it) }
        // A bend with nowhere else to go needs no words.
        if (others.isEmpty()) return null

        val heading = bearing(line, at, forwards = false)
        val turn = angle(heading, bearing(line, at, forwards = true))
        val turns = others.map { e ->
            val end = e.other(node)
            val (east, north) = metres(node.lat, node.lon, end.lat, end.lon)
            e to angle(heading, Math.toDegrees(atan2(east, north)))
        }
        val renamed = out.name.isNotEmpty() && out.name != into.name
        val side = if (turn < 0) "LEFT" else "RIGHT"
        val straighter = turns.any { abs(it.second) < abs(turn) - 10 }

        val arrow = when {
            abs(turn) > BACK -> "U_TURN"
            out.kind == RoadClass.Motorway && into.kind < RoadClass.Motorway -> "RAMP_$side"
            into.kind == RoadClass.Motorway && out.kind < RoadClass.Motorway -> "RAMP_$side"
            abs(turn) > AROUND -> arrow(turn)
            // The road bends where another leaves it.
            !renamed && turns.none { it.first.name == out.name && abs(it.second) < abs(turn) } &&
                out.name.isNotEmpty() && abs(turn) < AROUND -> null
            abs(turn) > SLIGHT && (renamed || straighter) -> arrow(turn)
            // Two ways that part gently.
            turns.any { abs(it.second - turn) < FORK && it.first.kind >= out.kind && it.first.name != into.name } &&
                (renamed || out.kind >= RoadClass.Trunk) ->
                if (turns.minBy { abs(it.second - turn) }.second > turn) "KEEP_LEFT" else "KEEP_RIGHT"
            renamed && into.name.isNotEmpty() -> "STRAIGHT"
            else -> null
        } ?: return null
        return Move(at, turn, arrow, out.name)
    }

    private fun arrow(turn: Double): String {
        val side = if (turn < 0) "LEFT" else "RIGHT"
        return when {
            abs(turn) > BACK -> "U_TURN"
            abs(turn) > SHARP -> "SHARP_$side"
            abs(turn) > AROUND -> "${side}_TURN"
            else -> "SLIGHT_$side"
        }
    }

    private fun words(arrow: String, road: String): String {
        val side = if ("LEFT" in arrow) "left" else "right"
        return when {
            arrow == "U_TURN" -> "Make a U-turn" + on(road, "onto")
            arrow.startsWith("RAMP") -> "Take the ramp on the $side" + on(road, "onto")
            arrow.startsWith("KEEP") -> "Keep $side" + on(road, "onto")
            arrow.startsWith("SHARP") -> "Take a sharp $side" + on(road, "onto")
            arrow.startsWith("SLIGHT") -> "Bear $side" + on(road, "onto")
            arrow == "STRAIGHT" -> "Continue" + on(road, "onto")
            else -> "Turn $side" + on(road, "onto")
        }
    }

    private fun on(road: String, word: String) = if (road.isEmpty()) "" else " $word $road"

    /** Which way the line goes on from a point, or came to it, taken over a few metres. */
    private fun bearing(line: List<LatLon>, at: Int, forwards: Boolean): Double {
        val step = if (forwards) 1 else -1
        var end = at
        var gone = 0.0
        while (end + step in line.indices && gone < LOOK) {
            gone += distanceOnEarth(line[end].lat, line[end].lon, line[end + step].lat, line[end + step].lon)
            end += step
        }
        val a = line[if (forwards) at else end]
        val b = line[if (forwards) end else at]
        val (east, north) = metres(a.lat, a.lon, b.lat, b.lon)
        return Math.toDegrees(atan2(east, north))
    }

    private fun between(line: List<LatLon>, from: Int, to: Int) =
        (from until to).sumOf { distanceOnEarth(line[it].lat, line[it].lon, line[it + 1].lat, line[it + 1].lon) }

    private fun angle(from: Double, to: Double) = ((to - from) % 360 + 540) % 360 - 180

    private fun compass(bearing: Double) =
        listOf("north", "northeast", "east", "southeast", "south", "southwest", "west", "northwest")[
            Math.floorMod((bearing / 45).roundToInt(), 8)]

    /** Metres over which a direction is taken. */
    private const val LOOK = 20.0
    /** Manoeuvres closer together than this are one. */
    private const val TOGETHER = 20.0
    // Degrees.
    private const val SLIGHT = 20.0
    private const val AROUND = 45.0
    private const val SHARP = 125.0
    private const val BACK = 160.0
    private const val FORK = 40.0
}
