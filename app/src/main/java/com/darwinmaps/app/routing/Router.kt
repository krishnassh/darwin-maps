package com.darwinmaps.app.routing

import com.darwinmaps.app.LatLon
import com.darwinmaps.app.distanceOnEarth
import java.util.PriorityQueue

/** How someone gets about: which roads they may take, and how fast they are on each. */
enum class Travel(val mode: String, private val fastest: Double) {
    Driving("driving", 100.0), Walking("walking", 5.0), Cycling("cycling", 17.0);

    /** Kilometres an hour on a road of a kind, or 0 where one may not go. */
    fun speed(kind: RoadClass, avoidHighways: Boolean = false): Double = when (this) {
        Driving -> when (kind) {
            RoadClass.Path -> 0.0
            RoadClass.Service -> 12.0
            RoadClass.Street -> 30.0
            RoadClass.Secondary -> 40.0
            RoadClass.Primary -> 50.0
            RoadClass.Trunk -> if (avoidHighways) 15.0 else 75.0
            RoadClass.Motorway -> if (avoidHighways) 10.0 else 95.0
        }
        Walking -> when (kind) {
            RoadClass.Motorway -> 0.0
            // Possible, but there is mostly something pleasanter close by.
            RoadClass.Trunk -> 3.5
            else -> 4.8
        }
        Cycling -> when (kind) {
            RoadClass.Motorway -> 0.0
            RoadClass.Trunk -> 9.0
            RoadClass.Path -> 8.0
            RoadClass.Service -> 12.0
            else -> 16.0
        }
    }

    val limitsDirection get() = this != Walking

    /** The most metres a second on any road. */
    val most get() = fastest / 3.6

    companion object {
        fun of(mode: String) = entries.firstOrNull { it.mode == mode } ?: Driving
    }
}

/** Where a path runs along one road, from one point of it to another. */
class Leg(val edge: Edge, val fromLat: Double, val fromLon: Double, val toLat: Double, val toLon: Double) {
    val meters = distanceOnEarth(fromLat, fromLon, toLat, toLon)
}

class Path(
    val legs: List<Leg>,
    /** The node at the end of each leg but the last. */
    val joints: List<Node>,
    val seconds: Double,
)

/** Finds the quickest way over a graph, by A*. */
class Router(
    private val graph: RoadGraph,
    private val travel: Travel,
    private val avoidHighways: Boolean = false,
    /** Called now and then, and may throw to give up. */
    private val check: () -> Unit = {},
) {
    private class Label(val node: Node, var cost: Double, var by: Edge?, var from: Label?) { var done = false }
    private class Entry(val label: Label, val cost: Double, val guess: Double) : Comparable<Entry> {
        override fun compareTo(other: Entry) = guess.compareTo(other.guess)
    }

    fun usable(edge: Edge) = travel.speed(edge.kind, avoidHighways) > 0

    private fun seconds(edge: Edge, meters: Double) = meters / (travel.speed(edge.kind, avoidHighways) / 3.6)

    private fun may(edge: Edge, forwards: Boolean) = forwards || !edge.oneWay || !travel.limitsDirection

    /**
     * The quickest way from one of [starts] to one of [goals], or null if there is none.
     * [penalty] makes roads dearer, to find other ways than one already found.
     */
    fun find(starts: List<Snap>, goals: List<Snap>, penalty: Map<Edge, Double> = emptyMap()): Path? {
        if (starts.isEmpty() || goals.isEmpty()) return null
        val from = LatLon(starts[0].lat, starts[0].lon)
        val to = LatLon(goals[0].lat, goals[0].lon)
        // On long journeys a slightly longer way is worth finding it much sooner.
        val eager = if (distanceOnEarth(from.lat, from.lon, to.lat, to.lon) > LONG) 1.2 else 1.0
        fun left(n: Node) = distanceOnEarth(n.lat, n.lon, to.lat, to.lon) / travel.most * eager

        val labels = HashMap<Node, Label>()
        val open = PriorityQueue<Entry>()
        fun offer(node: Node, cost: Double, by: Edge?, previous: Label?) {
            val label = labels.getOrPut(node) { Label(node, Double.MAX_VALUE, null, null) }
            if (label.done || cost >= label.cost) return
            label.cost = cost
            label.by = by
            label.from = previous
            open.add(Entry(label, cost, cost + left(node)))
        }

        // Getting to the road from where one is counts on foot, so that nearer roads are preferred.
        fun gap(snap: Snap) = snap.away / WALK * 2

        var best = Double.MAX_VALUE
        var bestPath: (() -> Path)? = null

        // Both on the same road: perhaps there is no corner to go round.
        for (a in starts) for (b in goals) {
            if (a.edge !== b.edge || !may(a.edge, b.along >= a.along)) continue
            val meters = a.edge.meters * kotlin.math.abs(b.along - a.along)
            val cost = gap(a) + gap(b) + seconds(a.edge, meters)
            if (cost < best) {
                best = cost
                bestPath = { Path(listOf(Leg(a.edge, a.lat, a.lon, b.lat, b.lon)), emptyList(), seconds(a.edge, meters)) }
            }
        }

        val first = HashMap<Node, Snap>()
        for (s in starts) {
            fun begin(node: Node, share: Double) {
                val cost = gap(s) + seconds(s.edge, s.edge.meters * share)
                if (cost < (labels[node]?.cost ?: Double.MAX_VALUE)) {
                    first[node] = s
                    offer(node, cost, null, null)
                }
            }
            if (may(s.edge, true)) begin(s.edge.to, 1 - s.along)
            if (may(s.edge, false)) begin(s.edge.from, s.along)
        }

        var expanded = 0
        while (true) {
            val entry = open.poll() ?: break
            if (entry.guess >= best) break
            val label = entry.label
            if (label.done || entry.cost > label.cost) continue
            label.done = true
            val node = label.node
            if (++expanded % 512 == 0) {
                check()
                if (graph.size > MOST_NODES) return null
            }

            for (g in goals) {
                val forwards = node === g.edge.from
                if (!forwards && node !== g.edge.to || !may(g.edge, forwards)) continue
                val cost = label.cost + gap(g) + seconds(g.edge, g.edge.meters * if (forwards) g.along else 1 - g.along) +
                    turn(node, label.by, g.edge)
                if (cost < best) {
                    best = cost
                    bestPath = { path(label, first, g) }
                }
            }

            graph.reach(node)
            // Far from both ends, only roads that go somewhere are worth looking at.
            val away = minOf(distanceOnEarth(node.lat, node.lon, from.lat, from.lon), distanceOnEarth(node.lat, node.lon, to.lat, to.lon))
            for (e in node.edges) {
                if (e === label.by || !usable(e) || !may(e, node === e.from)) continue
                if (away > FAR && travel == Travel.Driving && e.kind < RoadClass.Secondary) continue
                offer(e.other(node), label.cost + seconds(e, e.meters) * (penalty[e] ?: 1.0) + turn(node, label.by, e), e, label)
            }
        }
        return bestPath?.invoke()
    }

    /** Seconds lost in turning from one road into another where several meet. */
    private fun turn(at: Node, from: Edge?, into: Edge): Double {
        if (from == null || at.edges.size < 3 || travel == Travel.Walking) return 0.0
        val a = from.other(at)
        val b = into.other(at)
        val inX = (at.x - a.x).toDouble()
        val inY = (at.y - a.y).toDouble()
        val outX = (b.x - at.x).toDouble()
        val outY = (b.y - at.y).toDouble()
        val straight = (inX * outX + inY * outY) / (kotlin.math.hypot(inX, inY) * kotlin.math.hypot(outX, outY))
        return when { straight > 0.7 -> 1.0; straight > -0.5 -> 7.0; else -> 30.0 }
    }

    private fun path(end: Label, first: Map<Node, Snap>, goal: Snap): Path {
        val chain = generateSequence(end) { it.from }.toList().asReversed()
        val start = first.getValue(chain.first().node)
        val legs = ArrayList<Leg>(chain.size + 1)
        legs += Leg(start.edge, start.lat, start.lon, chain.first().node.lat, chain.first().node.lon)
        for (i in 1 until chain.size) {
            val a = chain[i - 1].node
            val b = chain[i].node
            legs += Leg(chain[i].by!!, a.lat, a.lon, b.lat, b.lon)
        }
        legs += Leg(goal.edge, end.node.lat, end.node.lon, goal.lat, goal.lon)
        // Time without the penalties that only steer the search.
        var seconds = 0.0
        legs.forEachIndexed { i, leg ->
            seconds += seconds(leg.edge, leg.meters)
            if (i > 0) seconds += turn(chain[i - 1].node, legs[i - 1].edge, leg.edge)
        }
        return Path(legs, chain.map { it.node }, seconds)
    }

    private companion object {
        const val WALK = 1.3
        /** Metres from both ends beyond which small roads are passed over. */
        const val FAR = 6_000.0
        const val LONG = 20_000.0
        /** More would not fit into the memory a phone gives an app. */
        const val MOST_NODES = 700_000
    }
}
